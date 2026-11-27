# API 配置说明

模型支持 ChatGPT 订阅与 API Key 两种连接方式。第三方工具使用各自的凭据，可在「设置 → 插件」的对应项目中配置。服务可独立关闭，显示的「已配置」表示本机字段齐全。权限、配额和模型能力会在实际请求时确认。

ChatGPT 账号、模型配置和 API Key 存入同一个由 Android Keystore 保护的本机文件。覆盖升级会读取该文件并迁移 0.3.0 及更早的加密配置。首次迁移无需导入或导出凭据，安装新版时保留原有应用数据。

## ChatGPT 订阅

在「设置 → 模型 → ChatGPT 订阅」打开 **Continue with ChatGPT**。在系统浏览器完成 OpenAI 授权后返回应用。符合条件的 ChatGPT 账号授予套餐调用权限后，应用读取该账号可用的模型并提供选择。可以分别保存多份账号注册，并在已保存账号间切换或退出。

登录凭据在手机本机加密保存，后续请求走 OpenAI 的 Responses API。订阅用量遵循 OpenAI 的套餐与账号限制，可以在 ChatGPT 设置中查看。模型可用性和视觉能力以当前账号、授权及选择的模型为准。

[OpenAI 官方接入说明](https://developers.openai.com/siwc/quickstart) · [模型目录和调用方式](https://developers.openai.com/siwc/token-sharing-open-source/models-and-inference)

## API Key 模型

| 模型服务 | Base URL 示例 | 要求 |
| --- | --- | --- |
| OpenAI | `https://api.openai.com/v1` | OpenAI API Key，支持 Chat Completions SSE 和函数调用的模型，例如 `gpt-4o-mini` |
| Gemini | `https://generativelanguage.googleapis.com/v1beta` | Gemini API Key，支持 `streamGenerateContent` 与函数声明的模型，例如 `gemini-2.5-flash` |
| OpenAI 兼容 | 此供应商的 HTTPS 地址及版本路径，例如 `https://your-provider.example/v1` | 使用该供应商的 Key 与模型 ID，支持 `/chat/completions`、`stream`、`tools` 及 tool 消息 |

填写服务地址和 Key 后，可以点击「查询可用模型」，再从结果里选择模型并保存。兼容服务没有开放模型目录时，可手动填写模型名。使用图片和屏幕需要支持图片输入。自定义 Base URL 指向你信任的供应商，模型密钥及请求内容会发送给该地址。工具声明可携带模型支持的并行调用。模型本身不支持工具、SSE 或图片时会报错。

「测试连接和工具（可能计费）」会向填写的端点发起一组实际请求，验证所选模型是否能流式调用测试函数、接收函数结果并回复。会计入服务商实际用量。在兼容服务的文档确认支持 `stream_options.include_usage` 后，再启用「请求流式用量」。原生 Gemini 与 OpenAI 订阅分别解析各自协议的用量字段。用量美元值覆盖应用已内置公开单价的模型，未返回数据或未知单价时显示不可估算。速率窗口来自有效的 `x-ratelimit-remaining-tokens` 标头。跨服务没有统一余额查询，ChatGPT 订阅额度及各平台账单请在其账号侧查看。

[OpenAI 函数调用](https://developers.openai.com/api/docs/guides/function-calling) · [Gemini 函数调用](https://ai.google.dev/gemini-api/docs/function-calling)

[OpenAI API 公开定价](https://developers.openai.com/api/docs/pricing) · [Gemini API 公开定价](https://ai.google.dev/gemini-api/docs/pricing)

## 插件

| 插件 | 所需配置 | 用途和范围 |
| --- | --- | --- |
| Google Maps | Google Cloud 地图 Key，启用 Places API (New)、Routes API 和 Maps Static API | 商家、营业信息、地图预览和步行或驾车路线。Maps Static 只在打开预览时请求。计费项目及内容展示条款取决于帐号与地区 |
| 高德地图 | Web 服务 API Key，允许 POI 2.0、坐标转换、路径规划及静态地图 | 设备 WGS-84 坐标先经高德转换为 GCJ-02。根据服务返回筛选人均及营业时段 |
| Steam 公开商店 | 无需 Key，默认地区 `HK` | 可换合法两位代码，例如 `US`、`JP`。价格取决于 Steam 的响应与区域识别 |
| Steam 游戏库 | 本人或有权查询的 SteamID64 及 Steam Web API Key | 手动把账号关联到本机。Steam 资料和游戏详情须向 API Key 的访问身份可见 |
| YouTube | 启用 YouTube Data API v3 的 Key | 视频与直播搜索。可用频道 ID 或 @handle 查询 |
| Twitch | Client ID 与对应的 app 或 user OAuth access token | 使用 Twitch 开发者注册的应用获取 token。应用无需填写 Client Secret。token 到期后到设置替换 |
| Brave Search | Brave Search API Key 与验证过的 HTTPS 查询端点 | 默认 `https://api.search.brave.com/res/v1/web/search`，自定义地址需接受 `X-Subscription-Token` 并返回 Brave JSON |
| Parallel AI | 独立的 Parallel API Key 与 HTTPS Search API 端点 | 默认 `https://api.parallel.ai/v1/search`，使用 `x-api-key` 请求头和官方 v1 JSON 请求 |
| 哔哩哔哩、美团 | 哔哩哔哩网页索引使用当前搜索供应商，附近生活服务选用地图 | 同时提供对应网站的直接入口。没有开放服务凭据时仍能使用外部跳转 |
| 微信 | 公开文章索引使用当前搜索供应商，分享需安装微信 | 当前版本通过 Android 分享界面交接；私人会话的通知访问在「自动任务」单独授权 |
| 抖音 | 开放平台访问令牌，含 `video.search` 授权，关键词按平台规则登记 | 服务拒绝或无令牌时，提供官方搜索入口和原因 |
| Gmail | 有 `https://www.googleapis.com/auth/gmail.readonly` 权限的用户 OAuth 访问令牌 | 填写短期访问令牌。到期后手动替换。进行只读搜索，最多读取 5 封邮件的主题、发件人、时间和服务返回的摘要 |

在「设置 → 插件 → Web Search」选择主供应商，主供应商的地址和密钥会直接显示在选择按钮下方。默认地址已填好，也可自定义；另一家的设置在「配置备用供应商」。点击供应商旁的「测试连接」会直接向它发起一笔搜索，显示结果数量或错误。启用自动切换时，主供应商缺配置、超时、请求失败或返回无效格式会用已配置的另一家重试，查询词也会发给它。有效的零结果直接返回。旧版已有的 Brave 地址和密钥会沿用。 [Parallel Search API](https://docs.parallel.ai/search/search-quickstart)

[Google Places](https://developers.google.com/maps/documentation/places/web-service/text-search) · [Google Maps Static](https://developers.google.com/maps/documentation/maps-static/start) · [高德 Web 服务](https://lbs.amap.com/api/webservice/summary/) · [Steam Web API](https://partner.steamgames.com/doc/webapi/IPlayerService) · [YouTube Search](https://developers.google.com/youtube/v3/docs/search/list) · [Twitch API](https://dev.twitch.tv/docs/api/get-started/) · [Brave Web Search](https://api-dashboard.search.brave.com/api-reference/web/search/get)

[抖音开放平台](https://developer.open-douyin.com/) · [Gmail 搜索消息](https://developers.google.com/workspace/gmail/api/reference/rest/v1/users.messages/list)

设置密钥时按供应商支持的方式限定 API 与配额。Google Maps 等服务可能要求启用计费。安卓客户端的用户自有密钥使用本地加密，加密存储无法替代服务端的密钥配额与访问限制。正式分发若改为共享开发者密钥，需要另行部署和设计凭据代理。
