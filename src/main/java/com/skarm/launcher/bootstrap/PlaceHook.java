package com.skarm.launcher.bootstrap;

/**
 * Called by every rewritten ProjectXSceneConfig constructor; the last config built says whether the player is in a
 * level. Defined again inside SK's loader, which cannot see SkBootstrap's, so it holds no other bootstrap type and
 * answers through a system property.
 */
public final class PlaceHook {

    /** Absent until the hook is installed. */
    public static final String STATE_PROPERTY = "sk.place.state";
    public static final String IDLE = "idle";
    public static final String COMBAT = "combat";
    public static final String UNAVAILABLE = "unavailable";

    /** These names survive obfuscation because the server sends them over the wire. */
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
