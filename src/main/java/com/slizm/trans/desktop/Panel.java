package com.slizm.trans.desktop;

import com.slizm.trans.infrastructure.windows.WindowsMouseClickObserver;
import com.slizm.trans.infrastructure.windows.WindowsPopupWindow;
import com.slizm.trans.model.LanguageOption;
import com.slizm.trans.model.LanguageOptions;
import com.slizm.trans.model.PromptPresets;
import com.slizm.trans.translation.LatencyRecorder;
import javafx.animation.Animation;
import javafx.animation.FadeTransition;
import javafx.animation.KeyFrame;
import javafx.animation.PauseTransition;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.geometry.Rectangle2D;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tooltip;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.stage.Window;
import javafx.util.Duration;

import java.awt.MouseInfo;
import java.awt.Point;
import java.util.List;

/**
 * 翻译悬浮面板：以清晰的原文/译文层级呈现结果，译文以打字机效果逐字流出，
 * 底部提供源语言 ⇄ 目标语言的快捷切换。
 */
public final class Panel {

    /** 语言快捷切换的桥接：面板只管 UI，保存配置与重新翻译由 AppModel 完成。 */
    public interface LanguageBridge {
        String sourceLanguage();

        String targetLanguage();

        /** 当前提示词预设 id（general/dev/custom），用于展示翻译模式徽标。 */
        String promptPresetId();

        /** retranslateText 非空时表示切换后需要立即重译当前原文。 */
        void languagesChanged(String source, String target, String retranslateText);
    }

    private static LanguageBridge languageBridge;

    private static Stage panelStage;
    private static Stage popupOwnerStage;
    private static Window ownerWindow;
    private static Node panelCard;
    private static Label originalLabel;
    private static Label translatedLabel;
    private static Label translatedTitle;
    private static Label streamingBadge;
    private static Label modeBadge;
    private static Tooltip modeBadgeTip;
    private static VBox originalBox;
    private static ScrollPane originalScroll;
    private static ScrollPane translatedScroll;
    private static Button copyButton;
    private static ComboBox<LanguageOption> sourceCombo;
    private static ComboBox<LanguageOption> targetCombo;
    private static PauseTransition copyFeedbackTransition;
    private static String currentTranslated = "";
    private static String currentOriginal = "";
    private static boolean updatingLanguageCombos;
    private static boolean desktopClickObservationEnabled = true;
    /** Focus fallback must not dismiss a popup before its first focus transition. */
    private static boolean panelHasBeenFocused;

    // ── 面板拖动状态 ────────────────────────────────────────────────
    private static boolean dragging;
    private static boolean manuallyPositioned;
    private static double dragOffsetX;
    private static double dragOffsetY;

    // ── 流式播放状态 ────────────────────────────────────────────────
    /** 选区读取中：尚未拿到原文，面板先显示活动指示，避免用户以为快捷键没生效。 */
    private static boolean preparing;
    private static boolean streaming;
    private static long displaySession;
    private static boolean firstTextPending;
    private static boolean finalTextPending;
    private static final StringBuilder streamShown = new StringBuilder();
    private static final StringBuilder streamPending = new StringBuilder();
    private static Timeline typewriter;
    /** 「翻译中」徽标的呼吸动画：流式期间循环淡入淡出。 */
    private static FadeTransition streamingPulse;
    private static boolean cursorVisible = true;
    private static int blinkCounter;
    private static int lastLayoutLines = -1;
    /** 流式过程中面板向上生长：记住底边位置，高度变化时保持底边不动。 */
    private static double anchorBottom = -1;
    private static Rectangle2D screenBounds;
    private static final WindowsMouseClickObserver outsideClickObserver = new WindowsMouseClickObserver();

    private static final int PANEL_WIDTH = 480;
    // 面板整体可用的最大高度（不跨过屏幕可视区）
    private static final int PANEL_MAX_HEIGHT = 600;
    // 单个文本区域理想最大高度（短文本时尽量不出现滚动条）
    private static final int ORIGINAL_MAX_HEIGHT = 120;
    private static final int TRANSLATED_MAX_HEIGHT = 330;
    // 估算的非内容区高度（顶栏+标题+语言行+内边距），用于内容高度反推 stage 高度
    private static final int CHROME_HEIGHT_ESTIMATE = 176;
    // 透明 stage 四周为阴影预留的边距
    private static final int SHADOW_MARGIN = 12;
    /** 打字机节拍（毫秒）：每拍至少放出 1 个字符，积压越多放得越快。 */
    private static final int TYPEWRITER_TICK_MS = 16;
    /** 跟流阶段单拍积压超过该值说明是整段 burst，直接冲出而不是逐字爬。 */
    private static final int TYPEWRITER_FLUSH_THRESHOLD = 48;
    private static final String PANEL_WINDOW_TITLE = "SlizmTrans Translation Popup";
    /** 准备态文案：选区还没读出来，此时没有原文可展示。 */
    private static final String PREPARING_TEXT = "正在读取选区…";

    private Panel() {
    }

    public static void setLanguageBridge(LanguageBridge bridge) {
        languageBridge = bridge;
    }

