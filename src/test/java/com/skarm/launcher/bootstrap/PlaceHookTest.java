package com.skarm.launcher.bootstrap;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.InputStream;
import org.junit.After;
import org.junit.Test;

public class PlaceHookTest {

    public static class Scene {
        public Scene() {}
    }

    public static class Level extends Scene {
        public Level() {}
    }

    public static class Native {
        public Native() {
            throw new UnsatisfiedLinkError("body ran");
        }
    }

    public enum Command { STRAFE, USE }

    public static class Scheme {
        private final int first;

        public Scheme(int first) {
            this.first = first;
        }

        public int[] getMapping(Command command) {
            if (command == null) return new int[0];
            return new int[] {first, -1, -1};
        }
    }

    private static class Loader extends ClassLoader {
        Loader() {
            super(PlaceHookTest.class.getClassLoader());
        }

        Class<?> refusing(Class<?> original, String message) throws Exception {
            String res = original.getName().replace('.', '/') + ".class";
            byte[] bytes;
            try (InputStream in = original.getClassLoader().getResourceAsStream(res)) {
                bytes = PlaceInstrumenter.failConstructors(in.readAllBytes(), original.getClassLoader(), message);
            }
            return defineClass(original.getName(), bytes, 0, bytes.length);
        }

        Class<?> bound(Class<?> original) throws Exception {
            String res = original.getName().replace('.', '/') + ".class";
            byte[] bytes;
            try (InputStream in = original.getClassLoader().getResourceAsStream(res)) {
                bytes = PlaceInstrumenter.bindStrafe(in.readAllBytes(), original.getClassLoader());
            }
            return defineClass(original.getName(), bytes, 0, bytes.length);
        }

        Class<?> instrumented(Class<?> original) throws Exception {
            String res = original.getName().replace('.', '/') + ".class";
            byte[] bytes;
            try (InputStream in = original.getClassLoader().getResourceAsStream(res)) {
                bytes = PlaceInstrumenter.instrumentConstructors(in.readAllBytes(), original.getClassLoader());
            }
            return defineClass(original.getName(), bytes, 0, bytes.length);
        }
    }

    @After
    public void clear() {
        System.clearProperty(PlaceHook.STATE_PROPERTY);
    }

    @Test
    public void levelTrainingAndArenaAreCombatTownAndHallsAreNot() {
        assertTrue(PlaceHook.isLevelClassName("com.threerings.projectx.dungeon.data.LevelSceneConfig"));
        assertTrue(PlaceHook.isLevelClassName("com.threerings.projectx.dungeon.data.TrainingSceneConfig"));
        assertTrue(PlaceHook.isLevelClassName("com.threerings.projectx.dungeon.arena.data.ArenaSceneConfig"));
        assertFalse(PlaceHook.isLevelClassName("com.threerings.projectx.town.data.TownSceneConfig"));
        assertFalse(PlaceHook.isLevelClassName("com.threerings.projectx.guild.data.GuildHallSceneConfig"));
        assertFalse(PlaceHook.isLevelClassName("com.threerings.projectx.mission.data.MissionSceneConfig"));
        assertFalse(PlaceHook.isCombat(Level.class));
    }

    @Test
    public void placedLeavesTheStateInTheProperty() {
        PlaceHook.placed(new Scene());
        assertEquals(PlaceHook.IDLE, System.getProperty(PlaceHook.STATE_PROPERTY));
    }

    @Test
    public void everyConstructorOfAnInstrumentedClassReportsThePlace() throws Exception {
        Class<?> c = new Loader().instrumented(Scene.class);
        assertEquals(null, System.getProperty(PlaceHook.STATE_PROPERTY));
        c.getDeclaredConstructor().newInstance();
        assertEquals(PlaceHook.IDLE, System.getProperty(PlaceHook.STATE_PROPERTY));
    }

    @Test
    public void aFailedConstructorThrowsAnExceptionNotAnError() throws Exception {
        Class<?> c = new Loader().refusing(Native.class, "nope");
        java.lang.reflect.InvocationTargetException e = assertThrows(
            java.lang.reflect.InvocationTargetException.class, () -> c.getDeclaredConstructor().newInstance());
        assertEquals(RuntimeException.class, e.getCause().getClass());
        assertEquals("nope", e.getCause().getMessage());
    }

    @Test
    public void onlyAnUnboundStrafeGetsAKey() throws Exception {
        Class<?> c = new Loader().bound(Scheme.class);
        java.lang.reflect.Method mapping = c.getMethod("getMapping", Command.class);
        Object unbound = c.getConstructor(int.class).newInstance(-1);
        Object bound = c.getConstructor(int.class).newInstance(90);
        assertArrayEquals(new int[] {PlaceHook.STRAFE_KEY, -1, -1}, (int[]) mapping.invoke(unbound, Command.STRAFE));
        assertArrayEquals(new int[] {-1, -1, -1}, (int[]) mapping.invoke(unbound, Command.USE));
        assertArrayEquals(new int[] {90, -1, -1}, (int[]) mapping.invoke(bound, Command.STRAFE));
        assertArrayEquals(new int[0], (int[]) mapping.invoke(unbound, (Object) null));
    }
}
