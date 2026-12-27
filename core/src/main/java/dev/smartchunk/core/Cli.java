package dev.smartchunk.core;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/** Offline tool: analyze | optimize | purge-backups. Work on a COPY of your world first. */
public final class Cli {
    public static void main(String[] a) throws Exception {
        if (a.length < 2) { usage(); return; }
        String cmd = a[0];
        Path world = Paths.get(a[1]).toAbsolutePath().normalize();
        if (!Files.isDirectory(world)) { System.err.println("Not a directory: " + world); System.exit(2); }
        OptimizerConfig cfg = new OptimizerConfig();
        boolean yes = false;
        for (int i = 2; i < a.length; i++) {
            switch (a[i]) {
                case "--yes": yes = true; break;
                case "--no-backup": cfg.backup = false; break;
                case "--iterations": cfg.zopfliIterations = Integer.parseInt(a[++i]); break;
                case "--threads": cfg.threads = Math.max(0, Integer.parseInt(a[++i])); break;
                default: System.err.println("Unknown option " + a[i]); usage(); System.exit(2);
            }
        }
        WorldOptimizer.Log log = new WorldOptimizer.Log() {
            public void info(String s) { System.out.println(s); }
            public void warn(String s) { System.err.println("WARN " + s); }
        };
        switch (cmd) {
            case "analyze": {
                WorldOptimizer.Summary s = WorldOptimizer.run(world, cfg, false, log, null);
                System.out.printf("%nAnalysis only - nothing was modified.%nRegion files: %d, would shrink: %d, already compact: %d, skipped: %d, failed: %d%nPotential saving on those: %s (%s -> %s)%n",
                    s.regionsSeen, s.optimized, s.noGain, s.skipped, s.failed, WorldOptimizer.human(s.savedBytes()), WorldOptimizer.human(s.bytesBefore), WorldOptimizer.human(s.bytesAfter));
                break;
            }
            case "optimize": {
                if (!yes) { System.err.println("This replaces region files (originals backed up unless --no-backup). Re-run with --yes to approve. Try 'analyze' first."); System.exit(3); }
                WorldOptimizer.Summary s = WorldOptimizer.run(world, cfg, true, log, null);
                System.out.printf("%nDone. optimized: %d, already compact: %d, unchanged: %d, skipped: %d, failed: %d, saved: %s%s%n",
                    s.optimized, s.noGain, s.upToDate, s.skipped, s.failed, WorldOptimizer.human(s.savedBytes()), s.worldBusy ? " (world in use - stopped early)" : "");
                if (s.failed > 0) System.exit(1);
                break;
            }
            case "purge-backups": {
                if (!yes) { System.err.println("Deletes " + world.resolve(WorldOptimizer.BACKUP_DIR) + ". Re-run with --yes."); System.exit(3); }
                System.out.println("Freed " + WorldOptimizer.human(WorldOptimizer.purgeBackups(world)));
                break;
            }
            default: usage();
        }
    }

    private static void usage() {
        System.err.println("Usage: java -jar chunk-press-cli.jar <analyze|optimize|purge-backups> <world-folder> [--yes] [--no-backup] [--iterations N] [--threads N (0 = auto)]");
    }
}