    /** 设置窗口在面板 HWND 创建前成为 owner，确保面板从首次显示起就是辅助窗口。 */
    public static void setOwnerWindow(Window owner) {
        runOnFx(() -> {
            ownerWindow = owner;
            if (panelStage != null && !panelStage.isShowing() && panelStage.getOwner() == null && owner != null) {
                panelStage.initOwner(owner);
            }
        });
    }

    /** 应用退出时关闭面板，确保动画和窗口资源不残留。 */
    public static void dispose() {
        runOnFx(() -> {
            hidePanel();
            if (popupOwnerStage != null) {
                popupOwnerStage.hide();
            }
        });
    }

    /**
     * 预建悬浮面板舞台：在应用启动阶段（JavaFX 应用线程上）就把场景图构建好并隐藏，
     * 把首次划词时 Stage 初始化（含 popup owner 与原生窗口注册）的延迟提前消化，
     * 用户第一次翻译时面板几乎瞬时弹出。
     */
    public static void prepare() {
        runOnFx(Panel::ensureStage);
    }

    /** 显示翻译结果或提示消息。面板保持显示，直到用户手动关闭或点击外部。 */
    public static void show(String originalText, String translatedText) {
        show(originalText, translatedText, 0L);
    }

    public static void show(String originalText, String translatedText, long session) {
        String translated = translatedText == null ? "" : translatedText;
        runOnFx(() -> {
            stopStreamingPlayback();
            beginDisplaySession(session);
            showInternal(originalText, translated);
            finalTextPending = session != 0L;
            firstTextPending = finalTextPending && !translated.isEmpty();
        });
    }

    /**
     * 进入准备状态：选区读取可能需要数百毫秒，先弹出面板给出活动指示，
     * 避免用户按下快捷键后长时间看不到任何反应。
     */
    public static void beginPreparing() {
        runOnFx(() -> {
            ensureStage();
            stopStreamingPlayback();
            preparing = true;
            beginDisplaySession(0L);
            streamShown.setLength(0);
            streamPending.setLength(0);
            cursorVisible = true;
            blinkCounter = 0;
            lastLayoutLines = -1;
            currentOriginal = "";
            currentTranslated = "";

            prepareContentAreas("", false);
            translatedLabel.setText(PREPARING_TEXT + "▌");
            layoutForContent("", PREPARING_TEXT);
            presentStage();
            resetCopyButton();
            typewriter.play();
        });
    }

    /** 进入流式接收状态：展示原文与闪烁光标，等待增量译文。 */
    public static void beginStream(String originalText) {
        beginStream(originalText, 0L);
    }

    public static void beginStream(String originalText, long session) {
        runOnFx(() -> {
            ensureStage();
            stopStreamingPlayback();
            streaming = true;
            beginDisplaySession(session);
            streamShown.setLength(0);
            streamPending.setLength(0);
            cursorVisible = true;
            blinkCounter = 0;
            lastLayoutLines = -1;
            currentOriginal = originalText == null ? "" : originalText;
            currentTranslated = "";

            prepareContentAreas(currentOriginal, true);
            translatedLabel.setText("▌");
            layoutForContent(currentOriginal, "");
            presentStage();
            translatedScroll.setVvalue(translatedScroll.getVmax());
            resetCopyButton();
            typewriter.play();
        });
    }

    /** 接收一段增量译文，交给打字机逐字放出。 */
    public static void appendStream(String delta) {
        if (delta == null || delta.isEmpty()) {
            return;
        }
        runOnFx(() -> {
            if (streaming) {
                streamPending.append(delta);
            }
        });
    }

    /** 服务端重试（传输中断/严格重试）：清空已展示的增量，从头再来。 */
    public static void restartStream() {
        runOnFx(() -> {
            if (streaming) {
                streamShown.setLength(0);
                streamPending.setLength(0);
                lastLayoutLines = -1;
                renderStreamText();
            }
        });
    }

    /** 完整译文优先于尚未播放的增量。 */
    public static void completeStream(String fullText) {
        runOnFx(() -> completeStream(fullText, displaySession));
    }

    public static void completeStream(String fullText, long session) {
        runOnFx(() -> {
            if (!streaming || session != displaySession) {
                LatencyRecorder.get().abandon(session);
                return; // 用户已手动关闭面板，不再打扰
            }
            finishStreaming(fullText == null ? "" : fullText);
            firstTextPending = session != 0L && !currentTranslated.isEmpty();
            finalTextPending = session != 0L;
        });
    }

    private static void beginDisplaySession(long session) {
        if (displaySession != session) {
            LatencyRecorder.get().abandon(displaySession);
        }
        displaySession = session;
        firstTextPending = false;
        finalTextPending = false;
    }

    private static void recordDisplayPulse() {
        if (displaySession == 0L || !panelStage.isShowing()) {
            return;
        }
        LatencyRecorder recorder = LatencyRecorder.get();
        recorder.panelVisible(displaySession);
        if (firstTextPending) {
            recorder.firstTextVisible(displaySession);
            firstTextPending = false;
        }
        if (finalTextPending) {
            recorder.complete(displaySession);
            displaySession = 0L;
            finalTextPending = false;
        }
    }

