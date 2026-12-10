package com.slizm.trans;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.slizm.trans.infrastructure.llm.ConnectionTester;
import com.slizm.trans.infrastructure.storage.SecretStore;
import com.slizm.trans.infrastructure.storage.SettingsStore;
import com.slizm.trans.infrastructure.windows.GlobalHotkeyService;
import com.slizm.trans.infrastructure.windows.UiaSelectionSidecarClient;
import com.slizm.trans.model.ApiProfile;
import com.slizm.trans.model.HotkeyConfiguration;
import com.slizm.trans.model.TranslationSettings;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongConsumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AppModelApiProfileTest {
    @TempDir
    Path tempDir;

    @Test
    void connectionTestUsesTheSelectedProfileEndpointAndKey() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<String> authorization = new AtomicReference<>();
        server.createContext("/first/models", exchange -> respond(exchange, 200, "{}"));
        server.createContext("/second/models", exchange -> {
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            respond(exchange, 200, "{}");
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            SettingsStore settingsStore = new SettingsStore(tempDir.resolve("settings.json"));
            AppModel model = new AppModel(
                    settingsStore,
                    new InMemorySecretStore(),
                    new UiaSelectionSidecarClient(tempDir.resolve("missing-sidecar.exe"), 1, new ObjectMapper()),
                    new ConnectionTester(HttpClient.newHttpClient()),
                    new TestHotkeyService());
            ApiProfile first = new ApiProfile("first", "First", base + "/first");
            ApiProfile second = new ApiProfile("second", "Second", base + "/second");
            TranslationSettings settings = model.getSettings();
            settings.setApiProfiles(List.of(first, second));
            settings.setActiveApiProfileId(second.getId());
            assertEquals("连接成功 (HTTP 200)",
                    model.testConnection(settings, "selected-key").join());
            assertEquals("Bearer selected-key", authorization.get());
            model.shutdown();
        } finally {
            server.stop(0);
        }
    }

    private static void respond(com.sun.net.httpserver.HttpExchange exchange,
                                int status,
                                String body) throws java.io.IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    @Test
    void savesAndReloadsTheSelectedProfileAndItsKey() throws Exception {
        SettingsStore settingsStore = new SettingsStore(tempDir.resolve("settings.json"));
        InMemorySecretStore secretStore = new InMemorySecretStore();
        AppModel model = new AppModel(
                settingsStore,
                secretStore,
                new UiaSelectionSidecarClient(tempDir.resolve("missing-sidecar.exe"), 1, new ObjectMapper()),
                new ConnectionTester(HttpClient.newHttpClient()),
                new TestHotkeyService());

        ApiProfile first = new ApiProfile("first", "OpenAI", "https://one.example/v1");
        ApiProfile second = new ApiProfile("second", "备用网关", "https://two.example/v1");
        TranslationSettings settings = model.getSettings();
        settings.setApiProfiles(List.of(first, second));
        settings.setActiveApiProfileId(second.getId());
        model.saveSettings(settings, Map.of(first.getId(), "key-one", second.getId(), "key-two"));

        assertEquals("second", model.getSettings().getActiveApiProfileId());
        assertEquals("key-two", model.getApiKey());
        assertFalse(Files.readString(settingsStore.getSettingsPath()).contains("key-two"));

        model.shutdown();
        AppModel reloaded = new AppModel(
                settingsStore,
                secretStore,
                new UiaSelectionSidecarClient(tempDir.resolve("missing-sidecar.exe"), 1, new ObjectMapper()),
                new ConnectionTester(HttpClient.newHttpClient()),
                new TestHotkeyService());
        assertEquals("second", reloaded.getSettings().getActiveApiProfileId());
        assertEquals("key-two", reloaded.getApiKey());
        reloaded.shutdown();
    }

    @Test
    void namedProfileWithoutKeyNeverBorrowsOrCopiesOtherCredentials() throws Exception {
        SettingsStore store = new SettingsStore(tempDir.resolve("settings.json"));
        TranslationSettings settings = TranslationSettings.defaults();
        settings.setApiProfiles(List.of(new ApiProfile("new", "New", "https://new.example/v1")));
        settings.setActiveApiProfileId("new");
        store.save(settings);
        var secrets = new InMemorySecretStore();
        for (String other : List.of(ApiProfile.DEFAULT_ID, ApiProfile.LEGACY_ID)) {
            var original = Map.of(other, "other-key");
            secrets.saveApiKeys(original);
            AppModel model = new AppModel(store, secrets,
                    new UiaSelectionSidecarClient(tempDir.resolve("missing.exe"), 1, new ObjectMapper()),
                    null, new TestHotkeyService());
            try {
                assertEquals("", model.getApiKey());
                assertEquals(original, secrets.loadApiKeys());
            } finally {
                model.shutdown();
            }
        }
    }

    @Test
    void failedSettingsSaveRestoresPreviousCredentialsAndRuntimeState() throws Exception {
        FailingSettingsStore settingsStore = new FailingSettingsStore(tempDir.resolve("settings.json"));
        InMemorySecretStore secretStore = new InMemorySecretStore();
        AppModel model = new AppModel(
                settingsStore,
                secretStore,
                new UiaSelectionSidecarClient(tempDir.resolve("missing-sidecar.exe"), 1, new ObjectMapper()),
                new ConnectionTester(HttpClient.newHttpClient()),
                new TestHotkeyService());

        TranslationSettings initial = model.getSettings();
        initial.setApiProfiles(List.of(new ApiProfile("first", "First", "https://one.example/v1")));
        initial.setActiveApiProfileId("first");
        model.saveSettings(initial, Map.of("first", "old-key"));
        settingsStore.failNextSave = true;

        TranslationSettings replacement = model.getSettings();
        replacement.setApiProfiles(List.of(new ApiProfile("second", "Second", "https://two.example/v1")));
        replacement.setActiveApiProfileId("second");
        assertThrows(IOException.class,
                () -> model.saveSettings(replacement, Map.of("second", "new-key")));

        assertEquals("first", model.getSettings().getActiveApiProfileId());
        assertEquals("old-key", model.getApiKey());
        assertEquals(Map.of("first", "old-key"), secretStore.loadApiKeys());
        model.shutdown();
    }

    private static final class FailingSettingsStore extends SettingsStore {
        private boolean failNextSave;

        private FailingSettingsStore(Path path) {
            super(path);
        }

        @Override
        public void save(TranslationSettings settings) throws Exception {
            if (failNextSave) {
                failNextSave = false;
                throw new IOException("模拟设置保存失败");
            }
            super.save(settings);
        }
    }

    private static final class InMemorySecretStore implements SecretStore {
        private Map<String, String> keys = new LinkedHashMap<>();

        @Override
        public Map<String, String> loadApiKeys() {
            return new LinkedHashMap<>(keys);
        }

        @Override
        public void saveApiKeys(Map<String, String> apiKeys) {
            keys = new LinkedHashMap<>(apiKeys);
        }
    }

    private static final class TestHotkeyService extends GlobalHotkeyService {
        @Override
        public synchronized boolean register(HotkeyConfiguration configuration, boolean doubleAltEnabled, LongConsumer callback) {
            return true;
        }

        @Override
        public synchronized void unregister() {
        }
    }
}
