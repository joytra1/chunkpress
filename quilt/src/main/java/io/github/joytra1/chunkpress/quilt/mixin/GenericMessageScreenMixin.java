package io.github.joytra1.chunkpress.quilt.mixin;

import io.github.joytra1.chunkpress.common.CancelCompression;
import io.github.joytra1.chunkpress.quilt.ChunkPressClient;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.FocusableTextWidget;
import net.minecraft.client.gui.screens.GenericMessageScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Handlers exist for both extractBackground signatures (26.3: with mouse/partialTick, 26.4: graphics only); the one that does not match is skipped (require = 0). Listed under "client" in the mixin config, so it is never applied on a dedicated server. */
@Mixin(GenericMessageScreen.class)
abstract class GenericMessageScreenMixin extends Screen {
    @Shadow private FocusableTextWidget textWidget;
    @Unique private Button chunkpress$cancel;

    private GenericMessageScreenMixin(Component title) { super(title); }

    @Inject(method = "init()V", at = @At("TAIL"))
    private void chunkpress$addCancel(CallbackInfo ci) { chunkpress$cancel = addRenderableWidget(CancelCompression.create()); }

    @Inject(method = "extractBackground(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V", at = @At("HEAD"), require = 0)
    private void chunkpress$hideText(GuiGraphicsExtractor graphics, CallbackInfo ci) { chunkpress$hide(); }

    @Inject(method = "extractBackground(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIF)V", at = @At("HEAD"), require = 0)
    private void chunkpress$hideText(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick, CallbackInfo ci) { chunkpress$hide(); }

    private void chunkpress$hide() {
        // move vanilla's "Saving level" text off-screen while the progress bar is drawn
        if (ChunkPressClient.active && textWidget != null) textWidget.setPosition(-10000, -10000);
        if (chunkpress$cancel != null) CancelCompression.update(chunkpress$cancel, width, height, ChunkPressClient.active);
    }

    @Inject(method = "extractBackground(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V", at = @At("TAIL"), require = 0)
    private void chunkpress$drawProgress(GuiGraphicsExtractor graphics, CallbackInfo ci) { chunkpress$draw(graphics); }

    @Inject(method = "extractBackground(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIF)V", at = @At("TAIL"), require = 0)
    private void chunkpress$drawProgress(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick, CallbackInfo ci) { chunkpress$draw(graphics); }

    private void chunkpress$draw(GuiGraphicsExtractor graphics) {
        if (ChunkPressClient.active) ChunkPressClient.draw((Screen) (Object) this, graphics);
    }
}
