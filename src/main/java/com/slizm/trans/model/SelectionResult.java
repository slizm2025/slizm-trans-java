package com.slizm.trans.model;

public class SelectionResult {
    private final boolean success;
    private final String text;
    private final boolean truncated;
    private final String error;

    public SelectionResult(boolean success, String text, boolean truncated, String error) {
        this.success = success;
        this.text = text == null ? "" : text;
        this.truncated = truncated;
        this.error = error;
    }

    public static SelectionResult success(String text, boolean truncated) {
        return new SelectionResult(true, text, truncated, null);
    }

    public static SelectionResult failure(String error) {
        return new SelectionResult(false, "", false, error);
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

    public boolean hasText() {
        return text != null && !text.isBlank();
    }
}