package com.skarm.launcher.bootstrap;

import com.threerings.getdown.data.EnvConfig;
import com.threerings.getdown.launcher.Getdown;

import java.io.File;
import java.io.FilenameFilter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/** Entry point called from native code once the JVM is up: runs Getdown headless, then the game in-process. */
public final class SkBootstrap {

    private static final String SK_MAIN_CLASS = "com.threerings.projectx.client.ProjectXApp";

    /** One of the editors pack's tools instead of the game; the host sets both (SKradle's editors, run on the game's classes). */
    private static final String EDITOR_CLASS = emptyToNull(System.getenv("SK_EDITOR_CLASS"));
    private static final String EDITOR_JAR = emptyToNull(System.getenv("SK_EDITOR_JAR"));

    private static String emptyToNull(String s) {
        return s == null || s.isEmpty() ? null : s;
    }

    /** args[0] = appdir; the rest are forwarded to the game's main. */
    public static void main(String[] args) {
        if (args.length < 1) {
            throw new IllegalArgumentException("SkBootstrap requires appdir as first argument");
        }
        File appDir = new File(args[0]);
        String[] skArgs = (args.length > 1)
            ? java.util.Arrays.copyOfRange(args, 1, args.length)
            : new String[0];

        System.out.println("[SkBootstrap] appdir = " + appDir);
        System.out.println("[SkBootstrap] sk args = " + java.util.Arrays.toString(skArgs));

        if (EDITOR_CLASS == null) signInToSteam();

        HeadlessGetdown gd = runGetdown(appDir);
        if (gd != null && gd.timedOut()) {
            System.err.println("[SkBootstrap] getdown timed out, trying once more: " + gd.failure());
            gd = runGetdown(appDir);
        }
        if (gd == null) return;

        if (gd.failure() != null) {
            System.err.println("[SkBootstrap] getdown failed: " + gd.failure());
            fail("The game's updater failed. Check your connection and free space, then try again.\n" + gd.failure());
            return;
        }
        if (gd.exitCode() != null) {
            System.out.println("[SkBootstrap] getdown exited with code " + gd.exitCode());
            fail("The game's updater stopped (code " + gd.exitCode() + "). Share the log if it persists.");
            return;
        }
        if (!gd.wasLaunchRequested()) {
            System.out.println("[SkBootstrap] getdown completed without requesting launch");
            fail("The game's updater finished without starting the game. Share the log if it persists.");
            return;
        }

        // Taken before any game or mod code loads, and never put in the environment or argv (crash reports print it).
        String[] login = takeWebLogin();

        // Platform parent; getdown jars excluded (loaded twice they error out), Android LWJGL jars added
        // (the desktop ones lack the Android natives).
        ClassLoader skParent = ClassLoader.getPlatformClassLoader();
        URLClassLoader skCl = buildSkClassLoader(appDir, skParent);
        if (skCl == null) return;

        Thread.currentThread().setContextClassLoader(skCl);
        ((SkClassLoader) skCl).preload();
        startPlaceWatcher();

        try {
            Class<?> glfw = skCl.loadClass("org.lwjgl.glfw.GLFW");
            registerGlfwNatives(glfw);
        } catch (Throwable t) {
            System.err.println("[SkBootstrap] registerGlfwNatives failed:");
            t.printStackTrace();
            // SK sometimes works without them.
        }

        applyExtraProperties(appDir);
        // Sent only if the game targets its server, since a game update can restore the stock config after the launcher
        // edited it.
        if (EDITOR_CLASS == null && login != null) {
            skArgs = withSavedLogin(skArgs, login[0], login[1], System.getenv("SK_LOGIN_HOST"), configuredHost(skCl));
        }
        if (EDITOR_CLASS != null) {
            try {
                skCl.loadClass("org.lwjgl.glfw.GLFW").getMethod("startAwtOverlay").invoke(null);
            } catch (Throwable e) {
                System.err.println("[SkBootstrap] awt overlay: " + e);
            }
        }
        if (EDITOR_CLASS != null) {
            System.setProperty("flatlaf.useWindowDecorations", "false"); // an empty title bar costs a strip of a small screen
            readAsLinux("com.formdev.flatlaf.util.SystemInfo", skCl);
        }
        final String mainName = EDITOR_CLASS != null ? EDITOR_CLASS : SK_MAIN_CLASS;

        try {
            System.out.println("[SkBootstrap] invoking " + mainName + ".main(" + skArgs.length + " args)");
            Class<?> skMain = Class.forName(mainName, true, skCl);
            Method main;
            try {
                main = skMain.getMethod("main", String[].class);
                main.invoke(null, (Object) skArgs);
            } catch (NoSuchMethodException noArgs) { // Java 25 launch protocol, as Silverweave's
                Method simple = skMain.getDeclaredMethod("main");
                simple.setAccessible(true);
                simple.invoke(null);
            }
            System.out.println("[SkBootstrap] " + mainName + ".main returned");
        } catch (Throwable t) {
            System.err.println("[SkBootstrap] SK launch threw:");
            t.printStackTrace();
            fail("The game stopped while starting. Share the log if it keeps happening.", t);
        }
    }

