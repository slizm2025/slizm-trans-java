package com.slizm.trans.translation;

import com.slizm.trans.infrastructure.windows.SelectionStrategyMemory;
import com.slizm.trans.model.SelectionResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.LongFunction;

/**
 * 选区读取的策略层：在真实读取器外包一层"按窗口类学习"的决策。
 *
 * <p>流程：</p>
 * <ol>
 *   <li>读取前先从 HWND 解析窗口类，查策略记忆——已学习"剪贴板优先"的窗口类
 *       直接跳过 UIA 枚举（省掉最多 128 次跨进程 COM 调用）；</li>
 *   <li>其余窗口类走 UIA 门控优先，门控失败是否剪贴板兜底由设置开关决定；</li>
 *   <li>用结果里的 gate 元数据反馈策略记忆：门控命中清零连击；兜底成功连击
 *       {@value SelectionStrategyMemory#PROMOTION_THRESHOLD} 次晋升；</li>
 *   <li>学习到的剪贴板优先路径失败时降回默认策略（自愈：同一窗口类换应用很常见）；</li>
 *   <li>兜底开关关闭且门控未发现选区时，在错误信息里附上开关提示。</li>
 * </ol>
 */
public final class StrategySelectionReader implements SelectionReader {
    private static final Logger log = LoggerFactory.getLogger(StrategySelectionReader.class);

    private final SelectionReader delegate;
    private final SelectionStrategyMemory memory;
    /** 读取"UIA 未发现选区时允许剪贴板兜底"设置：随设置保存实时变化。 */
    private final BooleanSupplier clipboardFallbackEnabled;
    private final LongFunction<String> windowClassResolver;

    public StrategySelectionReader(SelectionReader delegate,
                                   SelectionStrategyMemory memory,
                                   BooleanSupplier clipboardFallbackEnabled) {
        this(delegate, memory, clipboardFallbackEnabled, new com.slizm.trans.infrastructure.windows.WindowClassResolver()::resolve);
    }

    /** 测试用：注入确定性的窗口类解析器。 */
    StrategySelectionReader(SelectionReader delegate,
                            SelectionStrategyMemory memory,
                            BooleanSupplier clipboardFallbackEnabled,
                            LongFunction<String> windowClassResolver) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.memory = Objects.requireNonNull(memory, "memory");
        this.clipboardFallbackEnabled = Objects.requireNonNull(clipboardFallbackEnabled, "clipboardFallbackEnabled");
        this.windowClassResolver = Objects.requireNonNull(windowClassResolver, "windowClassResolver");
    }

    @Override
    public long captureSourceWindow() {
        return delegate.captureSourceWindow();
    }

    @Override
    public SelectionResult readSelectedText() {
        return readSelectedText(delegate.captureSourceWindow());
    }

    @Override
    public SelectionResult readSelectedText(long sourceHwnd) {
        boolean fallbackEnabled = clipboardFallbackEnabled.getAsBoolean();
        String windowClass = windowClassResolver.apply(sourceHwnd);

        SelectionResult result;
        if (fallbackEnabled && memory.strategyFor(windowClass) == SelectionStrategyMemory.Strategy.CLIPBOARD_FIRST) {
            result = delegate.readSelectedText(sourceHwnd, false, true);
            if (result.isSuccess() && result.hasText()) {
                return result;
            }
            // 学习到的策略失效：降回默认策略，本次失败按常规路径的失败语义返回。
            // 下次划词自动恢复 UIA 门控优先，若确属剪贴板可用场景会重新学习晋升。
            log.debug("窗口类 {} 的剪贴板优先策略失效，降回默认策略", windowClass);
            memory.forget(windowClass);
            memory.recordFallbackFailure(windowClass);
            return withFallbackHint(result, fallbackEnabled);
        }

        result = delegate.readSelectedText(sourceHwnd, fallbackEnabled, false);
        learnFrom(result, fallbackEnabled);
        return withFallbackHint(result, fallbackEnabled);
    }

    private void learnFrom(SelectionResult result, boolean fallbackAttempted) {
        String windowClass = result.getWindowClass();
        if (windowClass == null || windowClass.isBlank()) {
            return;
        }
        String gate = result.getGate();
        if (SelectionResult.GATE_UIA.equals(gate)) {
            memory.recordUiaHit(windowClass);
        } else if (SelectionResult.GATE_CLIPBOARD.equals(gate) && fallbackAttempted) {
            // clipboardOnly 直达不算兜底（已学习路径）；这里只统计常规路径的兜底连击。
            if (result.isSuccess() && result.hasText()) {
                memory.recordFallbackSuccess(windowClass);
            } else {
                memory.recordFallbackFailure(windowClass);
            }
        }
    }

    private SelectionResult withFallbackHint(SelectionResult result, boolean fallbackEnabled) {
        if (result.isSuccess()
                || fallbackEnabled
                || !SelectionResult.GATE_NONE.equals(result.getGate())
                || result.getError() == null) {
            return result;
        }
        return SelectionResult.failure(
                result.getError() + "。可在设置中开启「UIA 未发现选区时剪贴板兜底」",
                result.getGate(), result.getWindowClass(), result.getProcessName());
    }
}
