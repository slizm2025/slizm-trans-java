package com.slizm.trans.translation;

import com.slizm.trans.desktop.Panel;
import javafx.application.Platform;

public final class PanelTranslationView implements TranslationView {
    @Override
    public void showResult(String originalText, String translatedText, long session) {
        runOnFx(() -> Panel.show(originalText, translatedText, session));
    }

    @Override
    public void beginStream(String originalText, long session) {
        runOnFx(() -> Panel.beginStream(originalText, session));
    }

    @Override
    public void completeStream(String fullText, long session) {
        runOnFx(() -> Panel.completeStream(fullText, session));
    }

    @Override
    public void show(String originalText, String translatedText) {
        runOnFx(() -> Panel.show(originalText, translatedText));
    }

    @Override
    public void beginPreparing() {
        runOnFx(Panel::beginPreparing);
    }

    @Override
    public void beginStream(String originalText) {
        runOnFx(() -> Panel.beginStream(originalText));
    }

    @Override
    public void appendStream(String delta) {
        runOnFx(() -> Panel.appendStream(delta));
    }

    @Override
    public void restartStream() {
        runOnFx(Panel::restartStream);
    }

    @Override
    public void completeStream(String fullText) {
        runOnFx(() -> Panel.completeStream(fullText));
    }

    private static void runOnFx(Runnable action) {
        // FX-originated requests must not overtake updates already posted by the engine.
        Platform.runLater(action);
    }
}
