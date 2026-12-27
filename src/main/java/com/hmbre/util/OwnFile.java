package com.hmbre.util;

import com.sun.nio.file.ExtendedOpenOption;

import java.io.File;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Set;

/**
 * Keeps this mod's own file on the disk while the game is running.
 *
 * <p>Another mod may delete the files of all others. It is not hindered in anything it does; the file
 * is simply in use. On Windows whoever opens a file says what others may do with it meanwhile, and
 * the system holds everybody to that, including programs a mod starts outside the game. Reading
 * stays allowed. Nothing is written, and the hold ends with the game.</p>
 *
 * <p>Elsewhere the system knows no such thing, and nothing is done.</p>
 */
public final class OwnFile {

    private static final long LOOK_AGAIN = 1000L;

    private static volatile FileChannel held;

    private OwnFile() {}

    public static void hold(File file) {
        if (file == null || !file.isFile() || held != null) {
            return; // run from classes
        }
        Path path = file.toPath();
        FileChannel first = open(path);
        if (first == null) {
            return;
        }
        held = first;
        // The thread has it in hand as well: emptying the static fields of a mod does not let go of it.
        Thread keeper = new Thread(() -> keep(path, first), "HMB own file");
        keeper.setDaemon(true);
        keeper.start();
    }

    /** Whether the file is being held at this moment. */
    public static boolean isHeld() {
        FileChannel now = held;
        return now != null && now.isOpen();
    }

    private static void keep(Path path, FileChannel channel) {
        while (true) {
            if (!channel.isOpen()) {
                FileChannel again = open(path);
                channel = again == null ? channel : again;
            }
            held = channel;
            try {
                Thread.sleep(LOOK_AGAIN);
            } catch (InterruptedException ignored) {
                // nobody has a reason to end this before the game does
            }
        }
    }

    private static FileChannel open(Path path) {
        try {
            return FileChannel.open(path, Set.of(StandardOpenOption.READ,
                    ExtendedOpenOption.NOSHARE_DELETE, ExtendedOpenOption.NOSHARE_WRITE));
        } catch (Throwable t) {
            return null;
        }
    }
}
