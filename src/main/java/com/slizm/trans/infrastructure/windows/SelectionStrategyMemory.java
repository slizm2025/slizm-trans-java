package com.slizm.trans.infrastructure.windows;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.slizm.trans.infrastructure.storage.AtomicFileWrites;
import com.slizm.trans.infrastructure.storage.SettingsStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 按窗口类记忆取词策略（借鉴 nextai-translator macOS 端"按应用记忆成功通道"的思路）。
 *
 * <p>规则（保守起步）：</p>
 * <ul>
 *   <li>默认策略永远是 UIA 门控优先；</li>
 *   <li>开启"剪贴板兜底"后，同一窗口类连续 {@link #PROMOTION_THRESHOLD} 次
 *       「UIA 门控未发现选区 → 剪贴板兜底成功」即晋升为"剪贴板优先"，
 *       后续直接走剪贴板路径，省掉白跑 UIA 枚举；</li>
 *   <li>兜底失败或 UIA 门控命中都会清零计数，绝不因为偶发成功而永久绕过门控。</li>
 * </ul>
 *
 * <p>持久化在独立的 {@code selection-strategies.json}（settings.json 的兄弟文件）：
 * 学习发生在选区工作线程，与 UI 线程的设置保存并发，分开文件避免同路径写锁竞争。
 * 所有方法线程安全；任何 IO 失败都只记日志，绝不影响选区读取。</p>
 */
public class SelectionStrategyMemory {
    private static final Logger log = LoggerFactory.getLogger(SelectionStrategyMemory.class);

    /** 连续兜底成功多少次后晋升为剪贴板优先。 */
    static final int PROMOTION_THRESHOLD = 3;
    /** 策略条目上限：窗口类数量有限，防御异常环境下的无限膨胀。 */
    private static final int MAX_ENTRIES = 64;

    public enum Strategy {
        /** 默认：UIA 门控优先，门控失败即失败（或按开关兜底一次）。 */
        UIA_FIRST,
        /** 学习到的：该窗口类 UIA 拿不到选区但 Ctrl+C 可用，直接走剪贴板。 */
        CLIPBOARD_FIRST
    }

    private static final String STRATEGY_CLIPBOARD_FIRST = "clipboard-first";

    private final ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private final Path storagePath;
    private final Object lock = new Object();

    /** 已晋升的窗口类 → 策略；惰性从磁盘加载。由 lock 保护。 */
    private Map<String, String> strategies;
    /** 连续兜底成功计数（仅内存，不落盘——只有晋升才值得写文件）。由 lock 保护。 */
    private final Map<String, Integer> fallbackStreaks = new LinkedHashMap<>();

    public SelectionStrategyMemory(Path storagePath) {
        this.storagePath = Objects.requireNonNull(storagePath, "storagePath");
    }

    public static Path defaultStoragePath() {
        return SettingsStore.defaultSettingsPath().resolveSibling("selection-strategies.json");
    }

    /** 该窗口类当前应使用的策略。windowClass 为空时按默认策略处理。 */
    public Strategy strategyFor(String windowClass) {
        if (windowClass == null || windowClass.isBlank()) {
            return Strategy.UIA_FIRST;
        }
        synchronized (lock) {
            ensureLoadedLocked();
            return STRATEGY_CLIPBOARD_FIRST.equals(strategies.get(windowClass))
                    ? Strategy.CLIPBOARD_FIRST
                    : Strategy.UIA_FIRST;
        }
    }

    /** UIA 门控命中：清零兜底连击（该窗口类的门控工作正常）。 */
    public void recordUiaHit(String windowClass) {
        if (windowClass == null || windowClass.isBlank()) {
            return;
        }
        synchronized (lock) {
            fallbackStreaks.remove(windowClass);
        }
    }

    /** 剪贴板兜底成功：连击 +1，达到阈值则晋升并持久化。 */
    public void recordFallbackSuccess(String windowClass) {
        if (windowClass == null || windowClass.isBlank()) {
            return;
        }
        synchronized (lock) {
            ensureLoadedLocked();
            int streak = fallbackStreaks.merge(windowClass, 1, Integer::sum);
            // 与读取路径同一个 MAX_ENTRIES 上限：异常环境（无数窗口类轮番晋升）不无限膨胀。
            if (streak < PROMOTION_THRESHOLD
                    || strategies.containsKey(windowClass)
                    || strategies.size() >= MAX_ENTRIES) {
                return;
            }
            strategies.put(windowClass, STRATEGY_CLIPBOARD_FIRST);
            fallbackStreaks.remove(windowClass);
            persistLocked();
            log.info("窗口类 {} 连续 {} 次剪贴板兜底成功，已记住为剪贴板优先", windowClass, streak);
        }
    }

    /** 剪贴板兜底失败：清零连击。 */
    public void recordFallbackFailure(String windowClass) {
        if (windowClass == null || windowClass.isBlank()) {
            return;
        }
        synchronized (lock) {
            fallbackStreaks.remove(windowClass);
        }
    }

    /** 移除某个窗口类的学习结果（设置 UI 可用）。返回是否确实移除了。 */
    public boolean forget(String windowClass) {
        if (windowClass == null || windowClass.isBlank()) {
            return false;
        }
        synchronized (lock) {
            ensureLoadedLocked();
            fallbackStreaks.remove(windowClass);
            if (strategies.remove(windowClass) == null) {
                return false;
            }
            persistLocked();
            return true;
        }
    }

    /** 已学习的窗口类列表（设置 UI 展示用）。 */
    public Map<String, String> learnedStrategies() {
        synchronized (lock) {
            ensureLoadedLocked();
            return new LinkedHashMap<>(strategies);
        }
    }

    private void ensureLoadedLocked() {
        if (strategies != null) {
            return;
        }
        strategies = new LinkedHashMap<>();
        try {
            if (!Files.exists(storagePath)) {
                return;
            }
            JsonNode root = mapper.readTree(storagePath.toFile());
            JsonNode node = root.path("strategies");
            if (!node.isObject()) {
                return;
            }
            node.fieldNames().forEachRemaining(name -> {
                String value = node.path(name).asText("");
                if (STRATEGY_CLIPBOARD_FIRST.equals(value) && strategies.size() < MAX_ENTRIES) {
                    strategies.put(name, value);
                }
            });
        } catch (Exception e) {
            // 文件损坏按空处理：重新学习即可，不值得打断划词。
            log.debug("读取选区策略记忆失败（按空处理）: {}", e.toString());
            strategies = new LinkedHashMap<>();
        }
    }

    private void persistLocked() {
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("version", "1");
            payload.put("strategies", new LinkedHashMap<>(strategies));
            AtomicFileWrites.write(storagePath, temp -> mapper.writeValue(temp.toFile(), payload));
        } catch (IOException e) {
            log.debug("保存选区策略记忆失败: {}", e.toString());
        }
    }
}
