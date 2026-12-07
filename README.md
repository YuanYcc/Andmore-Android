# Andmore AI

[Releases][releases] · [Source][source] · [中文说明][chinese] · [AGPL-3.0][license]

Andmore AI is a personal AI assistant for Android and Windows. Connect your own model provider to chat, attach text files, search the web, and work with tools available on your device.

**Beyond conversation. Bring the power of AI agents to everyday devices.**

**不止于对话，让 AI Agent 真正融入日常设备。**

## Project Vision | 项目愿景

Andmore AI is an open-source personal AI agent for Android and Windows. Inspired by projects such as DSH Go, it explores how deeper system integration, an extensible plugin ecosystem, and broader user-authorized device capabilities can make AI agents more useful in everyday life.

We believe an agent's usefulness depends not only on its underlying model, but also on the tools, permissions, and environments available to it. Our goal is to enable more people to accomplish complex tasks directly on their smartphones without expensive hardware or complicated infrastructure.

Andmore AI 是面向 Android 和 Windows 的开源个人 AI Agent。受到 DSH Go 等项目的启发，我们希望探索更深层次的系统集成、更开放的插件生态，以及用户明确授权下更加丰富的设备操作能力。

我们认为，AI Agent 的实用性不仅取决于底层模型，也取决于它能够使用的工具、权限和运行环境。我们的目标是让更多普通用户直接在手机上完成复杂任务，而不必依赖昂贵的硬件或复杂的基础设施。

## Development Goals | 开发目标

| Direction / 方向 | Goal / 目标 |
| --- | --- |
| System integration / 系统集成 | Deeper user-authorized Android interactions / 用户授权下更深入的 Android 交互 |
| Plugin ecosystem / 插件生态 | Community-developed tools and installable plugins / 社区开发的工具与可安装插件 |
| Model freedom / 模型自由 | Multiple providers and user-configured models / 多模型服务商与自定义模型 |
| Mobile automation / 移动自动化 | Complex multi-step tasks on mobile devices / 手机端复杂多步骤任务 |
| Local execution / 本地执行 | Expanded on-device tools and computing / 扩展设备端工具与计算能力 |
| Privacy and security / 隐私与安全 | Transparent permissions, secure credentials and user-controlled execution / 透明权限、安全凭据与用户可控执行 |

## Our Philosophy | 开发理念

**More capabilities. More possibilities. More user control.**

Greater permissions should mean greater usefulness, not less user control. Users should remain informed about what their agents can access, what actions they can perform, and how their data is handled.

**更多能力，更多可能，更多用户自主权。**

更丰富的权限应当带来更强的实用性，而不是削弱用户的控制权。用户应当能够了解 AI 可以访问什么、执行什么操作，以及如何处理自己的数据。

## Development Status & Support | 开发现状与支持

Andmore AI is an independently maintained open-source project. Existing releases provide a foundation for AI conversations, device interaction, tool integration, and cross-device workflows. A broader installable plugin ecosystem and deeper system integration remain development goals.

Limited development resources, AI inference credits, and testing infrastructure constrain progress. Support from the open-source community and AI infrastructure providers would help accelerate development, improve reliability, expand device compatibility, and strengthen security testing.

Andmore AI 是由独立开发者维护的开源项目。现有版本已经为 AI 对话、设备交互、工具集成和跨设备协作建立了基础。更加开放的可安装插件生态和更深层次的系统集成仍是后续开发目标。

有限的开发资源、AI 推理额度和测试基础设施制约着项目的发展。来自开源社区及 AI 基础设施提供商的支持，将有助于加快开发、提高可靠性、扩大设备兼容范围并加强安全测试。

Contributions, suggestions, bug reports, and community collaboration are welcome.

欢迎代码贡献、功能建议、问题反馈及社区合作。

## Download

| Platform | Latest release | Requirements |
| --- | --- | --- |
| Android | 1.2.6 (.apk) | Android 13 or later |
| Windows | 1.2.2 (x64 installer) | Windows 10 or 11 x64 with Microsoft Edge WebView2 Runtime |

Get both installers and their SHA-256 checksums from the [release page][releases]. On Android, install the APK over the previous release to keep local data if the signatures match. On Windows, close Andmore before running the installer.

## Getting started

1. Open **Settings** and choose a model provider. Both clients support OpenAI, Gemini, and OpenAI-compatible API endpoints. Android also has a ChatGPT sign-in option for eligible accounts.
2. For an API provider, save a profile with the base URL, model ID, and API key. Select that profile before sending a message.
3. Start a chat. Use the attachment picker to send UTF-8 text, code, Markdown, or CSV. You can stop a response and keep the text already received, or send follow-up guidance while it is generating.

## What you can do

- **Both clients:** streaming chat, conversation history, model profiles, text attachments, and collapsible tool receipts. Available reasoning settings depend on the selected model and provider.
- **Android:** web and service lookups, device location, screen sharing, and phone actions with the relevant Android permissions. Android also includes an optional Alpine environment.
- **Windows:** work with a folder you choose. The optional project tools can also build, test, or edit files in that workspace.
- **Device connection:** Android and Windows can exchange tasks through a configured Andmore relay. The relay is optional for local chat and is distributed separately.

API credentials are stored with Android Keystore or Windows DPAPI. Requests and any attachments you send go to the configured model provider. Android accessibility, location, and screen sharing require separate authorization.

## Build from source

Switch to the [current client source branch][source] before building. The default branch also preserves older Android source.

### Android

Install JDK 17, Python 3, Android SDK Platform 35, and Build Tools 35.0.0. Use the included Gradle wrapper from the repository root.

```sh
./gradlew :app:assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. A first build downloads dependencies and the pinned Linux tool packages.

### Windows

Install Go 1.27 and use PowerShell from the repository root. The following builds the x64 executable. Building the installer also requires NSIS.

```powershell
Set-Location companion
$env:CGO_ENABLED = "0"
$env:GOOS = "windows"
$env:GOARCH = "amd64"
go build -trimpath -ldflags="-s -w -H=windowsgui" -o AndmoreAI.exe ./desktop
```

## Documentation and contributions

- [Android user guide][android-guide]
- [API configuration][api-guide]
- [Windows setup and device connection][windows-guide]
- [Known limits][limitations]

When reporting a bug, include the app version, OS version, steps to reproduce, and any Error ID. Remove API keys, tokens, and private conversation data from logs before posting.

## License

The current Android and Windows client source is licensed under the [GNU Affero General Public License v3.0][license]. Third-party components retain their own licenses and notices.

[releases]: https://github.com/mianbaodami-codeee/Andmore-Android/releases/tag/android-1.2.6-windows-1.2.2
[source]: https://github.com/mianbaodami-codeee/Andmore-Android/tree/email-clean-source
[chinese]: README.zh-CN.md
[license]: https://github.com/mianbaodami-codeee/Andmore-Android/blob/email-clean-source/LICENSE
[android-guide]: https://github.com/mianbaodami-codeee/Andmore-Android/blob/email-clean-source/docs/使用说明.md
[api-guide]: https://github.com/mianbaodami-codeee/Andmore-Android/blob/email-clean-source/docs/API配置.md
[windows-guide]: https://github.com/mianbaodami-codeee/Andmore-Android/blob/email-clean-source/docs/Windows与服务器.md
[limitations]: https://github.com/mianbaodami-codeee/Andmore-Android/blob/email-clean-source/docs/完成度.md
