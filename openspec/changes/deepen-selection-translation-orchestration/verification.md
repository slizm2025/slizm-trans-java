# Windows 验证记录

验证日期：2026-08-05  
环境：Windows 远程桌面、JDK 25、Chrome、UIA sidecar 发布版

## 已完成

- `mvn -DskipTests compile` 通过。
- `mvn test` 通过，94/94 测试通过；新增托盘 owner/首次菜单显示回归测试和并发请求接管回归测试。
- `openspec.cmd validate deepen-selection-translation-orchestration --type change --strict` 通过。
- `powershell -ExecutionPolicy Bypass -File .\scripts\package-windows.ps1` 通过，生成并校验
  `dist\SlizmTrans-0.1.0.msi`，同时重新发布 UIA sidecar。
- 使用隔离的 `user.home` 验证设置保存：临时实例保存了 `en -> ja` 和 `ALT+D`，配置文件为
  `%TEMP%\slizm-trans-manual-home\.slizmtrans\settings.json`；日志确认 `ALT+D` 注册成功。
- UIA sidecar 曾在当前 Chrome 窗口句柄 `1444502` 上成功读取选区，返回文本为 `用分析\r\n模型调`。

## 本轮代码修复

- 托盘初始化时预热透明的 JavaFX popup owner；首次右击菜单跨 JavaFX pulse 重试，设置页未打开时不再依赖主窗口 native peer。
- 托盘退出与 `Application.stop()` 共用幂等资源清理路径，移除直接 `System.exit(0)`。
- `TranslationFlow` 串行化请求切换，避免热键与快捷语言重译并发时取消错误 future，并在请求完成后释放引用。
- Windows 打包脚本默认运行测试，自动读取 `pom.xml` 版本并检查最终 MSI 是否生成；可通过 `-SkipTests` 显式跳过测试。

## 当前环境限制

- 当前远程桌面的物理合成快捷键没有稳定触发 Java 全局热键回调。
- Computer Use 窗口状态接口在本会话返回 `context not found`，因此无法安全点击 JavaFX 托盘菜单或面板控件。
- 本次重新直接调用 sidecar 时，UIA 能检测到 Chrome 选区，但 Ctrl+C 没有返回新剪贴板文本；这属于远程桌面输入注入限制，不能作为应用流程成功证据。

因此任务 5.2、5.3 暂不勾选。没有发现需要回滚的代码或持久化数据；自动化流程测试已覆盖单飞、来源窗口句柄、旧请求过滤、语言重译入口和关闭顺序。剩余项目需要在真实交互式 Windows 桌面会话中完成：热键、托盘来源窗口、重复触发、快捷语言重译、面板关闭和正常退出。
