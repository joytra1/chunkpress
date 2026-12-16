package io.github.joytra1.chunkpress.quilt.mixin;

import dev.smartchunk.core.AutoOptimizer;
import dev.smartchunk.core.WorldOptimizer;
import io.github.joytra1.chunkpress.quilt.ChunkPressClient;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import org.quiltmc.loader.api.QuiltLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MinecraftServer.class)
abstract class MinecraftServerMixin {
    private static final Logger LOG = LoggerFactory.getLogger("ChunkPress");
    private static final boolean CLIENT = isClient();

    private static boolean isClient() {
        try { Class.forName("net.minecraft.client.Minecraft", false, MinecraftServerMixin.class.getClassLoader()); return true; }
        catch (ClassNotFoundException e) { return false; }
    }

    /**
     * stopServer closes the ServerLevels and their region storage, then closes
     * LevelStorageAccess (releasing session.lock) before returning.
     */
    @Inject(method = "stopServer", at = @At("TAIL"))
    private void chunkpress$afterServerStopped(CallbackInfo ci) {
        MinecraftServer server = (MinecraftServer) (Object) this;
        var worldRoot = server.getWorldPath(LevelResource.ROOT);
        var configDir = QuiltLoader.getConfigDir();
        if (CLIENT) {
            // Inline so the leave screen shows progress and closing the window cancels it; a lingering
            // non-daemon thread made the client shutdown watchdog crash the game.
            LOG.info("Starting world optimization.");
            ChunkPressClient.run(worldRoot, configDir);
            return;
        }
        LOG.info("Starting world optimization in the background.");
        Thread worker = new Thread(() -> AutoOptimizer.onWorldClosed(worldRoot, configDir, new WorldOptimizer.Log() {
            @Override public void info(String message) { LOG.info(message); }
            @Override public void warn(String message) { LOG.warn(message); }
        }), "ChunkPress-shutdown");
        worker.setDaemon(false);
        worker.start();
    }
}
