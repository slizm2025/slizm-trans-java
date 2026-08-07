package com.slizm.trans.translation;

public interface StatusReporter {
    void thinking();

    void failed(String message);

    void result(String translatedText);
}
