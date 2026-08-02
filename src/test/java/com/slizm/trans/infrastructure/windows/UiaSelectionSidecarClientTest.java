package com.slizm.trans.infrastructure.windows;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.slizm.trans.model.SelectionResult;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UiaSelectionSidecarClientTest {
    private final UiaSelectionSidecarClient client =
            new UiaSelectionSidecarClient(Path.of("missing-sidecar"), 1, new ObjectMapper());

    @Test
    void parsesJsonSuccess() {
        SelectionResult result = client.parseOutput("""
                {"status":"success","text":"selected text","truncated":false}
                """);
        assertTrue(result.isSuccess());
        assertEquals("selected text", result.getText());
        assertFalse(result.isTruncated());
    }

    @Test
    void parsesJsonError() {
        SelectionResult result = client.parseOutput("""
                {"status":"error","text":"","truncated":false,"error":"no selection"}
                """);
        assertFalse(result.isSuccess());
        assertEquals("no selection", result.getError());
    }

    @Test
    void fallsBackToPlainText() {
        SelectionResult result = client.parseOutput("plain selected text");
        assertTrue(result.isSuccess());
        assertEquals("plain selected text", result.getText());
    }
}