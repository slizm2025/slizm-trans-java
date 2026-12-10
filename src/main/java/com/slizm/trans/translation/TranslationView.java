package com.slizm.trans.translation;

public interface TranslationView {
    void show(String originalText, String translatedText);

    default void showResult(String originalText, String translatedText, long session) {
        show(originalText, translatedText);
        LatencyRecorder.get().complete(session);
    }

    /**
     * 进入"准备中"状态：选区尚未读出，面板必须先给用户一个可见反馈。
     * 这是响应速度的关键——读选区本身可能耗时数百毫秒，不能让界面在这段时间里毫无反应。
     */
    void beginPreparing();

    void beginStream(String originalText);

    default void beginStream(String originalText, long session) {
        beginStream(originalText);
    }

    void appendStream(String delta);

    void restartStream();

    void completeStream(String fullText);

    default void completeStream(String fullText, long session) {
        completeStream(fullText);
        LatencyRecorder.get().complete(session);
    }
}
