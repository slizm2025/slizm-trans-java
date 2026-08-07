package com.slizm.trans.translation;

import com.slizm.trans.infrastructure.pet.PetStatusClient;

public final class PetStatusReporter implements StatusReporter {
    @Override
    public void thinking() {
        PetStatusClient.thinking();
    }

    @Override
    public void failed(String message) {
        PetStatusClient.failed(message);
    }

    @Override
    public void result(String translatedText) {
        PetStatusClient.result(translatedText);
    }
}
