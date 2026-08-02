package com.slizm.trans.infrastructure.storage;

public interface SecretStore {
    void saveApiKey(String apiKey) throws Exception;

    String loadApiKey() throws Exception;

    void clear() throws Exception;
}