package com.slizm.trans.model;

/**
 * 选区读取结果。除文本本身外还携带侧车回报的"取词路径元数据"：
 * gate（结果由哪条路径产出）、windowClass/processName（目标窗口身份）。
 * 这些字段驱动按窗口类的取词策略学习，缺失时全部为 null（旧版侧车/纯文本协议）。
 */
public class SelectionResult {
    /** gate 取值：UIA 门控放行后复制。 */
    public static final String GATE_UIA = "uia";
    /** gate 取值：剪贴板路径（clipboardOnly 直达，或门控失败后的兜底）。 */
    public static final String GATE_CLIPBOARD = "clipboard";
    /** gate 取值：UIA 门控未发现选区且未兜底。 */
    public static final String GATE_NONE = "none";

    private final boolean success;
    private final String text;
    private final boolean truncated;
    private final String error;
    private final String gate;
    private final String windowClass;
    private final String processName;

    public SelectionResult(boolean success, String text, boolean truncated, String error) {
        this(success, text, truncated, error, null, null, null);
    }

    public SelectionResult(boolean success, String text, boolean truncated, String error,
                           String gate, String windowClass, String processName) {
        this.success = success;
        this.text = text == null ? "" : text;
        this.truncated = truncated;
        this.error = error;
        this.gate = gate;
        this.windowClass = windowClass;
        this.processName = processName;
    }

    public static SelectionResult success(String text, boolean truncated) {
        return new SelectionResult(true, text, truncated, null);
    }

    public static SelectionResult success(String text, boolean truncated,
                                          String gate, String windowClass, String processName) {
        return new SelectionResult(true, text, truncated, null, gate, windowClass, processName);
    }

    public static SelectionResult failure(String error) {
        return new SelectionResult(false, "", false, error);
    }

    public static SelectionResult failure(String error, String gate, String windowClass, String processName) {
        return new SelectionResult(false, "", false, error, gate, windowClass, processName);
    }

    public boolean isSuccess() {
        return success;
    }

    public String getText() {
        return text;
    }

    public boolean isTruncated() {
        return truncated;
    }

    public String getError() {
        return error;
    }

    public String getGate() {
        return gate;
    }

    public String getWindowClass() {
        return windowClass;
    }

    public String getProcessName() {
        return processName;
    }

    public boolean hasText() {
        return text != null && !text.isBlank();
    }
}
