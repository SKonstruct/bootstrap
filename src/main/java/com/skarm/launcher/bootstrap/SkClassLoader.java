package com.skarm.launcher.bootstrap;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;

/**
 * Rewrites ProjectXSceneConfig (the one stable-named base of every place config); fails open to UNAVAILABLE. Also makes
 * DiscordClient refuse to construct: its native SDK ships for desktop only, and the missing library otherwise ends the
 * boot. And gives Strafe a key in the control scheme that has none ({@link PlaceHook#keys}).
 */
final class SkClassLoader extends URLClassLoader {

    static final String SCENE_CONFIG = "com.threerings.projectx.data.ProjectXSceneConfig";
    static final String DISCORD_CLIENT = "com.threerings.discord.DiscordClient";
    static final String CONTROL_SCHEME = "com.threerings.projectx.client.Command$ControlScheme";
    private static final String HOOK = PlaceHook.class.getName();

    SkClassLoader(URL[] urls, ClassLoader parent) {
        super(urls, parent);
    }

    /** Loads the scene config now so the state is known before the first place is entered. */
    void preload() {
        try {
            Class.forName(SCENE_CONFIG, false, this);
        } catch (Throwable t) {
            System.err.println("[SkBootstrap] place hook: " + SCENE_CONFIG + " did not load: " + t);
            System.setProperty(PlaceHook.STATE_PROPERTY, PlaceHook.UNAVAILABLE);
        }
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        if (!name.equals(SCENE_CONFIG) && !name.equals(HOOK) && !name.equals(DISCORD_CLIENT)
            && !name.equals(CONTROL_SCHEME)) {
            return super.loadClass(name, resolve);
        }
        synchronized (getClassLoadingLock(name)) {
            Class<?> c = findLoadedClass(name);
            if (c == null) {
                c = switch (name) {
                    case DISCORD_CLIENT -> defineDiscordClient();
                    case CONTROL_SCHEME -> defineControlScheme();
                    case SCENE_CONFIG -> defineSceneConfig();
                    default -> defineHook();
                };
            }
            if (resolve) resolveClass(c);
            return c;
        }
    }

    private Class<?> defineHook() throws ClassNotFoundException {
        byte[] bytes = read(PlaceHook.class.getClassLoader(), HOOK);
        if (bytes == null) throw new ClassNotFoundException(HOOK);
        return defineClass(HOOK, bytes, 0, bytes.length);
    }

    private Class<?> defineDiscordClient() throws ClassNotFoundException {
        byte[] original = read(this, DISCORD_CLIENT);
        if (original == null) throw new ClassNotFoundException(DISCORD_CLIENT);
        byte[] bytes = original;
        try {
            bytes = PlaceInstrumenter.failConstructors(original, this, "Discord is not available on this device");
        } catch (Throwable t) {
            System.err.println("[SkBootstrap] discord: could not rewrite " + DISCORD_CLIENT + ": " + t);
        }
        return defineClass(DISCORD_CLIENT, bytes, 0, bytes.length);
    }

    private Class<?> defineControlScheme() throws ClassNotFoundException {
        byte[] original = read(this, CONTROL_SCHEME);
        if (original == null) throw new ClassNotFoundException(CONTROL_SCHEME);
        byte[] bytes = original;
        try {
            bytes = PlaceInstrumenter.bindStrafe(original, this);
        } catch (Throwable t) {
            System.err.println("[SkBootstrap] strafe: could not rewrite " + CONTROL_SCHEME + ": " + t);
        }
        return defineClass(CONTROL_SCHEME, bytes, 0, bytes.length);
    }

    private Class<?> defineSceneConfig() throws ClassNotFoundException {
        byte[] original = read(this, SCENE_CONFIG);
        if (original == null) throw new ClassNotFoundException(SCENE_CONFIG);
        byte[] bytes = original;
        try {
            bytes = PlaceInstrumenter.instrumentConstructors(original, this);
            System.setProperty(PlaceHook.STATE_PROPERTY, PlaceHook.IDLE);
        } catch (Throwable t) {
            System.err.println("[SkBootstrap] place hook: could not rewrite " + SCENE_CONFIG + ": " + t);
            System.setProperty(PlaceHook.STATE_PROPERTY, PlaceHook.UNAVAILABLE);
        }
        return defineClass(SCENE_CONFIG, bytes, 0, bytes.length);
    }

    private static byte[] read(ClassLoader from, String className) {
        try (InputStream in = from.getResourceAsStream(className.replace('.', '/') + ".class")) {
            return in == null ? null : in.readAllBytes();
        } catch (IOException e) {
            return null;
        }
    }
}
