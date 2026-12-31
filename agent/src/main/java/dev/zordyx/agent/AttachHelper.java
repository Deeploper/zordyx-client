package dev.zordyx.agent;

import com.sun.tools.attach.VirtualMachine;

/**
 * Tiny helper run by the embedded jlink runtime. It attaches to the selected
 * Minecraft JVM and asks it to load the Zordyx overlay agent jar.
 *
 * Usage: AttachHelper &lt;pid&gt; &lt;agent-jar&gt; &lt;session-json&gt;
 */
public final class AttachHelper {
    private AttachHelper() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 3) {
            System.err.println("usage: AttachHelper <pid> <agent-jar> <session-json>");
            System.exit(2);
        }

        VirtualMachine vm = VirtualMachine.attach(args[0]);
        try {
            vm.loadAgent(args[1], args[2]);
        } finally {
            try {
                vm.detach();
            } catch (Exception ignored) {
                // Detach is best effort; the agent is already loading.
            }
        }
    }
}
