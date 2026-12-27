package com.hmbre.agent;

import java.io.File;
import java.io.IOException;

/**
 * Stand-alone attach helper. Spawned by {@link AutoAttacher} as its own JVM process and runs
 * {@code java -cp <agent jar> com.hmbre.agent.AttachHelper <pid> <agent jar>}.
 *
 * <p>Keeps retrying (the game JVM's attach listener starts lazily) then loads the same jar's
 * {@code Agent-Class} ({@code HmbAgent}), arming the guards via {@code agentmain()}. STDOUT is
 * redirected by the spawner into a temp log file for diagnosis.
 *
 * <p>Must not depend on any game/mod classes: the helper JVM only sees this jar.
 */
public final class AttachHelper {

    private static final long TIMEOUT_MS = 180_000L;

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            return;
        }
        String pid = args[0];
        String jar = new File(args[1]).getAbsolutePath();
        long deadline = System.currentTimeMillis() + TIMEOUT_MS;
        int attempt = 0;

        while (System.currentTimeMillis() < deadline) {
            attempt++;
            try {
                com.sun.tools.attach.VirtualMachine vm = com.sun.tools.attach.VirtualMachine.attach(pid);
                try {
                    vm.loadAgent(jar);
                } finally {
                    try { vm.detach(); } catch (IOException ignored) { }
                }
                return;
            } catch (com.sun.tools.attach.AgentLoadException e) {
                // bad jar / bad manifest: retrying cannot help
                System.exit(2);
            } catch (com.sun.tools.attach.AgentInitializationException e) {
                // agentmain threw: retrying cannot help
                System.exit(3);
            } catch (IOException e) {
                // target JVM temporarily not reachable; early game startup needs patience
            }
            Thread.sleep(1000L);
        }
        System.exit(4);
    }

    private AttachHelper() { }
}
