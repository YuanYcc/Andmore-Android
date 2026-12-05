# Andmore AI

Andmore AI 是 Android 13+ 的原生个人 Agent。通过 ChatGPT 订阅或 API Key 连接模型后，可以查询位置、地图商家、Steam、影音、邮件摘要和网页信息。0.6.0 让普通聊天可以直接调用按次授权的手机控制，也可从输入栏锁形按钮退出临时对话。

- [中文使用说明](docs/使用说明.md)
- [API 配置说明](docs/API配置.md)
- [功能清单与已知限制](docs/完成度.md)
- [测试与交付报告](docs/测试报告.md)
- [Windows 使用与自建服务器](docs/Windows与服务器.md)

Android 和 Windows 独立编号。本仓库包含 [Android 1.2.6 与 Windows 1.2.2](https://github.com/mianbaodami-codeee/Andmore-Android/releases/tag/android-1.2.6-windows-1.2.2) 的对应客户端源码。设备连接使用 API v1，服务端源码和二进制由单独的交付包提供。

## 许可证

Andmore AI 的 Android 与 Windows 客户端源码使用 [GNU Affero General Public License v3.0](LICENSE)。第三方组件保留各自许可证与版权说明。Android 内附带的 Termux 组件版本见 [PRoot 打包脚本](scripts/prepare_proot.py)，发布源码与配方见 [Termux packages](https://github.com/termux/termux-packages)。Alpine 工具版本见 [软件包锁定文件](scripts/linux-tools.lock)，附带工具的源码与配方见 [Alpine aports](https://gitlab.alpinelinux.org/alpine/aports)。

## 开发环境

需要 JDK 17、Python 3、Android SDK Platform 35 和 Build Tools 35.0.0。项目携带 Gradle 8.11.1 Wrapper。首次构建访问公开 Maven 仓库、Termux 和 Alpine 软件源。PRoot 执行器和 Alpine 常用工具包均按固定 SHA-256 校验。Android Studio 可以直接打开项目根目录。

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
| `app/src/main/java/ai/andmore/control` | 用户发起的单应用窗口检查、节点操作、滚动手势和本机诊断 |
| `app/src/main/java/ai/andmore/linux` | Alpine 用户态安装、校验、执行、取消与卸载 |
| `app/src/main/java/ai/andmore/tools` | 独立的地图、Steam、影音、搜索及统一工具入口 |
| `app/src/main/java/ai/andmore/store` | Keystore 加密、模型和服务配置、历史与显式记忆 |
| `app/src/main/java/ai/andmore/ui` | Material 3 Compose 会话、卡片、地图预览、设置 |
| `app/src/test`、`app/src/androidTest` | 本地协议与 Agent 测试、Android 真系统权限与启动测试 |

1.0.0 的 [设备工作区与 Windows 接口](docs/设备工作区.md) 记录了后台下载、应用检索证据、手机技能和 Linux 的运行边界。

版本号由主版本、次版本和修订号组成。大型更新升主版本，中等更新升次版本，Bug 修复升修订号。升级的一位加一，左侧保留，右侧清零。

## Agent 运行和扩展

每次请求建立一个模型会话、当前配置快照和工具实例。ChatGPT 订阅使用官方 OAuth 和 Responses API。OpenAI API Key、Gemini 和兼容平台仍使用各自的协议。模型通过 JSON Schema 自主选择工具。Agent 验证参数，同一批查询最多并发五个，截图、分析和外部跳转按顺序请求。模型收到带时间、来源、结果和错误的工具返回后继续推理，单次请求最多处理七批工具调用。

后台任务由通知事件启动。用户允许后，WorkManager 合并待处理通知。任务和独立 Luna 分类共享同一把锁。锁屏等待会在解锁或再次打开 Andmore AI 时恢复。回复前先尝试通知的 RemoteInput 接口，再按用户配置访问已核对的对话界面。发送前持久化状态，以便进程异常中断后提示核对，避免自动重复发送。

通知回调先用所选包名过滤，再读取候选通知的发件人。提交本机加密队列时重新核对保存的规则。按 App 的名单可继承默认名单、接受所有发件人或指定联系人。自动回复仍要求该 App 生效的具体个人名单。应用通过 Android 的通知访问和应用启动项接口获得所需范围。

手机控制从用户明确选择的 App 进入。读取页面后，节点编号只在当前窗口的短期快照内可用。执行动作前再校验窗口、包名和节点身份。手动控制与自动回复互斥，任务期间通知可立即停止。向视觉模型发送截图需逐次授权且只使用 Android 14+ 的单窗口接口。诊断只记录阶段、原因和随机编号，保留最近 20 项。

普通对话可调用 `control_phone_app`，解析已安装的目标 App 后显示任务确认。确认后的操作和「手机控制」页共用无障碍引擎。模型读取可见控件及其开关状态，用 `set_phone_toggle` 设置期望值，复查页面后才提交完成证据。Hiddify 分流提示区分 Bypass 和 Proxy only，并按设备实际页面查找选项。 [Hiddify 按应用分流](https://hiddify.com/app/Per-app-routing-in-Hiddify-app/)

无障碍开关由 Android 管理。状态由系统设置和服务实际连接共同决定。服务在 `onServiceConnected` 注册可用实例，并按实例在 `onUnbind` 与 `onDestroy` 清理。离开应用页面时不会修改系统开关。代码遵循原生列表、可读层级与触控目标的 Material 3 设计。 [Android 无障碍服务生命周期](https://developer.android.com/guide/topics/ui/accessibility/views/service) · [Material 3 列表](https://m3.material.io/components/lists/overview) · [Compose 无障碍触控尺寸](https://developer.android.com/develop/ui/compose/accessibility/api-defaults)

新增服务时，在 `tools` 目录封装客户端，将带权限声明、参数 Schema、来源与超时的 `Tool` 注册进 `Toolset`。由服务端返回的结果才能进入原生卡片，无法确认的字段留空或返回错误。权限请求通过 `DeviceActions` 触发。HTTPS 只读请求在短暂网络失败、429 或 5xx 时重试一次，超时或取消时关闭请求。模型流中途失败会反馈错误，避免重新发起可能计费的模型请求。

应用可直接调用用户配置的服务，无后端部署依赖。API 凭据不进入对话请求或日志，使用 Keystore AES-256-GCM 加密后写入本机应用私有存储。应用禁用系统备份和明文 HTTP。屏幕共享通知可以停止前台服务，截图经系统保护机制后只在内存中短暂存在。

0.4.0 在应用私有 `no_backup/machine-login.aes` 中保存模型配置、API 密钥、ChatGPT 账号令牌及设备标识。继续使用 `andmore.local.v1` 设备密钥。迁移时先加密写入、原子替换并回读校验，旧字段在成功后才移除。应用 ID 和签名不变时可以直接覆盖。文件绑定本机应用数据与 Keystore，卸载、清除数据、更换设备或签名后需重新配置。

界面设计参考 Android 的 Material 3 顶栏、卡片和 Reply 布局，采用独立的草绿色配色、操作入口及卡片结构。[Material 3 in Compose](https://developer.android.com/develop/ui/compose/designsystems/material3) · [Material 3 顶栏](https://m3.material.io/components/app-bars/) · [Material 3 卡片](https://m3.material.io/components/cards/overview)