    /** Null when it never finished; the failure is already shown. */
    private static HeadlessGetdown runGetdown(File appDir) {
        HeadlessGetdown gd = new HeadlessGetdown(newEnvConfig(appDir));
        try {
            System.out.println("[SkBootstrap] Getdown.run() spawned");
            Getdown.run(gd);
        } catch (Throwable t) {
            System.err.println("[SkBootstrap] Getdown.run() threw:");
            t.printStackTrace();
            fail("The game's updater could not start (" + t.getClass().getSimpleName() + ").");
            return null;
        }

        try {
            System.out.println("[SkBootstrap] awaiting getdown completion (stall limit "
                + STALL_MINUTES + " min)…");
            boolean ok = gd.awaitCompletionUnlessStalled(TimeUnit.MINUTES.toMillis(STALL_MINUTES));
            if (!ok) {
                String stuck = stuckAt();
                System.err.println("[SkBootstrap] getdown stalled" + stuck);
                gd.releaseLock();
                fail("The game's updater stopped responding. Check your connection and try again." + stuck);
                return null;
            }
        } catch (InterruptedException e) {
            System.err.println("[SkBootstrap] interrupted waiting for getdown");
            return null;
        }
        return gd;
    }

    /** FlatLaf reads os.name once and on "Mac OS X" starts the Aqua look and feel, which the iOS JRE lacks. */
    private static void readAsLinux(String className, ClassLoader cl) {
        String real = System.getProperty("os.name");
        if (real == null || !real.startsWith("Mac")) return;
        System.setProperty("os.name", "Linux");
        try {
            Class.forName(className, true, cl);
        } catch (Throwable e) {
            System.err.println("[SkBootstrap] " + className + ": " + e);
        } finally {
            System.setProperty("os.name", real);
        }
    }

    /** {user, password} from the host, which hands them out once; null if there are none. */
    private static String[] takeWebLogin() {
        try {
            String both = nativeTakeWebLogin();
            if (both == null) return null;
            String[] login = both.split("\n", 2);
            return login.length == 2 ? login : null;
        } catch (UnsatisfiedLinkError e) {
            System.err.println("[SkBootstrap] no saved-login bridge in this host");
            return null;
        }
    }

    static String[] withSavedLogin(String[] skArgs, String user, String pass) {
        if (skArgs.length > 0 || user == null || user.isEmpty() || pass == null || pass.isEmpty()) {
            return skArgs;
        }
        return new String[] {user, pass};
    }

    static String[] withSavedLogin(String[] skArgs, String user, String pass, String expectedHost, String actualHost) {
        if (expectedHost != null && !expectedHost.isEmpty() && !expectedHost.equals(actualHost)) {
            if (user != null && !user.isEmpty()) {
                System.err.println("[SkBootstrap] saved login withheld: the game is set up for "
                    + actualHost + ", the login is for " + expectedHost);
            }
            return skArgs;
        }
        return withSavedLogin(skArgs, user, pass);
    }

