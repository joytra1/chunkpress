package io.github.joytra1.chunkpress.common;

import java.io.IOException;
import java.nio.file.Path;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Small loader-neutral screen with the single requested backup setting. */
public final class ChunkPressConfigScreen extends Screen {
    private final Screen parent;
    private final Path configDir;
    private boolean backupsEnabled;

    public ChunkPressConfigScreen(Screen parent, Path configDir) {
        super(Component.literal("Chunk Press"));
        this.parent = parent;
        this.configDir = configDir;
        this.backupsEnabled = ChunkPressSettings.backupsEnabled(configDir);
    }

    @Override
    protected void init() {
        addRenderableWidget(Button.builder(backupLabel(), button -> {
            boolean next = !backupsEnabled;
            try {
                ChunkPressSettings.setBackupsEnabled(configDir, next);
                backupsEnabled = next;
                button.setMessage(backupLabel());
            } catch (IOException e) {
                button.setMessage(Component.literal("Could not save backup setting"));
            }
        }).bounds(width / 2 - 100, height / 2 - 55, 200, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Done"), button -> onClose())
            .bounds(width / 2 - 100, height / 2 - 25, 200, 20).build());
    }

    private Component backupLabel() {
        return Component.literal("Chunk backups: " + (backupsEnabled ? "Enabled" : "Disabled"));
    }

    @Override
    public void onClose() {
        minecraft.setScreenAndShow(parent);
    }
}
