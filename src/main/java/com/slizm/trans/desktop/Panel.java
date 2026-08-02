package com.slizm.trans.desktop;

import com.slizm.trans.model.LanguageOption;
import com.slizm.trans.model.LanguageOptions;
import com.slizm.trans.model.PromptPresets;
import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.PauseTransition;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.geometry.Rectangle2D;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.util.Duration;

import java.awt.MouseInfo;
import java.awt.Point;
import java.util.List;

/**
 * 翻译悬浮面板：Claude Code CLI 风格的深灰卡片，译文以打字机效果逐字流出，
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
    private static ToggleButton pinButton;
    private static ComboBox<LanguageOption> sourceCombo;
    private static ComboBox<LanguageOption> targetCombo;
    private static PauseTransition hideTransition;
    private static PauseTransition copyFeedbackTransition;
    private static String currentTranslated = "";
    private static String currentOriginal = "";
    private static int lastHideSeconds = 8;
    private static boolean updatingLanguageCombos;

    // ── 流式播放状态 ────────────────────────────────────────────────
    private static boolean streaming;
    private static boolean streamSourceDone;
    private static String streamFinalText;
    private static final StringBuilder streamShown = new StringBuilder();
    private static final StringBuilder streamPending = new StringBuilder();
    private static Timeline typewriter;
    private static boolean cursorVisible = true;
    private static int blinkCounter;
    private static int lastLayoutLines = -1;
    /** 流式过程中面板向上生长：记住底边位置，高度变化时保持底边不动。 */
    private static double anchorBottom = -1;
    private static Rectangle2D screenBounds;

    private static final int PANEL_WIDTH = 440;
    // 面板整体可用的最大高度（不跨过屏幕可视区）
    private static final int PANEL_MAX_HEIGHT = 540;
    // 单个文本区域理想最大高度（短文本时尽量不出现滚动条）
    private static final int ORIGINAL_MAX_HEIGHT = 130;
    private static final int TRANSLATED_MAX_HEIGHT = 290;
    // 估算的非内容区高度（顶栏+标题+语言行+内边距），用于内容高度反推 stage 高度
    private static final int CHROME_HEIGHT_ESTIMATE = 148;
    // 透明 stage 四周为阴影预留的边距
    private static final int SHADOW_MARGIN = 12;
    /** 打字机节拍（毫秒）：每拍至少放出 1 个字符，积压越多放得越快。 */
    private static final int TYPEWRITER_TICK_MS = 16;

    private Panel() {
    }

    public static void setLanguageBridge(LanguageBridge bridge) {
        languageBridge = bridge;
    }

    /** 显示翻译结果或提示消息（即时、非流式），自动隐藏时长按译文长度动态计算。 */
    public static void show(String originalText, String translatedText) {
        String translated = translatedText == null ? "" : translatedText;
        runOnFx(() -> {
            stopStreamingPlayback();
            showInternal(originalText, translated, hideSecondsFor(translated));
        });
    }

    /** 进入流式接收状态：展示原文与闪烁光标，等待增量译文。 */
    public static void beginStream(String originalText) {
        runOnFx(() -> {
            ensureStage();
            stopStreamingPlayback();
            streaming = true;
            streamSourceDone = false;
            streamFinalText = null;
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
            // 流式结果最终会覆盖；这里只留一个兜底时长，防止上游悄悄挂掉后面板赖着不走。
            lastHideSeconds = 20;
            armHideTimer(90);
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

    /** 上游已给出完整译文：等打字机放完剩余字符后收尾。 */
    public static void completeStream(String fullText) {
        runOnFx(() -> {
            if (!streaming) {
                return; // 用户已手动关闭面板，不再打扰
            }
            streamFinalText = fullText == null ? "" : fullText;
            currentTranslated = streamFinalText;
            streamSourceDone = true;
        });
    }

    private static void showInternal(String originalText, String translatedText, int hideSeconds) {
        ensureStage();
        currentTranslated = translatedText;
        currentOriginal = originalText == null ? "" : originalText;

        prepareContentAreas(currentOriginal, false);
        translatedLabel.setText(translatedText);
        layoutForContent(currentOriginal, translatedText);
        presentStage();

        lastHideSeconds = hideSeconds;
        armHideTimer(hideSeconds);
        resetCopyButton();

        // 弹窗显示后，把译文滚动到顶部，确保优先看到结果而非原文末尾。
        Platform.runLater(() -> translatedScroll.setVvalue(0));
    }

    /** 原文区显隐、标题、语言下拉/模式徽标同步等两种展示模式共用的准备工作。 */
    private static void prepareContentAreas(String original, boolean isStreaming) {
        boolean hasOriginal = !original.isBlank();
        originalBox.setVisible(hasOriginal);
        originalBox.setManaged(hasOriginal);
        translatedTitle.setText(hasOriginal ? "译文" : "提示");
        streamingBadge.setVisible(isStreaming);
        streamingBadge.setManaged(isStreaming);
        originalLabel.setText(original);
        syncLanguageCombos();
        syncModeBadge();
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

    /** 先隐身显示拿到真实尺寸，再按鼠标位置定位并记录底边锚点。 */
    private static void presentStage() {
        Point mouse = MouseInfo.getPointerInfo() == null ? null : MouseInfo.getPointerInfo().getLocation();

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

        panelStage.setOpacity(0);
        panelStage.show();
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

        x = Math.max(screenBounds.getMinX() + 8, Math.min(x, screenBounds.getMaxX() - stageWidth - 8));
        y = Math.max(screenBounds.getMinY() + 8, Math.min(y, screenBounds.getMaxY() - stageHeight - 8));
        panelStage.setX(x);
        panelStage.setY(y);
        anchorBottom = y + stageHeight;
        panelStage.setOpacity(1);
        panelStage.toFront();
    }

    /** 按内容长度估算阅读时间：基础 6 秒，每 12 个字符加 1 秒，上限 30 秒。 */
    private static int hideSecondsFor(String translated) {
        return Math.min(30, Math.max(6, 4 + translated.length() / 12));
    }

    private static void armHideTimer(int seconds) {
        if (hideTransition != null) {
            hideTransition.stop();
        }
        if (pinButton != null && pinButton.isSelected()) {
            return;
        }
        hideTransition = new PauseTransition(Duration.seconds(seconds));
        hideTransition.setOnFinished(e -> hidePanel());
        hideTransition.play();
    }

    private static void hidePanel() {
        stopStreamingPlayback();
        if (hideTransition != null) {
            hideTransition.stop();
        }
        if (pinButton != null) {
            pinButton.setSelected(false);
        }
        if (panelStage != null) {
            panelStage.hide();
        }
    }

    // ── 打字机 ──────────────────────────────────────────────────────

    private static void typewriterTick() {
        if (!streaming) {
            return;
        }
        int backlog = streamPending.length();
        if (backlog > 0) {
            // 积压越多放得越快：正常跟流时逐字，收尾/落后时成串补齐，保证不拖后腿。
            int step = streamSourceDone ? Math.max(3, backlog / 6) : Math.max(1, backlog / 24);
            step = Math.min(step, backlog);
            streamShown.append(streamPending, 0, step);
            streamPending.delete(0, step);
            renderStreamText();
        } else if (streamSourceDone) {
            finishStreaming();
            return;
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
        String cursor = streamShown.length() == 0 ? (cursorVisible ? "▌" : "") : "▌";
        translatedLabel.setText(streamShown + cursor);

        // 行数变化时重新分配高度；面板向上生长，底边由高度监听保持不动。
        int lines = estimateLines(streamShown.toString(), 18, 42);
        if (lines != lastLayoutLines) {
            lastLayoutLines = lines;
            layoutForContent(currentOriginal, streamShown.toString());
            panelStage.sizeToScene();
        }
        translatedScroll.setVvalue(1.0);
    }

    private static void finishStreaming() {
        streaming = false;
        typewriter.stop();
        streamingBadge.setVisible(false);
        streamingBadge.setManaged(false);
        String finalText = streamFinalText != null ? streamFinalText : streamShown.toString();
        currentTranslated = finalText;
        translatedLabel.setText(finalText);
        layoutForContent(currentOriginal, finalText);
        panelStage.sizeToScene();
        lastHideSeconds = hideSecondsFor(finalText);
        armHideTimer(lastHideSeconds);
    }

    private static void stopStreamingPlayback() {
        streaming = false;
        streamSourceDone = false;
        streamFinalText = null;
        streamShown.setLength(0);
        streamPending.setLength(0);
        if (typewriter != null) {
            typewriter.stop();
        }
        if (streamingBadge != null) {
            streamingBadge.setVisible(false);
            streamingBadge.setManaged(false);
        }
    }

    /**
     * 根据原文与译文的字数估算各自需要的高度，并据此调整两个滚动区域的最大高度。
     * 译文是用户真正关心的结果，分配空间时优先保障译文可见；原文超长时降为有限高度并启用滚动。
     */
    private static void layoutForContent(String originalText, String translatedText) {
        // 行高约 22px（译文 13px 等宽 + 行间距），按每行约 18 个 CJK 字符或 42 个半角字符估算。
        int translatedLines = estimateLines(translatedText, 18, 42);
        int originalLines = estimateLines(originalText, 20, 46);

        // 理想：译文尽量完整展示，原文较次。
        int translatedIdeal = Math.min(TRANSLATED_MAX_HEIGHT, translatedLines * 22 + 6);
        int originalIdeal = Math.min(ORIGINAL_MAX_HEIGHT, originalLines * 20 + 6);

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

    // ── 组件构建 ────────────────────────────────────────────────────

    private static void ensureStage() {
        if (panelStage != null) {
            return;
        }

        panelStage = new Stage(StageStyle.TRANSPARENT);
        panelStage.setAlwaysOnTop(true);
        panelStage.setResizable(false);
        panelStage.setTitle("SlizmTrans");
        for (int size : new int[]{16, 24, 32, 48}) {
            java.net.URL url = Panel.class.getResource("/icons/app-" + size + ".png");
            if (url != null) {
                panelStage.getIcons().add(new javafx.scene.image.Image(url.toExternalForm()));
            }
        }

        // 顶栏：❯ SlizmTrans [模式徽标] + 固定 + 关闭
        Label promptMark = new Label("❯");
        promptMark.getStyleClass().add("prompt-mark");
        Label appTitle = new Label("SlizmTrans");
        appTitle.getStyleClass().add("app-name");
        modeBadge = new Label();
        modeBadge.getStyleClass().add("mode-badge");
        modeBadgeTip = new Tooltip();
        Tooltip.install(modeBadge, modeBadgeTip);
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        pinButton = new ToggleButton("固定");
        pinButton.setFocusTraversable(false);
        pinButton.getStyleClass().add("pin-button");
        pinButton.selectedProperty().addListener((obs, was, selected) -> {
            if (selected) {
                if (hideTransition != null) {
                    hideTransition.stop();
                }
            } else {
                armHideTimer(lastHideSeconds);
            }
        });
        Button closeButton = new Button("✕");
        closeButton.setFocusTraversable(false);
        closeButton.getStyleClass().add("close-button");
        closeButton.setOnAction(e -> hidePanel());
        HBox header = new HBox(6, promptMark, appTitle, modeBadge, spacer, pinButton, closeButton);
        header.setAlignment(Pos.CENTER_LEFT);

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
        Region titleSpacer = new Region();
        HBox.setHgrow(titleSpacer, Priority.ALWAYS);
        HBox translatedHeader = new HBox(8, translatedTitle, titleSpacer, streamingBadge);
        translatedHeader.setAlignment(Pos.CENTER_LEFT);

        translatedLabel = new Label();
        translatedLabel.setWrapText(true);
        translatedLabel.setMaxWidth(PANEL_WIDTH - 40);
        translatedLabel.getStyleClass().add("translated-text");

        originalScroll = createScrollPane(originalLabel);
        translatedScroll = createScrollPane(translatedLabel);
        originalBox = new VBox(4, originalTitle, originalScroll);

        // 底部：语言快切（源 ⇄ 目标） + 复制
        sourceCombo = createLanguageCombo(LanguageOptions.sources());
        targetCombo = createLanguageCombo(LanguageOptions.targets());
        sourceCombo.setTooltip(new Tooltip("原文语言"));
        targetCombo.setTooltip(new Tooltip("译文语言"));
        Button swapButton = new Button("⇄");
        swapButton.setFocusTraversable(false);
        swapButton.getStyleClass().add("swap-button");
        swapButton.setTooltip(new Tooltip("交换源语言与目标语言"));
        swapButton.setOnAction(e -> swapLanguages());
        sourceCombo.valueProperty().addListener((obs, old, val) -> onLanguagePicked(true));
        targetCombo.valueProperty().addListener((obs, old, val) -> onLanguagePicked(false));

        Region footerSpacer = new Region();
        HBox.setHgrow(footerSpacer, Priority.ALWAYS);
        copyButton = new Button("复制译文");
        copyButton.setFocusTraversable(false);
        copyButton.getStyleClass().add("copy-button");
        copyButton.setOnAction(e -> copyToClipboard(currentTranslated.isEmpty()
                ? streamShown.toString() + streamPending : currentTranslated));

        HBox footer = new HBox(6, sourceCombo, swapButton, targetCombo, footerSpacer, copyButton);
        footer.setAlignment(Pos.CENTER_LEFT);

        VBox card = new VBox(7, header, originalBox, translatedHeader, translatedScroll, footer);
        card.setPadding(new Insets(12, 14, 12, 14));
        card.getStyleClass().add("panel-card");
        card.setMaxWidth(PANEL_WIDTH);

        // 鼠标停在弹窗上时暂停自动隐藏，移出后重新计时。
        card.setOnMouseEntered(e -> {
            if (hideTransition != null) {
                hideTransition.pause();
            }
        });
        card.setOnMouseExited(e -> {
            if (hideTransition != null && !pinButton.isSelected()) {
                hideTransition.playFromStart();
            }
        });

        // 外层留出透明边距，让圆角卡片的阴影完整显示。
        StackPane wrapper = new StackPane(card);
        wrapper.setPadding(new Insets(SHADOW_MARGIN));
        wrapper.setStyle("-fx-background-color: transparent;");

        Scene scene = new Scene(wrapper);
        scene.setFill(Color.TRANSPARENT);
        scene.getStylesheets().add(Panel.class.getResource("/css/panel.css").toExternalForm());
        scene.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                hidePanel();
            }
        });
        panelStage.setScene(scene);

        // 流式生长时保持底边不动：高度一变就按锚点回推 Y。
        panelStage.heightProperty().addListener((obs, oldH, newH) -> {
            if (streaming && anchorBottom > 0 && screenBounds != null) {
                double y = Math.max(screenBounds.getMinY() + 8, anchorBottom - newH.doubleValue());
                panelStage.setY(y);
            }
        });

        typewriter = new Timeline(new KeyFrame(Duration.millis(TYPEWRITER_TICK_MS), e -> typewriterTick()));
        typewriter.setCycleCount(Animation.INDEFINITE);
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
        combo.setFocusTraversable(false);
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
        copyButton.setText("已复制 ✓");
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
            copyButton.setText("复制译文");
        }
    }
}
