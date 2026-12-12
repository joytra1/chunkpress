package dev.smartchunk.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;

/** Shared configuration (smart-chunk-optimizer.properties). */
public final class OptimizerConfig {
    /** Optimization is on for a new install; owners can opt out by setting enabled=false. */
    public boolean enabled = true;
    /** Keep a verified copy of every original region file until the owner deletes it. */
    public boolean backup = true;
    /** Zopfli iterations: 0 uses faster Deflater level 9; higher values trade time for smaller output. */
    public int zopfliIterations = 0;
    public int threads = 2;
    /** Time budget per server shutdown; work resumes next time. */
    public int maxRuntimeSeconds = 1800;
    /** A region is only replaced if it shrinks by at least this many bytes. */
    public long minSavedBytes = 4096;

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
        c.zopfliIterations = clamp(parse(p, "zopfliIterations", 0), 0, 200);
        if (p.getProperty("zopfliIterations", "").trim().equals("5")) {
            try {
                List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                String oldDefaultComment = "# 0 = plain Deflater level 9; higher = smaller files, more CPU (5 is fast; 15+ is slower for a few % more).";
                if (lines.contains(oldDefaultComment)) {
                    for (int i = 0; i < lines.size(); i++) {
                        if (lines.get(i).trim().equals("zopfliIterations=5")) lines.set(i, "zopfliIterations=0");
                    }
                    Files.write(file, lines, StandardCharsets.UTF_8);
                    c.zopfliIterations = 0;
                }
            } catch (IOException ignored) { /* keep the loaded setting */ }
        }
        c.threads = clamp(parse(p, "threads", 2), 1, 16);
        c.maxRuntimeSeconds = clamp(parse(p, "maxRuntimeSeconds", 1800), 10, 86400);
        c.minSavedBytes = Math.max(0, parse(p, "minSavedBytes", 4096));
        return c;
    }

    private void write(Path file) throws IOException {
        if (file.getParent() != null) Files.createDirectories(file.getParent());
        String s = "# Chunk Press\n"
            + "# Runs after a world is closed. Rewrites region files (.mca) into smaller, vanilla-compatible ones.\n"
            + "# Chunk data is never modified; every result is verified chunk-by-chunk before it replaces the original.\n"
            + "#\n"
            + "# Optimization runs automatically when a world closes. Set enabled=false to opt out.\n"
            + "enabled=true\n"
            + "# Keep original region files in <world>/chunk-press-backup/ (delete that folder yourself once you are satisfied).\n"
            + "backup=true\n"
            + "# 0 = faster Deflater level 9; higher values use slower Zopfli compression for smaller files.\n"
            + "zopfliIterations=0\n"
            + "threads=2\n"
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
