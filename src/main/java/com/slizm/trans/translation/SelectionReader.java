package com.slizm.trans.translation;

import com.slizm.trans.model.SelectionResult;

public interface SelectionReader {
    long captureSourceWindow();

    SelectionResult readSelectedText();

    SelectionResult readSelectedText(long sourceHwnd);
}
