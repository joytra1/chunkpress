package io.github.joytra1.chunkpress.quilt.mixin;

import io.github.joytra1.chunkpress.quilt.ChunkPressClient;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
abstract class MinecraftClientMixin {
    @Inject(method = "disconnectFromWorld", at = @At("HEAD"))
    private void chunkpress$clearPreviousResult(CallbackInfo ci) {
        ChunkPressClient.clearResult();
    }

    // Wait for vanilla to finish disconnecting, not for the player to dismiss the results.
    @Inject(method = "disconnectFromWorld", at = @At("TAIL"))
    private void chunkpress$showResult(CallbackInfo ci) {
        Minecraft mc = (Minecraft) (Object) this;
        if (mc.gui.screen() instanceof TitleScreen title) ChunkPressClient.showResult(mc, title);
    }
}
