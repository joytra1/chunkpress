package io.github.joytra1.chunkpress.quilt;

import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;
import io.github.joytra1.chunkpress.common.ChunkPressConfigScreen;
import org.quiltmc.loader.api.QuiltLoader;

public final class ChunkPressModMenu implements ModMenuApi {
    @Override
    public ConfigScreenFactory<?> getModConfigScreenFactory() {
        return parent -> new ChunkPressConfigScreen(parent, QuiltLoader.getConfigDir());
    }
}
