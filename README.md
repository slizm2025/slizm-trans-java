# SlizmTrans Windows Java Edition

Windows 划词翻译桌面应用（JavaFX + UIA sidecar）。

## 当前实现状态

已实现：

- JavaFX 设置页（Base URL / API Key / 模型 / 语言 / 快捷键录制）
- 设置持久化（`~/.slizmtrans/settings.json`）
- API Key 独立存储（Windows DPAPI；非 Windows 开发环境使用本地文件）
- OpenAI-compatible 真实翻译 API（`HttpClient` + Jackson）
- 连接测试（`/models`）
- 翻译控制器（取消旧请求、防止旧结果覆盖）
- 系统托盘 + 浮动结果面板
- Windows 全局热键（JNA `RegisterHotKey`）
- C# UIA 选区侧车协议与 Java 客户端
- 单元测试与 Windows MSI 打包脚本

平台限制：

- 全局热键与 UIA 侧车仅在 Windows 上完整可用
- 当前 macOS/Linux 可用于开发、编译、测试 Java 逻辑
- MSI 打包需要 Windows + JDK `jpackage` + .NET 8 SDK

## 环境要求

- JDK 17+
- Maven 3.9+
- Windows 运行时：.NET 8（构建/运行 UIA 侧车）
- 可选：jpackage（打包 MSI）

## 构建与测试

```bash
# 在仓库根目录
mvn clean test
```

运行（开发）：

```bash
mvn javafx:run
```

指定侧车路径：

```bash
mvn javafx:run -Dslizm.trans.sidecar.path="C:/path/to/UiaSelection.exe"
# 或
export SLIZM_TRANS_SIDECAR=/path/to/UiaSelection.exe
```

## Windows UIA 侧车

```powershell
cd native/UiaSelection
dotnet publish -c Release -r win-x64 --self-contained false -o publish
```

侧车 stdout 协议：

```json
{
  "status": "success",
  "text": "selected text",
  "truncated": false,
  "error": null
}
```

## 打包 MSI（Windows）

```powershell
./scripts/package-windows.ps1
```

输出目录：`dist/`

签名证书需由你的发布流水线单独处理；脚本不会在无证书时伪造签名成功。

## 配置说明

默认配置：

- Base URL: `https://api.openai.com/v1`
- Model: `gpt-4o-mini`
- Target: `zh-Hans`
- Source: `auto`
- Hotkey: `ALT+D`

设置文件：

- `~/.slizmtrans/settings.json`
- `~/.slizmtrans/api-key.dat`
- 日志：`~/.slizmtrans/logs/slizmtrans.log`

## 使用流程

1. 启动应用，填写 API Base URL / Key / Model
2. 点击“测试连接”
3. 录制或确认划词快捷键并保存
4. 在任意窗口选中文本，按快捷键或托盘“翻译当前选区”
5. 查看浮动面板，可复制译文

## 目录结构

```text
slizm-trans-java/
├── pom.xml
├── src/main/java/com/slizm/trans/
│   ├── AppModel.java
│   ├── TranslationController.java
│   ├── desktop/
│   ├── infrastructure/
│   └── model/
├── src/main/resources/fxml/SettingsView.fxml
├── src/test/java/
├── native/UiaSelection/
└── scripts/package-windows.ps1
```