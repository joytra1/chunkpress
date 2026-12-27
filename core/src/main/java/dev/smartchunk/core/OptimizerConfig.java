package dev.smartchunk.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Properties;

/** Shared configuration (smart-chunk-optimizer.properties). */
public final class OptimizerConfig {
    public static final String FILE_NAME = "smart-chunk-optimizer.properties";
    private static final int DEFAULT_ITERATIONS = 5;
    private static final String ITERATIONS_COMMENT = "# Zopfli iterations. 5 = default; 0 = much faster Deflater level 9 but saves far less; 15+ is slower for little more.";
    private static final List<String> OLD_ITERATION_COMMENTS = List.of(
        "# 0 = plain Deflater level 9; higher = smaller files, more CPU (5 is fast; 15+ is slower for a few % more).",
        "# 0 = faster Deflater level 9; higher values use slower Zopfli compression for smaller files.");

    private static final String THREADS_COMMENT = "# Worker threads: auto = all CPU threads but one, or a number.";

    /** Optimization is on for a new install; owners can opt out by setting enabled=false. */
    public boolean enabled = true;
    /** Keep the most recent original of every replaced region file until the owner deletes it. */
    public boolean backup = true;
    /** Zopfli iterations: 0 uses faster Deflater level 9; higher values trade time for smaller output. */
    public int zopfliIterations = DEFAULT_ITERATIONS;
    /** 0 = auto, see {@link #workers()}. */
    public int threads = 0;
    /** Time budget per server shutdown; work resumes next time. */
    public int maxRuntimeSeconds = 1800;
    /** A region is only replaced if it shrinks by at least this many bytes. */
    public long minSavedBytes = 4096;

    /** Worker threads to use; auto leaves one CPU thread free for the game and the system. */
    public int workers() { return threads > 0 ? threads : Math.max(1, Runtime.getRuntime().availableProcessors() - 1); }

    public static OptimizerConfig load(Path file) {
        OptimizerConfig c = new OptimizerConfig();
        Properties p = new Properties();
        try {
            if (Files.exists(file)) {
                try (InputStream in = Files.newInputStream(file)) { p.load(in); }
            } else {
                c.write(file);
            }
        } catch (IOException ignored) { /* defaults */ }
        c.enabled = Boolean.parseBoolean(p.getProperty("enabled", "true").trim());
        c.backup = Boolean.parseBoolean(p.getProperty("backup", "true").trim());
        c.zopfliIterations = clamp(parse(p, "zopfliIterations", DEFAULT_ITERATIONS), 0, 200);
        migrateOldDefault(file, c);
        c.threads = clamp(parse(p, "threads", 0), 0, 256); // "auto" is not a number, so it gives 0
        migrateOldThreads(file, c);
        c.maxRuntimeSeconds = clamp(parse(p, "maxRuntimeSeconds", 1800), 10, 86400);
        c.minSavedBytes = Math.max(0, parse(p, "minSavedBytes", 4096));
        return c;
    }

    /** Older versions wrote (or reset the file to) 0. Move that to the new default once; the new comment marks it done, so a later 0 sticks. */
    private static void migrateOldDefault(Path file, OptimizerConfig c) {
        try {
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            boolean old = false;
            for (int i = 0; i < lines.size(); i++)
                if (OLD_ITERATION_COMMENTS.contains(lines.get(i).trim())) { lines.set(i, ITERATIONS_COMMENT); old = true; }
            if (!old) return;
            for (int i = 0; i < lines.size(); i++)
                if (lines.get(i).trim().equals("zopfliIterations=0")) { lines.set(i, "zopfliIterations=" + DEFAULT_ITERATIONS); c.zopfliIterations = DEFAULT_ITERATIONS; }
            Files.write(file, lines, StandardCharsets.UTF_8);
        } catch (IOException ignored) { /* keep the loaded setting */ }
    }

    /** Older versions wrote threads=2 as the default. Move that to auto once; the new comment marks it done, so a later 2 sticks. */
    private static void migrateOldThreads(Path file, OptimizerConfig c) {
        try {
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            if (lines.contains(THREADS_COMMENT)) return;
            int at = 0;
            while (at < lines.size() && !lines.get(at).trim().startsWith("threads=")) at++;
            if (at == lines.size()) lines.add("threads=auto");
            else if (c.threads == 2) { lines.set(at, "threads=auto"); c.threads = 0; }
            lines.add(at, THREADS_COMMENT);
            Files.write(file, lines, StandardCharsets.UTF_8);
        } catch (IOException ignored) { /* keep the loaded setting */ }
    }

    /** Changes one setting in the file, keeping comments and every other line. */
    public static void set(Path file, String key, Object value) throws IOException {
        if (!Files.exists(file)) new OptimizerConfig().write(file);
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        String entry = key + "=" + value;
        boolean replaced = false;
        for (int i = 0; i < lines.size(); i++) {
            int equals = lines.get(i).indexOf('=');
            if (equals > 0 && lines.get(i).substring(0, equals).trim().equals(key)) { lines.set(i, entry); replaced = true; }
        }
        if (!replaced) lines.add(entry);
        Path temp = file.resolveSibling(file.getFileName() + ".ui-tmp");
        try {
            Files.write(temp, lines, StandardCharsets.UTF_8);
            try {
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private void write(Path file) throws IOException {
        if (file.getParent() != null) Files.createDirectories(file.getParent());
        String s = "# Chunk Press\n"
            + "# Runs after a world is closed. Rewrites region files (.mca) into smaller, vanilla-compatible ones.\n"
            + "# Chunk data is never modified; every result is verified chunk-by-chunk before it replaces the original.\n"
            + "#\n"
            + "# Optimization runs automatically when a world closes. Set enabled=false to opt out.\n"
            + "enabled=true\n"
            + "# Keep the latest original of each region file in <world>/chunk-press-backup/. Disk use only drops once you delete that folder or set this to false.\n"
            + "backup=true\n"
            + ITERATIONS_COMMENT + "\n"
            + "zopfliIterations=" + DEFAULT_ITERATIONS + "\n"
            + THREADS_COMMENT + "\n"
            + "threads=auto\n"
            + "# Stop after this long at each shutdown; unfinished regions are handled next time.\n"
            + "maxRuntimeSeconds=1800\n"
            + "minSavedBytes=4096\n";
        try (OutputStream out = Files.newOutputStream(file)) { out.write(s.getBytes(StandardCharsets.UTF_8)); }
    }

    private static int parse(Properties p, String k, int d) {
        try { return Integer.parseInt(p.getProperty(k, Integer.toString(d)).trim()); } catch (NumberFormatException e) { return d; }
    }

    private static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }
}
