package com.slizm.trans.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.Objects;
import java.util.UUID;

/** User-visible API endpoint profile; credentials are stored separately. */
@JsonIgnoreProperties(ignoreUnknown = true)
public class ApiProfile {
    public static final String DEFAULT_ID = "default";
    public static final String LEGACY_ID = "legacy-default";
    public static final String DEFAULT_NAME = "OpenAI";
    public static final String LEGACY_NAME = "默认配置";
    public static final String DEFAULT_MODEL_NAME = "gpt-4o-mini";

    private String id;
    private String name;
    private String baseURL;
    private String modelName;

    public ApiProfile() {
        this.id = UUID.randomUUID().toString();
        this.name = "新配置";
        this.baseURL = "https://api.openai.com/v1";
        // Keep this blank for Jackson migration: old profile JSON had no model field.
        this.modelName = "";
    }

    public ApiProfile(String id, String name, String baseURL) {
        this(id, name, baseURL, DEFAULT_MODEL_NAME);
    }

    public ApiProfile(String id, String name, String baseURL, String modelName) {
        this.id = id == null || id.isBlank() ? UUID.randomUUID().toString() : id.trim();
        this.name = name == null ? "" : name.trim();
        this.baseURL = baseURL == null ? "" : baseURL.trim();
        this.modelName = modelName == null ? "" : modelName.trim();
    }

    public static ApiProfile defaultProfile() {
        return new ApiProfile(DEFAULT_ID, DEFAULT_NAME, "https://api.openai.com/v1", DEFAULT_MODEL_NAME);
    }

    public static ApiProfile legacyProfile(String baseURL) {
        return legacyProfile(baseURL, DEFAULT_MODEL_NAME);
    }

    public static ApiProfile legacyProfile(String baseURL, String modelName) {
        return new ApiProfile(LEGACY_ID, LEGACY_NAME,
                baseURL == null || baseURL.isBlank() ? "https://api.openai.com/v1" : baseURL,
                modelName == null || modelName.isBlank() ? DEFAULT_MODEL_NAME : modelName);
    }

    public ApiProfile copy() {
        return new ApiProfile(id, name, baseURL, modelName);
    }

    public void validate() {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("API 配置组 ID 不能为空");
        }
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("API 配置组名称不能为空");
        }
        if (baseURL == null || baseURL.isBlank()) {
            throw new IllegalArgumentException("API Base URL 不能为空");
        }
        if (!baseURL.startsWith("http://") && !baseURL.startsWith("https://")) {
            throw new IllegalArgumentException("API Base URL 必须以 http:// 或 https:// 开头");
        }
        if (modelName == null || modelName.isBlank()) {
            throw new IllegalArgumentException("模型不能为空: " + name);
        }
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id == null ? null : id.trim();
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name == null ? null : name.trim();
    }

    public String getBaseURL() {
        return baseURL;
    }

    public void setBaseURL(String baseURL) {
        this.baseURL = baseURL == null ? null : baseURL.trim();
    }

    public String getModelName() {
        return modelName;
    }

    public void setModelName(String modelName) {
        this.modelName = modelName == null ? null : modelName.trim();
    }

    public String normalizedBaseUrl() {
        if (baseURL == null) {
            return "";
        }
        String value = baseURL.trim();
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        return value;
    }

    @Override
    public String toString() {
        return name == null || name.isBlank() ? "未命名配置" : name;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof ApiProfile that)) {
            return false;
        }
        return Objects.equals(id, that.id)
                && Objects.equals(name, that.name)
                && Objects.equals(baseURL, that.baseURL)
                && Objects.equals(modelName, that.modelName);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, name, baseURL, modelName);
    }
}
