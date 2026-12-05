# Windows 与自建服务器

## 安装并使用 Windows 版

1. 在 Windows 10 或 11 的 x64 电脑上运行 `AndmoreAI-1.2.2-Setup-x64.exe`，然后从开始菜单打开 Andmore AI。使用原生窗口需要已安装 Microsoft Edge WebView2 Runtime。缺少运行时时会尝试用默认浏览器打开本机界面。[Microsoft Edge WebView2 Runtime](https://developer.microsoft.com/en-us/microsoft-edge/webview2/)
2. 打开“设置”，选择 OpenAI API、Gemini API 或 OpenAI 兼容服务。为配置命名并填写 API 地址、模型名和 Key。可以保存多个同供应商配置，从发送键旁选择。思考强度随当前模型切换。兼容服务如返回档位元数据，可在保存配置后点「读取模型思考档位」。
3. 填 Windows 本机工作目录后，Agent 可以查找文件、列目录、读取 UTF-8 文本和新建 TXT。新建时同名文件会保留。设置里的「单次文本读取上限」可选 1、2、4 或 8 MiB，默认 2 MiB。已识别的 GPT 和 Gemini 型号会按剩余上下文缩短当次读取，空间足够时一次发送全文。未知型号沿用设置值。
4. 用“导入对话”和“导出当前对话”在两端交换 JSON。Android 对话历史的“对话选项”可导出。交换文件包含文本，凭据、附件和卡片保存在各端原来的位置。把导出文件像普通文档一样保存。

**覆盖升级。** 退出正在运行的 Andmore 后运行新版安装器。安装路径固定为 `%LOCALAPPDATA%\Programs\AndmoreAI`，开始菜单和系统卸载入口沿用同名项。之前手动保存的便携 EXE 可以在退出后自行移除。

**卸载。** 在 Windows “已安装的应用”里卸载 Andmore AI。模型、账号与历史仍在原 Windows 账号的 `%APPDATA%\AndmoreAI\desktop.dpapi`，由 DPAPI 保护。重新安装后继续读取这份资料。安装包当前未做 Windows Authenticode 签名。

## 在后台做项目任务

1. 在 Windows 端“设置”填写你信任的项目根目录，勾选“启用后台项目任务和源码编辑”。Agent 可按任务读取文件、对普通源文件做唯一文本替换，也可运行 Git 状态和差异检查、Go 构建与测试、npm 项目脚本及 .NET 构建与测试。开发工具和项目依赖需已在电脑安装。使用包含 `go.mod`、`package.json` 或 .NET 项目文件的目录。
2. 从 Windows 本机聊天发任务即可运行。后台进程使用当前 Windows 用户权限，结果包含工具状态和退出码。单条项目命令最多运行 3 分钟，整轮项目任务最多 6 分钟。
3. 要从 Android 发任务，两端先连接同一 Andmore 服务器并登录同一账号。在 Windows 「设备连接」页选择允许自动接收的来源设备并保存。保持 Windows 端运行，窗口可以最小化。Android 在首页「设备连接」里选择目标 Windows 并发任务。结果回传到跨设备任务列表，本机历史也保留工具记录。关闭自动接收会中止当前远程执行。

当前后台工具面向项目文件、构建和测试。桌面控件操作仍待接入。

## 配置一台 2 核 4 GB 的 Linux 服务器

服务端只处理邮箱验证码、设备列表和短文本任务转发。模型调用和工具执行由接收设备完成。单独的服务端交付包包含 Linux amd64 二进制与 Go 源码。适合从单实例开始部署。

1. 给域名添加公网服务器的 A 或 AAAA 记录，并按你的防火墙配置开放 HTTPS。以下示例使用 Caddy 申请和管理证书。将示例域名换成实际域名。
2. 把 Linux 二进制、配置模板和 systemd 单元装到服务器。使用实际的 SMTP 邮箱账号和应用密码。SMTP 465 使用 TLS，其他端口使用 STARTTLS。注册默认关闭。准备公开或限名单注册时，再将 `ANDMORE_OPEN_REGISTRATION` 设置为 `1`。如填写了 `ANDMORE_ALLOWED_EMAILS`，开放期间仅名单中的新邮箱可以注册。已有账号在注册关闭后仍可登录。
3. 部署后检查健康接口。项目方在「管理员连接设置」填写 HTTPS 地址，用户使用邮箱、验证码和设备名称登录。服务器以账号隔离设备，同一账号的设备可以互发任务。

分发时也可以预置项目方的连接。Android 构建传 `-PandmoreServerUrl=https://你的域名`，或设置环境变量 `ANDMORE_SERVER_URL`。Windows 构建在现有链接参数追加 `-X main.defaultServerURL=https://你的域名`。

在已安装 systemd 和 Caddy 的服务器上，进入交付包的 `Server` 文件夹后执行以下命令。

```bash
sudo install -m 0755 andmore-server-linux-amd64 /usr/local/bin/andmore-server
sudo install -d -m 0700 /etc/andmore
sudo install -m 0600 deploy/server.env.example /etc/andmore/server.env
sudoedit /etc/andmore/server.env
sudo install -m 0644 deploy/andmore.service /etc/systemd/system/andmore.service
sudo systemctl daemon-reload
sudo systemctl enable --now andmore

# 将 deploy/Caddyfile.example 的反向代理配置合入自己的 Caddyfile
sudo caddy validate --config /etc/caddy/Caddyfile
sudo systemctl reload caddy
curl --fail https://andmore.example.com/api/v1/health
```

两端首页都提供「设备连接」。设备页打开时刷新任务。Android 可按任务授权使用定位、屏幕、文件、手机操作或已关联服务。Windows 已指定自动来源时可在后台接收。接收端执行任务并把回答发回。

验证码 10 分钟过期。服务器保存邮箱、设备和令牌摘要，任务文本与结果保存约 24 小时。服务器管理员有权访问服务器上的任务文本。请备份 `/var/lib/andmore/server.json` 并按账号资料保护。

## 构建

```bash
cd companion
go test ./...
CGO_ENABLED=0 GOOS=windows GOARCH=amd64 go build -trimpath -ldflags="-s -w -H=windowsgui" -o AndmoreAI.exe ./desktop
makensis -DPRODUCT_VERSION=1.2.2 "-DDESKTOP_EXE=$PWD/AndmoreAI.exe" "-DINSTALLER_EXE=$PWD/AndmoreAI-1.2.2-Setup-x64.exe" desktop/install/AndmoreAI.nsi
```

API 位于 `/api/v1`，包括 `accounts/code`、`accounts/verify`、`accounts/logout`、`devices`、`devices/revoke`、`tasks` 与 `tasks/transition`。登录后用设备专属 Bearer 令牌。任务首次接受与提交结果有独立的状态校验。对话交换格式为 `andmore.conversation.v1`。

## 当前范围

- Windows 本机支持文本对话、模型选择、对话导入导出和工作目录工具。ChatGPT 订阅登录、Windows 屏幕共享、键鼠操控和通知自动化尚未移植。
- 账号模式支持同账号设备。好友跨账号邀请、P2P 直连、实时远控画面和键鼠待开发。当前中继传送任务指令和文本结果。
- 需要实际域名和 SMTP 凭据才能验证公网发信。本项目没有替你开通主机或发信服务。
