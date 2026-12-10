package com.slizm.trans.translation;

import com.slizm.trans.model.SelectionResult;

public interface SelectionReader {
    long captureSourceWindow();

    SelectionResult readSelectedText();

    SelectionResult readSelectedText(long sourceHwnd);

    /**
     * 带取词策略的读取：clipboardFallback = UIA 门控未发现选区时允许剪贴板兜底；
     * clipboardOnly = 跳过 UIA 枚举直达剪贴板路径。默认实现忽略策略参数，
     * 让测试桩与简化读取器保持旧语义。
     */
    default SelectionResult readSelectedText(long sourceHwnd, boolean clipboardFallback, boolean clipboardOnly) {
        return readSelectedText(sourceHwnd);
    }
}
