package com.slizm.trans.infrastructure.storage;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.slizm.trans.model.TranslationResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TranslationHistoryStoreTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void appendsOneJsonLinePerTranslation(@TempDir Path dir) throws Exception {
        TranslationHistoryStore store = new TranslationHistoryStore(dir);

        store.record(new TranslationResult("Hello", "你好", "gpt-test"), "auto", "zh-Hans");
        store.record(new TranslationResult("World", "世界", "gpt-test"), "auto", "zh-Hans");
        store.flush(Duration.ofSeconds(5));

        Path file = findHistoryFile(dir);
        List<String> lines = Files.readAllLines(file);
        assertEquals(2, lines.size());

        JsonNode first = mapper.readTree(lines.get(0));
        assertEquals("Hello", first.path("original").asText());
        assertEquals("你好", first.path("translated").asText());
        assertEquals("gpt-test", first.path("model").asText());
        assertEquals("auto", first.path("sourceLanguage").asText());
        assertEquals("zh-Hans", first.path("targetLanguage").asText());
        assertFalse(first.path("time").asText().isBlank());

        assertEquals("世界", mapper.readTree(lines.get(1)).path("translated").asText());
    }

    /** 含换行与引号的文本必须仍是合法的单行 JSON，否则整个文件无法按行解析。 */
    @Test
    void escapesMultilineAndQuotedText(@TempDir Path dir) throws Exception {
        TranslationHistoryStore store = new TranslationHistoryStore(dir);

        store.record(new TranslationResult("line1\nline2 \"quoted\"", "第一行\n第二行", "m"), "auto", "zh-Hans");
        store.flush(Duration.ofSeconds(5));

        List<String> lines = Files.readAllLines(findHistoryFile(dir));
        assertEquals(1, lines.size());
        assertEquals("line1\nline2 \"quoted\"", mapper.readTree(lines.get(0)).path("original").asText());
    }

    @Test
    void purgeRemovesOnlyExpiredFiles(@TempDir Path dir) throws Exception {
        Path stale = dir.resolve("history-2000-01-01.jsonl");
        Path fresh = dir.resolve("history-2999-01-01.jsonl");
        Files.writeString(stale, "{}\n");
        Files.writeString(fresh, "{}\n");
        Files.setLastModifiedTime(stale,
                java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() - Duration.ofDays(90).toMillis()));

        new TranslationHistoryStore(dir).purgeOlderThan(30);

        assertFalse(Files.exists(stale));
        assertTrue(Files.exists(fresh));
    }

    private static Path findHistoryFile(Path dir) throws Exception {
        try (var files = Files.list(dir)) {
            return files.filter(path -> path.getFileName().toString().endsWith(".jsonl"))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("未生成翻译记录文件"));
        }
    }
}
