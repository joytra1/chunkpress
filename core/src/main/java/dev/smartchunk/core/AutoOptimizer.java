package dev.smartchunk.core;

import java.nio.file.Path;

/** Entry point the loader modules call once a world has been closed. Contains no Minecraft classes. */
public final class AutoOptimizer {
    private AutoOptimizer() {}

    /**
     * Runs on the calling thread (loaders call it from the server-stopped event, i.e. after the world's files are closed).
     * Returns quickly if the owner has not enabled the mod in its config.
     */
    public static void onWorldClosed(Path worldRoot, Path configDir, WorldOptimizer.Log log) {
        onWorldClosed(worldRoot, configDir, log, null, null);
    }

    /** As above, with an optional cancel check and progress callback (used by the client to show a progress bar). */
    public static void onWorldClosed(Path worldRoot, Path configDir, WorldOptimizer.Log log,
                                     java.util.function.BooleanSupplier cancel, WorldOptimizer.Progress progress) {
        OptimizerConfig cfg = OptimizerConfig.load(configDir.resolve("smart-chunk-optimizer.properties"));
        if (!cfg.enabled) {
            log.info("Chunk Press is installed but disabled. Set enabled=true in config/smart-chunk-optimizer.properties to approve optimizing worlds (originals are backed up by default).");
            return;
        }
        long deadline = System.nanoTime() + cfg.maxRuntimeSeconds * 1_000_000_000L;
        try {
            WorldOptimizer.Summary s = WorldOptimizer.run(worldRoot, cfg, true, log, () -> System.nanoTime() > deadline || (cancel != null && cancel.getAsBoolean()), progress);
            log.info(String.format("Chunk Press: %d region file(s) optimized, %d already compact, %d unchanged since last run, saved %s%s%s.",
                s.optimized, s.noGain, s.upToDate, WorldOptimizer.human(Math.max(0, s.savedBytes())),
                s.stoppedEarly ? " (time budget reached; will continue next time)" : "", s.worldBusy ? " (world was reopened; stopped)" : ""));
        } catch (Throwable t) {
            log.warn("Chunk Press failed safely; world files untouched: " + t);
        }
    }
}
