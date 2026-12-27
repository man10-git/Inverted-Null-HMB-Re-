package com.hmbre.agent;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The Java installations here that can attach an agent to a running game. The runtimes that come with
 * launchers cannot; a JDK can. Told from the files of an installation, without starting it.
 */
final class JdkFinder {

    /** The attach helper is compiled for this version. */
    private static final int NEEDED = 17;

    private JdkFinder() {}

    /** Paths of their java programs, those of the game's own version first. */
    static List<File> find() {
        Set<File> homes = new LinkedHashSet<>();
        File own = new File(System.getProperty("java.home", ""));
        homes.add(own);
        for (String name : new String[]{"JAVA_HOME", "JDK_HOME"}) {
            String value = System.getenv(name);
            if (value != null && !value.isBlank()) {
                homes.add(new File(value.trim()));
            }
        }
        // Each folder of the path by itself: asked for just "java", Windows starts the one beside the
        // running program, which is the game's.
        String path = System.getenv("PATH");
        for (String dir : path == null ? new String[0] : path.split(File.pathSeparator)) {
            String clean = dir.replace("\"", "").trim();
            if (!clean.isEmpty() && java(new File(clean)) != null) {
                homes.add(homeOf(java(new File(clean))));
            }
        }
        // Where installations are put, whoever made them: <place>/<installation> or <place>/<maker>/<installation>.
        String user = System.getProperty("user.home", "");
        below(own.getParentFile(), 1, homes);
        for (String variable : new String[]{"ProgramFiles", "ProgramW6432", "ProgramFiles(x86)"}) {
            below(folder(System.getenv(variable), ""), 2, homes);
        }
        below(folder(System.getenv("LOCALAPPDATA"), "Programs"), 2, homes);
        for (String place : new String[]{".jdks", ".gradle/jdks", ".sdkman/candidates/java"}) {
            below(new File(user, place), 2, homes);
        }
        for (String place : new String[]{"/usr/lib/jvm", "/usr/java", "/opt", "/Library/Java/JavaVirtualMachines"}) {
            below(new File(place), 2, homes);
        }

        int game = Runtime.version().feature();
        Set<File> real = new LinkedHashSet<>();
        for (File home : homes) {
            if (canAttach(home) && version(home) >= NEEDED) {
                real.add(home);
            }
        }
        List<File> sorted = new ArrayList<>(real);
        sorted.sort(Comparator.comparingInt(home -> version(home) == game ? 0 : 1));
        List<File> out = new ArrayList<>();
        for (File home : sorted) {
            out.add(java(new File(home, "bin")));
        }
        return out;
    }

    private static File folder(String base, String inside) {
        return base == null || base.isBlank() ? null : new File(base, inside);
    }

    private static void below(File place, int depth, Set<File> homes) {
        File[] kids = place == null ? null : place.listFiles(File::isDirectory);
        if (kids == null) {
            return;
        }
        for (File kid : kids) {
            File bundle = new File(kid, "Contents/Home");
            if (java(new File(kid, "bin")) != null) {
                homes.add(kid);
            } else if (bundle.isDirectory()) {
                homes.add(bundle);
            } else if (depth > 1) {
                below(kid, depth - 1, homes);
            }
        }
    }

    /** The java program in this folder, or null. */
    private static File java(File bin) {
        for (String name : new String[]{"java.exe", "java"}) {
            File f = new File(bin, name);
            if (f.isFile()) {
                return f;
            }
        }
        return null;
    }

    /** The path may lead to a link. */
    private static File homeOf(File java) {
        try {
            java = java.toPath().toRealPath().toFile();
        } catch (Exception ignored) {
        }
        File bin = java.getParentFile();
        return bin.getParentFile() != null ? bin.getParentFile() : bin;
    }

    /** The library of the attach module. */
    private static boolean canAttach(File home) {
        return java(new File(home, "bin")) != null
                && (new File(home, "bin/attach.dll").isFile() || new File(home, "lib/libattach.so").isFile()
                || new File(home, "lib/libattach.dylib").isFile());
    }

    /** 0 when it does not say. */
    private static int version(File home) {
        try {
            for (String line : Files.readAllLines(new File(home, "release").toPath())) {
                if (line.startsWith("JAVA_VERSION=")) {
                    return Integer.parseInt(line.substring(13).replace("\"", "").split("[^0-9]", 2)[0]);
                }
            }
        } catch (Exception ignored) {
        }
        return 0;
    }
}
