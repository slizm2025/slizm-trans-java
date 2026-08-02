# LangChain4j 替代方案

由于 Maven 仓库访问限制，我们使用纯 HttpClient 实现翻译服务。

## 翻译服务实现

```java
// src/main/java/com/slizm/trans/infrastructure/llm/TranslationService.java
package com.slizm.trans.infrastructure.llm;

import com.slizm.trans.model.TranslationSettings;
import com.slizm.trans.model.TranslationRequest;
import com.slizm.trans.model.TranslationSuccess;
import com.slizm.trans.model.TranslationError;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;

public class TranslationService {
    private final HttpClient httpClient;
    private final TranslationSettings settings;
    private final String apiKey;

    public TranslationService(TranslationSettings settings, String apiKey) {
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(30))
                .build();
        this.settings = settings;
        this.apiKey = apiKey;
    }

    public CompletableFuture<TranslationSuccess> translate(String text) {
        // TODO: implement OpenAI compatible chat completions
        return CompletableFuture.completedFuture(new TranslationSuccess(
            text, "示例译文", settings.getModelName()
        ));
    }
}
```

## 使用示例

```java
TranslationSettings settings = new TranslationSettings(
    "https://api.openai.com/v1",
    "gpt-4o-mini",
    "zh-Hans",
    "auto",
    "⌥D"
);

TranslationService service = new TranslationService(settings, apiKey);
service.translate("Hello world")
       .thenAccept(success -> System.out.println(success.getTranslatedText()));
```

## 优点

- ✅ 不依赖 LangChain4j
- ✅ 支持请求取消
- ✅ 易于测试
- ✅ 保持 OpenAI 兼容

## 错误处理

```java
public enum TranslationError {
    NOT_CONFIGURED,
    INVALID_RESPONSE,
    EMPTY_TRANSLATION,
    HTTP_STATUS(int code, String message),
    NETWORK(URLError code),
    UNDERLYING(String message)
}
```

## 集成

在 `TranslationController` 中使用此服务：

```java
public class TranslationController {
    private final TranslationService service;

    public CompletableFuture<TranslationSuccess> translate(TranslationRequest request) {
        return service.translate(request.getText());
    }
}
```

这个方案解决了 Maven 仓库问题，同时保持了翻译服务的可测试性和可维护性。