    private static String configuredHost(ClassLoader loader) {
        try (java.io.InputStream in = loader.getResourceAsStream("deployment.properties")) {
            if (in == null) return null;
            java.util.Properties props = new java.util.Properties();
            props.load(in);
            return props.getProperty("server_host");
        } catch (java.io.IOException e) {
            return null;
        }
    }

    /** The -D lines of extra.txt; the JVM is already running, so only system properties can still apply. */
    static Map<String, String> extraProperties(List<String> lines) {
        Map<String, String> props = new LinkedHashMap<>();
        for (String raw : lines) {
            String line = raw.trim();
            int eq = line.indexOf('=');
            if (line.startsWith("-D") && eq > 2) {
                String key = line.substring(2, eq).trim();
                if (!key.isEmpty()) props.put(key, line.substring(eq + 1)); // setProperty throws on "", losing every later line
            }
        }
        return props;
    }

    private static void applyExtraProperties(File appDir) {
        File extra = new File(appDir, "extra.txt");
        if (!extra.isFile()) return;
        try {
            Map<String, String> props = extraProperties(Files.readAllLines(extra.toPath(), StandardCharsets.UTF_8));
            for (Map.Entry<String, String> e : props.entrySet()) {
                System.setProperty(e.getKey(), e.getValue());
            }
            // Keys only: a value can be a password.
            System.out.println("[SkBootstrap] extra.txt properties: " + props.keySet());
        } catch (Exception e) {
            System.err.println("[SkBootstrap] could not read extra.txt: " + e);
        }
    }

    private static final int STALL_MINUTES = 2;

    /** "\n" and where getdown's thread is, for the report; empty when no thread is in getdown. */
    private static String stuckAt() {
        for (Map.Entry<Thread, StackTraceElement[]> e : Thread.getAllStackTraces().entrySet()) {
            if (e.getKey() == Thread.currentThread()) continue;
            StackTraceElement[] stack = e.getValue();
            if (Arrays.stream(stack).noneMatch(f -> f.getClassName().startsWith("com.threerings.getdown"))) continue;
            return "\n" + stack[0] + " <- " + Arrays.stream(stack)
                .filter(f -> f.getClassName().startsWith("com.threerings."))
                .limit(3).map(StackTraceElement::toString).collect(Collectors.joining(" <- "));
        }
        return "";
    }

    /** Hosts without nativeBootFailed (older builds, iOS) fall back to the overlay text. */
    private static void fail(String message) {
        fail(message, null);
    }

    /** The host shows only the first line to the user and sends the rest with the report. */
    private static void fail(String message, Throwable cause) {
        if (cause != null) message = message + '\n' + describe(cause);
        try {
            nativeBootFailed(message);
            return;
        } catch (Throwable notRegistered) {
            // fall through
        }
        try {
            nativeLaunchStatus(message);
        } catch (Throwable ignored) {
            // best effort
        }
    }

    /** The game's classes are obfuscated, so the top frame is what locates the fault. */
    static String describe(Throwable t) {
        Throwable root = t;
        while (root instanceof InvocationTargetException && root.getCause() != null) root = root.getCause();
        StringBuilder sb = new StringBuilder(root.getClass().getName());
        String message = root.getMessage();
        if (message != null && !message.isEmpty()) sb.append(": ").append(message);
        StackTraceElement[] frames = root.getStackTrace();
        if (frames.length > 0) sb.append(" at ").append(frames[0]);
        String line = sb.toString().replaceAll("\\s+", " ");
        return line.length() <= 400 ? line : line.substring(0, 400);
    }

    /** getdown.txt stays as served: it is digested, and any edit makes Getdown redownload mod changes. */
    private static EnvConfig newEnvConfig(File appDir) {
        return new EnvConfig(appDir);
    }

    private static final Set<String> SK_LWJGL_OVERRIDES = new HashSet<>();
    static {
        SK_LWJGL_OVERRIDES.add("lwjgl.jar");
        SK_LWJGL_OVERRIDES.add("lwjgl-opengl.jar");
        SK_LWJGL_OVERRIDES.add("lwjgl-openal.jar");
        SK_LWJGL_OVERRIDES.add("lwjgl-glfw.jar");
    }

