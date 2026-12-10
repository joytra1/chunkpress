package io.github.joytra1.chunkpress.fabric;

import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;
import io.github.joytra1.chunkpress.common.ChunkPressConfigScreen;
import net.fabricmc.loader.api.FabricLoader;

public final class ChunkPressModMenu implements ModMenuApi {
    @Override
    public ConfigScreenFactory<?> getModConfigScreenFactory() {
        return parent -> new ChunkPressConfigScreen(parent, FabricLoader.getInstance().getConfigDir());
    }
}
