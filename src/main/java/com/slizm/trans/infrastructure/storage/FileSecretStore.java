package com.slizm.trans.infrastructure.storage;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Base64;

/**
 * Development-only secret store for non-Windows platforms.
 * Windows production path uses {@link WindowsDpapiSecretStore}.
 */
public class FileSecretStore implements SecretStore {
    private final Path secretPath;

    public FileSecretStore(Path secretPath) {
        this.secretPath = secretPath;
    }

    @Override
    public void saveApiKey(String apiKey) throws Exception {
        Files.createDirectories(secretPath.getParent());
        String encoded = Base64.getEncoder().encodeToString(
                apiKey == null ? new byte[0] : apiKey.getBytes(StandardCharsets.UTF_8));
        Path temp = secretPath.resolveSibling(secretPath.getFileName() + ".tmp");
        Files.writeString(temp, encoded, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
        Files.move(temp, secretPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    @Override
    public String loadApiKey() throws Exception {
        if (!Files.exists(secretPath)) {
            return "";
        }
        String encoded = Files.readString(secretPath, StandardCharsets.UTF_8).trim();
        if (encoded.isEmpty()) {
            return "";
        }
        return new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8);
    }

    @Override
    public void clear() throws Exception {
        Files.deleteIfExists(secretPath);
    }
}