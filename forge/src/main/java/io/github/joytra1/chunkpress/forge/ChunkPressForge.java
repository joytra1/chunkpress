package io.github.joytra1.chunkpress.forge;

import dev.smartchunk.core.AutoOptimizer;
import dev.smartchunk.core.WorldOptimizer;
import io.github.joytra1.chunkpress.common.ChunkPressConfigScreen;
import net.minecraftforge.client.ConfigScreenHandler;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.loading.FMLEnvironment;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLPaths;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Mod("chunkpress")
public class ChunkPressForge {
    private static final Logger LOG = LoggerFactory.getLogger("ChunkPress");

    public ChunkPressForge(FMLJavaModLoadingContext context) {
        if (FMLEnvironment.dist == Dist.CLIENT) {
            context.registerExtensionPoint(ConfigScreenHandler.ConfigScreenFactory.class,
                () -> new ConfigScreenHandler.ConfigScreenFactory((minecraft, parent) ->
                    new ChunkPressConfigScreen(parent, FMLPaths.CONFIGDIR.get())));
        }
        ServerStoppedEvent.BUS.addListener((ServerStoppedEvent event) ->
            runOptimizerInBackground(event.getServer().getWorldPath(LevelResource.ROOT))
        );
    }

    private static void runOptimizerInBackground(java.nio.file.Path worldRoot) {
        var configDir = FMLPaths.CONFIGDIR.get();
        LOG.info("Starting world optimization in the background.");
        Thread worker = new Thread(() -> AutoOptimizer.onWorldClosed(worldRoot, configDir, new WorldOptimizer.Log() {
            @Override
            public void info(String message) { LOG.info(message); }

            @Override
            public void warn(String message) { LOG.warn(message); }
        }), "ChunkPress-shutdown");
        // Client: a non-daemon thread would hold up game exit and trip the shutdown watchdog. Being killed is safe (atomic replace).
        worker.setDaemon(FMLEnvironment.dist == Dist.CLIENT);
        worker.start();
    }
}
