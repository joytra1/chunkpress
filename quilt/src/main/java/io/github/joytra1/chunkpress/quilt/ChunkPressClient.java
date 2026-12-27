package io.github.joytra1.chunkpress.quilt;

import dev.smartchunk.core.AutoOptimizer;
import dev.smartchunk.core.WorldOptimizer;
import io.github.joytra1.chunkpress.common.CancelCompression;
import java.nio.file.Path;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.AlertScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Client-only (never loaded on a dedicated server): "Compressing World..." progress state and drawing. */
public final class ChunkPressClient {
    private static final Logger LOG = LoggerFactory.getLogger("ChunkPress");
    private static final Component TITLE = Component.literal("Compressing World...");
    private static final Component DONE = Component.literal("World compressed");
    private static volatile boolean resultReady;
    public static volatile boolean active;
    private static volatile long done, total, chunks, saved;
    private static volatile int regionsDone, regionsTotal;

    private ChunkPressClient() {}

    public static void draw(Screen s, GuiGraphicsExtractor g) {
        var font = Minecraft.getInstance().font;
        int cx = s.width / 2, cy = s.height / 2, bw = 200, bh = 10, x = cx - bw / 2, y = cy + 4;
        long t = total, d = Math.min(done, t);
        int fill = t <= 0 ? 0 : (int) (bw * d / t);
        g.centeredText(font, TITLE, cx, cy - 12, -1);
        g.fill(x - 1, y - 1, x + bw + 1, y + bh + 1, 0xFFFFFFFF);
        g.fill(x, y, x + bw, y + bh, 0xFF000000);
        g.fill(x, y, x + fill, y + bh, 0xFF55FF55);
        g.centeredText(font, Component.literal(t <= 0 ? "" : (int) (100 * d / t) + "%  -  region " + Math.min(regionsDone + 1, regionsTotal) + " of " + regionsTotal), cx, y + bh + 6, 0xFFAAAAAA);
        if (d > 0) {
            g.centeredText(font, Component.literal(totals(d)), cx, y + bh + 20, 0xFFAAAAAA);
        }
    }

    private static String totals(long processed) {
        long after = Math.max(0, processed - saved);
        return String.format(java.util.Locale.ROOT, "%,d chunks  -  %s -> %s (-%.1f%%)", chunks,
            WorldOptimizer.human(processed), WorldOptimizer.human(after), 100.0 * (processed - after) / processed);
    }

    public static void clearResult() {
        resultReady = false;
    }

    public static void showResult(Minecraft mc, Screen next) {
        if (!resultReady || mc.getWindow().shouldClose()) return;
        clearResult();
        mc.gui.setScreen(new AlertScreen(() -> {
            LOG.info("Chunk Press: OK acknowledged");
            mc.gui.setScreen(next);
        }, DONE, Component.literal(totals(Math.min(done, total))), CommonComponents.GUI_OK, false));
    }

    /** Runs on the server thread while the client thread keeps rendering the leave screen. */
    public static void run(Path worldRoot, Path configDir) {
        var mc = Minecraft.getInstance();
        CancelCompression.reset();
        try {
            AutoOptimizer.onWorldClosed(worldRoot, configDir, new WorldOptimizer.Log() {
                public void info(String s) { LOG.info(s); }
                public void warn(String s) { LOG.warn(s); }
            }, () -> mc.getWindow().shouldClose() || CancelCompression.requested(), (dn, tt, rd, rt, ch, sv) -> { done = dn; total = tt; regionsDone = rd; regionsTotal = rt; chunks = ch; saved = sv; active = true; });
            resultReady = active && !CancelCompression.requested() && Math.min(done, total) > 0;
        } finally {
            active = false;
        }
    }
}
