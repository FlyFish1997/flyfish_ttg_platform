# MCP 适配层

MCP（Model Context Protocol）适配层把既有业务 Service 暴露为 AI 客户端可调用的工具。工具不改写业务规则：身份取自调用者令牌，权限、归属、可见性与状态机复用 REST 同一套 Service。

## 1. 概况

| 项 | 当前实现 |
|---|---|
| 端点 | `POST /mcp`（默认后端端口 `8001`；反向代理对外地址按部署配置） |
| 传输 | Streamable HTTP（Spring AI MCP Server WebMVC，`protocol=STREAMABLE`、`type=SYNC`） |
| 工具数 | **163 个**：**57** 只读 + **24** 非破坏性写 + **82** 改动既有记录的写 |
| 身份 | 调用者 Bearer 令牌对应账号；不引入服务账号 |
| 可用角色 | 店家 / 管理员（`SHOP_OR_ADMIN`）；玩家调用工具返回 `40300` |
| 依赖 | `spring-ai-starter-mcp-server-webmvc`（Spring AI 2.0.1） |

工具数量按源码 `@McpTool(name=...)` 核对：`McpTools` 13 + `McpCreateTools` 8 + `McpContentTools` 45 + `McpPersonaTools` 7 + `McpNpcTools` 25 + `McpMapTools` 20 + `McpBuildingTools` 12 + `McpDefinitionTools` 29 + `McpPriceAssetTools` 4 = **163**。

## 2. 工具范围与标注

覆盖【内容创作】与【定义与价格】两个菜单下的店家功能：剧本、独立章节、世界观、人格、书架/分享、NPC 角色卡、地图、建筑、物品、技能、天赋、增减益、价格表、图片上传，以及 `whoami` 和基础只读/新建工具。

| 源码模块 | 工具数 | 覆盖内容 |
|---|---:|---|
| `McpTools.java` | 13 | `whoami`、基础只读、发现类查询 |
| `McpCreateTools.java` | 8 | `create_*` 新建（剧本、NPC、技能、物品等） |
| `McpContentTools.java` | 45 | 剧本、独立章节、世界观、书架、分享 |
| `McpPersonaTools.java` | 7 | 人格列表/详情/新建/更新/软删除/启停/同步 |
| `McpNpcTools.java` | 25 | NPC 改卡/启停/转让/授权/复制、物品/能力/属性/人格 |
| `McpMapTools.java` | 20 | 地图、格子、落位、格增减益、固定物、站位 |
| `McpBuildingTools.java` | 12 | 建筑改/启停/转让/授权/撤回/放弃/复制/删除 |
| `McpDefinitionTools.java` | 29 | 物品/技能/天赋/增减益改、启停、定价、发放与读辅助 |
| `McpPriceAssetTools.java` | 4 | 店铺价格表、管理员选店、图片上传 |

MCP 工具标注（`tools/list` 的 annotations）与数量：

| 分类 | 数量 | `readOnlyHint` | `destructiveHint` | 典型动作 |
|---|---:|---|---|---|
| 只读 | 57 | `true` | `false` | `get_*`、`list_*`、`whoami`；`idempotentHint=true` |
| 非破坏性写 | 24 | `false` | `false` | 新建、复制、发放凭据、落位、上传、upsert |
| 改动既有记录的写 | 82 | `false` | `true` | 改/删/启停/发布/归档/转让/授权/撤回/定价/绑定等；幂等性按 Service 语义标注 |

`destructiveHint` 是给 AI 宿主的风险提示：`true` 表示会改动或删除既有数据，调用前应先向用户确认；它不替代后端权限和业务校验。

## 3. 鉴权与 OAuth

`/mcp` 受 Spring Security 保护，未认证或无效令牌返回 HTTP 401。支持两种 Bearer 方式：

| 方式 | 说明 |
|---|---|
| **OAuth 2.1（推荐）** | 支持 MCP 2025-06-18 Authorization 的客户端只填 URL：无令牌请求 `/mcp` 得 401 + `WWW-Authenticate` → 读取 `/.well-known/oauth-protected-resource/mcp` → 授权服务器发现 → `/oauth2/register` 动态注册 → `/oauth2/authorize`（强制 PKCE）→ 用户在同意页登录并同意 → `/oauth2/token` 换 access token（默认 15 分钟，RS256）与 refresh token（默认 30 天），自动续期 |
| **手工令牌（兜底）** | 客户端配置 `Authorization: Bearer <JWT>`；取自 flyfish_ttg_platform 登录接口 `POST /api/auth/login`，HS256，默认 12 小时有效，过期后重新获取 |

- 首次接入需在浏览器登录并点击同意；撤销访问在「我的授权」页解除授权（粒度：一个用户 × 一个客户端），管理员可在「OAuth 客户端」页禁用客户端。
- 服务端仅保存令牌的 SHA-256 摘要，不保存原文；OAuth 公钥通过 `/oauth2/jwks` 暴露。
- OAuth issuer / 资源标识由 `APP_OAUTH_ISSUER`、`APP_OAUTH_RESOURCE` 配置，必须为外部可访问地址且二者不相等；反向代理需覆盖 `/mcp`、`/oauth2/**`、`/.well-known/**`。细节见 [部署与启动](部署与启动.md)。

## 4. 权限与安全边界

