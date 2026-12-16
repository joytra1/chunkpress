package io.github.joytra1.chunkpress.fabric;

import dev.smartchunk.core.AutoOptimizer;
import dev.smartchunk.core.WorldOptimizer;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Uses Minecraft 26.3's unobfuscated names; runs on Fabric and Quilt, client and dedicated server. */
public class ChunkPressFabric implements ModInitializer {
    private static final Logger LOG = LoggerFactory.getLogger("ChunkPress");

    @Override public void onInitialize() {
        boolean client = FabricLoader.getInstance().getEnvironmentType() == EnvType.CLIENT;
        if (client) ChunkPressClient.init();
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            var root = server.getWorldPath(LevelResource.ROOT);
            // Client: run inline so the leave screen shows progress and closing the window cancels it (a lingering
            // non-daemon thread made the shutdown watchdog crash the game).
            if (client) ChunkPressClient.runWithProgress(root, FabricLoader.getInstance().getConfigDir());
            else runOptimizerInBackground(root);
        });
    }

    private static void runOptimizerInBackground(java.nio.file.Path worldRoot) {
        var configDir = FabricLoader.getInstance().getConfigDir();
        LOG.info("Starting world optimization in the background.");
        Thread worker = new Thread(() -> AutoOptimizer.onWorldClosed(worldRoot, configDir, new WorldOptimizer.Log() {
            public void info(String s) { LOG.info(s); }
            public void warn(String s) { LOG.warn(s); }
        }), "ChunkPress-shutdown");
        worker.setDaemon(false);
        worker.start();
    }
}
