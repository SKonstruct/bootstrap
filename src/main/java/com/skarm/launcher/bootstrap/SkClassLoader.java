package com.skarm.launcher.bootstrap;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;

/**
 * SK's class loader. Besides loading the game it rewrites {@code ProjectXSceneConfig}, the one stable-named base
 * of every place config, so the app learns when a level is entered or left (see {@link PlaceHook}).
 *
 * <p>Fails open: if the class is missing or cannot be rewritten the game loads untouched and the state is
 * {@link PlaceHook#UNAVAILABLE}, which the app answers by showing the combat buttons whenever the controls are on.
 */
final class SkClassLoader extends URLClassLoader {

    static final String SCENE_CONFIG = "com.threerings.projectx.data.ProjectXSceneConfig";
    private static final String HOOK = PlaceHook.class.getName();

    SkClassLoader(URL[] urls, ClassLoader parent) {
        super(urls, parent);
    }

    /** Loads (and so rewrites) the scene config now, so the state is known before the first place is entered. */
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
        if (!name.equals(SCENE_CONFIG) && !name.equals(HOOK)) return super.loadClass(name, resolve);
        synchronized (getClassLoadingLock(name)) {
            Class<?> c = findLoadedClass(name);
            if (c == null) c = name.equals(HOOK) ? defineHook() : defineSceneConfig();
            if (resolve) resolveClass(c);
            return c;
        }
    }

    private Class<?> defineHook() throws ClassNotFoundException {
        byte[] bytes = read(PlaceHook.class.getClassLoader(), HOOK);
        if (bytes == null) throw new ClassNotFoundException(HOOK);
        return defineClass(HOOK, bytes, 0, bytes.length);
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
