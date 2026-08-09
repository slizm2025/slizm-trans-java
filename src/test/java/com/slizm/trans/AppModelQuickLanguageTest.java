package com.slizm.trans;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.slizm.trans.infrastructure.llm.ConnectionTester;
import com.slizm.trans.infrastructure.storage.SecretStore;
import com.slizm.trans.infrastructure.storage.SettingsStore;
import com.slizm.trans.infrastructure.windows.GlobalHotkeyService;
import com.slizm.trans.infrastructure.windows.UiaSelectionSidecarClient;
import com.slizm.trans.model.HotkeyConfiguration;
import com.slizm.trans.model.SelectionResult;
import com.slizm.trans.model.TranslationSettings;
import com.slizm.trans.translation.SelectionReader;
import com.slizm.trans.translation.StatusReporter;
import com.slizm.trans.translation.TranslationFlow;
import com.slizm.trans.translation.TranslationView;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.http.HttpClient;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.function.LongConsumer;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AppModelQuickLanguageTest {
    @TempDir
    Path tempDir;

    @Test
    void quickLanguageChangeRetranslatesProvidedText() throws Exception {
        SettingsStore settingsStore = new SettingsStore(tempDir.resolve("settings.json"));
        TranslationSettings initial = TranslationSettings.defaults();
        initial.setBaseURL("http://127.0.0.1:1/v1");
        settingsStore.save(initial);

        RecordingView view = new RecordingView();
        TranslationFlow flow = new TranslationFlow(
                new NoopSelectionReader(),
                (text, listener) -> new CompletableFuture<>(),
                view,
                new NoopStatusReporter(),
                (result, source, target) -> {
                },
                Executors.newSingleThreadExecutor());
        AppModel model = new AppModel(
                settingsStore,
                new InMemorySecretStore(),
                new UiaSelectionSidecarClient(tempDir.resolve("missing-sidecar.exe"), 1, new ObjectMapper()),
                new ConnectionTester(HttpClient.newHttpClient()),
                new TestHotkeyService(),
                flow);
        try {
            model.applyQuickLanguages("en", "ja", "hello");

            assertEquals("en", model.getSettings().getSourceLanguage());
            assertEquals("ja", model.getSettings().getTargetLanguage());
            assertEquals(List.of("hello"), view.startedTranslations);
        } finally {
            model.shutdown();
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
        public synchronized boolean register(HotkeyConfiguration configuration, LongConsumer callback) {
            return true;
        }

        @Override
        public synchronized void unregister() {
        }
    }

    private static final class NoopSelectionReader implements SelectionReader {
        @Override
        public long captureSourceWindow() {
            return 0;
        }

        @Override
        public SelectionResult readSelectedText() {
            return SelectionResult.failure("not used");
        }

        @Override
        public SelectionResult readSelectedText(long sourceHwnd) {
            return SelectionResult.failure("not used");
        }
    }

    private static final class RecordingView implements TranslationView {
        private final List<String> startedTranslations = new CopyOnWriteArrayList<>();

        @Override
        public void show(String originalText, String translatedText) {
        }

        @Override
        public void beginStream(String originalText) {
            startedTranslations.add(originalText);
        }

        @Override
        public void appendStream(String delta) {
        }

        @Override
        public void restartStream() {
        }

        @Override
        public void completeStream(String fullText) {
        }
    }

    private static final class NoopStatusReporter implements StatusReporter {
        @Override
        public void thinking() {
        }

        @Override
        public void failed(String message) {
        }

        @Override
        public void result(String translatedText) {
        }
    }
}
