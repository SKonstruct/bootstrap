package org.lwjgl.glfw;

import org.lwjgl.PointerBuffer;

import java.nio.IntBuffer;

/**
 * Pure-Java shadow of LWJGL's GLFW (no libglfw.so here; upstream's clinit would throw UnsatisfiedLinkError).
 * Only this entry point is shadowed, and only what SK uses. Null/0 from queries such as glfwGetVideoModes is
 * intentional: SK handles it.
 */
public final class GLFW {

    private GLFW() {}

    public static final int GLFW_JOYSTICK_HAT_BUTTONS = 0x50001;
    public static final int GLFW_COCOA_CHDIR_RESOURCES = 0x51001;
    public static final int GLFW_COCOA_MENUBAR = 0x51002;
    public static final int GLFW_X11_XCB_VULKAN_SURFACE = 0x52001;
    public static final int GLFW_PLATFORM = 0x50003;

    public static final int GLFW_JOYSTICK_1 = 0;
    public static final int GLFW_JOYSTICK_LAST = 15;

    public static boolean glfwInit() {
        return true;
    }

    public static void glfwTerminate() { /* no-op */ }

    public static void glfwInitHint(int hint, int value) { /* no-op */ }

    // Input arrives as 4-int records [type, a, b, c] in a native ring buffer (filled on the UI thread). Draining it
    // in glfwPollEvents fires SK's callbacks on the polling thread, as desktop GLFW does.
    private static final int EV_CURSOR_POS   = 1; // a=x, b=y (framebuffer px, y-down)
    private static final int EV_MOUSE_BUTTON = 2; // a=button, b=action (1=press,0=release)
    private static final int EV_SCROLL       = 3; // a=delta (+/-1)
    private static final int EV_KEY          = 4; // a=key, b=action, c=mods
    private static final int EV_CHAR         = 5; // a=codepoint
    private static final int EV_FRAMEBUFFER_SIZE = 6; // a=width, b=height (framebuffer px)

    private static final int DRAIN_RECORDS = 256;
    private static final int[] drainBuf = new int[DRAIN_RECORDS * 4];
    private static native int nativeDrainInput(int[] out);
    private static native void nativeAwtFrame(int width, int height, int[] argb);
    private static native void nativeCanvasRect(int x, int y, int w, int h, int canvasW, int canvasH);

    // Editor mode: cacio's Swing windows are copied to the activity's overlay, and touches also go to cacio.
    private static volatile boolean awtOverlay;
    private static java.lang.invoke.MethodHandle awtInput;

    public static void startAwtOverlay() {
        try {
            Class<?> input = Class.forName("com.github.caciocavallosilano.cacio.ctc.CTCAndroidInput");
            awtInput = java.lang.invoke.MethodHandles.publicLookup().findStatic(input, "receiveData",
                    java.lang.invoke.MethodType.methodType(void.class, int.class, int.class, int.class, int.class, int.class));
            Class<?> screen = Class.forName("com.github.caciocavallosilano.cacio.ctc.CTCScreen");
            java.lang.invoke.MethodHandle rgb = java.lang.invoke.MethodHandles.publicLookup().findStatic(screen,
                    "getCurrentScreenRGB", java.lang.invoke.MethodType.methodType(int[].class));
            Class<?> factory = Class.forName("com.github.caciocavallosilano.cacio.peer.managed.FullScreenWindowFactory");
            java.lang.invoke.MethodHandle dim = java.lang.invoke.MethodHandles.publicLookup().findStatic(factory,
                    "getScreenDimension", java.lang.invoke.MethodType.methodType(java.awt.Dimension.class));
            awtOverlay = true;
            Thread t = new Thread(() -> {
                int tick = 0;
                int[] raw = null;
                int[] last = null;
                while (true) {
                    try {
                        Thread.sleep(16);
                        glfwPollEvents();
                        if (++tick % 3 != 0) continue;
                        int[] px = (int[]) rgb.invoke();
                        if (px == null) continue;
                        if (raw != null && java.util.Arrays.equals(raw, px)) continue;
                        raw = px.clone();
                        java.awt.Dimension d = (java.awt.Dimension) dim.invoke();
                        awtW = d.width;
                        awtH = d.height;
                        last = raw.clone();
                        canvasSeen = false;
                        canvasWindow = null;
                        for (java.awt.Window w : java.awt.Window.getWindows()) clearGlCanvas(w, last, d.width, d.height);
                        restoreWindowsAboveCanvas(raw, last, d.width, d.height);
                        if (!canvasSeen) sendCanvasRect(0, 0, 0, 0, 0, 0);
                        int top = Math.min(titleTop, d.height - 1);
                        if ((long) d.width * d.height == last.length) {
                            nativeAwtFrame(d.width, d.height - top, top == 0 ? last : java.util.Arrays.copyOfRange(last, top * d.width, last.length));
                        }
                    } catch (Throwable ignored) {
                        // cacio's screen does not exist until the first window is shown
                    }
                }
            }, "sk-awt-overlay");
            t.setDaemon(true);
            t.start();
        } catch (Throwable e) {
            System.err.println("[GLFW] awt overlay unavailable: " + e);
        }
    }

