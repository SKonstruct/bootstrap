package org.lwjgl.opengl.awt;

import org.lwjgl.glfw.GLFW;

import java.util.concurrent.locks.ReentrantLock;

/** The canvas's GL context is the GLFW shim's window, which the host presents on the Android surface. */
final class AndroidGLCanvas implements PlatformGLCanvas {
    private final ReentrantLock lock = new ReentrantLock();
    private long window;

    @Override
    public long create(java.awt.Canvas canvas, GLData attribs, GLData effective) {
        GLFW.glfwInit();
        window = GLFW.glfwCreateWindow(Math.max(canvas.getWidth(), 1), Math.max(canvas.getHeight(), 1), "", 0L, 0L);
        return window;
    }

    @Override
    public boolean deleteContext(long context) {
        return true;
    }

    @Override
    public boolean makeCurrent(long context) {
        GLFW.glfwMakeContextCurrent(context);
        return true;
    }

    @Override
    public boolean isCurrent(long context) {
        return GLFW.glfwGetCurrentContext() == context;
    }

    @Override
    public boolean swapBuffers() {
        GLFW.glfwSwapBuffers(window);
        return true;
    }

    @Override
    public boolean delayBeforeSwapNV(float seconds) {
        return false;
    }

    @Override
    public void lock() {
        lock.lock();
    }

    @Override
    public void unlock() {
        lock.unlock();
    }

    @Override
    public void dispose() {
    }
}
