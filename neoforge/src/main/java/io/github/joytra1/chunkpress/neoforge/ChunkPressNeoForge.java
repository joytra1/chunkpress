package io.github.joytra1.chunkpress.neoforge;

import dev.smartchunk.core.AutoOptimizer;
import dev.smartchunk.core.WorldOptimizer;
import io.github.joytra1.chunkpress.common.ChunkPressConfigScreen;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Runs on NeoForge client and dedicated server using Minecraft 26.3 names. */
@Mod("chunkpress")
public class ChunkPressNeoForge {
    private static final Logger LOG = LoggerFactory.getLogger("ChunkPress");

    public ChunkPressNeoForge(ModContainer modContainer) {
        if (FMLEnvironment.getDist() == Dist.CLIENT) {
            modContainer.registerExtensionPoint(IConfigScreenFactory.class,
                (container, parent) -> new ChunkPressConfigScreen(parent, FMLPaths.CONFIGDIR.get()));
        }
        NeoForge.EVENT_BUS.addListener(ServerStoppedEvent.class, e ->
            runOptimizerInBackground(e.getServer().getWorldPath(LevelResource.ROOT)));
    }

    private static void runOptimizerInBackground(java.nio.file.Path worldRoot) {
        var configDir = FMLPaths.CONFIGDIR.get();
        LOG.info("Starting world optimization in the background.");
        Thread worker = new Thread(() -> AutoOptimizer.onWorldClosed(worldRoot, configDir, new WorldOptimizer.Log() {
                public void info(String s) { LOG.info(s); }
                public void warn(String s) { LOG.warn(s); }
            }), "ChunkPress-shutdown");
        // Client: a non-daemon thread would hold up game exit and trip the shutdown watchdog. Being killed is safe (atomic replace).
        worker.setDaemon(FMLEnvironment.getDist() == Dist.CLIENT);
        worker.start();
    }
}
