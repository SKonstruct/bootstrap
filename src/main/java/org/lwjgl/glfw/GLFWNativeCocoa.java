package org.lwjgl.glfw;

// SK runs as the macOS build and queries the Cocoa window via this class. Returning 0 makes isFullscreen() report
// windowed and avoids the real class, whose clinit needs GLFW.getLibrary() and Cocoa symbols that do not exist.
public final class GLFWNativeCocoa {
    private GLFWNativeCocoa() {}

    public static long glfwGetCocoaMonitor(long monitor) { return 0L; }

    public static long glfwGetCocoaWindow(long window) { return 0L; }

    public static long glfwGetCocoaView(long window) { return 0L; }
}
