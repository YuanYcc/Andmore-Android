# API 配置说明

所有服务均使用用户自己的凭据。找到「设置 → 模型」或「设置 → 插件」，展开对应项目，再填写并保存。服务可独立关闭，显示的「已配置」表示本机字段齐全。权限、配额和模型能力会在实际请求时确认。

## 模型

| 模型服务 | Base URL 示例 | 要求 |
| --- | --- | --- |
| OpenAI | `https://api.openai.com/v1` | OpenAI API Key，支持 Chat Completions SSE 和函数调用的模型，例如 `gpt-4o-mini` |
| Gemini | `https://generativelanguage.googleapis.com/v1beta` | Gemini API Key，支持 `streamGenerateContent` 与函数声明的模型，例如 `gemini-2.5-flash` |
| OpenAI 兼容 | 此供应商的 HTTPS 地址及版本路径，例如 `https://your-provider.example/v1` | 使用该供应商的 Key 与模型 ID，支持 `/chat/completions`、`stream`、`tools` 及 tool 消息 |

使用图片和屏幕需要支持图片输入。自定义 Base URL 指向你信任的供应商，模型密钥及请求内容会发送给该地址。工具声明可携带模型支持的并行调用。模型本身不支持工具、SSE 或图片时会报错。

[OpenAI 函数调用](https://developers.openai.com/api/docs/guides/function-calling) · [Gemini 函数调用](https://ai.google.dev/gemini-api/docs/function-calling)

## 插件

| 插件 | 所需配置 | 用途和范围 |
| --- | --- | --- |
| Google Maps | Google Cloud 地图 Key，启用 Places API (New)、Routes API 和 Maps Static API | 商家、营业信息、地图预览和步行或驾车路线。Maps Static 只在打开预览时请求。计费项目及内容展示条款取决于帐号与地区 |
| 高德地图 | Web 服务 API Key，允许 POI 2.0、坐标转换、路径规划及静态地图 | 设备 WGS-84 坐标先经高德转换为 GCJ-02。根据服务返回筛选人均及营业时段 |
| Steam 公开商店 | 无需 Key，默认地区 `HK` | 可换合法两位代码，例如 `US`、`JP`。价格取决于 Steam 的响应与区域识别 |
| Steam 游戏库 | 本人或有权查询的 SteamID64 及 Steam Web API Key | 手动把账号关联到本机；Steam 资料和游戏详情须向 API Key 的访问身份可见 |
| YouTube | 启用 YouTube Data API v3 的 Key | 视频与直播搜索；可用频道 ID 或 @handle 查询 |
| Twitch | Client ID 与对应的 app 或 user OAuth access token | 使用 Twitch 开发者注册的应用获取 token。应用无需填写 Client Secret；token 到期后到设置替换 |
| Brave Search | Brave Search API Key 与验证过的 HTTPS 查询端点 | 默认 `https://api.search.brave.com/res/v1/web/search`，自定义地址需接受 `X-Subscription-Token` 并返回 Brave JSON |
| 哔哩哔哩、美团 | 哔哩哔哩网页索引选用 Brave，附近生活服务选用地图 | 同时提供对应网站的直接入口。没有开放服务凭据时仍能使用外部跳转 |

[Google Places](https://developers.google.com/maps/documentation/places/web-service/text-search) · [Google Maps Static](https://developers.google.com/maps/documentation/maps-static/start) · [高德 Web 服务](https://lbs.amap.com/api/webservice/summary/) · [Steam Web API](https://partner.steamgames.com/doc/webapi/IPlayerService) · [YouTube Search](https://developers.google.com/youtube/v3/docs/search/list) · [Twitch API](https://dev.twitch.tv/docs/api/get-started/) · [Brave Web Search](https://api-dashboard.search.brave.com/api-reference/web/search/get)

设置密钥时按供应商支持的方式限定 API 与配额。Google Maps 等服务可能要求启用计费。安卓客户端的用户自有密钥使用本地加密，加密存储无法替代服务端的密钥配额与访问限制。正式分发若改为共享开发者密钥，需要另行部署和设计凭据代理。
