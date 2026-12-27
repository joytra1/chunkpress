package io.github.joytra1.chunkpress.fabric;

import dev.smartchunk.core.AutoOptimizer;
import dev.smartchunk.core.WorldOptimizer;
import io.github.joytra1.chunkpress.common.CancelCompression;
import java.nio.file.Path;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.minecraft.client.Minecraft;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.GenericMessageScreen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Client-only: replaces the "Saving level" text with "Compressing World..." and a progress bar while optimizing. */
final class ChunkPressClient {
    private static final Logger LOG = LoggerFactory.getLogger("ChunkPress");
    private static final Component TITLE = Component.literal("Compressing World...");
    private static final Component DONE = Component.literal("World compressed");
    private static volatile boolean finished, active, acknowledged;
    private static Button okButton;
    private static volatile long done, total, chunks, saved;
    private static volatile int regionsDone, regionsTotal;

    private ChunkPressClient() {}

    static void init() {
        ScreenEvents.AFTER_INIT.register((mc, screen, w, h) -> {
            if (!(screen instanceof GenericMessageScreen)) return;
            Button ok = Button.builder(CommonComponents.GUI_OK, b -> { LOG.info("Chunk Press: OK acknowledged"); acknowledged = true; }).bounds(w / 2 - 100, h / 2 + 50, 200, 20).build();
            ok.setVisible(false);
            okButton = ok;
            Screens.getWidgets(screen).add(ok);
            Button cancel = CancelCompression.create();
            Screens.getWidgets(screen).add(cancel);
            ScreenEvents.beforeExtract(screen).register((s, g) -> {
                // push vanilla's "Saving level" text off-screen while we draw our own
                if (active) for (var c : s.children()) if (c instanceof AbstractWidget aw && aw != ok) aw.setPosition(-10000, -10000);
                CancelCompression.update(cancel, s.width, s.height, active && !finished);
                // Minecraft.disconnect's wait loop only renders; poll input here so the OK click arrives
                if (active && finished) CancelCompression.pollInput();
                ok.setVisible(active && finished);
                if (active && finished && s.getFocused() != ok) s.setFocused(ok);
            });
            ScreenEvents.afterExtract(screen).register((s, g) -> {
                if (!active) return;
                var font = mc.font;
                int cx = s.width / 2, cy = s.height / 2, bw = 200, bh = 10, x = cx - bw / 2, y = cy + 4;
                long t = total, d = Math.min(done, t);
                int fill = t <= 0 ? 0 : (int) (bw * d / t);
                g.centeredText(font, finished ? DONE : TITLE, cx, cy - 12, -1);
                g.fill(x - 1, y - 1, x + bw + 1, y + bh + 1, 0xFFFFFFFF);
                g.fill(x, y, x + bw, y + bh, 0xFF000000);
                g.fill(x, y, x + fill, y + bh, 0xFF55FF55);
                g.centeredText(font, Component.literal(t <= 0 ? "" : (int) (100 * d / t) + "%  -  region " + Math.min(regionsDone + 1, regionsTotal) + " of " + regionsTotal), cx, y + bh + 6, 0xFFAAAAAA);
        if (d > 0) {
            long after = Math.max(0, d - saved);
            String line = String.format(java.util.Locale.ROOT, "%,d chunks  -  %s -> %s (-%.1f%%)", chunks,
                WorldOptimizer.human(d), WorldOptimizer.human(after), 100.0 * (d - after) / d);
            g.centeredText(font, Component.literal(line), cx, y + bh + 20, 0xFFAAAAAA);
        }
            });
        });
    }

    /** Runs on the server thread while the client thread keeps rendering the leave screen. */
    static void runWithProgress(Path worldRoot, Path configDir) {
        LOG.info("Starting world optimization.");
        CancelCompression.reset();
        var mc = Minecraft.getInstance();
        try {
            AutoOptimizer.onWorldClosed(worldRoot, configDir, new WorldOptimizer.Log() {
                public void info(String s) { LOG.info(s); }
                public void warn(String s) { LOG.warn(s); }
            }, () -> mc.getWindow().shouldClose() || CancelCompression.requested(), (dn, tt, rd, rt, ch, sv) -> { done = dn; total = tt; regionsDone = rd; regionsTotal = rt; chunks = ch; saved = sv; active = true; });
            // Keep the final result on screen until the player clicks OK (or closes the game).
            if (active && total > 0 && !CancelCompression.requested()) {
                finished = true;
                while (!acknowledged && !mc.getWindow().shouldClose()) Thread.sleep(50);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            active = false;
            finished = false;
            acknowledged = false;
        }
    }
}
