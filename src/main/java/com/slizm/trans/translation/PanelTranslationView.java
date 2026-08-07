package com.slizm.trans.translation;

import com.slizm.trans.desktop.Panel;
import javafx.application.Platform;

public final class PanelTranslationView implements TranslationView {
    @Override
    public void show(String originalText, String translatedText) {
        runOnFx(() -> Panel.show(originalText, translatedText));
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
        if (Platform.isFxApplicationThread()) {
            action.run();
        } else {
            Platform.runLater(action);
        }
    }
}
