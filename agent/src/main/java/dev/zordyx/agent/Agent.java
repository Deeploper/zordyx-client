package dev.zordyx.agent;

import java.lang.instrument.Instrumentation;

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
        PlaceholderAgent.start(args == null ? "" : args, fabricDetected(instrumentation), instrumentation);
    }

    public static void premain(String args, Instrumentation instrumentation) {
        PlaceholderAgent.start(args == null ? "" : args, fabricDetected(instrumentation), instrumentation);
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
