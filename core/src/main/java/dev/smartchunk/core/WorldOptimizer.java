package dev.smartchunk.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;

/**
 * Optimizes every region/entities/poi file of a world.
 *
 * <p>Per region file: (1) build + verify an optimized copy WITHOUT any lock (original untouched);
 * (2) take the world lock, confirm the original did not change, optionally back it up, and atomically rename the
 * verified copy over it. A crash at any point leaves either the old or the new complete file, never a mixture.
 */
public final class WorldOptimizer {
    public interface Log { void info(String s); void warn(String s); }

    public static final String BACKUP_DIR = "chunk-press-backup";
    static final String TMP_SUFFIX = ".sco-tmp";
    static final String STATE_FILE = "smart-chunk-optimizer.state";

    public static final class Summary {
        public long chunks;
        public int regionsSeen, optimized, noGain, upToDate, skipped, failed;
        public long bytesBefore, bytesAfter; // only regions actually processed
        public boolean worldBusy, stoppedEarly;
        public long savedBytes() { return bytesBefore - bytesAfter; }
    }

    private WorldOptimizer() {}

    /**
     * @param apply false = analyze only (never touches the world's files, only reports achievable savings)
     */
    /** Reports bytes of region files finished so far versus the total to be examined. */
    public interface Progress { void update(long doneBytes, long totalBytes, int regionsDone, int regionsTotal, long chunks, long savedBytes); }

    public static Summary run(Path world, OptimizerConfig cfg, boolean apply, Log log, BooleanSupplier cancelled) throws IOException {
        return run(world, cfg, apply, log, cancelled, null);
    }