    private static void showInternal(String originalText, String translatedText) {
        ensureStage();
        currentTranslated = translatedText;
        currentOriginal = originalText == null ? "" : originalText;

        prepareContentAreas(currentOriginal, false);
        translatedLabel.setText(translatedText);
        layoutForContent(currentOriginal, translatedText);
        presentStage();
        resetCopyButton();

        // 弹窗显示后，把译文滚动到顶部，确保优先看到结果而非原文末尾。
        translatedScroll.setVvalue(0);
    }

    /** 原文区显隐、标题、语言下拉/模式徽标同步等两种展示模式共用的准备工作。 */
    private static void prepareContentAreas(String original, boolean isStreaming) {
        boolean hasOriginal = !original.isBlank();
        originalBox.setVisible(hasOriginal);
        originalBox.setManaged(hasOriginal);
        translatedTitle.setText(hasOriginal ? "译文" : "提示");
        setStreamingBadgeVisible(isStreaming);
        originalLabel.setText(original);
        syncLanguageCombos();
        syncModeBadge();
    }

    /** 流式徽标显隐 + 呼吸动画的统一入口，保证透明度总能复位。 */
    private static void setStreamingBadgeVisible(boolean visible) {
        if (streamingBadge == null) {
            return;
        }
        streamingBadge.setVisible(visible);
        streamingBadge.setManaged(visible);
        if (streamingPulse == null) {
            return;
        }
        if (visible) {
            streamingPulse.play();
        } else {
            streamingPulse.stop();
            streamingBadge.setOpacity(1.0);
        }
    }

    /** 用一个短标志展示当前翻译模式：Aa=日常翻译，&lt;/&gt;=程序开发，✎=自定义。 */
    private static void syncModeBadge() {
        if (modeBadge == null) {
            return;
        }
        String presetId = languageBridge == null ? "" : languageBridge.promptPresetId();
        modeBadge.setText(presetGlyph(presetId));
        modeBadgeTip.setText("翻译模式: " + presetName(presetId));
    }

    private static String presetGlyph(String presetId) {
        String id = presetId == null ? "" : presetId.trim().toLowerCase(java.util.Locale.ROOT);
        return switch (id) {
            case "dev" -> "</>";
            case "custom" -> "✎";
            default -> "Aa"; // general 及未知 id 都按日常翻译展示
        };
    }

    private static String presetName(String presetId) {
        String id = presetId == null ? "" : presetId.trim().toLowerCase(java.util.Locale.ROOT);
        if (PromptPresets.CUSTOM_ID.equals(id)) {
            return "自定义提示词";
        }
        return PromptPresets.findById(id).displayName();
    }

    /**
     * 让面板可见，并给埋点记下"面板可见"这一刻——
     * 三个分支（首次弹出 / 用户拖过位置 / 鼠标悬停原地更新）走到终点时窗口都已在屏幕上。
     */
    private static void presentStage() {
        Point mouse = MouseInfo.getPointerInfo() == null ? null : MouseInfo.getPointerInfo().getLocation();

        // 已由用户拖动过的面板只更新尺寸，不因后续重译跳回鼠标位置。
        if (panelStage.isShowing() && manuallyPositioned) {
            panelStage.sizeToScene();
            clampStageToScreen();
            panelStage.toFront();
            return;
        }

        // 鼠标正悬停在已显示的面板上（典型场景：点了语言快切触发重译）：
        // 原地更新、底边保持不动，避免面板跳到鼠标处闪动。
        boolean mouseOverPanel = panelStage.isShowing() && anchorBottom > 0 && screenBounds != null
                && mouse != null
                && mouse.getX() >= panelStage.getX() && mouse.getX() <= panelStage.getX() + panelStage.getWidth()
                && mouse.getY() >= panelStage.getY() && mouse.getY() <= panelStage.getY() + panelStage.getHeight();
        if (mouseOverPanel) {
            panelStage.sizeToScene();
            double y = Math.max(screenBounds.getMinY() + 8, anchorBottom - panelStage.getHeight());
            panelStage.setY(y);
            panelStage.toFront();
            return;
        }

        panelHasBeenFocused = false;
        panelStage.setOpacity(0);
        panelStage.show();
        panelStage.requestFocus();
        Platform.runLater(() -> {
            if (panelStage.isShowing() && panelCard != null) {
                panelCard.requestFocus();
            }
        });
        panelStage.sizeToScene();

        Screen screen = mouse == null
                ? Screen.getPrimary()
                : Screen.getScreensForRectangle(mouse.getX(), mouse.getY(), 1, 1)
                .stream()
                .findFirst()
                .orElse(Screen.getPrimary());
        screenBounds = screen.getVisualBounds();

        double stageHeight = panelStage.getHeight();
        double stageWidth = panelStage.getWidth();

        double x = mouse == null ? screenBounds.getMinX() + 20 : mouse.getX() + 20;
        // 默认让弹窗上边缘略高于鼠标，长内容时整体往上展开，避免挡住光标。
        double y = mouse == null ? screenBounds.getMinY() + 20 : mouse.getY() - stageHeight - 8;

        x = clamp(x, screenBounds.getMinX() + 8, screenBounds.getMaxX() - stageWidth - 8);
        y = clamp(y, screenBounds.getMinY() + 8, screenBounds.getMaxY() - stageHeight - 8);
        panelStage.setX(x);
        panelStage.setY(y);
        anchorBottom = y + stageHeight;
        if (desktopClickObservationEnabled) {
            outsideClickObserver.start(Panel::handleDesktopPrimaryClick);
        }
        panelStage.setOpacity(1);
        panelStage.toFront();
    }

