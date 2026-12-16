package io.github.joytra1.chunkpress.quilt.mixin;

import io.github.joytra1.chunkpress.quilt.ChunkPressClient;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.FocusableTextWidget;
import net.minecraft.client.gui.screens.GenericMessageScreen;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Signature matches Minecraft 26.3 (the Quilt target). Listed under "client" in the mixin config, so it is never applied on a dedicated server. */
@Mixin(GenericMessageScreen.class)
abstract class GenericMessageScreenMixin {
    @Shadow private FocusableTextWidget textWidget;

    @Inject(method = "extractBackground", at = @At("HEAD"))
    private void chunkpress$hideText(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick, CallbackInfo ci) {
        // move vanilla's "Saving level" text off-screen while the progress bar is drawn
        if (ChunkPressClient.active && textWidget != null) textWidget.setPosition(-10000, -10000);
    }

    @Inject(method = "extractBackground", at = @At("TAIL"))
    private void chunkpress$drawProgress(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick, CallbackInfo ci) {
        if (ChunkPressClient.active) ChunkPressClient.draw((Screen) (Object) this, graphics);
    }
}
