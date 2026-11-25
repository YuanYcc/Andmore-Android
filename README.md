# Andmore AI

Andmore AI 是 Android 13+ 的原生个人 Agent。通过 ChatGPT 订阅或 API Key 连接模型后，可以在同一次对话中查询位置、地图商家、Steam、影音、邮件摘要和网页信息。0.3.0 新增本次模型用量、用户选取文本文件以及可选的重要消息任务。应用通过 Android 官方权限界面获取定位、屏幕共享和通知读取授权。

- [中文使用说明](docs/使用说明.md)
- [API 配置说明](docs/API配置.md)
- [功能清单与已知限制](docs/完成度.md)
- [测试与交付报告](docs/测试报告.md)

## 开发环境

需要 JDK 17、Android SDK Platform 35 和 Build Tools 35.0.0。项目携带 Gradle 8.11.1 Wrapper。首次构建需要访问 Google Maven、Maven Central 和 Gradle 的公开仓库。Android Studio 可以直接打开项目根目录。

```bash
sdkmanager "platform-tools" "platforms;android-35" "build-tools;35.0.0"
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

APK 默认位于 `app/build/outputs/apk/debug/app-debug.apk`。可用手机的文件管理器安装。开发者也可运行 `adb install -r app/build/outputs/apk/debug/app-debug.apk`。连接已启动的测试模拟器或设备后，运行 `./gradlew :app:connectedDebugAndroidTest`。权限用例假定全新应用数据及英文 Android 系统弹窗。

## 项目结构

| 目录 | 职责 |
| --- | --- |
| `app/src/main/java/ai/andmore/agent` | SSE、模型协议、工具注册和调度、传输与数据结构 |
| `app/src/main/java/ai/andmore/device` | Android 定位、前台屏幕共享服务与外部 Intent |
| `app/src/main/java/ai/andmore/automation` | 通知监听、加密任务队列、三档模型分配、通知回复及无障碍会话校验 |
| `app/src/main/java/ai/andmore/tools` | 独立的地图、Steam、影音、搜索及统一工具入口 |
| `app/src/main/java/ai/andmore/store` | Keystore 加密、模型和服务配置、历史与显式记忆 |
| `app/src/main/java/ai/andmore/ui` | Material 3 Compose 会话、卡片、地图预览、设置 |
| `app/src/test`、`app/src/androidTest` | 本地协议与 Agent 测试、Android 真系统权限与启动测试 |

## Agent 运行和扩展

每次请求建立一个模型会话、当前配置快照和工具实例。ChatGPT 订阅使用官方 OAuth 和 Responses API。OpenAI API Key、Gemini 和兼容平台仍使用各自的协议。模型通过 JSON Schema 自主选择工具。Agent 验证参数，同一批查询最多并发五个，截图、分析和外部跳转按顺序请求。模型收到带时间、来源、结果和错误的工具返回后继续推理，单次请求最多处理七批工具调用。

后台任务由通知事件启动。用户允许后，WorkManager 合并待处理通知。任务和独立 Luna 分类共享同一把锁。锁屏等待会在解锁或再次打开 Andmore AI 时恢复。回复前先尝试通知的 RemoteInput 接口，再按用户配置访问已核对的对话界面。发送前持久化状态，以便进程异常中断后提示核对，避免自动重复发送。

新增服务时，在 `tools` 目录封装客户端，将带权限声明、参数 Schema、来源与超时的 `Tool` 注册进 `Toolset`。由服务端返回的结果才能进入原生卡片，无法确认的字段留空或返回错误。权限请求通过 `DeviceActions` 触发。HTTPS 只读请求在短暂网络失败、429 或 5xx 时重试一次，超时或取消时关闭请求。模型流中途失败会反馈错误，避免重新发起可能计费的模型请求。

应用可直接调用用户配置的服务，无后端部署依赖。API 凭据不进入对话请求或日志，使用 Keystore AES-256-GCM 加密后写入本机应用私有存储。应用禁用系统备份和明文 HTTP。屏幕共享通知可以停止前台服务，截图经系统保护机制后只在内存中短暂存在。

界面设计参考 Android 的 Material 3 顶栏、卡片和 Reply 布局，采用独立的草绿色配色、操作入口及卡片结构。[Material 3 in Compose](https://developer.android.com/develop/ui/compose/designsystems/material3) · [Material 3 顶栏](https://m3.material.io/components/app-bars/) · [Material 3 卡片](https://m3.material.io/components/cards/overview)
