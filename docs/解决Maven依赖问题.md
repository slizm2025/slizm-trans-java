# 解决 Maven 依赖问题

由于 Maven 仓库访问限制，我们使用本地仓库备份或切换到其他方式。

## 临时解决方案

```bash
# 1. 手动下载依赖（如果可能）

# 2. 使用本地仓库模式
cd /Users/slizm/Desktop/slizm-trans-java
mkdir -p /tmp/m2-repo/org/langchain4j
# 这里可以手动放置依赖 jar
```

## 推荐方案

1. **使用 HttpClient**（推荐）
2. **切换到本地仓库**
3. **使用私有仓库或 CI 预下载**

## 当前状态

我们已经完成了：

- ✅ Maven 工程结构
- ✅ JavaFX 设置界面
- ✅ Tray 系统托盘
- ✅ 悬浮翻译面板
- ✅ C# sidecar 协议
- ✅ UIA 选区读取
- ✅ 快捷键注册

下一步是实现核心翻译控制器和 LangChain4j 适配器。

请告诉我下一步要实现什么功能？