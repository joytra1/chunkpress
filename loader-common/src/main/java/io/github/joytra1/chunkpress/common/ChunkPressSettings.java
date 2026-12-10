package io.github.joytra1.chunkpress.common;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

/** UI access to the existing optimizer backup option. The optimizer core is unchanged. */
public final class ChunkPressSettings {
    private static final String FILE_NAME = "smart-chunk-optimizer.properties";

    private ChunkPressSettings() {}

    public static boolean backupsEnabled(Path configDir) {
        Path config = configDir.resolve(FILE_NAME);
        if (!Files.exists(config)) return true;
        try {
            for (String line : Files.readAllLines(config, StandardCharsets.UTF_8)) {
                String trimmed = line.trim();
                if (trimmed.startsWith("#") || trimmed.startsWith("!") || !trimmed.startsWith("backup")) continue;
                int equals = trimmed.indexOf('=');
                if (equals > 0 && trimmed.substring(0, equals).trim().equals("backup")) {
                    return Boolean.parseBoolean(trimmed.substring(equals + 1).trim());
                }
            }
        } catch (IOException ignored) {
            // Keep the safe default if the config cannot be read.
        }
        return true;
    }

    public static void setBackupsEnabled(Path configDir, boolean enabled) throws IOException {
        Files.createDirectories(configDir);
        Path config = configDir.resolve(FILE_NAME);
        List<String> lines = Files.exists(config)
            ? Files.readAllLines(config, StandardCharsets.UTF_8)
            : List.of("# Chunk Press options");
        boolean replaced = false;
        for (int i = 0; i < lines.size(); i++) {
            String trimmed = lines.get(i).trim();
            if (trimmed.startsWith("#") || trimmed.startsWith("!") || !trimmed.startsWith("backup")) continue;
            int equals = trimmed.indexOf('=');
            if (equals > 0 && trimmed.substring(0, equals).trim().equals("backup")) {
                lines.set(i, "backup=" + enabled);
                replaced = true;
                break;
            }
        }
        if (!replaced) lines.add("backup=" + enabled);

        Path temp = config.resolveSibling(config.getFileName() + ".ui-tmp");
        Files.write(temp, lines, StandardCharsets.UTF_8);
        try {
            Files.move(temp, config, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, config, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
