package org.lwjgl.opengl.awt;

/** Shadows lwjgl3-awt's factory: an AWTGLCanvas (the editors' 3D view) draws on the app's one GL surface instead of an X11 window. */
final class PlatformLinuxGLCanvasFactory {
    private PlatformLinuxGLCanvasFactory() {}

    static PlatformGLCanvas create() {
        return new AndroidGLCanvas();
    }
}
