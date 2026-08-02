package com.slizm.trans.infrastructure.storage;

import com.sun.jna.platform.win32.Crypt32Util;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Base64;

public class WindowsDpapiSecretStore implements SecretStore {
    private final Path secretPath;

    public WindowsDpapiSecretStore(Path secretPath) {
        this.secretPath = secretPath;
    }

    @Override
    public void saveApiKey(String apiKey) throws Exception {
        Files.createDirectories(secretPath.getParent());
        byte[] plain = apiKey == null ? new byte[0] : apiKey.getBytes(StandardCharsets.UTF_8);
        byte[] encrypted = Crypt32Util.cryptProtectData(plain);
        String encoded = Base64.getEncoder().encodeToString(encrypted);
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
        byte[] encrypted = Base64.getDecoder().decode(encoded);
        byte[] plain = Crypt32Util.cryptUnprotectData(encrypted);
        return new String(plain, StandardCharsets.UTF_8);
    }

    @Override
    public void clear() throws Exception {
        Files.deleteIfExists(secretPath);
    }
}