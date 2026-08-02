package com.slizm.trans.infrastructure.storage;

import java.nio.file.Path;
import java.util.Locale;

public final class SecretStores {
    private SecretStores() {
    }

    public static SecretStore createDefault() {
        return create(SettingsStore.defaultSecretPath());
    }

    public static SecretStore create(Path secretPath) {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            return new WindowsDpapiSecretStore(secretPath);
        }
        return new FileSecretStore(secretPath);
    }

    public static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }
}