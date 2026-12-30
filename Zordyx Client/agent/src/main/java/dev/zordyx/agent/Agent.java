package dev.zordyx.agent;

import java.awt.GraphicsEnvironment;
import java.awt.Toolkit;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Field;
import java.util.Map;
import java.util.Set;

/**
 * JVM agent entry point. Loaded dynamically through the Attach API by the
 * Rust injector; also supports -javaagent for manual testing.
 *
 * Target: Minecraft 1.21.11 running under Fabric Loader. The version itself
 * is checked by the Rust injector from the window title; here we verify that
 * Fabric Loader classes are present in the game's JVM.
 */
public final class Agent {
    private Agent() {
    }

    public static void agentmain(String args, Instrumentation instrumentation) {
        ensureHeaded(instrumentation);
        PlaceholderAgent.start(args == null ? "" : args, fabricDetected(instrumentation));
    }

    public static void premain(String args, Instrumentation instrumentation) {
        ensureHeaded(instrumentation);
        PlaceholderAgent.start(args == null ? "" : args, fabricDetected(instrumentation));
    }

    /**
     * Minecraft sets java.awt.headless=true at startup, which causes Swing
     * (new JWindow()) to throw HeadlessException when the overlay initializes.
     * Switch it back to false before AWT is initialized; if GraphicsEnvironment
     * already cached true, use Instrumentation.redefineModule to clear the
     * cached flags and any HeadlessToolkit instance.
     */
    static void ensureHeaded(Instrumentation instrumentation) {
        System.setProperty("java.awt.headless", "false");
        if (!GraphicsEnvironment.isHeadless()) {
            return;
        }
        if (instrumentation == null) {
            return;
        }
        try {
            Module desktopModule = GraphicsEnvironment.class.getModule();
            Module selfModule = Agent.class.getModule();
            if (desktopModule != null && selfModule != null) {
                instrumentation.redefineModule(
                    desktopModule,
                    Set.of(),
                    Map.of(),
                    Map.of("java.awt", Set.of(selfModule)),
                    Set.of(),
                    Map.of()
                );
            }

            Field headlessField = GraphicsEnvironment.class.getDeclaredField("headless");
            headlessField.setAccessible(true);
            headlessField.set(null, Boolean.FALSE);

            Field defaultHeadlessField = GraphicsEnvironment.class.getDeclaredField("defaultHeadless");
            defaultHeadlessField.setAccessible(true);
            defaultHeadlessField.set(null, Boolean.FALSE);

            Field toolkitField = Toolkit.class.getDeclaredField("toolkit");
            toolkitField.setAccessible(true);
            Object currentToolkit = toolkitField.get(null);
            if (currentToolkit != null && currentToolkit.getClass().getName().contains("Headless")) {
                toolkitField.set(null, null);
            }
        } catch (Throwable ignored) {
            // If resetting fails, PlaceholderAgent will log the resulting exception.
        }
    }

    private static boolean fabricDetected(Instrumentation instrumentation) {
        if (instrumentation == null) {
            return false;
        }
        try {
            for (Class<?> loaded : instrumentation.getAllLoadedClasses()) {
                String name = loaded.getName();
                if (name.startsWith("net.fabricmc.loader.") || name.startsWith("net.fabricmc.api.")) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
            // Treat an introspection failure as "Fabric not detected".
        }
        return false;
    }
}
