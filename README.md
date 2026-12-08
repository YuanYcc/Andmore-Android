# Andmore AI

A personal AI assistant for Android and Windows. Use a model provider you choose for streaming chat, local documents, and tools you explicitly enable. [中文说明](README.zh-CN.md) · [Downloads][release] · [Contributing](CONTRIBUTING.md) · [Security](SECURITY.md)

Inspired by projects such as DSH Go, Andmore focuses on letting people use device tools from their phones without dedicated infrastructure.

## Install

| Client | Published version | Requirements |
| --- | --- | --- |
| Android | [1.2.6 APK](https://raw.githubusercontent.com/mianbaodami-codeee/Andmore-Android/0bc540cfddc4f717de1dff4a37ac3e2ec5dd4036/AndmoreAI-1.2.6-Android.apk) | Android 13+ |
| Windows | [1.2.2 x64 installer](https://raw.githubusercontent.com/mianbaodami-codeee/Andmore-Android/0bc540cfddc4f717de1dff4a37ac3e2ec5dd4036/AndmoreAI-1.2.2-Setup-x64.exe) | Windows 10/11 x64, Microsoft Edge WebView2 Runtime |

[Download checksums](https://raw.githubusercontent.com/mianbaodami-codeee/Andmore-Android/0bc540cfddc4f717de1dff4a37ac3e2ec5dd4036/SHA256SUMS-android-1.2.6-windows-1.2.2.txt) · [Corresponding stable source](https://github.com/mianbaodami-codeee/Andmore-Android/tree/94c3d301102b60768f5ae64dcdaa297cb318e3fd).

Use the installers and SHA-256 file on the [published release][release]. Android can preserve local data on in-place upgrade only if the app ID and signing certificate match. Back up any important conversations before changing installations; do not uninstall just to install a differently signed APK. CI downloads are debug/test artifacts, not substitutes for a published installer.

## Features and limitations

- **Available:** streaming chat, history, provider profiles, text/code attachments, tool receipts, and OpenAI, Gemini and OpenAI-compatible API connections. Android includes web tools, optional device/location/screen permissions and an optional Alpine environment. Windows supports work in a folder you select; optional project tasks run with your OS permissions.
- **Optional / experimental:** the Android ChatGPT sign-in path depends on current service authorization, account eligibility and supported regions. Use an API key from your provider when it is unavailable. Android automation, Linux tools and cross-device tasks are device- or service-dependent. The optional relay server is distributed separately; it is not in this checkout. Local chat does not require the relay.
- **Planned:** a broader installable plugin system and richer user-authorized device integrations. These are project goals, not existing features or commitments.

Open **Settings → model configuration**, choose the provider, and enter its official or trusted API address, model ID and API key. Messages, attachments and data from enabled tools can go to the configured provider. Android uses Keystore-backed encryption and Windows uses DPAPI for local credentials. Device permissions are separate from model login; see [security and privacy](SECURITY.md).


## Build and test

**Android:** JDK 17, Python 3, Android SDK Platform 35 and Build Tools 35.0.0. The first build downloads declared dependencies and pinned Linux tool packages. If Termux no longer serves the pinned PRoot packages, the build restores only the native libraries and notices from the hash-verified 1.2.6 release.
```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
# With an emulator or a test device:
./gradlew :app:connectedDebugAndroidTest
```
The debug APK is at `app/build/outputs/apk/debug/app-debug.apk`. On Windows use `gradlew.bat`.

**Windows:** Go 1.27 and WebView2. To build the installer as opposed to the executable, install NSIS as well.
```powershell
Set-Location companion
go test ./...
$env:CGO_ENABLED = "0"
$env:GOARCH = "amd64"
go build -trimpath -ldflags="-s -w -H=windowsgui" -o AndmoreAI.exe ./desktop
```

## Repository map

- `app/`: native Kotlin/Compose Android client, provider transport and permission-gated tools.
- `companion/`: Go Windows client, its bundled WebView2 interface and relay client.
- `scripts/`: Android Linux asset preparation and pinned packages.
- `docs/`: [Android guide](docs/使用说明.md), [API configuration](docs/API配置.md), [Windows and relay](docs/Windows与服务器.md), and [known limits](docs/完成度.md).

This project is independently maintained and uses AI-assisted development. Contributions and reproducible bug reports are welcome. Both clients use [AGPL-3.0](LICENSE); third-party components keep their own licenses and notices. See [third-party notices](THIRD_PARTY_NOTICES.md).

[release]: https://github.com/mianbaodami-codeee/Andmore-Android/releases/tag/android-1.2.6-windows-1.2.2