    // The 3D view is the Android surface behind the overlay, so the canvas's rectangle must stay transparent.
    private static void clearGlCanvas(java.awt.Component c, int[] px, int sw, int sh) {
        if (c.getClass().getName().contains("GLCanvas") && c.isShowing()) {
            java.awt.Point p = c.getLocationOnScreen();
            int x0 = Math.max(0, p.x), y0 = Math.max(0, p.y);
            int x1 = Math.min(sw, p.x + c.getWidth()), y1 = Math.min(sh, p.y + c.getHeight());
            for (int y = y0; y < y1; y++) java.util.Arrays.fill(px, y * sw + x0, y * sw + Math.max(x0, x1), 0);
            // The game's viewport is relative to the canvas; the surface is the whole window, so tell native where the canvas is.
            canvasSeen = true;
            canvasWindow = javax.swing.SwingUtilities.getWindowAncestor(c);
            titleTop = canvasWindow == null ? 0 : canvasWindow.getInsets().top;
            // Silverweave never creates a GLFW window, so the surface's size is only known once asked.
            int[] dims = nativeGetSurfaceSize();
            if (dims != null && dims.length >= 2 && dims[0] > 0 && dims[1] > 0) {
                width = dims[0];
                height = dims[1];
            }
            long fx = (long) width, fy = (long) height;
            int top = titleTop, vh = sh - top;
            sendCanvasRect((int) (p.x * fx / sw), (int) (fy - (long) (p.y - top + c.getHeight()) * fy / vh),
                    (int) (c.getWidth() * fx / sw), (int) (c.getHeight() * fy / vh), c.getWidth(), c.getHeight());
            return;
        }
        if (c instanceof java.awt.Container) {
            for (java.awt.Component k : ((java.awt.Container) c).getComponents()) clearGlCanvas(k, px, sw, sh);
        }
    }

    private static boolean canvasSeen;
    private static java.awt.Window canvasWindow;
    // The frame's empty title bar: cropped from the picture, and added back to the pointer's y.
    private static volatile int titleTop;
    private static volatile int awtW, awtH;

    // The host's pointer is in the surface's pixels; cacio's screen may be a different size, with the title bar above what is shown.
    private static int awtX(int x) {
        return awtW > 0 && width > 0 ? (int) ((long) x * awtW / width) : x;
    }

