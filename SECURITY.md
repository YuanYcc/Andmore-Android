# Security and privacy / 安全与隐私

**Report privately.** Use [GitHub's private vulnerability reporting](https://github.com/mianbaodami-codeee/Andmore-Android/security/advisories/new) if enabled. If unavailable, ask the maintainer for a private channel without putting any vulnerability details or secrets in the public issue. Include the affected version, configuration, impact, and the smallest redacted reproduction.

请优先使用 GitHub 私密安全报告。若仓库未开通该入口，可公开请求联系渠道，但不要贴漏洞细节、凭据、带隐私数据的截图或日志。报告中请写清版本、配置和影响；如怀疑密钥泄露，先在服务商处撤销或轮换。删除 Git 文件不会撤销密钥。

## Data and permission boundaries

- Provider endpoints receive messages, attachments, and enabled tool results. Only add a service endpoint you trust. The selected provider's processing terms apply. Use API keys for official API usage; a ChatGPT subscription does not include API credits. [OpenAI sign-in guidance](https://developers.openai.com/siwc/token-sharing-open-source) describes optional open-source integration, not project endorsement or guaranteed access.
- Screen capture uses Android's system consent. Approval for one session is not blanket permission. Enabled notification automation can share selected notification or window content with a configured provider; leave access disabled when not needed.
- Windows project commands run with the user's operating-system permissions, not in a security sandbox. Use only a workspace you trust. The optional cross-device relay is a separate service; review its access controls before enabling it.
- This repository distributes through GitHub; it does not claim Google Play approval. Review [Accessibility API policy](https://support.google.com/googleplay/android-developer/answer/10964491) and [all-files access policy](https://support.google.com/googleplay/android-developer/answer/10467955) before considering Play distribution.

模型和可选的远程服务会处理你主动提交或许可转交的数据。Android 屏幕捕获使用系统授权，每次会话都要同意；通知自动化可能向你选择的服务提供已选通知或窗口内容。Windows 项目命令不是安全沙箱。不要在不可信的工作目录开启它。本项目没有声明通过 Google Play 的无障碍或文件权限审核。