    private static final Set<String> EXCLUDE_FROM_SK = new HashSet<>();
    static {
        EXCLUDE_FROM_SK.add("getdown-pro.jar");
        EXCLUDE_FROM_SK.add("getdown-pro-new.jar");
        EXCLUDE_FROM_SK.add("sk-bootstrap.jar");
    }

    /**
     * Steam mode only: signs in before the updater and game start, so the QR is the first thing shown. frenchpress
     * stores the refresh token from its own loader; the game's copy signs in from it, or is told not to ask on cancel.
     */
    private static void signInToSteam() {
        try {
            runSteamSignIn();
        } finally {
            // The host turns landscape once sign-in is over, so it needs this even when nothing was shown.
            try {
                nativeHideSignIn();
            } catch (Throwable ignored) {
                // a host without the native: nothing waits for it
            }
        }
    }

    private static void runSteamSignIn() {
        String fpJar = System.getProperty("frenchpress.jar");
        if (fpJar == null || fpJar.isEmpty()) return;
        File fp = new File(fpJar);
        if (!fp.isFile()) return; // buildSkClassLoader reports it
        // A stored token means the game's own frenchpress signs in silently.
        String credFile = System.getenv("FRENCHPRESS_CRED_FILE");
        if (credFile != null && new File(credFile).isFile()) return;
        try {
            URL own = SkBootstrap.class.getProtectionDomain().getCodeSource().getLocation();
            // NativeBridgePrompt (this jar) must see frenchpress's CredentialPrompt: one loader.
            URLClassLoader cl = new URLClassLoader(new URL[] { own, fp.toURI().toURL() },
                ClassLoader.getPlatformClassLoader());
            Object session = Class.forName("co.frenchpress.SteamSession", true, cl)
                .getMethod("get").invoke(null);
            if (session == null) {
                System.out.println("[SkBootstrap] no Steam sign-in; continuing without Steam");
                System.setProperty("frenchpress.signInDeclined", "true");
                return;
            }
            session.getClass().getMethod("disconnect").invoke(session);
            System.out.println("[SkBootstrap] signed in to Steam before launch");
        } catch (Throwable t) {
            System.err.println("[SkBootstrap] Steam sign-in before launch failed:");
            t.printStackTrace();
            System.setProperty("frenchpress.signInDeclined", "true");
        }
    }

    private static URLClassLoader buildSkClassLoader(File appDir, ClassLoader parent) {
        File codeDir = new File(appDir, "code");
        File[] skJars = codeDir.listFiles((FilenameFilter) (dir, name) -> name.endsWith(".jar"));
        if (skJars == null || skJars.length == 0) {
            System.err.println("[SkBootstrap] no jars in " + codeDir + " — getdown didn't populate code/?");
            return null;
        }

        List<URL> urls = new ArrayList<>();
        int included = 0, skippedLwjgl = 0, skippedExcluded = 0, skippedNatives = 0;
        try {
            // First, so our shadow classes (org.lwjgl.glfw.GLFW) win over upstream.
            File ownJar = new File(codeDir, "sk-bootstrap.jar");
            if (ownJar.isFile()) {
                urls.add(ownJar.toURI().toURL());
                System.out.println("[SkBootstrap] sk-bootstrap.jar pinned first on SK classpath");
            }

            // Ahead of the SK jars so its com.threerings.froth.* shadows the copies in projectx-pcode.jar.
            // Set by sklauncher.c in Steam mode only: a stored token must not override a web launch.
            String fpJar = System.getProperty("frenchpress.jar");
            if (fpJar != null && !fpJar.isEmpty()) {
                File fp = new File(fpJar);
                if (fp.isFile()) {
                    urls.add(fp.toURI().toURL());
                    System.out.println("[SkBootstrap] frenchpress.jar pinned ahead of SK jars: " + fp);
                } else {
                    System.err.println("[SkBootstrap] -Dfrenchpress.jar set but missing: " + fp);
                }
            }

            // The pack's own classes win (spiralview's hooks need its Clyde); the host strips its desktop LWJGL.
            if (EDITOR_CLASS != null && EDITOR_JAR != null) {
                File pack = new File(EDITOR_JAR);
                if (pack.isFile()) urls.add(pack.toURI().toURL());
                else System.err.println("[SkBootstrap] editors pack missing: " + pack);
            }

            for (File jar : skJars) {
                String name = jar.getName();
                if (EXCLUDE_FROM_SK.contains(name))                     { skippedExcluded++; continue; }
                if (SK_LWJGL_OVERRIDES.contains(name))                  { skippedLwjgl++;    continue; }
                if (name.startsWith("lwjgl-") && name.contains("-natives-")) { skippedNatives++; continue; }
                urls.add(jar.toURI().toURL());
                included++;
            }

            File lwjglDir = new File(appDir.getParentFile(), "lwjgl/jars");
            File[] ourLwjgl = lwjglDir.listFiles((dir, name) -> name.endsWith(".jar"));
            int androidLwjgl = 0;
            if (ourLwjgl != null) {
                for (File jar : ourLwjgl) { urls.add(jar.toURI().toURL()); androidLwjgl++; }
            }

            System.out.println("[SkBootstrap] SK classpath: " + included + " SK jars + "
                + androidLwjgl + " Android LWJGL jars; "
                + "skipped " + skippedExcluded + " excluded, "
                + skippedLwjgl + " replaced LWJGL, " + skippedNatives + " natives");
        } catch (Throwable t) {
            System.err.println("[SkBootstrap] failed to build classpath URLs:");
            t.printStackTrace();
            return null;
        }

        return new SkClassLoader(urls.toArray(new URL[0]), parent);
    }

