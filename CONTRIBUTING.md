# Contributing / 参与贡献

Keep changes scoped to one verifiable problem. Branch from `main`, preserve existing installs/settings, and open a PR that explains the before/after behavior. For user-facing changes, update both READMEs when their claims change.

- Android: run `./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug`. For UI/device changes, also run instrumentation on a clean app with test data when possible.
- Windows: run `go test ./...` and `go vet ./...` in `companion/`. Build on Windows and test through the desktop entry point for UI/OS changes.
- Test model calls against mocks instead of a real user's API key. List checks you could not run.
- Use [SECURITY.md](SECURITY.md) for non-public vulnerabilities. Do not commit personal device paths, credentials, customer data, or generated packages.

欢迎提交可复现、小范围的变更。说明改动前后行为、测试环境和实际结果；没跑的测试明确标出。保留用户数据兼容性和已有下载链接。接受经过人工核查的 AI 辅助贡献，请说明其作用和你实际做过的验证。
