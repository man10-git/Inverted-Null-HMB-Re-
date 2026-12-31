package com.hmbre.agent;

import java.io.File;

/**
 * Mod-side auto-attach trigger, called once during mod construction.
 *
 * <p>If the agent is not already armed (no {@code -javaagent} system property marker), this
 * spawns {@link AttachHelper} in a separate JVM process and lets it attach to this very game
 * process by PID. Attach timing is irrelevant for correctness: classes loaded before the
 * attach are covered by {@code HmbAgent#retransformLoaded}, everything later is covered by
 * the normal class-definition hook.
 *
 * <p>Runs in the game JVM and must stay exception-free: a failed auto-attach must never break
 * mod loading (-javaagent remains the manual fallback).
 */
public final class AutoAttacher {

    /** The game waits for this, so all tries together may not take longer. */
    private static final long WAIT_SECONDS = 45L;
    private static final String FIRED_MARKER = "hmbre.autoattach.fired";

    /** Callers that were refused already, so the log carries each one once. */
    private static final java.util.Set<String> REFUSED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * Only this mod and the agent's own threads start the attach child. Another mod could call
     * these methods reflectively on the thread that ticks the world, and the wait for the child
     * would stall the server; a reflective call shows its own class as the caller.
     */
    private static boolean ours() {
        try {
            return Boolean.TRUE.equals(StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE)
                    .walk(frames -> {
                        for (java.util.Iterator<StackWalker.StackFrame> it = frames.iterator(); it.hasNext(); ) {
                            String n = it.next().getClassName();
                            if (n.startsWith("com.hmbre.agent.AutoAttacher")) {
                                continue;
                            }
                            return n.startsWith("com.hmbre.") || n.startsWith("java.") || n.startsWith("jdk.");
                        }
                        return Boolean.FALSE;
                    }));
        } catch (Throwable t) {
            return false;
        }
    }

    private static void refuse() {
        String who = "-";
        try {
            who = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE)
                    .walk(frames -> frames.filter(f -> !f.getClassName().startsWith("com.hmbre.agent.AutoAttacher"))
                            .findFirst().map(f -> f.getClassName() + "." + f.getMethodName()).orElse("-"));
        } catch (Throwable ignored) {
        }
        if (REFUSED.add(who)) {
        }
    }

    public static void maybeSpawn() {
        if (!ours()) {
            refuse();
            return;
        }
        maybeSpawn(null);
    }

    /**
     * Preferred entry point: the caller (which has FML available) supplies the exact jar path of
     * this mod via {@code ModList.get().getModFileById(...).getFile().getFilePath()}. That is the
     * reliable way to locate the jar under ModLauncher's {@code union:}/{@code jar:} SecureJar URIs,
     * where {@code codeSource.getLocation().toURI()} throws "URI scheme is not file" - the exact
     * production failure that left the game without the agent.
     */
    public static void maybeSpawn(File knownJar) {
        if (!ours()) {
            refuse();
            return;
        }
        jarOfThisMod = knownJar;
        String active = System.getProperty("hmbre.agent");
        if (active != null) {
            return;
        }
        if (System.getProperty(FIRED_MARKER) != null) {
            return;
        }
        System.setProperty(FIRED_MARKER, "1");
        attach(knownJar, "hmbre.agent");
    }

    private static volatile File jarOfThisMod;

    /**
     * Once more, when all other mods have started: see {@link LastWord}. Nobody waits for it.
     * Nothing is done if the agent did not come by itself the first time.
     */
    public static void attachLast() {
        if (!ours()) {
            refuse();
            return;
        }
        if (System.getProperty(LAST_MARKER) != null || !"agentmain".equals(System.getProperty("hmbre.agent"))) {
            return;
        }
        System.setProperty(LAST_MARKER, "false");
        Thread t = new Thread(() -> {
            if (!ours()) {
                refuse();
                return;
            }
            attach(jarOfThisMod, LAST_MARKER);
        }, "HMB attach");
        t.setDaemon(true);
        t.start();
    }

    private static final String LAST_MARKER = "hmbre.agent.last";

    /** @param sign the property the agent sets when it is there */
    private static void attach(File knownJar, String sign) {
        if (!ours()) {
            refuse();
            return;
        }
        String before = System.getProperty(sign);
        try {
            File jar = knownJar != null && knownJar.isFile() ? knownJar : selfJar();
            if (jar == null) {
                return;
            }
            long pid = ProcessHandle.current().pid();
            // Only a JDK has the attach API (module jdk.attach), the runtimes of launchers do not. The
            // CHILD needs it; the TARGET (this game JVM) only needs its always-on attach listener.
            java.util.List<File> candidates = JdkFinder.find();
            if (candidates.isEmpty()) {
                return;
            }
            long end = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
            for (File javaBin : candidates) {
                try {
                    ProcessBuilder pb = new ProcessBuilder(
                            javaBin.getAbsolutePath(),
                            "--add-modules", "jdk.attach",
                            "-cp", jar.getAbsolutePath(),
                            "com.hmbre.agent.AttachHelper",
                            Long.toString(pid),
                            jar.getAbsolutePath());
                    pb.redirectErrorStream(true);
                    pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
                    Process proc = pb.start();
                    proc.getOutputStream().close();
                    boolean done = proc.waitFor(end - System.nanoTime(), java.util.concurrent.TimeUnit.NANOSECONDS);
                    if (!done) {
                        proc.destroyForcibly();
                        return;
                    }
                    int code = proc.exitValue();
                    if (code == 0 && !java.util.Objects.equals(before, System.getProperty(sign))) {
                        return;
                    }
                } catch (Throwable t) {
                }
            }
        } catch (Throwable t) {
        }
    }

    /**
     * Location of this mod jar; null when running from a classes directory (dev loop).
     *
     * <p>Under ModLauncher the code source is a {@code union:/...} / {@code jar:...!/} SecureJar
     * URI, so {@code new File(location.toURI())} throws "URI scheme is not file" - the exact
     * production failure that left every run without the agent. Resolve in order:
     * <ol>
     *   <li>a {@code file:} code-source (plain launcher / agent): direct jar path;</li>
     *   <li>the FML mod-folder system property ({@code fml.modFolders}) pointing at the jar;</li>
     *   <li>a scan of the working directory's {@code mods/} for our jar name.</li>
     * </ol>
     */
    private static File selfJar() {
        try {
            java.net.URL loc = AutoAttacher.class.getProtectionDomain().getCodeSource()
                    .getLocation();
            if (loc != null) {
                String s = loc.toString();
                if (s.startsWith("file:")) {
                    try {
                        File f = new File(loc.toURI());
                        if (f.isFile() && f.getName().endsWith(".jar")) {
                            return f;
                        }
                    } catch (Throwable ignored) {
                    }
                }
                // jar:file:/path/to/x.jar!/  or union:file:/...!/...
                int bang = s.indexOf("!/");
                String head = bang >= 0 ? s.substring(0, bang) : s;
                int fileIdx = head.indexOf("file:");
                if (fileIdx >= 0) {
                    String p = head.substring(fileIdx + 5);
                    if (p.startsWith("//")) {
                        p = p.substring(2);
                    }
                    try {
                        File f = new File(p);
                        if (f.isFile() && f.getName().endsWith(".jar")) {
                            return f;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        // Fallback: locate our jar in the mods folder (production layout).
        try {
            String jarName = System.getProperty("hmbre.jar.name", "hmb-1.20.1-1.0.0.jar");
            String modFolders = System.getProperty("fml.modFolders", "");
            for (String entry : modFolders.split(java.io.File.pathSeparator)) {
                int eq = entry.indexOf('=');
                String p = eq >= 0 ? entry.substring(eq + 1) : entry;
                for (String part : p.split(",")) {
                    File f = new File(part.trim());
                    if (f.isFile() && f.getName().equals(jarName)) {
                        return f;
                    }
                }
            }
            File mods = new File("mods");
            File candidate = new File(mods, jarName);
            if (candidate.isFile()) {
                return candidate;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private AutoAttacher() { }
}
