# Chunk Press

Chunk Press optimizes a world’s region files after the world closes. It recompresses supported chunks and compacts unused space in `.mca` files in the `region`, `entities`, and `poi` folders across dimensions.

The optimizer verifies each result before replacing the original. Backups are enabled by default: the latest original of each replaced region file is stored in `chunk-press-backup` inside the world folder, so total disk use only drops once you delete that folder or turn backups off. It waits for Minecraft’s `session.lock` to be released and stops safely if the world is opened again. Turn it off, or change the compression level, threads, time limit and backups, from the mod's settings screen (Mod Menu on Fabric and Quilt, the mod list on Forge and NeoForge) or in `config/smart-chunk-optimizer.properties`.

World data is kept in vanilla-readable formats, so optimized worlds can be opened without the mod. Chunk Press runs server-side, including in singleplayer.

Supports Minecraft 26.3, 26.4, and 26.4.1 on Fabric, Forge, and NeoForge. Quilt support is for 26.3.

## Building

Requires Java 25.

```sh
./gradlew :fabric:build
```

On Windows, use `gradlew.bat`. Replace `:fabric:` with `:forge:`, `:neoforge:`, or `:quilt:` to build another loader. Fabric, Forge, and NeoForge target Minecraft 26.4.1 by default; for an older version, set `minecraft_version` and the matching loader and dependency versions in `gradle.properties`. Quilt targets 26.3.

Run the core self-tests with:

```sh
./gradlew :core:selfTest
```

## Links

- Mod page: https://modrinth.com/mod/chunkpress
- Repository: https://github.com/joytra1/chunkpress
- Issues: https://github.com/joytra1/chunkpress/issues

## License

Apache-2.0
