package org.lwjgl.opengl.awt;

/** Shadows lwjgl3-awt's macOS canvas, which needs JAWT and Cocoa; iOS reports itself as macOS and takes the same surface as Android. */
final class PlatformMacOSXGLCanvas implements PlatformGLCanvas {
    private final AndroidGLCanvas delegate = new AndroidGLCanvas();

    @Override
    public long create(java.awt.Canvas canvas, GLData attribs, GLData effective) {
        return delegate.create(canvas, attribs, effective);
    }

    @Override
    public boolean deleteContext(long context) {
        return delegate.deleteContext(context);
    }

    @Override
    public boolean makeCurrent(long context) {
        return delegate.makeCurrent(context);
    }

    @Override
    public boolean isCurrent(long context) {
        return delegate.isCurrent(context);
    }

    @Override
    public boolean swapBuffers() {
        return delegate.swapBuffers();
    }

    @Override
    public boolean delayBeforeSwapNV(float seconds) {
        return delegate.delayBeforeSwapNV(seconds);
    }

    @Override
    public void lock() {
        delegate.lock();
    }

    @Override
    public void unlock() {
        delegate.unlock();
    }

    @Override
    public void dispose() {
        delegate.dispose();
    }
}