    public static Summary run(Path world, OptimizerConfig cfg, boolean apply, Log log, BooleanSupplier cancelled, Progress progress) throws IOException {
        Summary sum = new Summary();
        if (apply && cfg.backup) {
            try (WorldLock lock = WorldLock.tryAcquire(world)) {
                if (lock == null) {
                    sum.worldBusy = true;
                    log.warn("World is in use; stopping before optimization. Nothing was changed.");
                    return sum;
                }
                Files.createDirectories(world.resolve(BACKUP_DIR));
            }
            log.info("Backup folder ready: " + world.resolve(BACKUP_DIR));
        }
        List<Path> files = discover(world);
        files.sort(Comparator.comparingLong((Path p) -> sizeOf(p)).reversed()); // biggest wins first
        sum.regionsSeen = files.size();
        long totalBytes = 0, doneBytes = 0;
        int regionIdx = 0;
        long lastStateSave = System.nanoTime();
        for (Path f : files) totalBytes += sizeOf(f);
        final long allBytes = totalBytes;
        Map<String, String> state = apply ? loadState(world) : new HashMap<>();
        String runId = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC).format(Instant.now());
        ExecutorService pool = cfg.workers() > 1 ? Executors.newFixedThreadPool(cfg.workers(), r -> {
            Thread t = new Thread(r, "ChunkPress-worker");
            t.setDaemon(true);
            t.setPriority(Thread.MIN_PRIORITY); // auto uses nearly every core; keep the game responsive
            return t;
        }) : null;
        try {
            for (Path f : files) {
                if (progress != null) progress.update(doneBytes, totalBytes, regionIdx, files.size(), sum.chunks, sum.savedBytes());
                regionIdx++;
                // the client may exit while a daemon thread runs this, so do not rely on the final save alone
                if (apply && System.nanoTime() - lastStateSave > 5_000_000_000L) { saveState(world, state); lastStateSave = System.nanoTime(); }
                long doneBefore = doneBytes;
                int regionsBefore = regionIdx - 1;
                doneBytes += sizeOf(f);
                if (cancelled != null && cancelled.getAsBoolean()) { sum.stoppedEarly = true; break; }
                String rel = world.relativize(f).toString().replace('\\', '/');
                BasicFileAttributes at = Files.readAttributes(f, BasicFileAttributes.class);
                String stamp = stamp(at, cfg);
                if (apply && stamp.equals(state.get(rel))) { sum.upToDate++; continue; }
                if (apply) {
                    try (WorldLock probe = WorldLock.tryAcquire(world)) {
                        if (probe == null) { sum.worldBusy = true; log.warn("World is in use; stopping. Nothing was changed for " + rel); break; }
                    }
                }
                Path tmp = f.resolveSibling(f.getFileName() + TMP_SUFFIX);
                try {
                    RegionOptimizer.Result r = RegionOptimizer.prepare(f, tmp, cfg.zopfliIterations, cfg.minSavedBytes, pool, cancelled,
                        progress == null ? null : (bytes, chunks, saved) -> progress.update(doneBefore + bytes, allBytes, regionsBefore, files.size(), sum.chunks + chunks, sum.savedBytes() + saved));
                    sum.chunks += r.chunks;
                    switch (r.status) {
                        case CANCELLED: sum.stoppedEarly = true; return sum;
                        case SKIPPED_EMPTY: sum.skipped++; if (apply) state.put(rel, stamp); continue;
                        case SKIPPED_INVALID: sum.skipped++; log.warn("Skipped " + rel + " (left untouched): " + r.message); continue;
                        case NO_GAIN: sum.noGain++; if (apply) state.put(rel, stamp); log.info(rel + ": already compact"); continue;
                        default: break;
                    }
                    if (!apply) {
                        RegionOptimizer.verify(f, tmp);
                        sum.bytesBefore += r.bytesBefore; sum.bytesAfter += r.bytesAfter;
                        sum.optimized++;
                        log.info(String.format("%s: %s -> %s (-%.1f%%)", rel, human(r.bytesBefore), human(r.bytesAfter), 100.0 * r.savedBytes() / r.bytesBefore));
                        continue;
                    }
                    if (commit(world, f, tmp, rel, at, cfg.backup, runId, log, cancelled)) {
                        sum.bytesBefore += r.bytesBefore; sum.bytesAfter += r.bytesAfter;
                        sum.optimized++;
                        state.put(rel, stamp(Files.readAttributes(f, BasicFileAttributes.class), cfg));
                        log.info(String.format("%s: %s -> %s (-%.1f%%)", rel, human(r.bytesBefore), human(r.bytesAfter), 100.0 * r.savedBytes() / r.bytesBefore));
                    } else {
                        sum.skipped++;
                    }
                } catch (RegionOptimizer.Cancelled c) {
                    sum.stoppedEarly = true;
                    return sum; // original untouched; tmp removed below
                } catch (IOException | RuntimeException e) {
                    sum.failed++;
                    log.warn("Could not optimize " + rel + " (original left untouched): " + e);
                } finally {
                    Files.deleteIfExists(tmp);
                }
            }
        } finally {
            if (pool != null) pool.shutdownNow();
            if (apply) saveState(world, state);
            if (progress != null) progress.update(doneBytes, totalBytes, regionIdx, files.size(), sum.chunks, sum.savedBytes());
        }
        return sum;
    }

    private static boolean commit(Path world, Path orig, Path tmp, String rel, BasicFileAttributes before,
                                  boolean backup, String runId, Log log, BooleanSupplier cancelled) throws IOException {
        try (WorldLock lock = WorldLock.tryAcquire(world)) {
            if (lock == null) { log.warn("World was opened during optimization; discarded result for " + rel); return false; }
            BasicFileAttributes now = Files.readAttributes(orig, BasicFileAttributes.class);
            if (now.size() != before.size() || !now.lastModifiedTime().equals(before.lastModifiedTime())) {
                log.warn(rel + " changed during optimization; discarded result");
                return false;
            }
            RegionOptimizer.verify(orig, tmp, cancelled);
            if (backup) {
                Path b = world.resolve(BACKUP_DIR).resolve(runId).resolve(rel);
                Files.createDirectories(b.getParent());
                try {
                    // The move below replaces orig with a new file, so a hard link keeps the old bytes untouched for free.
                    Files.createLink(b, orig);
                } catch (IOException | UnsupportedOperationException e) {
                    Files.copy(orig, b, StandardCopyOption.COPY_ATTRIBUTES);
                }
                if (Files.size(b) != before.size()) throw new IOException("backup size mismatch");
            }
            Files.setLastModifiedTime(tmp, before.lastModifiedTime());
            Files.move(tmp, orig, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            if (backup) dropOlderBackups(world.resolve(BACKUP_DIR), runId, rel, log);
            return true;
        }
    }

    /** Once this run's backup of {@code rel} exists, copies from earlier runs only cost disk space. */
    private static void dropOlderBackups(Path root, String runId, String rel, Log log) {
        try (DirectoryStream<Path> runs = Files.newDirectoryStream(root, "????????-??????")) {
            for (Path run : runs) {
                if (run.getFileName().toString().compareTo(runId) >= 0 || !Files.deleteIfExists(run.resolve(rel))) continue;
                try {
                    for (Path d = run.resolve(rel).getParent(); !d.equals(root); d = d.getParent()) Files.delete(d);
                } catch (DirectoryNotEmptyException stillUsed) { /* other regions remain in that run */ }
            }
        } catch (IOException | DirectoryIteratorException e) {
            log.warn("Could not remove older backup of " + rel + ": " + e);
        }
    }

    /** Includes the compression setting so changing it re-examines files that are otherwise unchanged. */
    private static String stamp(BasicFileAttributes at, OptimizerConfig cfg) {
        return at.size() + ":" + at.lastModifiedTime().toMillis() + ":z" + cfg.zopfliIterations;
    }

    /** Finds r.*.*.mca inside any directory named region / entities / poi. Never follows symlinks, never enters backups. */
    static List<Path> discover(Path world) throws IOException {
        List<Path> out = new ArrayList<>();
        Files.walkFileTree(world, EnumSet.noneOf(FileVisitOption.class), 12, new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes a) {
                String n = d.getFileName() == null ? "" : d.getFileName().toString();
                if (!d.equals(world) && (n.equals(BACKUP_DIR)
                        || n.equals("playerdata") || n.equals("datapacks"))) return FileVisitResult.SKIP_SUBTREE;
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path f, BasicFileAttributes a) throws IOException {
                String n = f.getFileName().toString();
                Path parent = f.getParent();
                String pn = parent.getFileName().toString();
                if (a.isRegularFile() && !a.isSymbolicLink() && n.startsWith("r.") && n.endsWith(".mca")
                        && (pn.equals("region") || pn.equals("entities") || pn.equals("poi"))) out.add(f);
                else if (n.endsWith(".mca" + TMP_SUFFIX)) Files.deleteIfExists(f); // stale leftovers from a crashed run
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFileFailed(Path f, IOException e) { return FileVisitResult.CONTINUE; }
        });
        return out;
    }

    /** Deletes all backups. Only ever called on explicit request. */
    public static long purgeBackups(Path world) throws IOException {
        long[] freed = {0};
        Path root = world.resolve(BACKUP_DIR);
        if (Files.isDirectory(root)) Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult visitFile(Path f, BasicFileAttributes a) throws IOException { freed[0] += a.size(); Files.delete(f); return FileVisitResult.CONTINUE; }
            @Override public FileVisitResult postVisitDirectory(Path d, IOException e) throws IOException { Files.delete(d); return FileVisitResult.CONTINUE; }
        });
        return freed[0];
    }

    private static Map<String, String> loadState(Path world) {
        Map<String, String> m = new HashMap<>();
        try {
            for (String line : Files.readAllLines(world.resolve(STATE_FILE), StandardCharsets.UTF_8)) {
                int i = line.lastIndexOf('=');
                if (i > 0) m.put(line.substring(0, i), line.substring(i + 1));
            }
        } catch (IOException ignored) { }
        return m;
    }

    private static void saveState(Path world, Map<String, String> m) {
        try {
            List<String> lines = new ArrayList<>();
            new TreeMap<>(m).forEach((k, v) -> lines.add(k + "=" + v));
            Path tmp = world.resolve(STATE_FILE + ".tmp");
            Files.write(tmp, lines, StandardCharsets.UTF_8);
            Files.move(tmp, world.resolve(STATE_FILE), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ignored) { }
    }

    private static long sizeOf(Path p) { try { return Files.size(p); } catch (IOException e) { return 0; } }

    public static String human(long b) {
        if (b < 1024) return b + " B";
        double v = b / 1024.0; String[] u = {"KiB", "MiB", "GiB", "TiB"}; int i = 0;
        while (v >= 1024 && i < u.length - 1) { v /= 1024; i++; }
        return String.format(Locale.ROOT, "%.1f %s", v, u[i]);
    }
}
