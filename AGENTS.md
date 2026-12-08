# Andmore engineering notes

- Work on a separate branch. Do not rewrite public history, modify release tags, switch the default branch, publish binaries, or change licensing without maintainer approval.
- Confirm the stable source version before editing. Keep Android package ID, version ordering, settings migration, and installer paths compatible.
- Never log or add credentials, private chats, file contents, or identifiers. Tests use generated or mock data. Do not expand device capabilities or permissions for UI work.
- Kotlin/Compose UI lives in `app/`; Windows Go and bundled WebView2 UI live in `companion/`. Keep styling centralized per platform and theme controls consistent.
- Validate through the actual entry point and with targeted regressions. Distinguish compilation, emulation, browser-only rendering, and physical-device verification.
- Describe the real behavior in both READMEs. Label roadmap items and upstream/platform dependencies.
