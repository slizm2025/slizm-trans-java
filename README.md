# SlizmTrans Windows Java Edition

Windows 划词翻译桌面应用（JavaFX + UIA sidecar）。

## 当前实现状态

已实现：

- JavaFX 设置页（Base URL / API Key / 模型 / 语言 / 快捷键录制）
- 设置持久化（`~/.slizmtrans/settings.json`）
- API Key 独立存储（Windows DPAPI；非 Windows 开发环境使用本地文件）
- OpenAI-compatible 真实翻译 API（`HttpClient` + Jackson）
- 连接测试（`/models`）
- 统一翻译流程（取消旧请求、防止旧结果覆盖）
- 系统托盘 + 浮动结果面板
- Windows 全局热键（组合键使用 JNA `RegisterHotKey`，双击 Alt 使用低级键盘钩子）
- C# UIA 选区侧车协议与 Java 客户端
- UIA TextPattern 父级/文档节点遍历与剪贴板复制回退（Ctrl+C；终端使用 Ctrl+Shift+C）
- 单元测试与 Windows MSI 打包脚本

平台限制：

- 全局热键与 UIA 侧车仅在 Windows 上完整可用
- 当前 macOS/Linux 可用于开发、编译、测试 Java 逻辑
- MSI 打包需要 Windows + JDK `jpackage` + .NET 10 SDK

## 环境要求

- JDK 17+
- Maven 3.9+
- 构建 UIA 侧车使用 .NET 10 SDK，自包含发布后运行时无需单独安装 .NET
- MSI 打包：JDK `jpackage` 与 WiX 7 CLI（首次使用需接受 WiX 7 OSMF EULA）

## 构建与测试

```bash
# 在仓库根目录
mvn clean test
```

Windows 原生取词回归测试（需要 .NET 10 SDK，不读写系统剪贴板）：

```powershell
dotnet run --project native/UiaSelection.RegressionTests -c Release
```

发布侧车后，可在交互式 Windows 桌面运行 `pwsh -STA -File scripts/test-readonly-selection.ps1 -Sidecar <UiaSelection.exe 路径>`。测试临时打开一个文本框，锁住但不修改剪贴板，验证侧车仍能读到准确选区。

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
dotnet publish -c Release -r win-x64 --self-contained true -p:PublishSingleFile=true -o publish
```

侧车采用自包含 single-file 发布，并在启动时自动提取 WPF 原生运行库，目标机器不需要预装 .NET Runtime。

侧车 stdout 协议：

```json
{
  "status": "success",
  "text": "selected text",
  "truncated": false,
  "error": null
}
```

选区读取策略：

1. 通过快捷键触发时先记录源窗口句柄，并将其传给侧车；
2. 在源窗口、当前焦点元素及其父级中查找 UI Automation `TextPattern`；
3. 仅在剪贴板能完整备份时才模拟复制；遇到 OLE 私有格式、不可还原的句柄或剪贴板被占用时，不发送复制快捷键，而在隔离进程中通过 UIA 直接读取原窗口选区。若控件不提供可读选区，则保留剪贴板并报告原因；
4. 普通窗口发送 `Ctrl+C`，Windows Terminal/Cascadia/Console 窗口发送 `Ctrl+Shift+C`。

管理员权限窗口、密码框、受保护或扫描 PDF、没有复制能力的画布，以及被 UIPI 阻止输入注入的窗口仍可能无法读取。侧车不会把 `ValuePattern` 的整个控件值或 `Name` 标签误当成选中文本。

## 打包 MSI（Windows）

```powershell
./scripts/package-windows.ps1
```

输出目录：`dist/`

签名证书需由你的发布流水线单独处理；脚本不会在无证书时伪造签名成功。

## 配置说明

在设置页的快捷键区域可独立开启“双击 Alt”，保存后与已设置的组合快捷键同时生效。选中文本后，连续短按两次同一侧 Alt，第二次松开时触发翻译；每次按住及两次松开的间隔均不超过 400 毫秒。长按、组合键、左右 Alt 混按或切换窗口会中断识别。开关不影响组合键的录制或保存，组合键默认仍为 `ALT+D`。配置分别保存为 `hotkey` 和 `doubleAltEnabled`；旧版 `ALT+ALT` 配置加载时迁移为双击 Alt 开启、组合键 `ALT+D`。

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
   - 优先读取 UI Automation TextPattern；浏览器、Office、Electron、PDF 等应用必要时回退到复制快捷键
   - Windows Terminal 使用 Ctrl+Shift+C；管理员窗口、受保护/扫描文档和不支持复制的画布可能无法读取
5. 查看浮动面板，可复制译文

## 目录结构

```text
slizm-trans-java/
├── pom.xml
├── src/main/java/com/slizm/trans/
│   ├── AppModel.java
│   ├── translation/             # 选区读取、翻译请求与结果交付流程
│   ├── desktop/
│   ├── infrastructure/
│   └── model/
├── src/main/resources/fxml/SettingsView.fxml
├── src/test/java/
├── native/UiaSelection/
└── scripts/package-windows.ps1
```