    private static int awtY(int y) {
        int shown = awtH - titleTop;
        return (shown > 0 && height > 0 ? (int) ((long) y * shown / height) : y) + titleTop;
    }
    private static java.util.Set<java.awt.Window> painted = java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());

    // Swing opens a menu that overlaps the heavyweight canvas as its own window: it must stay visible over the cleared rectangle,
    // and it arrives unpainted into cacio's buffer until it is validated and repainted once each time it opens.
    private static void restoreWindowsAboveCanvas(int[] raw, int[] out, int sw, int sh) {
        if (canvasWindow == null) return;
        java.util.Set<java.awt.Window> now = java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());
        for (java.awt.Window w : java.awt.Window.getWindows()) {
            if (w == canvasWindow || !w.isShowing() || w.getOwner() == null) continue;
            now.add(w);
            if (!painted.contains(w)) java.awt.EventQueue.invokeLater(() -> { w.invalidate(); w.validate(); w.repaint(); });
            java.awt.Point p = w.getLocationOnScreen();
            int x0 = Math.max(0, p.x), x1 = Math.min(sw, p.x + w.getWidth());
            int y0 = Math.max(0, p.y), y1 = Math.min(sh, p.y + w.getHeight());
            for (int y = y0; y < y1; y++) if (x1 > x0) System.arraycopy(raw, y * sw + x0, out, y * sw + x0, x1 - x0);
        }
        painted = now;
    }
    private static long canvasKey;

    private static void sendCanvasRect(int x, int y, int w, int h, int cw, int ch) {
        long key = (((((x * 31L + y) * 31 + w) * 31 + h) * 31 + cw) * 31 + ch);
        if (key == canvasKey) return;
        canvasKey = key;
        nativeCanvasRect(x, y, w, h, cw, ch);
    }

    private static boolean awtInputFailed;

    private static void toAwt(int type, int a, int b, int c) {
        try {
            awtInput.invokeExact(type, a, b, c, 0);
        } catch (Throwable e) {
            if (!awtInputFailed) {
                awtInputFailed = true;
                System.err.println("[GLFW] awt input: " + e);
            }
        }
    }

    // Printable keys reach AWT as characters; these are the ones that do not.
    private static int awtKey(int glfw) {
        switch (glfw) {
            case 259: return 8;    // backspace
            case 261: return 127;  // delete
            case 258: return 9;    // tab
            case 257: case 335: return 10; // enter, keypad enter
            case 256: return 27;   // escape
            case 262: return 39;   // right
            case 263: return 37;   // left
            case 264: return 40;   // down
            case 265: return 38;   // up
            case 268: return 36;   // home
            case 269: return 35;   // end
            case 266: return 33;   // page up
            case 267: return 34;   // page down
            default: return 0;
        }
    }

    private static int awtButton(int glfw) {
        return glfw == 0 ? 16 : glfw == 1 ? 4 : 8;
    }

    public static void glfwPollEvents() {
        int n;
        do {
            n = nativeDrainInput(drainBuf);
            for (int i = 0; i < n; i++) {
                int base = i * 4;
                int type = drainBuf[base];
                int a = drainBuf[base + 1];
                int b = drainBuf[base + 2];
                int c = drainBuf[base + 3];
                switch (type) {
                    case EV_CURSOR_POS:
                        cursorX = a;
                        cursorY = b;
                        if (awtOverlay) toAwt(1003, awtX(a), awtY(b), 0);
                        if (cursorPosCb != null) cursorPosCb.invoke(FAKE_WINDOW, cursorX, cursorY);
                        break;
                    case EV_MOUSE_BUTTON:
                        mouseButtons[a & 0x7] = (b != 0);
                        if (awtOverlay) toAwt(1006, awtButton(a), b, 0);
                        if (mouseButtonCb != null) mouseButtonCb.invoke(FAKE_WINDOW, a, b, 0);
                        break;
                    case EV_SCROLL:
                        if (awtOverlay) for (int k = Math.abs(a); k > 0; k--) toAwt(1007, a > 0 ? -1 : 1, 0, 0);
                        if (scrollCb != null) scrollCb.invoke(FAKE_WINDOW, 0.0, a);
                        break;
                    case EV_KEY:
                        if (b != 0) pressedKeys.add(a); else pressedKeys.remove(a);
                        if (awtOverlay && b != 2) {
                            int vk = awtKey(a);
                            if (vk != 0) toAwt(1005, 0, vk, b);
                        }
                        if (keyCb != null) keyCb.invoke(FAKE_WINDOW, a, a /*scancode*/, b, c);
                        break;
                    case EV_CHAR:
                        if (awtOverlay) toAwt(1000, a, 0, 0);
                        if (charCb != null) charCb.invoke(FAKE_WINDOW, a);
                        break;
                    case EV_FRAMEBUFFER_SIZE:
                        width = a;
                        height = b;
                        if (framebufferSizeCb != null) framebufferSizeCb.invoke(FAKE_WINDOW, width, height);
                        if (windowSizeCb != null) windowSizeCb.invoke(FAKE_WINDOW, width, height);
                        break;
                    default:
                        break;
                }
            }
        } while (n == DRAIN_RECORDS); // buffer was full; keep draining
    }

    public static void glfwWaitEvents() { /* no-op */ }

    public static void glfwWaitEventsTimeout(double timeout) { /* no-op */ }

    public static void glfwPostEmptyEvent() { /* no-op */ }

    public static long glfwGetPrimaryMonitor() {
        // Non-zero handle: SK needs a monitor, none is enumerated.
        return 1L;
    }

    public static PointerBuffer glfwGetMonitors() {
        return null;
    }

    public static long glfwGetWindowMonitor(long window) {
        // 0 = windowed; SK's isFullscreen then returns false.
        return 0L;
    }

    public static void glfwGetMonitorPos(long monitor, int[] x, int[] y) {
        if (x != null && x.length > 0) x[0] = 0;
        if (y != null && y.length > 0) y[0] = 0;
    }
    public static void glfwGetMonitorWorkarea(long monitor, int[] x, int[] y, int[] w, int[] h) {
        if (x != null && x.length > 0) x[0] = 0;
        if (y != null && y.length > 0) y[0] = 0;
        if (w != null && w.length > 0) w[0] = width;
        if (h != null && h.length > 0) h[0] = height;
    }
    public static void glfwGetMonitorPhysicalSize(long monitor, int[] mmW, int[] mmH) {
        // Assumes 96 DPI.
        if (mmW != null && mmW.length > 0) mmW[0] = width * 254 / 960;
        if (mmH != null && mmH.length > 0) mmH[0] = height * 254 / 960;
    }
    public static void glfwGetMonitorContentScale(long monitor, float[] xs, float[] ys) {
        if (xs != null && xs.length > 0) xs[0] = 1.0f;
        if (ys != null && ys.length > 0) ys[0] = 1.0f;
    }
    public static String glfwGetMonitorName(long monitor) { return "android-surface"; }
    public static GLFWGammaRamp glfwGetGammaRamp(long monitor) { return null; }
    public static void glfwSetGamma(long monitor, float gamma) { /* no-op */ }
    public static void glfwSetGammaRamp(long monitor, GLFWGammaRamp ramp) { /* no-op */ }
    public static long glfwGetMonitorUserPointer(long monitor) { return 0L; }
    public static void glfwSetMonitorUserPointer(long monitor, long pointer) { /* no-op */ }

    public static GLFWVidMode glfwGetVideoMode(long monitor) {
        return null;
    }

    public static GLFWVidMode.Buffer glfwGetVideoModes(long monitor) {
        return null;
    }

    public static void glfwDefaultWindowHints() { /* no-op */ }
    public static void glfwWindowHint(int hint, int value) { /* no-op */ }
    public static void glfwWindowHint(int hint, boolean value) { /* no-op */ }
    public static void glfwWindowHintString(int hint, CharSequence value) { /* no-op */ }
    public static void glfwWindowHintString(int hint, java.nio.ByteBuffer value) { /* no-op */ }

    private static final long FAKE_WINDOW = 0xBEEF7AC0; // any non-zero sentinel
    private static volatile boolean shouldClose = false;
    // Just above SK's minimum.
    private static volatile int width = 1280;
    private static volatile int height = 720;

    private static volatile double cursorX = 0, cursorY = 0;
    private static final boolean[] mouseButtons = new boolean[8];
    private static final java.util.Set<Integer> pressedKeys =
        java.util.concurrent.ConcurrentHashMap.newKeySet();

    // Kept as the *I functional interfaces SK passes; SK ignores the "previous callback" return value.
    private static GLFWKeyCallbackI         keyCb;
    private static GLFWCharCallbackI        charCb;
    private static GLFWMouseButtonCallbackI mouseButtonCb;
    private static GLFWCursorPosCallbackI   cursorPosCb;
    private static GLFWScrollCallbackI      scrollCb;
    private static GLFWWindowFocusCallbackI focusCb;
    private static GLFWFramebufferSizeCallbackI framebufferSizeCb;
    private static GLFWWindowSizeCallbackI      windowSizeCb;

    public static long glfwCreateWindow(int w, int h, CharSequence title, long monitor, long share) {
        // SK asks for a size; Android and EGL decide the real one.
        int[] dims = nativeGetSurfaceSize();
        if (dims != null && dims.length >= 2 && dims[0] > 0 && dims[1] > 0) {
            width = dims[0];
            height = dims[1];
        } else {
            width = w;
            height = h;
        }
        return FAKE_WINDOW;
    }

    private static native int[] nativeGetSurfaceSize();
    public static void glfwDestroyWindow(long window) { /* no-op */ }
    public static void glfwShowWindow(long window) { /* no-op */ }
    public static void glfwHideWindow(long window) { /* no-op */ }
    public static void glfwFocusWindow(long window) { /* no-op */ }
    public static void glfwRequestWindowAttention(long window) { /* no-op */ }
    public static void glfwSetWindowTitle(long window, CharSequence title) { /* no-op */ }
    public static void glfwSetWindowTitle(long window, java.nio.ByteBuffer title) { /* no-op */ }
    public static void glfwSetWindowSize(long window, int w, int h) { width = w; height = h; }
    public static void glfwSetWindowPos(long window, int x, int y) { /* no-op */ }
    public static void glfwSetWindowMonitor(long window, long monitor, int x, int y, int w, int h, int refresh) {
        width = w; height = h;
    }
    public static void glfwSetWindowIcon(long window, GLFWImage.Buffer images) { /* no-op */ }
    public static void glfwSetWindowIcon(long window, GLFWImage image) { /* no-op */ }
    public static void glfwSetWindowAspectRatio(long window, int numer, int denom) { /* no-op */ }
    public static void glfwSetWindowSizeLimits(long window, int minW, int minH, int maxW, int maxH) { /* no-op */ }
    public static void glfwIconifyWindow(long window) { /* no-op */ }
    public static void glfwRestoreWindow(long window) { /* no-op */ }
    public static void glfwMaximizeWindow(long window) { /* no-op */ }
    // Report a focused, visible, non-minimised window: SK refuses to render otherwise.
    public static int glfwGetWindowAttrib(long window, int attrib) {
        switch (attrib) {
            case 0x00020001: return 1; // GLFW_FOCUSED
            case 0x00020002: return 0; // GLFW_ICONIFIED
            case 0x00020003: return 0; // GLFW_RESIZABLE
            case 0x00020004: return 1; // GLFW_VISIBLE
            case 0x00020005: return 0; // GLFW_DECORATED
            case 0x00020006: return 0; // GLFW_AUTO_ICONIFY
            case 0x00020007: return 0; // GLFW_FLOATING
            case 0x00020008: return 0; // GLFW_MAXIMIZED
            case 0x00020009: return 0; // GLFW_CENTER_CURSOR
            case 0x0002000A: return 0; // GLFW_TRANSPARENT_FRAMEBUFFER
            case 0x0002000B: return 1; // GLFW_HOVERED
            case 0x0002000C: return 0; // GLFW_FOCUS_ON_SHOW
            case 0x00022002: return 2; // GLFW_CONTEXT_VERSION_MAJOR
            case 0x00022003: return 1; // GLFW_CONTEXT_VERSION_MINOR
            case 0x00022004: return 0; // GLFW_CONTEXT_REVISION
            case 0x00022008: return 0; // GLFW_OPENGL_PROFILE = ANY
            default:         return 0;
        }
    }
    public static void glfwSetWindowAttrib(long window, int attrib, int value) { /* no-op */ }
    public static long glfwGetWindowUserPointer(long window) { return 0L; }
    public static void glfwSetWindowUserPointer(long window, long pointer) { /* no-op */ }

    public static boolean glfwWindowShouldClose(long window) { return shouldClose; }
    public static void glfwSetWindowShouldClose(long window, boolean v) { shouldClose = v; }

    public static void glfwGetFramebufferSize(long window, IntBuffer w, IntBuffer h) {
        if (w != null) w.put(0, width);
        if (h != null) h.put(0, height);
    }
    public static void glfwGetFramebufferSize(long window, int[] w, int[] h) {
        if (w != null && w.length > 0) w[0] = width;
        if (h != null && h.length > 0) h[0] = height;
    }
    public static void glfwGetWindowSize(long window, IntBuffer w, IntBuffer h) {
        glfwGetFramebufferSize(window, w, h);
    }
    public static void glfwGetWindowSize(long window, int[] w, int[] h) {
        glfwGetFramebufferSize(window, w, h);
    }
    public static void glfwGetWindowPos(long window, int[] x, int[] y) {
        if (x != null && x.length > 0) x[0] = 0;
        if (y != null && y.length > 0) y[0] = 0;
    }
    public static void glfwGetWindowContentScale(long window, float[] xs, float[] ys) {
        if (xs != null && xs.length > 0) xs[0] = 1.0f;
        if (ys != null && ys.length > 0) ys[0] = 1.0f;
    }

    public static void glfwMakeContextCurrent(long window) { nativeMakeContextCurrent(window); }
    public static long glfwGetCurrentContext() { return FAKE_WINDOW; }
    public static void glfwSwapBuffers(long window) { nativeSwapBuffers(window); }
    public static void glfwSwapInterval(int interval) { /* no-op */ }

    private static native void nativeMakeContextCurrent(long window);
    private static native void nativeSwapBuffers(long window);

    public static GLFWErrorCallback glfwSetErrorCallback(GLFWErrorCallbackI cb) { return null; }
    public static GLFWKeyCallback glfwSetKeyCallback(long window, GLFWKeyCallbackI cb) { keyCb = cb; return null; }
    public static GLFWCharCallback glfwSetCharCallback(long window, GLFWCharCallbackI cb) { charCb = cb; return null; }
    public static GLFWCharModsCallback glfwSetCharModsCallback(long window, GLFWCharModsCallbackI cb) { return null; }
    public static GLFWMouseButtonCallback glfwSetMouseButtonCallback(long window, GLFWMouseButtonCallbackI cb) { mouseButtonCb = cb; return null; }
    public static GLFWCursorPosCallback glfwSetCursorPosCallback(long window, GLFWCursorPosCallbackI cb) { cursorPosCb = cb; return null; }
    public static GLFWCursorEnterCallback glfwSetCursorEnterCallback(long window, GLFWCursorEnterCallbackI cb) { return null; }
    public static GLFWScrollCallback glfwSetScrollCallback(long window, GLFWScrollCallbackI cb) { scrollCb = cb; return null; }
    public static GLFWFramebufferSizeCallback glfwSetFramebufferSizeCallback(long window, GLFWFramebufferSizeCallbackI cb) { framebufferSizeCb = cb; return null; }
    public static GLFWWindowSizeCallback glfwSetWindowSizeCallback(long window, GLFWWindowSizeCallbackI cb) { windowSizeCb = cb; return null; }
    public static GLFWWindowPosCallback glfwSetWindowPosCallback(long window, GLFWWindowPosCallbackI cb) { return null; }
    public static GLFWWindowFocusCallback glfwSetWindowFocusCallback(long window, GLFWWindowFocusCallbackI cb) { focusCb = cb; return null; }
    public static GLFWWindowCloseCallback glfwSetWindowCloseCallback(long window, GLFWWindowCloseCallbackI cb) { return null; }
    public static GLFWWindowIconifyCallback glfwSetWindowIconifyCallback(long window, GLFWWindowIconifyCallbackI cb) { return null; }
    public static GLFWWindowMaximizeCallback glfwSetWindowMaximizeCallback(long window, GLFWWindowMaximizeCallbackI cb) { return null; }
    public static GLFWWindowRefreshCallback glfwSetWindowRefreshCallback(long window, GLFWWindowRefreshCallbackI cb) { return null; }
    public static GLFWDropCallback glfwSetDropCallback(long window, GLFWDropCallbackI cb) { return null; }
    public static GLFWMonitorCallback glfwSetMonitorCallback(GLFWMonitorCallbackI cb) { return null; }

    public static int glfwGetKey(long window, int key) {
        return pressedKeys.contains(key) ? 1 /* GLFW_PRESS */ : 0 /* GLFW_RELEASE */;
    }
    public static int glfwGetMouseButton(long window, int button) {
        return (button >= 0 && button < mouseButtons.length && mouseButtons[button]) ? 1 : 0;
    }
    public static void glfwGetCursorPos(long window, double[] xs, double[] ys) {
        if (xs != null && xs.length > 0) xs[0] = cursorX;
        if (ys != null && ys.length > 0) ys[0] = cursorY;
    }
    public static void glfwSetCursorPos(long window, double x, double y) { cursorX = x; cursorY = y; }
    public static void glfwSetInputMode(long window, int mode, int value) {
        if (mode == GLFW_CURSOR) {
            cursorHidden = value == GLFW_CURSOR_HIDDEN || value == GLFW_CURSOR_DISABLED;
            publishCursor();
        }
    }
    public static int glfwGetInputMode(long window, int mode) { return 0; }

    // The game's cursor art comes via glfwCreateCursor; with no window system here the selected one goes to the
    // native side to draw. A standard (shape) cursor has no art and shows nothing.
    private static final int GLFW_CURSOR = 0x33001;
    private static final int GLFW_CURSOR_HIDDEN = 0x34002;
    private static final int GLFW_CURSOR_DISABLED = 0x34003;
    private static final int MAX_CURSOR_PIXELS = 128 * 128;

    private static final class CursorImage {
        final int width, height, hotX, hotY;
        final byte[] rgba;

        CursorImage(int width, int height, byte[] rgba, int hotX, int hotY) {
            this.width = width;
            this.height = height;
            this.rgba = rgba;
            this.hotX = hotX;
            this.hotY = hotY;
        }
    }

    private static final java.util.Map<Long, CursorImage> cursors = new java.util.concurrent.ConcurrentHashMap<>();
    private static long nextCursor = 0x100L;
    private static volatile long currentCursor = 0L;
    private static volatile boolean cursorHidden = false;
    private static CursorImage publishedCursor;
    private static boolean cursorPublished;

    /** (0, 0, null, 0, 0) means no art. */
    private static native void nativeSetCursor(int width, int height, byte[] rgba, int hotX, int hotY);

    private static synchronized void publishCursor() {
        CursorImage image = cursorHidden ? null : cursors.get(currentCursor);
        if (cursorPublished && image == publishedCursor) return;
        cursorPublished = true;
        publishedCursor = image;
        try {
            if (image == null) nativeSetCursor(0, 0, null, 0, 0);
            else nativeSetCursor(image.width, image.height, image.rgba, image.hotX, image.hotY);
        } catch (UnsatisfiedLinkError e) {
            // Older native library without the cursor hook: no visible cursor.
        }
    }

    public static synchronized long glfwCreateCursor(GLFWImage image, int xhot, int yhot) {
        long handle = ++nextCursor;
        try {
            int w = image.width(), h = image.height();
            if (w > 0 && h > 0 && (long) w * h <= MAX_CURSOR_PIXELS) {
                byte[] rgba = new byte[w * h * 4];
                image.pixels(rgba.length).get(rgba);
                cursors.put(handle, new CursorImage(w, h, rgba, xhot, yhot));
            }
        } catch (RuntimeException | LinkageError e) {
        }
        return handle;
    }
    public static synchronized long glfwCreateStandardCursor(int shape) { return ++nextCursor; }
    public static void glfwDestroyCursor(long cursor) {
        cursors.remove(cursor);
        if (currentCursor == cursor) {
            currentCursor = 0L;
            publishCursor();
        }
    }
    // In-game copy and paste only: the host clipboard is not bridged, and the game calls these without a guard.
    private static volatile String clipboard = "";
    public static void glfwSetClipboardString(long window, CharSequence string) { clipboard = string.toString(); }
    public static String glfwGetClipboardString(long window) { return clipboard; }

    public static void glfwSetCursor(long window, long cursor) {
        currentCursor = cursor;
        publishCursor();
    }
    public static boolean glfwRawMouseMotionSupported() { return false; }

    public static double glfwGetTime() { return System.nanoTime() / 1e9; }
    public static void glfwSetTime(double time) { /* no-op */ }
    public static long glfwGetTimerValue() { return System.nanoTime(); }
    public static long glfwGetTimerFrequency() { return 1_000_000_000L; }
    public static String glfwGetVersionString() { return "3.4.1 (sk-launcher shadow)"; }
    public static void glfwGetVersion(int[] major, int[] minor, int[] rev) {
        if (major != null && major.length > 0) major[0] = 3;
        if (minor != null && minor.length > 0) minor[0] = 4;
        if (rev != null && rev.length > 0)   rev[0]   = 1;
    }
    public static String glfwGetKeyName(int key, int scancode) { return null; }
    public static int glfwGetKeyScancode(int key) { return key; }

    // One virtual controller on jid 0, backed by native Android input state already in the GLFW standard layout.
    private static final int GP_BUTTONS = 15;
    private static final int GP_AXES = 6;
    private static final int GP_AXIS_LEFT_TRIGGER = 4;
    private static final int GP_AXIS_RIGHT_TRIGGER = 5;
    private static final byte[] gpButtons = new byte[GP_BUTTONS];
    private static final float[] gpAxes = new float[GP_AXES];
    private static native boolean nativeGetGamepadState(byte[] outButtons, float[] outAxes);

    // Always connected: SK binds its controller commands once, early, and only if a pad is present then, so one that appeared
    // later (touch controls switched on in Haven, a pad paired mid-game) would have no bindings. With no source it reads as at rest.
    public static boolean glfwJoystickPresent(int jid) {
        return jid == GLFW_JOYSTICK_1;
    }
    public static boolean glfwJoystickIsGamepad(int jid) {
        return jid == GLFW_JOYSTICK_1;
    }
    private static void readGamepad() {
        if (nativeGetGamepadState(gpButtons, gpAxes)) return;
        java.util.Arrays.fill(gpButtons, (byte) 0);
        java.util.Arrays.fill(gpAxes, 0f);
        gpAxes[GP_AXIS_LEFT_TRIGGER] = -1f;
        gpAxes[GP_AXIS_RIGHT_TRIGGER] = -1f;
    }
    // SK validates controller bindings (PseudoKeys.isValid) through these raw reads, so back them with the same state.
    private static java.nio.FloatBuffer joyAxesBuf;
    private static java.nio.ByteBuffer  joyButtonsBuf;
    public static java.nio.FloatBuffer glfwGetJoystickAxes(int jid) {
        if (jid != GLFW_JOYSTICK_1) return null;
        readGamepad();
        if (joyAxesBuf == null) {
            joyAxesBuf = java.nio.ByteBuffer.allocateDirect(GP_AXES * 4)
                .order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer();
        }
        joyAxesBuf.clear();
        joyAxesBuf.put(gpAxes, 0, GP_AXES).flip();
        return joyAxesBuf;
    }
    public static java.nio.ByteBuffer glfwGetJoystickButtons(int jid) {
        if (jid != GLFW_JOYSTICK_1) return null;
        readGamepad();
        if (joyButtonsBuf == null) {
            joyButtonsBuf = java.nio.ByteBuffer.allocateDirect(GP_BUTTONS)
                .order(java.nio.ByteOrder.nativeOrder());
        }
        joyButtonsBuf.clear();
        joyButtonsBuf.put(gpButtons, 0, GP_BUTTONS).flip();
        return joyButtonsBuf;
    }
    public static java.nio.ByteBuffer   glfwGetJoystickHats(int jid)    { return null; }
    public static String glfwGetJoystickName(int jid) { return null; }
    public static String glfwGetJoystickGUID(int jid) { return null; }
    public static String glfwGetGamepadName(int jid) { return "android-gamepad"; }
    public static boolean glfwGetGamepadState(int jid, GLFWGamepadState state) {
        if (jid != GLFW_JOYSTICK_1 || state == null) return false;
        readGamepad();
        for (int i = 0; i < GP_BUTTONS; i++) state.buttons(i, gpButtons[i]);
        for (int i = 0; i < GP_AXES; i++) state.axes(i, gpAxes[i]);
        return true;
    }
    public static void glfwSetJoystickUserPointer(int jid, long pointer) { /* no-op */ }
    public static long glfwGetJoystickUserPointer(int jid) { return 0L; }
    public static boolean glfwUpdateGamepadMappings(java.nio.ByteBuffer mapping) { return false; }
    public static int glfwUpdateGamepadMappings(CharSequence mapping) { return 0; }
    public static GLFWJoystickCallback glfwSetJoystickCallback(GLFWJoystickCallbackI cb) { return null; }
}
