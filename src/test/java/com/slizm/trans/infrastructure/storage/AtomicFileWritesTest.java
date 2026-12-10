package com.slizm.trans.infrastructure.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AtomicFileWritesTest {
    @TempDir
    Path tempDir;

    @Test
    void writesContentAtomicallyAndLeavesNoTempFiles() throws Exception {
        Path target = tempDir.resolve("nested/dir/config.json");

        AtomicFileWrites.write(target, temp -> Files.writeString(temp, "hello", StandardCharsets.UTF_8));

        assertEquals("hello", Files.readString(target));
        try (var stream = Files.list(target.getParent())) {
            assertEquals(List.of(target), stream.toList(), "写完后目录里不应残留临时文件");
        }
    }

    @Test
    void concurrentWritesNeverInterleave() throws Exception {
        Path target = tempDir.resolve("api-key.dat");
        int threads = 8;
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                String payload = String.valueOf((char) ('A' + i)).repeat(4096);
                futures.add(pool.submit(() -> {
                    start.await(2, TimeUnit.SECONDS);
                    AtomicFileWrites.write(target, temp -> Files.writeString(temp, payload, StandardCharsets.UTF_8));
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get(5, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        String written = Files.readString(target);
        assertTrue(written.length() == 4096, "内容长度应完整，实际=" + written.length());
        // 全文必须是同一个字符：混写会留下多种字符。
        assertEquals(1, written.chars().distinct().count(), "并发写入不能交织");
    }

    @Test
    void failedWriteDoesNotTrashExistingFile() throws Exception {
        Path target = tempDir.resolve("settings.json");
        Files.writeString(target, "original");

        try {
            AtomicFileWrites.write(target, temp -> {
                Files.writeString(temp, "partial");
                throw new java.io.IOException("写入中途失败");
            });
        } catch (java.io.IOException expected) {
            // 预期：失败要冒泡，让调用方感知
        }

        assertEquals("original", Files.readString(target), "写入失败不应破坏原文件");
        try (var stream = Files.list(tempDir)) {
            assertFalse(stream.anyMatch(path -> path.getFileName().toString().contains(".tmp")),
                    "失败后应清掉临时文件");
        }
    }
}
