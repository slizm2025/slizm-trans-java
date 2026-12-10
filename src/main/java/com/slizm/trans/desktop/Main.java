package com.slizm.trans.desktop;

public final class Main {
    /**
     * HTTP keep-alive 兜底：JDK-8297558 之后 HttpClient 连接池默认保活从 1200s 缩到 30s，
     * 划词翻译高频复用同一 API 网关，30s 一过就得重付 TCP+TLS 握手（数百毫秒）。
     * 这里在创建任何 HttpClient 之前把保活拉回 600s；
     * 打包脚本也会传同名 JVM 参数，用户显式配置优先，不覆盖。
     */
    private static final String KEEPALIVE_PROPERTY = "jdk.httpclient.keepalive.timeout";

    private Main() {
    }

    public static void main(String[] args) {
        if (System.getProperty(KEEPALIVE_PROPERTY) == null) {
            System.setProperty(KEEPALIVE_PROPERTY, "600");
        }
        App.main(args);
    }
}
