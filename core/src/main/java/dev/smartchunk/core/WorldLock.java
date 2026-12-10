package dev.smartchunk.core;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Holds the same OS-level lock on {@code session.lock} that Minecraft takes while a world is open.
 * While we hold it vanilla refuses to open the world; if the game already holds it we never get it.
 * The file's contents are never modified.
 */
final class WorldLock implements AutoCloseable {
    private final FileChannel ch;
    private final FileLock lock;
    private final Path path;
    private final boolean created;

    private WorldLock(FileChannel ch, FileLock lock, Path path, boolean created) {
        this.ch = ch; this.lock = lock; this.path = path; this.created = created;
    }

    /** @return the lock, or null if the world is in use. */
    static WorldLock tryAcquire(Path world) throws IOException {
        Path p = world.resolve("session.lock");
        boolean existed = Files.exists(p);
        FileChannel ch = FileChannel.open(p, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        try {
            FileLock l = ch.tryLock();
            if (l == null) { ch.close(); return null; }
            return new WorldLock(ch, l, p, !existed);
        } catch (OverlappingFileLockException e) {
            ch.close();
            return null;
        }
    }

    @Override public void close() {
        try { lock.release(); } catch (IOException ignored) { }
        try { ch.close(); } catch (IOException ignored) { }
        if (created) { try { Files.deleteIfExists(path); } catch (IOException ignored) { } }
    }
}