    private static native void registerGlfwNatives(Class<?> glfwClass);

    /** 0 = not in a level, 1 = in a level, -1 = hook not installed (host then always shows combat buttons). */
    static native void nativeCombatState(int state);

    private static native String nativeTakeWebLogin();

    /** PlaceHook runs in the game's loader, so it leaves its answer in a system property. */
    private static void startPlaceWatcher() {
        Thread t = new Thread(() -> {
            String last = null;
            while (true) {
                String now = System.getProperty(PlaceHook.STATE_PROPERTY);
                if (now != null && !now.equals(last)) {
                    last = now;
                    System.out.println("[SkBootstrap] place: " + now);
                    try {
                        nativeCombatState(PlaceHook.COMBAT.equals(now) ? 1 : PlaceHook.UNAVAILABLE.equals(now) ? -1 : 0);
                    } catch (UnsatisfiedLinkError e) {
                        // The host registers natives late (iOS) or never (older builds): retry.
                        last = null;
                    }
                }
                try {
                    Thread.sleep(250);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "sk-place-watcher");
        t.setDaemon(true);
        t.start();
    }

    // Natives below are registered from sklauncher.c and bridge HotSpot to ART's NativeBridge, which the two
    // VMs cannot call directly. Each is a no-op until registration runs; none blocks.

    static native void nativeLaunchStatus(String message);

    static native void nativeBootFailed(String message);

    /** Foreground service that keeps :game alive while the user tabs out to approve the Steam sign-in. */
    static native void nativeSteamKeepAlive(boolean active);

    /**
     * qrModules is one row per line, '1' dark and '0' light, no quiet zone. NativeBridgePrompt runs in SK's
     * loader and must call this system-loader copy: the one whose natives the host registered.
     */
    static native void nativeShowSignIn(String challengeUrl, String qrModules);

    static native void nativeHideSignIn();

    static native boolean nativeSignInCancelled();

    // Hosts without the password natives still sign in by QR: NativeBridgePrompt treats a missing one as not offered.

    /**
     * kind is "credentials", "guard-device" or "guard-email". detail: why the last credentials were refused,
     * or the masked address for guard-email. retry: the previous Guard code was refused.
     */
    static native void nativeShowSignInForm(String kind, String detail, boolean retry);

    /** Cleared when the user goes back to the QR code; not a cancel. */
    static native boolean nativeSignInPasswordRequested();

    /** {@code "username\npassword"} once after submit, else null. */
    static native String nativeTakeSignInCredentials();

    static native String nativeTakeSignInGuardCode();

    private SkBootstrap() {}
}
