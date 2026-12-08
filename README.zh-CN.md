# Andmore AI

面向 Android 和 Windows 的个人 AI 助手。接入自己选择的模型服务，使用流式对话、本地文档和你明确启用的工具。[English](README.md) · [下载][release] · [参与贡献](CONTRIBUTING.md) · [安全与隐私](SECURITY.md)

受到 DSH Go 等项目启发，Andmore 希望普通用户不依赖专用基础设施，也能在手机上使用设备工具。

## 安装

| 客户端 | 已发布版本 | 系统要求 |
| --- | --- | --- |
| Android | [1.2.6 APK](https://raw.githubusercontent.com/mianbaodami-codeee/Andmore-Android/0bc540cfddc4f717de1dff4a37ac3e2ec5dd4036/AndmoreAI-1.2.6-Android.apk) | Android 13 或以上 |
| Windows | [1.2.2 x64 安装包](https://raw.githubusercontent.com/mianbaodami-codeee/Andmore-Android/0bc540cfddc4f717de1dff4a37ac3e2ec5dd4036/AndmoreAI-1.2.2-Setup-x64.exe) | Windows 10/11 x64，Microsoft Edge WebView2 Runtime |

[SHA-256 校验文件](https://raw.githubusercontent.com/mianbaodami-codeee/Andmore-Android/0bc540cfddc4f717de1dff4a37ac3e2ec5dd4036/SHA256SUMS-android-1.2.6-windows-1.2.2.txt) · [固定对应源码](https://github.com/mianbaodami-codeee/Andmore-Android/tree/94c3d301102b60768f5ae64dcdaa297cb318e3fd)。

请使用[发布页][release]上的安装包与 SHA-256 校验文件。Android 覆盖升级需应用 ID 和签名证书一致才能保留本地数据。更换安装来源前先备份重要对话；不要为了安装不同签名的 APK 直接卸载旧版。CI 产物是调试或测试包，不替代正式发布包。

## 功能与限制

- **已实现：** 流式聊天、历史记录、服务配置、文本及代码附件、工具结果，以及 OpenAI、Gemini 和 OpenAI 兼容 API。Android 有网页工具、独立授权的设备/定位/屏幕功能和可选 Alpine 环境。Windows 支持操作用户选定的目录；可选项目任务以当前系统用户权限运行。
- **可选／实验性：** Android 的 ChatGPT 登录取决于服务授权、账号资格和支持地区，不可用时请使用服务商 API Key。Android 自动化、Linux 工具和跨设备任务取决于设备或服务。可选中继服务独立分发，不在当前仓库中；本地聊天无需中继。
- **计划：** 更开放的可安装插件生态，以及进一步的用户授权设备集成。它们不是已经实现的功能，也没有预设交付时间。

进入 **设置 → 模型配置**，选择服务商，填写官方或可信 API 地址、模型 ID 和 API Key。消息、附件和已启用工具的数据可能发给对应模型服务。Android 用 Keystore 支持的加密，Windows 用 DPAPI 保存本地凭据。设备权限与模型登录是两件事，详见[安全与隐私](SECURITY.md)。


## 构建和测试

**Android：** JDK 17、Python 3、Android SDK Platform 35 和 Build Tools 35.0.0。首次构建会下载声明的依赖和锁定版本的 Linux 软件包。若 Termux 下架锁定的 PRoot 包，构建只从校验过 SHA-256 的 1.2.6 发行包取回同一批原生库与许可证。
```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
# 已连接模拟器或测试设备时：
./gradlew :app:connectedDebugAndroidTest
```
APK 输出位于 `app/build/outputs/apk/debug/app-debug.apk`。Windows 上用 `gradlew.bat`。

**Windows：** Go 1.27 和 WebView2。仅构建程序无需 NSIS；制作安装包时需要。
```powershell
Set-Location companion
go test ./...
$env:CGO_ENABLED = "0"
$env:GOARCH = "amd64"
go build -trimpath -ldflags="-s -w -H=windowsgui" -o AndmoreAI.exe ./desktop
```

## 仓库结构

- `app/`：原生 Kotlin/Compose Android 客户端、模型通信和权限控制下的工具。
- `companion/`：Go Windows 客户端、内置 WebView2 界面和中继客户端。
- `scripts/`：Android 内附 Linux 工具的构建脚本与锁定清单。
- `docs/`：[Android 使用说明](docs/使用说明.md)、[API 配置](docs/API配置.md)、[Windows 和中继](docs/Windows与服务器.md)、[已知限制](docs/完成度.md)。

项目由独立开发者维护，并使用 AI 辅助开发。欢迎代码贡献和可复现的问题反馈。两端源码使用 [AGPL-3.0](LICENSE)，第三方组件保留原许可证与声明。见[第三方声明](THIRD_PARTY_NOTICES.md)。

[release]: https://github.com/mianbaodami-codeee/Andmore-Android/releases/tag/android-1.2.6-windows-1.2.2
