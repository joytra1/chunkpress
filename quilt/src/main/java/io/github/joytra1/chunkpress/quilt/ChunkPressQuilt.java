package io.github.joytra1.chunkpress.quilt;

import net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Quilt Loader entrypoint for the Quilt-specific distribution. */
public final class ChunkPressQuilt implements PreLaunchEntrypoint {
    private static final Logger LOG = LoggerFactory.getLogger("ChunkPress");

    @Override
    public void onPreLaunch() {
        LOG.info("Chunk Press Quilt entrypoint loaded");
    }
}
