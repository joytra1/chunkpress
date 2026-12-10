# Chunk Press

Reduces the chunk data Minecraft needs to process by optimizing world files.

Supports Minecraft 26.3 and 26.4 on Fabric, Forge, and NeoForge. Quilt support is for 26.3 only.

## Building

Requires Java 25.

```sh
./gradlew :fabric:build
```

On Windows, use `gradlew.bat` instead of `./gradlew`. Replace `:fabric:` with `:forge:`, `:neoforge:`, or `:quilt:` for another loader.

Builds target Minecraft 26.4 by default. For 26.3, add `-Pminecraft_version=26.3`. Quilt always targets 26.3.

## Links

- Repository: https://github.com/joytra1/chunkpress
- Issues: https://github.com/joytra1/chunkpress/issues

## License

Apache-2.0