package com.slizm.trans.translation;

import com.slizm.trans.infrastructure.windows.UiaSelectionSidecarClient;
import com.slizm.trans.model.SelectionResult;

import java.util.Objects;

public final class UiaSelectionReader implements SelectionReader {
    private final UiaSelectionSidecarClient client;

    public UiaSelectionReader(UiaSelectionSidecarClient client) {
        this.client = Objects.requireNonNull(client, "client");
    }

    @Override
    public long captureSourceWindow() {
        return client.captureSourceWindow();
    }

    @Override
    public SelectionResult readSelectedText() {
        return client.getSelectedText();
    }

    @Override
    public SelectionResult readSelectedText(long sourceHwnd) {
        return client.getSelectedText(sourceHwnd);
    }

    @Override
    public SelectionResult readSelectedText(long sourceHwnd, boolean clipboardFallback, boolean clipboardOnly) {
        return client.getSelectedText(sourceHwnd, clipboardFallback, clipboardOnly);
    }
}
