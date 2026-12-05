# Andmore AI

[Releases][releases] · [Source][source] · [中文说明][chinese] · [AGPL-3.0][license]

Andmore AI is a personal AI assistant for Android and Windows. Connect your own model provider to chat, attach text files, search the web, and work with tools available on your device.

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