1. **权限同源**：每个工具先执行 `assertShopRole()`（`hasAnyRole('SHOP','ADMIN')`），随后调用既有 Service；归属、可见性、管理员放行、状态机、组闸等都由 Service 判定。玩家令牌调用任意工具均返回 `isError=true`，文案包含 `40300`。
2. **身份不可伪造**：`CurrentUser.id()` 读取当前认证上下文，不接受入参里的 `creatorId` / `userId` / `ownerId` / `fromUserId` / `status` 等身份或状态字段；业务目标（如 `toUserId`、`shopId`）由 Service 校验归属和合法性。
3. **业务拒绝不绕过**：工具不吞异常；拒绝结果以可读错误文本返回。除权限闸门 `40300` 外，其他业务错误码通常不写入 MCP 错误文案，客户端按文案识别。
4. **整体替换风险**：`update_item`、`update_skill`、`update_talent`、`update_buff` 是整体替换语义，描述明确要求先 `get_*` 再提交完整期望状态，未传的可选字段会清空/回默认；`update_scenario` / `update_chapter` / `update_worldview` / `update_map` / `update_building` / `update_npc_character` 为部分更新（`null` 或未传=不改该字段）。
5. **线程模型**：当前 `STREAMABLE + SYNC + Servlet` 下 `SecurityContextHolder` 传播到工具执行线程；改为异步或 WebFlux 前需重新验证身份上下文。
6. **返回格式**：工具返回字符串化 JSON，无输出 schema；`initialize` 返回 `application/json`，`tools/list` / `tools/call` 返回 `text/event-stream`。SSE 响应头不带 `charset`，自行解析的客户端应按 UTF-8 读取字节，并识别首行可能为 `id:<uuid>`。

## 5. 客户端接入与调用示例

1. 先获取令牌：

```powershell
node -e "fetch('http://127.0.0.1:8001/api/auth/login',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({loginName:'demo_shop',password:'Demo12345'})}).then(r=>r.json()).then(j=>console.log(j.data.token))"
```

2. 通用 MCP 客户端配置（Streamable HTTP；`type` 按宿主要求填写，如 `http`）：

```jsonc
{
  "mcpServers": {
    "flyfish-ttg-platform": {
      "type": "http",
      "url": "http://127.0.0.1:8001/mcp",
      "headers": { "Authorization": "Bearer <登录返回的 token>" }
    }
  }
}
```

支持 OAuth 的宿主只填写 URL `https://<flyfish_ttg_platform 对外地址>/mcp` 即可发起发现与授权。启动日志应出现 `Registered tools: 163`。

3. 参数形状以 `tools/list` 返回的 `inputSchema` 为准，有两种形态：

```jsonc
// 扁平形态：标量/只读/简单动作
{"name": "whoami", "arguments": {}}
{"name": "list_races", "arguments": {}}
{"name": "get_scenario", "arguments": {"scenarioId": "s1"}}
{"name": "enable_item", "arguments": {"itemId": "i1"}}

// input 形态：新建、整体/部分更新、带嵌套数组的写操作
{"name": "update_scenario", "arguments": {"input": {"scenarioId": "s1", "scenarioName": "新名称"}}}
{"name": "upsert_map_cells", "arguments": {"input": {"mapId": "m1", "cells": [{"rowNo": 0, "colNo": 0, "cellType": "GRASS"}]}}}
{"name": "upload_image", "arguments": {"input": {"fileName": "cover.png", "contentBase64": "iVBOR..."}}}
```

- 若 `required` 是 `["input"]`，必须包一层 `input` 对象；写成扁平会报 `未找到所需属性"input"`。若 `required` 是参数名，则直接平铺在 `arguments` 中。
- `create_*` / 更新类工具内部同样校验必填字段；缺少内层必填字段会返回工具错误，不会写入半条数据。
- 写操作后用对应 `get_*` / `list_*` 读回真实结果；不要编造 ID。首次接入可按 `whoami` → `list_races` → `list_my_scenarios` → `create_scenario` → `update_scenario` → `get_scenario` 的顺序自检。
- 图片上传 `upload_image` 使用 Base64 文本入参，原图 ≤2MB；返回上传 URL 后可写入封面/立绘/图标字段。

## 6. 验证

- `McpFlowTest` 15 条：匿名/伪造令牌 401、握手与 163 工具清单、三类标注、`whoami`、可见性、全部 163 个工具对玩家令牌返回 `40300`、店家正对照、新建落库与权限。
- `McpDomainFlowTest` 5 条：内容创作、定义与价格、NPC、地图与建筑、人格域端到端写操作及 REST 回读。
- `tools/smoke/mcp-handshake.mjs` 不依赖 MCP SDK，直接发 Streamable HTTP JSON-RPC 请求做真后端冒烟；当前计数常量与 163 工具清单一致。

```powershell
# 后端自动测试
cd backend
mvn -B -ntp test -Dtest=McpFlowTest,McpDomainFlowTest

# 真后端冒烟（先用 -Smoke 起独立冒烟库）
.\start.ps1 -Smoke -Reset
$env:BASE='http://localhost:9091'
node tools/smoke/mcp-handshake.mjs
```

需要把这些步骤交给 Agent 执行时，使用 [Agent 连接 MCP 指南](Agent连接MCP指南.md)：包含令牌获取、DSH 配置、无 SDK 自检脚本、工具调用纪律与故障排查。

接口与错误码总表见 [接口契约](接口契约.md)；OAuth 环境变量与部署见 [部署与启动](部署与启动.md)。