    private static void clampStageToScreen() {
        if (screenBounds == null || panelStage == null) {
            return;
        }
        panelStage.setX(clamp(panelStage.getX(), screenBounds.getMinX() + 8,
                screenBounds.getMaxX() - panelStage.getWidth() - 8));
        panelStage.setY(clamp(panelStage.getY(), screenBounds.getMinY() + 8,
                screenBounds.getMaxY() - panelStage.getHeight() - 8));
    }

    static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(value, Math.max(min, max)));
    }

    static double draggedPosition(double pointer, double offset, double min, double max) {
        return clamp(pointer - offset, min, max);
    }

    private static void hidePanel() {
        beginDisplaySession(0L);
        stopStreamingPlayback();
        outsideClickObserver.stop();
        dragging = false;
        manuallyPositioned = false;
        anchorBottom = -1;
        resetCopyButton();
        panelHasBeenFocused = false;
        if (panelStage != null) {
            panelStage.hide();
        }
    }

    // ── 打字机 ──────────────────────────────────────────────────────

    private static void typewriterTick() {
        // 准备态：还没有原文，只闪烁光标告知用户快捷键已生效。
        if (preparing) {
            blinkCounter++;
            if (blinkCounter >= 500 / TYPEWRITER_TICK_MS) {
                blinkCounter = 0;
                cursorVisible = !cursorVisible;
                translatedLabel.setText(PREPARING_TEXT + (cursorVisible ? "▌" : ""));
            }
            return;
        }
        if (!streaming) {
            return;
        }
        int backlog = streamPending.length();
        if (backlog > 0) {
            // 跟流阶段：小批量逐段推进，积压明显（burst 到齐）时整段冲出，保证不拖后腿。
            int step = backlog > TYPEWRITER_FLUSH_THRESHOLD
                    ? backlog
                    : Math.max(3, backlog / 8);
            step = Math.min(step, backlog);
            streamShown.append(streamPending, 0, step);
            streamPending.delete(0, step);
            renderStreamText();
        }

        // 尚无内容时闪烁光标，表示"正在思考"。
        if (streamShown.length() == 0) {
            blinkCounter++;
            if (blinkCounter >= 500 / TYPEWRITER_TICK_MS) {
                blinkCounter = 0;
                cursorVisible = !cursorVisible;
                renderStreamText();
            }
        }
    }

    private static void renderStreamText() {
        double offset = readingOffset();
        String cursor = streamShown.length() == 0 ? (cursorVisible ? "▌" : "") : "▌";
        translatedLabel.setText(streamShown + cursor);
        firstTextPending = displaySession != 0L && !streamShown.isEmpty();

        // 行数变化时重新分配高度；面板向上生长，底边由高度监听保持不动。
        int lines = estimateLines(streamShown.toString(), 21, 46);
        if (lines != lastLayoutLines) {
            lastLayoutLines = lines;
            layoutForContent(currentOriginal, streamShown.toString());
            panelStage.sizeToScene();
        }
        restoreReadingOffset(offset);
    }

    private static void finishStreaming(String finalText) {
        double offset = readingOffset();
        stopStreamingPlayback();
        currentTranslated = finalText;
        translatedLabel.setText(finalText);
        layoutForContent(currentOriginal, finalText);
        panelStage.sizeToScene();
        restoreReadingOffset(offset);
    }

    // A growing document changes the meaning of a fractional scrollbar position.
    private static double readingOffset() {
        double overflow = translatedLabel.getHeight() - translatedScroll.getViewportBounds().getHeight();
        double value = translatedScroll.getVvalue();
        return overflow <= 0 || value >= 0.999 ? -1 : overflow * value;
    }

    private static void restoreReadingOffset(double offset) {
        if (offset < 0) {
            translatedScroll.setVvalue(translatedScroll.getVmax());
            return;
        }
        translatedScroll.layout();
        double overflow = translatedLabel.getHeight() - translatedScroll.getViewportBounds().getHeight();
        translatedScroll.setVvalue(overflow > 0 ? Math.min(1, offset / overflow) : 0);
    }

    private static void stopStreamingPlayback() {
        preparing = false;
        streaming = false;
        streamShown.setLength(0);
        streamPending.setLength(0);
        if (typewriter != null) {
            typewriter.stop();
        }
        setStreamingBadgeVisible(false);
    }

    /**
     * 根据原文与译文的字数估算各自需要的高度，并据此调整两个滚动区域的最大高度。
     * 译文是用户真正关心的结果，分配空间时优先保障译文可见；原文超长时降为有限高度并启用滚动。
     */
    private static void layoutForContent(String originalText, String translatedText) {
        // 译文使用更大的展示字体；估算略偏保守，避免实际换行后底部内容被截断。
        int translatedLines = estimateLines(translatedText, 21, 46);
        int originalLines = estimateLines(originalText, 28, 58);

        // 理想：译文尽量完整展示，原文较次。
        int translatedIdeal = Math.min(TRANSLATED_MAX_HEIGHT, translatedLines * 27 + 8);
        int originalIdeal = Math.min(ORIGINAL_MAX_HEIGHT, originalLines * 21 + 6);

        // 受面板整体最大高度约束，必要时压缩原文给译文让位。
        int availableForContent = PANEL_MAX_HEIGHT - CHROME_HEIGHT_ESTIMATE;
        if (translatedIdeal + originalIdeal > availableForContent) {
            // 译文优先
            int translatedFinal = Math.min(translatedIdeal, availableForContent - 60);
            int originalFinal = Math.max(48, Math.min(originalIdeal, availableForContent - translatedFinal));
            originalScroll.setMaxHeight(originalFinal);
            translatedScroll.setMaxHeight(translatedFinal);
        } else {
            originalScroll.setMaxHeight(originalIdeal);
            translatedScroll.setMaxHeight(translatedIdeal);
        }
        originalScroll.setPrefHeight(originalScroll.getMaxHeight());
        translatedScroll.setPrefHeight(translatedScroll.getMaxHeight());
    }

    private static int estimateLines(String text, int perCjk, int perHalf) {
        if (text == null || text.isEmpty()) {
            return 1;
        }
        // 统计 CJK 与半角字符数，估算总宽度对应的行数，再叠加显式换行。
        String[] lines = text.split("\n", -1);
        int total = 0;
        for (String line : lines) {
            int cjk = 0;
            int half = 0;
            for (int i = 0; i < line.length(); i++) {
                char c = line.charAt(i);
                if (c >= 0x4E00 && c <= 0x9FFF) {
                    cjk++;
                } else {
                    half++;
                }
            }
            // 每行至少算 1 行，避免空行被合并消失
            total += Math.max(1, (int) Math.ceil(cjk / (double) perCjk + half / (double) perHalf));
        }
        return Math.max(1, total);
    }

    private static boolean isInternalPopupShowing() {
        if ((sourceCombo != null && sourceCombo.isShowing())
                || (targetCombo != null && targetCombo.isShowing())) {
            return true;
        }
        for (Window window : Window.getWindows()) {
            if (window instanceof javafx.stage.PopupWindow popup
                    && popup.isShowing() && popup.getOwnerWindow() == panelStage) {
                return true;
            }
            if (window instanceof Stage stage
                    && stage.isShowing() && stage.getOwner() == panelStage) {
                return true;
            }
        }
        return false;
    }

    /**
     * The low-level hook reports physical screen coordinates. Only the opaque card
     * and popup windows count as inside; the transparent shadow margin remains a
     * dismiss target just like the JavaFX wrapper handler.
     */
    private static boolean isPointInsidePanelOrPopup(double screenX, double screenY) {
        // The native hook reports physical pixels. Prefer the panel HWND bounds,
        // which are measured in the same coordinate space on scaled displays.
        if (WindowsPopupWindow.containsPoint(PANEL_WINDOW_TITLE,
                (int) Math.round(screenX), (int) Math.round(screenY))) {
            return true;
        }
        if (panelCard != null && panelCard.isVisible()) {
            javafx.geometry.Bounds bounds = panelCard.localToScreen(panelCard.getBoundsInLocal());
            if (bounds != null && bounds.contains(screenX, screenY)) {
                return true;
            }
        }
        for (Window window : Window.getWindows()) {
            if (!window.isShowing()) {
                continue;
            }
            boolean ownedByPanel = false;
            if (window instanceof javafx.stage.PopupWindow popup) {
                ownedByPanel = popup.getOwnerWindow() == panelStage;
            } else if (window instanceof Stage stage) {
                ownedByPanel = stage.getOwner() == panelStage;
            }
            if (ownedByPanel && new javafx.geometry.Rectangle2D(
                    window.getX(), window.getY(), window.getWidth(), window.getHeight())
                    .contains(screenX, screenY)) {
                return true;
            }
        }
        return false;
    }

    private static void handleDesktopPrimaryClick(int screenX, int screenY) {
        runOnFx(() -> {
            if (panelStage == null || !panelStage.isShowing()) {
                return;
            }
            if (!isPointInsidePanelOrPopup(screenX, screenY)) {
                hidePanel();
            }
        });
    }

    static void setDesktopClickObservationEnabled(boolean enabled) {
        desktopClickObservationEnabled = enabled;
        if (!enabled) {
            outsideClickObserver.stop();
        }
    }

    static void simulateDesktopPrimaryClick(double screenX, double screenY) {
        handleDesktopPrimaryClick((int) Math.round(screenX), (int) Math.round(screenY));
    }

    private static void installDragHandlers(Node card, Node... interactiveNodes) {
        card.addEventFilter(MouseEvent.MOUSE_PRESSED, event -> {
            if (event.getButton() != MouseButton.PRIMARY
                    || isInteractiveTarget(event.getTarget(), interactiveNodes)) {
                return;
            }
            dragging = true;
            dragOffsetX = event.getScreenX() - panelStage.getX();
            dragOffsetY = event.getScreenY() - panelStage.getY();
            manuallyPositioned = true;
            event.consume();
        });
        card.addEventFilter(MouseEvent.MOUSE_DRAGGED, event -> {
            if (!dragging || !event.isPrimaryButtonDown()) {
                return;
            }
            double x = event.getScreenX() - dragOffsetX;
            double y = event.getScreenY() - dragOffsetY;
            updateScreenBounds(event.getScreenX(), event.getScreenY());
            panelStage.setX(clamp(x, screenBounds.getMinX() + 8,
                    screenBounds.getMaxX() - panelStage.getWidth() - 8));
            panelStage.setY(clamp(y, screenBounds.getMinY() + 8,
                    screenBounds.getMaxY() - panelStage.getHeight() - 8));
            anchorBottom = panelStage.getY() + panelStage.getHeight();
            event.consume();
        });
        card.addEventFilter(MouseEvent.MOUSE_RELEASED, event -> finishDragging(event));
    }

    private static void finishDragging(MouseEvent event) {
        if (dragging && event.getButton() == MouseButton.PRIMARY) {
            dragging = false;
            anchorBottom = panelStage.getY() + panelStage.getHeight();
            event.consume();
        }
    }

    static boolean isInteractiveTarget(Object target, Node... interactiveNodes) {
        if (!(target instanceof Node node)) {
            return false;
        }
        for (Node current = node; current != null; current = current.getParent()) {
            for (Node interactive : interactiveNodes) {
                if (current == interactive) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void updateScreenBounds(double screenX, double screenY) {
        screenBounds = Screen.getScreensForRectangle(screenX, screenY, 1, 1)
                .stream()
                .findFirst()
                .orElse(Screen.getPrimary())
                .getVisualBounds();
    }

    // ── 组件构建 ────────────────────────────────────────────────────

    private static void ensureStage() {
        if (panelStage != null) {
            return;
        }

        // Create a hidden utility owner first. Its native HWND exists before the
        // translation Stage is shown, so Windows can classify the popup as owned
        // from its first visible frame rather than after Shell registration.
        Window popupOwner = ensurePopupOwner();
        panelStage = new Stage(StageStyle.TRANSPARENT);
        if (popupOwner != null) {
            panelStage.initOwner(popupOwner);
        }

        panelStage.setAlwaysOnTop(true);
        panelStage.setResizable(false);
        panelStage.setTitle(PANEL_WINDOW_TITLE);
        // 面板不设置 Stage 图标，图标只属于设置主窗口和系统托盘。

        // 顶栏：品牌标记 + 当前翻译模式 + 关闭
        Label promptMark = new Label("S");
        promptMark.getStyleClass().add("prompt-mark");
        Label appTitle = new Label("SlizmTrans");
        appTitle.getStyleClass().add("app-name");
        modeBadge = new Label();
        modeBadge.getStyleClass().add("mode-badge");
        modeBadgeTip = new Tooltip();
        Tooltip.install(modeBadge, modeBadgeTip);
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        Button closeButton = new Button("×");
        closeButton.getStyleClass().add("close-button");
        closeButton.setTooltip(new Tooltip("关闭"));
        closeButton.setAccessibleText("关闭翻译弹窗");
        closeButton.setOnAction(e -> hidePanel());
        HBox header = new HBox(8, promptMark, appTitle, modeBadge, spacer, closeButton);
        header.setAlignment(Pos.CENTER_LEFT);
        header.getStyleClass().add("panel-header");

        Label originalTitle = new Label("原文");
        originalTitle.getStyleClass().add("section-label");
        originalLabel = new Label();
        originalLabel.setWrapText(true);
        originalLabel.setMaxWidth(PANEL_WIDTH - 40);
        originalLabel.getStyleClass().add("original-text");

        translatedTitle = new Label("译文");
        translatedTitle.getStyleClass().addAll("section-label", "section-label-accent");
        streamingBadge = new Label("✻ 翻译中");
        streamingBadge.getStyleClass().add("streaming-badge");
        streamingPulse = new FadeTransition(Duration.millis(900), streamingBadge);
        streamingPulse.setFromValue(1.0);
        streamingPulse.setToValue(0.35);
        streamingPulse.setCycleCount(Animation.INDEFINITE);
        streamingPulse.setAutoReverse(true);
        Region titleSpacer = new Region();
        HBox.setHgrow(titleSpacer, Priority.ALWAYS);
        HBox translatedHeader = new HBox(8, translatedTitle, titleSpacer, streamingBadge);
        translatedHeader.setAlignment(Pos.CENTER_LEFT);

        translatedLabel = new Label();
        translatedLabel.setWrapText(true);
        translatedLabel.setMaxWidth(PANEL_WIDTH - 70);
        translatedLabel.getStyleClass().add("translated-text");

        originalScroll = createScrollPane(originalLabel);
        translatedScroll = createScrollPane(translatedLabel);
        originalScroll.getStyleClass().add("original-scroll");
        translatedScroll.getStyleClass().add("translated-scroll");
        originalBox = new VBox(4, originalTitle, originalScroll);
        originalBox.getStyleClass().add("original-section");
        VBox translatedBox = new VBox(8, translatedHeader, translatedScroll);
        translatedBox.getStyleClass().add("translated-section");

        // 底部：语言快切（源 ⇄ 目标） + 复制
        sourceCombo = createLanguageCombo(LanguageOptions.sources());
        targetCombo = createLanguageCombo(LanguageOptions.targets());
        sourceCombo.setId("source-language-combo");
        targetCombo.setId("target-language-combo");
        sourceCombo.setTooltip(new Tooltip("原文语言"));
        targetCombo.setTooltip(new Tooltip("译文语言"));
        Button swapButton = new Button("⇄");
        swapButton.getStyleClass().add("swap-button");
        swapButton.setTooltip(new Tooltip("交换源语言与目标语言"));
        swapButton.setAccessibleText("交换源语言与目标语言");
        swapButton.setOnAction(e -> swapLanguages());
        sourceCombo.valueProperty().addListener((obs, old, val) -> onLanguagePicked(true));
        targetCombo.valueProperty().addListener((obs, old, val) -> onLanguagePicked(false));

        Region footerSpacer = new Region();
        HBox.setHgrow(footerSpacer, Priority.ALWAYS);
        copyButton = new Button("⧉  复制");
        copyButton.getStyleClass().add("copy-button");
        copyButton.setAccessibleText("复制译文");
        copyButton.setOnAction(e -> copyToClipboard(currentTranslated.isEmpty()
                ? streamShown.toString() + streamPending : currentTranslated));

        HBox footer = new HBox(6, sourceCombo, swapButton, targetCombo, footerSpacer, copyButton);
        footer.setAlignment(Pos.CENTER_LEFT);
        footer.getStyleClass().add("panel-footer");

        VBox card = new VBox(10, header, originalBox, translatedBox, footer);
        card.setPadding(new Insets(16, 18, 14, 18));
        card.getStyleClass().add("panel-card");
        card.setFocusTraversable(true);
        card.setMaxWidth(PANEL_WIDTH);
        panelCard = card;

        // 外层留出透明边距，让圆角卡片的阴影完整显示。
        StackPane wrapper = new StackPane(card);
        wrapper.setPadding(new Insets(SHADOW_MARGIN));
        wrapper.setStyle("-fx-background-color: transparent;");
        // Stage 的透明阴影边距也属于面板外部，点击这里直接关闭。
        wrapper.addEventHandler(MouseEvent.MOUSE_PRESSED, event -> {
            if (event.getButton() == MouseButton.PRIMARY && event.getTarget() == wrapper) {
                hidePanel();
                event.consume();
            }
        });

        installDragHandlers(card, closeButton, copyButton, sourceCombo, targetCombo,
                swapButton, originalScroll, translatedScroll);

        Scene scene = new Scene(wrapper);
        scene.addPostLayoutPulseListener(Panel::recordDisplayPulse);
        scene.setFill(Color.TRANSPARENT);
        scene.getStylesheets().add(Panel.class.getResource("/css/panel.css").toExternalForm());
        // 释放事件可能发生在卡片外，场景级监听确保拖动状态总能收敛。
        scene.addEventFilter(MouseEvent.MOUSE_RELEASED, Panel::finishDragging);
        scene.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                hidePanel();
            }
        });
        panelStage.setScene(scene);

        // 流式生长时保持底边不动：高度一变就按锚点回推 Y。
        panelStage.heightProperty().addListener((obs, oldH, newH) -> {
            if (streaming && !manuallyPositioned && anchorBottom > 0 && screenBounds != null) {
                double y = Math.max(screenBounds.getMinY() + 8, anchorBottom - newH.doubleValue());
                panelStage.setY(y);
            }
        });

        // Stage 失焦表示用户点击了面板外部；ComboBox 的下拉弹层属于面板内部交互。
        panelStage.focusedProperty().addListener((obs, wasFocused, focused) -> {
            if (focused) {
                panelHasBeenFocused = true;
                return;
            }
            if (panelHasBeenFocused && panelStage.isShowing()) {
                Platform.runLater(() -> {
                    // Native desktop clicks are authoritative on Windows. Focus is only
                    // the fallback when the native observer could not be installed.
                    if (desktopClickObservationEnabled && !outsideClickObserver.isRunning()
                            && !panelStage.isFocused() && !isInternalPopupShowing()) {
                        hidePanel();
                    }
                });
            }
        });

        typewriter = new Timeline(new KeyFrame(Duration.millis(TYPEWRITER_TICK_MS), e -> typewriterTick()));
        typewriter.setCycleCount(Animation.INDEFINITE);
    }

    private static Window ensurePopupOwner() {
        if (!isWindowsPlatform()) {
            return ownerWindow;
        }
        if (popupOwnerStage != null) {
            return popupOwnerStage;
        }
        try {
            popupOwnerStage = new Stage(StageStyle.UTILITY);
            popupOwnerStage.setTitle("SlizmTrans Popup Owner");
            popupOwnerStage.setResizable(false);
            popupOwnerStage.setOpacity(0);
            popupOwnerStage.setScene(new Scene(new StackPane(), 1, 1));
            popupOwnerStage.setX(-10000);
            popupOwnerStage.setY(-10000);
            popupOwnerStage.show();
            return popupOwnerStage;
        } catch (Throwable t) {
            popupOwnerStage = null;
            return ownerWindow;
        }
    }

    private static boolean isWindowsPlatform() {
        return System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win");
    }

    private static ScrollPane createScrollPane(Label content) {
        ScrollPane scrollPane = new ScrollPane(content);
        scrollPane.setFitToWidth(true);
        scrollPane.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scrollPane.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        scrollPane.getStyleClass().add("panel-scroll");
        // 初始给一个合理高度，show() 时会按内容重新分配
        scrollPane.setPrefHeight(120);
        scrollPane.setMinHeight(48);
        VBox.setVgrow(scrollPane, Priority.ALWAYS);
        return scrollPane;
    }

    // ── 语言快切 ────────────────────────────────────────────────────

    private static ComboBox<LanguageOption> createLanguageCombo(List<LanguageOption> catalog) {
        ComboBox<LanguageOption> combo = new ComboBox<>();
        combo.getItems().setAll(catalog);
        combo.getStyleClass().add("lang-combo");
        combo.setCellFactory(list -> new CompactLanguageCell());
        combo.setButtonCell(new CompactLanguageCell());
        return combo;
    }

    /** 面板展示时从配置同步语言下拉，不触发保存回调。 */
    private static void syncLanguageCombos() {
        if (languageBridge == null || sourceCombo == null) {
            return;
        }
        updatingLanguageCombos = true;
        try {
            selectLanguage(sourceCombo, languageBridge.sourceLanguage(), LanguageOptions.sources());
            selectLanguage(targetCombo, languageBridge.targetLanguage(), LanguageOptions.targets());
        } finally {
            updatingLanguageCombos = false;
        }
    }

    private static void selectLanguage(ComboBox<LanguageOption> combo, String code, List<LanguageOption> catalog) {
        LanguageOption option = LanguageOptions.resolve(code, catalog);
        if (!combo.getItems().contains(option)) {
            combo.getItems().add(option);
        }
        combo.getSelectionModel().select(option);
    }

    private static void onLanguagePicked(boolean sourceChanged) {
        if (updatingLanguageCombos) {
            return;
        }
        String source = selectedCode(sourceCombo);
        String target = selectedCode(targetCombo);
        if (source.isEmpty() || target.isEmpty()) {
            return;
        }
        // 源=目标（非 auto）是非法组合：自动调整"另一侧"，不打断用户。
        if (!"auto".equalsIgnoreCase(source) && source.equalsIgnoreCase(target)) {
            updatingLanguageCombos = true;
            try {
                if (sourceChanged) {
                    String altTarget = "zh-Hans".equalsIgnoreCase(target) ? "en" : "zh-Hans";
                    selectLanguage(targetCombo, altTarget, LanguageOptions.targets());
                } else {
                    selectLanguage(sourceCombo, "auto", LanguageOptions.sources());
                }
            } finally {
                updatingLanguageCombos = false;
            }
        }
        applyLanguageChange();
    }

    /** 交换源/目标语言；源为「自动检测」时无法直接对调，目标侧回退到 中文↔英文 的常用组合。 */
    private static void swapLanguages() {
        String source = selectedCode(sourceCombo);
        String target = selectedCode(targetCombo);
        String newSource = target;
        String newTarget = "auto".equalsIgnoreCase(source)
                ? ("zh-Hans".equalsIgnoreCase(target) ? "en" : "zh-Hans")
                : source;
        updatingLanguageCombos = true;
        try {
            selectLanguage(sourceCombo, newSource, LanguageOptions.sources());
            selectLanguage(targetCombo, newTarget, LanguageOptions.targets());
        } finally {
            updatingLanguageCombos = false;
        }
        applyLanguageChange();
    }

    private static void applyLanguageChange() {
        if (languageBridge == null) {
            return;
        }
        String retranslate = currentOriginal == null || currentOriginal.isBlank() ? null : currentOriginal;
        languageBridge.languagesChanged(selectedCode(sourceCombo), selectedCode(targetCombo), retranslate);
    }

    private static String selectedCode(ComboBox<LanguageOption> combo) {
        LanguageOption selected = combo == null ? null : combo.getSelectionModel().getSelectedItem();
        return selected == null ? "" : selected.code();
    }

    /** 悬浮框空间有限，语言下拉只显示语言名，不带代码。 */
    private static final class CompactLanguageCell extends ListCell<LanguageOption> {
        @Override
        protected void updateItem(LanguageOption item, boolean empty) {
            super.updateItem(item, empty);
            setGraphic(null);
            setText(empty || item == null ? null : item.label());
        }
    }

    // ── 工具 ────────────────────────────────────────────────────────

    private static void runOnFx(Runnable action) {
        if (Platform.isFxApplicationThread()) {
            action.run();
        } else {
            Platform.runLater(action);
        }
    }

    private static void copyToClipboard(String text) {
        ClipboardContent content = new ClipboardContent();
        content.putString(text == null ? "" : text);
        Clipboard.getSystemClipboard().setContent(content);

        // 给出复制成功的即时反馈，1.5 秒后恢复按钮文案。
        copyButton.setText("✓  已复制");
        if (copyFeedbackTransition != null) {
            copyFeedbackTransition.stop();
        }
        copyFeedbackTransition = new PauseTransition(Duration.seconds(1.5));
        copyFeedbackTransition.setOnFinished(e -> resetCopyButton());
        copyFeedbackTransition.play();
    }

    private static void resetCopyButton() {
        if (copyFeedbackTransition != null) {
            copyFeedbackTransition.stop();
        }
        if (copyButton != null) {
            copyButton.setText("⧉  复制");
        }
    }
}
