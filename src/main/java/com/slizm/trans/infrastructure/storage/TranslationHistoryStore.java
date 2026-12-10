package com.slizm.trans.infrastructure.storage;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.slizm.trans.model.TranslationResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * 翻译历史记录，按天滚动写入 {@code ~/.slizmtrans/history/history-YYYY-MM-DD.jsonl}。
 *
 * <p>选择 JSONL（每行一条 JSON）而非单个 JSON 数组或数据库：追加一条记录只需在文件尾写一行，
 * 无需读出并重写全量内容；进程崩溃最多损坏最后一行而不会毁掉整个文件；同时仍可被 grep 直接检索、
 * 被任意脚本逐行解析。写入在单独的守护线程上进行，绝不阻塞翻译链路与 UI 线程。
 */
public class TranslationHistoryStore {
    private static final Logger log = LoggerFactory.getLogger(TranslationHistoryStore.class);
    private static final DateTimeFormatter FILE_DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter ENTRY_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    /** 单条文本上限，避免选中超长文档时把历史文件撑爆。 */
    private static final int MAX_ENTRY_CHARS = 20000;

    private final Path historyDir;
    private final ObjectMapper mapper = new ObjectMapper();
    private final ExecutorService writer = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "slizm-history-writer");
        thread.setDaemon(true);
        return thread;
    });

    public TranslationHistoryStore() {
        this(defaultHistoryDir());
    }

    public TranslationHistoryStore(Path historyDir) {
        this.historyDir = historyDir;
    }

    public static Path defaultHistoryDir() {
        return Path.of(System.getProperty("user.home"), ".slizmtrans", "history");
    }

    public Path getHistoryDir() {
        return historyDir;
    }

    /** 异步追加一条翻译记录；任何失败都只记日志，不影响翻译结果的展示。 */
    public void record(TranslationResult result, String sourceLanguage, String targetLanguage) {
        if (result == null) {
            return;
        }
        String line;
        try {
            ObjectNode entry = mapper.createObjectNode();
            entry.put("time", LocalDateTime.now().format(ENTRY_TIME));
            entry.put("model", result.getModelName());
            entry.put("sourceLanguage", sourceLanguage);
            entry.put("targetLanguage", targetLanguage);
            entry.put("original", truncate(result.getSourceText()));
            entry.put("translated", truncate(result.getTranslatedText()));
            line = mapper.writeValueAsString(entry) + System.lineSeparator();
        } catch (Exception e) {
            log.warn("序列化翻译记录失败: {}", e.toString());
            return;
        }

        try {
            writer.execute(() -> append(line));
        } catch (RuntimeException e) {
            log.debug("翻译记录写入队列已关闭: {}", e.toString());
        }
    }

    private void append(String line) {
        try {
            Files.createDirectories(historyDir);
            Files.writeString(currentFile(), line, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            log.warn("写入翻译记录失败: {}", e.toString());
        }
    }

    private Path currentFile() {
        return historyDir.resolve("history-" + LocalDate.now().format(FILE_DATE) + ".jsonl");
    }

    /** 删除超过保留天数的历史文件，避免无限增长。 */
    public void purgeOlderThan(int retentionDays) {
        if (retentionDays <= 0 || !Files.isDirectory(historyDir)) {
            return;
        }
        long cutoff = System.currentTimeMillis() - Duration.ofDays(retentionDays).toMillis();
        try (Stream<Path> files = Files.list(historyDir)) {
            files.filter(path -> path.getFileName().toString().endsWith(".jsonl"))
                    .filter(path -> {
                        try {
                            return Files.getLastModifiedTime(path).toMillis() < cutoff;
                        } catch (IOException e) {
                            return false;
                        }
                    })
                    .forEach(path -> {
                        try {
                            Files.deleteIfExists(path);
                            log.info("已清理过期翻译记录: {}", path.getFileName());
                        } catch (IOException e) {
                            log.debug("清理翻译记录失败: {}", e.toString());
                        }
                    });
        } catch (IOException e) {
            log.debug("遍历翻译记录目录失败: {}", e.toString());
        }
    }

    /** 等待队列中的写入落盘，主要供测试与退出流程使用。 */
    public void flush(Duration timeout) {
        try {
            Future<?> pending = writer.submit(() -> { });
            pending.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.debug("等待翻译记录写入超时: {}", e.toString());
        }
    }

    public void shutdown() {
        flush(Duration.ofSeconds(2));
        writer.shutdownNow();
    }

    /**
     * 超长文本截断。按码点边界切而不是按 char 切：char 会落在代理对中间，
     * 生成半个代理字符，落盘后 JSON 解析直接失败。
     */
    private static String truncate(String text) {
        if (text == null) {
            return "";
        }
        int codePoints = text.codePointCount(0, text.length());
        if (codePoints <= MAX_ENTRY_CHARS) {
            return text;
        }
        int end = text.offsetByCodePoints(0, MAX_ENTRY_CHARS);
        return text.substring(0, end) + "…";
    }
}
