package io.github.joytra1.chunkpress.common;

import dev.smartchunk.core.OptimizerConfig;
import java.io.IOException;
import java.nio.file.Path;
import java.util.function.Supplier;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Loader-neutral settings screen. Plain buttons because CycleButton's API differs between Minecraft 26.3 and 26.4. */
public final class ChunkPressConfigScreen extends Screen {
    private static final int[] ITERATIONS = {0, 5, 15}, SECONDS = {60, 300, 600, 1800, 3600};

    private final Screen parent;
    private final Path file;
    private final OptimizerConfig config;
    private int row;

    public ChunkPressConfigScreen(Screen parent, Path configDir) {
        super(Component.literal("Chunk Press"));
        this.parent = parent;
        this.file = configDir.resolve(OptimizerConfig.FILE_NAME);
        this.config = OptimizerConfig.load(file);
    }

    @Override
    protected void init() {
        row = 0;
        option("enabled", () -> "Compress worlds on exit: " + onOff(config.enabled), () -> config.enabled, () -> config.enabled = !config.enabled,
            "Compress region files each time a world closes.");
        option("zopfliIterations", () -> "Compression: " + compression(), () -> config.zopfliIterations, () -> config.zopfliIterations = next(ITERATIONS, config.zopfliIterations),
            "Fast: quick, but saves far less.\nBalanced: smaller files, much slower.\nMaximum: slower again for very little extra.\nChanging this re-checks every region next time.");
        threadsSlider("Auto (far left) uses all but one of this computer's CPU threads.\nMore threads finish sooner but use more CPU. This computer has " + Runtime.getRuntime().availableProcessors() + ".");
        option("maxRuntimeSeconds", () -> "Time limit: " + time(), () -> config.maxRuntimeSeconds, () -> config.maxRuntimeSeconds = next(SECONDS, config.maxRuntimeSeconds),
            "Stop after this long. Unfinished regions are handled next time.");
        option("backup", () -> "Chunk backups: " + onOff(config.backup), () -> config.backup, () -> config.backup = !config.backup,
            "Keep the latest original of each region in the world's chunk-press-backup folder. Disk space is only freed once you delete it.");
        addRenderableWidget(Button.builder(Component.literal("Done"), button -> onClose()).bounds(width / 2 - 100, rowY() + 6, 200, 20).build());
    }

    private void option(String key, Supplier<String> label, Supplier<Object> value, Runnable change, String tooltip) {
        addRenderableWidget(Button.builder(Component.literal(label.get()), button -> {
            change.run();
            try {
                OptimizerConfig.set(file, key, value.get());
                button.setMessage(Component.literal(label.get()));
            } catch (IOException e) {
                button.setMessage(Component.literal("Could not save setting"));
            }
        }).bounds(width / 2 - 100, rowY(), 200, 20).tooltip(Tooltip.create(Component.literal(tooltip))).build());
        row++;
    }

    /** Far left is auto, then 1 up to every CPU thread (or a higher hand-edited value). */
    private void threadsSlider(String tooltip) {
        int max = Math.max(Runtime.getRuntime().availableProcessors(), config.threads);
        var slider = new AbstractSliderButton(width / 2 - 100, rowY(), 200, 20, threads(), (double) config.threads / max) {
            private boolean failed;

            @Override
            protected void updateMessage() { setMessage(failed ? Component.literal("Could not save setting") : threads()); }

            @Override
            protected void applyValue() {
                int chosen = (int) Math.round(value * max);
                if (chosen == config.threads && !failed) return;
                config.threads = chosen;
                try {
                    OptimizerConfig.set(file, "threads", chosen == 0 ? "auto" : chosen);
                    failed = false;
                } catch (IOException e) {
                    failed = true;
                }
            }
        };
        slider.setTooltip(Tooltip.create(Component.literal(tooltip)));
        addRenderableWidget(slider);
        row++;
    }

    private Component threads() {
        return Component.literal("Threads: " + (config.threads == 0 ? "Auto (" + config.workers() + ")" : config.threads));
    }

    private int rowY() { return height / 2 - 75 + row * 24; }

    /** The next larger preset, wrapping round; hand-edited values in between are kept until clicked. */
    private static int next(int[] presets, int current) {
        for (int p : presets) if (p > current) return p;
        return presets[0];
    }

    private static String onOff(boolean on) { return on ? "On" : "Off"; }

    private String compression() {
        return switch (config.zopfliIterations) {
            case 0 -> "Fast";
            case 5 -> "Balanced";
            case 15 -> "Maximum";
            default -> "Custom (" + config.zopfliIterations + ")";
        };
    }

    private String time() {
        int s = config.maxRuntimeSeconds;
        return s % 60 == 0 ? s / 60 + " min" : s + " sec";
    }

    @Override
    public void onClose() {
        minecraft.setScreenAndShow(parent);
    }
}
