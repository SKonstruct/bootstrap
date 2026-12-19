package org.lwjgl.opengl.awt;

/** Compile-time copy of lwjgl3-awt's interface; the game's own lwjgl3-awt.jar supplies the real one at run time. */
public interface PlatformGLCanvas {
    long create(java.awt.Canvas canvas, GLData attribs, GLData effective) throws java.awt.AWTException;
    boolean deleteContext(long context);
    boolean makeCurrent(long context);
    boolean isCurrent(long context);
    boolean swapBuffers();
    boolean delayBeforeSwapNV(float seconds);
    void lock() throws java.awt.AWTException;
    void unlock() throws java.awt.AWTException;
    void dispose();
}
