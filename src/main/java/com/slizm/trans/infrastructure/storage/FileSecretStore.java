package com.slizm.trans.infrastructure.storage;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Development-only secret store for non-Windows platforms.
 * Windows production path uses {@link WindowsDpapiSecretStore}.
 *
 * <p><b>安全提示</b>：这里只是 base64，不是加密——任何能读到
 * {@code ~/.slizmtrans/api-key.dat} 的进程都能还原出明文 API Key。
 * 仅用于非 Windows 的开发/测试环境；若将来要跨平台发布，必须换成
 * 系统密钥环（Keychain / libsecret / SecretService）。</p>
 */
public class FileSecretStore implements SecretStore {
    private final Path secretPath;

    public FileSecretStore(Path secretPath) {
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
        byte[] payload = Base64.getDecoder().decode(encoded);
        return ApiKeyPayload.decode(payload);
    }

    @Override
    public void saveApiKeys(Map<String, String> apiKeys) throws Exception {
        byte[] payload = ApiKeyPayload.encode(apiKeys);
        String encoded = Base64.getEncoder().encodeToString(payload);
        AtomicFileWrites.write(secretPath, temp -> Files.writeString(temp, encoded, StandardCharsets.UTF_8));
    }
}
