package com.slizm.trans.infrastructure.storage;

import com.sun.jna.platform.win32.Crypt32Util;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/** Windows DPAPI-backed API key storage. */
public class WindowsDpapiSecretStore implements SecretStore {
    private final Path secretPath;

    public WindowsDpapiSecretStore(Path secretPath) {
        this.secretPath = secretPath;
    }

    @Override
    public Map<String, String> loadApiKeys() throws Exception {
        if (!Files.exists(secretPath)) {
            return new LinkedHashMap<>();
        }
        String encoded = Files.readString(secretPath, StandardCharsets.UTF_8).trim();
        if (encoded.isEmpty()) {
            return new LinkedHashMap<>();
        }
        byte[] encrypted = Base64.getDecoder().decode(encoded);
        byte[] plain = Crypt32Util.cryptUnprotectData(encrypted);
        return ApiKeyPayload.decode(plain);
    }

    @Override
    public void saveApiKeys(Map<String, String> apiKeys) throws Exception {
        byte[] plain = ApiKeyPayload.encode(apiKeys);
        byte[] encrypted = Crypt32Util.cryptProtectData(plain);
        String encoded = Base64.getEncoder().encodeToString(encrypted);
        AtomicFileWrites.write(secretPath, temp -> Files.writeString(temp, encoded, StandardCharsets.UTF_8));
    }
}
