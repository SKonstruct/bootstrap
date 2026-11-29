package com.skarm.launcher.bootstrap;

/**
 * Called by every {@code ProjectXSceneConfig} constructor once {@link PlaceInstrumenter} has rewritten it: the
 * game builds one scene config each time it streams in a place, so the last one built says whether the player is
 * in a level.
 *
 * <p>Defined a second time inside SK's own class loader (see {@link SkClassLoader}), which cannot see
 * SkBootstrap's loader, so it holds no other bootstrap type and talks to the host through a plain-String
 * system property that {@link SkBootstrap} polls.
 */
public final class PlaceHook {

    /** Holds {@link #IDLE}, {@link #COMBAT} or {@link #UNAVAILABLE}; absent until the hook is installed. */
    public static final String STATE_PROPERTY = "sk.place.state";
    public static final String IDLE = "idle";
    public static final String COMBAT = "combat";
    public static final String UNAVAILABLE = "unavailable";

    /**
     * The config classes the game streams for a level (also Training and Arena, which extend it). These names
     * survive the game's obfuscation because the server sends them over the wire.
     */
    private static final String LEVEL_CONFIG = "com.threerings.projectx.dungeon.data.LevelSceneConfig";
    private static final String DUNGEON_PACKAGE = "com.threerings.projectx.dungeon.";

    private PlaceHook() {}

    public static void placed(Object config) {
        try {
            System.setProperty(STATE_PROPERTY, isCombat(config.getClass()) ? COMBAT : IDLE);
        } catch (Throwable ignored) {
            // Never let the hook break the game's own constructor.
        }
    }

    static boolean isCombat(Class<?> config) {
        for (Class<?> c = config; c != null; c = c.getSuperclass()) {
            if (isLevelClassName(c.getName())) return true;
        }
        return false;
    }

    static boolean isLevelClassName(String name) {
        return name.equals(LEVEL_CONFIG) || name.startsWith(DUNGEON_PACKAGE);
    }
}
