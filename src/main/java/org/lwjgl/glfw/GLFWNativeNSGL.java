package org.lwjgl.glfw;

// Same reason as GLFWNativeCocoa: the real class's clinit needs GLFW.getLibrary() and NSGL symbols that do not exist here.
public final class GLFWNativeNSGL {
    private GLFWNativeNSGL() {}

    public static long glfwGetNSGLContext(long window) { return 0L; }
}
