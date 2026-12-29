# Agent 连接 MCP 指南

你是要连接 flyfish_ttg_platform MCP 的 Agent。按本指南完成连接与自检，再调用工具。工具范围与安全边界见 [MCP 适配层](MCP适配层.md)。

## 执行清单

1. 用第 2.0 节向用户索取 MCP 端点 URL 与令牌获取信息。不得自行假设或使用默认地址。
2. 用第 2.1 节探测用户给出的端点。未认证请求必须返回 401。
3. 用第 2.2 节选择令牌获取方式。`/mcp` 只接受 Bearer 令牌；宿主支持 MCP 授权时用 OAuth 2.1 获取 access token，否则用登录接口换取登录令牌。
4. 用第 2.3 节配置 MCP 宿主。没有 MCP 宿主时，用第 3.3 节直接发 JSON-RPC 请求。
5. 用第 3.3 节的自检脚本或 `whoami` 工具确认连接。确认 `serverInfo.name` 为 `flyfish-ttg-platform`，工具数为 163，`userType` 为 `SHOP` 或 `ADMIN`。
6. 调用工具前读取 `tools/list` 的实时 schema。入参形态与工具名以实时返回为准。
7. 调用 `destructiveHint=true` 的工具前，先向用户确认。写操作后用 `get_*` 或 `list_*` 读回结果。报告、日志与文件中不得出现令牌或密码。

## 1. 连接前必须知道的事实

| 项 | 当前口径 |
|---|---|
| 端点 | 用户提供的完整 MCP URL；当前实现为 `POST /mcp`，后端默认端口 `8001`。实际主机、端口、路径以用户给出的地址为准 |
| 传输 | Streamable HTTP；JSON-RPC 2.0；不使用旧版 HTTP+SSE 传输（响应格式仍可以是 `text/event-stream`） |
| 服务名 | `flyfish-ttg-platform`（`initialize` 返回的 `serverInfo.name`） |
| 工具 | 当前版本 **163** 个：57 只读、24 非破坏性写、82 改动既有记录的写；只暴露工具，不提供 MCP resources 与 prompts |
| 鉴权头 | 只有一种：`Authorization: Bearer <token>`。不接受其他 HTTP 鉴权头，也不接受 query 参数传令牌 |
| 身份 | 取 Bearer 令牌对应的账号；不接受入参传入的身份字段 |
| 可用角色 | 店家 `SHOP`、管理员 `ADMIN`；玩家 `PLAYER` 调用任意工具均返回 `isError=true`，文案含 `40300` |
| 令牌来源 | 两种：OAuth 2.1 access token（RS256），或手工登录令牌（HS256，登录接口返回的 JWT）；二者都作为 Bearer 令牌提交 |
| 协议版本基线 | 2025-06-18（仓库冒烟脚本的 `protocolVersion`） |
| OAuth 地址约束 | 连接 URL 必须与部署方的 issuer、resource 配置一致。代码默认 issuer 为 `http://localhost:8001`，默认 resource 为 `http://localhost:8001/mcp`；部署方可以覆盖 |

开始前确认四件事：已向用户取得完整 URL、端点可达、令牌属于店家或管理员账号、宿主是否原生支持 MCP。

所有请求都必须发往用户给出的 URL。不得自行替换主机名、端口或路径。使用 OAuth 时，地址还必须与服务端配置一致，见第 2.2 节 A。

## 2. 接入流程

### 2.0 向用户获取连接信息

开始连接前，你必须向用户询问以下信息：

1. MCP 端点的完整 URL。必须包含协议、主机、端口（如有）、路径。当前实现的端点路径为 `/mcp`；用户只给出基址时，要求用户确认完整端点，不得自行拼接猜测。
2. 令牌获取方式。`/mcp` 只接受 Bearer 令牌；用户选择用 OAuth 2.1 获取 access token，或提供店家/管理员账号的手工登录令牌。手工方式需要用户提供现成 JWT，或明确授权你调用登录接口并提供凭据来源。

- 用户给出的 URL 是唯一目标。不得用仓库配置默认值、源码默认值、历史会话或指南中的任何地址替换它。
- 拿到 URL 前，不得发送探测请求、写入 MCP 配置或安装插件。
- 无法向用户提问时，把缺少连接 URL 列为阻塞项并报告给用户。
- 不得把令牌或密码写入仓库、配置包、日志或回复。需要持久配置时，只用宿主凭据机制或环境变量引用。

### 2.1 确认后端可达

把用户给出的完整 URL 赋给 `FLYFISH_MCP_URL`，再执行下面的只读探测。必须把赋值与探测放在同一次 shell 调用中。命令不会回退到任何默认地址。未带令牌向该 URL 发送 `initialize` 请求，正常结果是 HTTP 401，响应头 `WWW-Authenticate` 含 `resource_metadata=`。

```powershell
node -e "const u=process.env.FLYFISH_MCP_URL;if(!u){console.error('缺少 FLYFISH_MCP_URL：先向用户索取完整 MCP 端点 URL');process.exit(2)}fetch(u,{method:'POST',headers:{'Content-Type':'application/json','Accept':'application/json, text/event-stream'},body:JSON.stringify({jsonrpc:'2.0',id:1,method:'initialize',params:{protocolVersion:'2025-06-18',capabilities:{},clientInfo:{name:'probe',version:'1'}}})}).then(r=>{console.log('status',r.status);console.log('www-authenticate:',r.headers.get('www-authenticate'))}).catch(e=>console.log('unreachable:',e.cause?.code??e.message))"
```

- 返回 `status 401` 且带 `www-authenticate`：后端可达，继续第 2.2 节。
- 返回 `unreachable: ECONNREFUSED`：后端未启动，或用户给出的地址、端口不对。向用户确认目标环境与 URL。不得自行改用 `localhost`、`127.0.0.1` 或其他端口。
- 仅当用户确认目标是本机开发环境时，由用户或你在仓库根目录启动后端：`.\start.ps1 -Demo`。该命令会阻塞，必须用独立终端或后台任务启动。生产环境不得开启演示数据。
- `-Reset` 会删除对应数据目录。未获用户许可时，你不得加 `-Reset`。

### 2.2 选择令牌获取方式

`/mcp` 的 HTTP 鉴权只有一种：请求头 `Authorization: Bearer <token>`。不同路径只决定如何取得这枚令牌；以下两条路径二选一，最终都以同一请求头发送。

#### A. 用 OAuth 2.1 获取 access token（宿主支持 MCP 授权时使用）

宿主支持 MCP 2025-06-18 Authorization 时，只在宿主填写用户给出的 URL，不配置 `Authorization` 头。客户端自动走以下流程：

1. 无令牌请求 `/mcp`，读取 401 响应头的 `WWW-Authenticate`。
2. 读取受保护资源元数据：`/.well-known/oauth-protected-resource/mcp`。
3. 读取授权服务器元数据：`/.well-known/oauth-authorization-server`。
4. 调 `POST /oauth2/register` 动态注册客户端（公开客户端，无密钥）。
5. 打开 `/oauth2/authorize`，使用 PKCE S256，`scope=mcp`。
6. 用户在同意页登录并同意。账号必须是店家或管理员；玩家不能获得 MCP 授权。
7. 调 `POST /oauth2/token` 换取令牌：access token 默认 15 分钟（RS256），refresh token 默认 30 天。支持 OAuth 的宿主自动刷新 access token。

你通常不能代替用户完成第 6 步的浏览器登录与同意。需要人工授权时，把授权 URL 或宿主提示交给用户，等待用户确认授权完成。

OAuth 配置要求：

- `APP_OAUTH_ISSUER` 与 `APP_OAUTH_RESOURCE` 必须是客户端可访问的外部地址，且二者不相等。401 响应头的元数据地址由 issuer 拼出，不使用请求的 Host 头。
- 反向代理必须转发 `/mcp`、`/oauth2/**`、`/.well-known/**`。
- 代码默认 issuer 为 `http://localhost:8001`，默认 resource 为 `http://localhost:8001/mcp`；部署方可以覆盖这两个配置。用户给出的 URL 必须与该部署的 issuer、resource 地址一致。
- 服务端保持默认配置时，OAuth 资源标识是 `http://localhost:8001/mcp`。若用户给出的 URL 使用 `127.0.0.1`、其他主机名或其他端口，401 响应头与发现元数据仍返回配置中的地址；严格校验资源标识的客户端会拒绝。遇到这种不一致，你不得自行改写 URL，必须按上一条报告用户，由部署方同步修改 `APP_OAUTH_ISSUER` 与 `APP_OAUTH_RESOURCE`。
- 经用户同意改用有权限账号的手工登录令牌时，不经过 OAuth 发现，但请求仍必须发往用户给出的 URL。
- 令牌撤销见第 5 节。

#### B. 用登录接口获取登录令牌（手工兜底）

宿主不能完成 OAuth 发现或刷新时，使用用户提供的现成登录令牌（`/api/auth/login` 返回的 JWT），或经用户明确授权后用店家/管理员账号调用登录接口取得 JWT，再把它配置为 `Authorization: Bearer <token>`。

登录接口基址向用户索取。只有 MCP 端点 URL 时，不得自行推断登录基址；除非用户确认两者同源。

```powershell
$apiBase = ($env:FLYFISH_API_BASE ?? '').TrimEnd('/')
if (-not $apiBase) { throw '缺少 FLYFISH_API_BASE：先向用户索取登录接口基址' }
$body = @{ loginName = $env:FLYFISH_MCP_USER; password = $env:FLYFISH_MCP_PASSWORD } | ConvertTo-Json
$login = Invoke-RestMethod -Method Post -Uri "$apiBase/api/auth/login" -ContentType 'application/json' -Body $body
$env:FLYFISH_MCP_TOKEN = $login.data.token
```

- 请求体字段：`loginName`、`password`。令牌位于响应的 `data.token`。
- `FLYFISH_API_BASE` 不含 `/api/auth/login`。若用户已提供 `FLYFISH_MCP_TOKEN`，跳过登录步骤。
- 上述赋值只在当前 PowerShell 进程生效。DSH 的每次 `pwsh` 工具调用都是独立进程，不要假定变量能跨调用保留。手工直连时，把登录与后续请求放在同一次调用中，或由宿主凭据机制注入令牌。
- 登录令牌为 HS256 JWT，默认 12 小时有效；账号禁用或改密后立即失效。
- 登录令牌与 OAuth access token 都通过同一个 `Authorization: Bearer` 头提交，`/mcp` 均接受。手工登录令牌过期后返回 401，必须重新登录获取，不会自动续期。
- 开发环境用 `.\start.ps1 -Demo` 启动后，演示店家账号为 `demo_shop`，密码为 `Demo12345`。该账号只用于开发与冒烟，生产环境必须使用真实店家或管理员账号。
- 令牌等同账号身份。你不得把令牌或密码写入仓库、文档、日志、提交信息和面向用户的回复。用环境变量或宿主凭据机制传递，并在报告中省略令牌原文。

### 2.3 配置 MCP 宿主

#### 通用 MCP 客户端配置

大多数宿主使用 `mcpServers` 形态的 JSON。`type` 字段按宿主文档填写，常见值为 `http` 或 `streamable-http`。

```jsonc
{
  "mcpServers": {
    "flyfish-ttg-platform": {
      "type": "http",
      "url": "<用户提供的完整 MCP 端点 URL>",
      "headers": { "Authorization": "Bearer <token>" }
    }
  }
}
```

- 写入宿主前，必须把 `url` 替换为用户给出的完整 URL。不得保留占位符，也不得填入指南示例或资产默认值。
- 支持 OAuth 的宿主删除 `headers`，只保留 `type` 与 `url`。
- 多数 JSON 配置不会自动展开环境变量。宿主没有凭据机制时，用占位符 `<token>` 说明替换位置，并让宿主在运行时注入真实令牌。你不得把真实令牌写入配置文件、提交到仓库或共享给他人。
- 配置完成后，新会话或重载连接才会出现工具。工具名前缀由宿主决定，以宿主实际展示的名称为准。

#### DSH（DeepSeek Harness）示例

DSH 用 `@deepseek-ai/dsh-mcp-client` 插件连接外部 MCP。当前安装版本 `0.3.0-rc.5` 的配置字段如下。本示例使用手工登录令牌作为 Bearer 令牌；DSH 的 OAuth 需要凭据提供者并在 MCP 管理页显式授权，不与 `Authorization` 头混用。

1. 在工作区建一个配置包目录，例如 `dsh-flyfish-mcp/`，写入两个文件。

`package.json`：

```json
{
  "name": "@local/flyfish-mcp",
  "version": "1.0.0",
  "private": true,
  "type": "module",
  "files": ["cordis.patch.yml"],
  "dsh": { "bundle": { "patch": "./cordis.patch.yml" } }
}
```

`cordis.patch.yml`：

```yaml
- insert:
    - id: flyfish-ttg-platform-mcp
      name: '@deepseek-ai/dsh-mcp-client'
        config:
          serverName: flyfish_ttg_platform
          transport: streamable-http
          url: "<用户提供的完整 MCP 端点 URL>"
          toolLoading: on-demand
        failOnStartupError: true
        startupTimeoutMs: 30000
        headers:
          Authorization: !!js '`Bearer ${process.env.FLYFISH_MCP_TOKEN}`'
```

这两个文件是连接所需的最小配置，不含插件展示元数据。写入前必须把 `url` 替换为用户给出的完整 URL。需要插件页显示名称与图标时，按 DSH 插件规范补 `locale/`、`icon.svg` 与详情文档，或直接使用 `dsh-doc` 的 MCP 模板。

2. 你把两个文件写入工作区的独立目录后，交给用户通过 DSH「插件（Plugins）→ 添加插件（Add plugin）」安装。如果你有 `plugin_manager` 工具且有权限，可以调用 `plugin_manager({action:"install_bundle", target:"<包目录的绝对路径>"})`，并检查返回的 `application`。你不得修改用户 profile 的配置文件或启停无关插件。
3. 宿主进程必须在启动时就有环境变量 `FLYFISH_MCP_TOKEN`。`!!js` 表达式在 DSH Host 中求值；你在 shell 工具里设置的临时环境变量不会传回 Host。若 DSH 已在运行且变量未设置，请用户在宿主环境中设置后重启，再验证连接。不得把真实令牌写入配置包、对话或仓库。
4. 连接成功后，工具的公开名为 `mcp__flyfish_ttg_platform__<原始工具名>`。`toolLoading: on-demand` 让 163 个工具不全部进入每轮请求。先读系统提示中 `On-demand tools from MCP server flyfish_ttg_platform` 的清单，再调用 `mcp__flyfish_ttg_platform__load_tools`，入参示例：`{"tools":["whoami","list_my_scenarios"]}`。`tools` 只填清单中的原始工具名，不带 `mcp__flyfish_ttg_platform__` 前缀。加载成功后调用 `mcp__flyfish_ttg_platform__whoami`，入参 `{}`。加载只对当前 Agent 生效；子 Agent 必须自行加载。
5. `failOnStartupError: true` 让首次连接失败时插件激活失败。安装前先完成第 2.0 与 2.1 节。后端不可达或令牌无效时先修连接，不要反复重装。工具未出现时，检查配置包中的 URL、宿主环境变量、插件激活状态与 DSH 日志。

## 3. 直连协议：握手与自检

没有 MCP 宿主时，你可以直接发送 Streamable HTTP JSON-RPC 请求。仓库的 `tools/smoke/mcp-handshake.mjs` 是不依赖 SDK 的完整参考实现，`rpc()` 函数见该文件第 49–82 行。

### 3.1 请求顺序与请求头

1. 向用户给出的完整 MCP URL 发送 `initialize`。必须带 `Content-Type: application/json`、`Accept: application/json, text/event-stream`、`Authorization: Bearer <token>`。成功响应是 `application/json`，记录响应头 `Mcp-Session-Id`。
2. 发送 `notifications/initialized`。它是通知，不带 `id`；必须带 `Mcp-Session-Id`。
3. 发送 `tools/list` 或 `tools/call`。必须继续带 `Mcp-Session-Id`。响应通常是 `text/event-stream`。
4. 响应头不带 `charset`。必须按 UTF-8 解码响应字节。
5. 解析 `text/event-stream`：逐行取 `data:` 后的 JSON，并选择 `id` 与请求匹配的消息；首行可能为 `id:<uuid>`，跳过非 `data:` 行。解析 `application/json` 响应时按普通 JSON 处理。
6. 会话失效时，丢弃旧 `Mcp-Session-Id`，重新从 `initialize` 开始。不得在失效会话上重复发送写请求。

### 3.2 最小 JSON-RPC 报文

```jsonc
// 1. initialize（id=1）
{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"my-agent","version":"1.0"}}}

// 2. notifications/initialized（无 id）
{"jsonrpc":"2.0","method":"notifications/initialized"}

// 3. tools/list（id=2）
{"jsonrpc":"2.0","id":2,"method":"tools/list","params":{}}

// 4. tools/call 调用 whoami（id=3）
{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"whoami","arguments":{}}}
```

### 3.3 只读自检脚本（无 SDK）

把以下内容保存为临时目录下的 `mcp-agent-check.mjs` 后运行。运行前必须向用户索取完整 MCP URL 并赋给 `FLYFISH_MCP_URL`。没有现成令牌时，还必须向用户索取登录接口基址并赋给 `FLYFISH_API_BASE`，同时设置 `FLYFISH_MCP_USER` 与 `FLYFISH_MCP_PASSWORD`。这些变量必须在同一次 shell 调用中设置并运行脚本。脚本不会回退到任何默认地址。

脚本只做握手、列工具和 `whoami`，不写业务数据。检查失败时脚本抛出错误并以非零状态退出。

```js
// mcp-agent-check.mjs — Node 24，无需依赖；只读自检
const mcpUrl = process.env.FLYFISH_MCP_URL;
if (!mcpUrl) throw new Error('缺少 FLYFISH_MCP_URL：先向用户索取完整 MCP 端点 URL，再运行本脚本');
let token = process.env.FLYFISH_MCP_TOKEN;
if (!token) {
  const user = process.env.FLYFISH_MCP_USER;
  const password = process.env.FLYFISH_MCP_PASSWORD;
  if (!user || !password) {
    throw new Error('缺少凭据：设置 FLYFISH_MCP_TOKEN，或同时设置 FLYFISH_MCP_USER 与 FLYFISH_MCP_PASSWORD');
  }
  const apiBase = (process.env.FLYFISH_API_BASE ?? '').replace(/\/+$/, '');
  if (!apiBase) throw new Error('缺少 FLYFISH_API_BASE：向用户索取登录接口基址，或提供 FLYFISH_MCP_TOKEN');
  const r = await fetch(apiBase + '/api/auth/login', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ loginName: user, password }),
  });
  if (!r.ok) throw new Error(`登录失败：HTTP ${r.status} ${(await r.text()).slice(0, 200)}`);
  token = (await r.json())?.data?.token;
  if (!token) throw new Error('登录响应缺少 data.token');
}

let sessionId;
async function rpc(method, params, id) {
  const headers = {
    'Content-Type': 'application/json',
    Accept: 'application/json, text/event-stream',
    Authorization: 'Bearer ' + token,
  };
  if (sessionId) headers['Mcp-Session-Id'] = sessionId;
  const body = { jsonrpc: '2.0', method };
  if (id !== undefined) body.id = id;
  if (params !== undefined) body.params = params;

  const res = await fetch(mcpUrl, { method: 'POST', headers, body: JSON.stringify(body) });
  const sid = res.headers.get('mcp-session-id');
  if (sid) sessionId = sid;
  const text = await res.text();
  if (!res.ok) throw new Error(`HTTP ${res.status}: ${text.slice(0, 300)}`);
  if (!text.trim()) return null;
  if ((res.headers.get('content-type') || '').includes('text/event-stream')) {
    let matched;
    for (const line of text.split('\n')) {
      if (!line.startsWith('data:')) continue;
      try {
        const message = JSON.parse(line.slice(5).trim());
        if (message && (id === undefined || message.id === id)) matched = message;
      } catch { /* 跳过非 JSON 的 data 行 */ }
    }
    return matched;
  }
  return JSON.parse(text);
}

const init = await rpc('initialize', {
  protocolVersion: '2025-06-18',
  capabilities: {},
  clientInfo: { name: 'agent-check', version: '1' },
}, 1);
if (init?.error) throw new Error('initialize 失败：' + JSON.stringify(init.error));
const server = init?.result?.serverInfo;
if (server?.name !== 'flyfish-ttg-platform') throw new Error('目标不是 flyfish-ttg-platform：' + JSON.stringify(server));
await rpc('notifications/initialized');
const list = await rpc('tools/list', {}, 2);
if (list?.error) throw new Error('tools/list 失败：' + JSON.stringify(list.error));
const count = list?.result?.tools?.length ?? 0;
const who = await rpc('tools/call', { name: 'whoami', arguments: {} }, 3);
if (who?.error) throw new Error('whoami 失败：' + JSON.stringify(who.error));
const whoResult = who?.result;
const whoText = whoResult?.content?.[0]?.text;
let whoJson = null;
try { whoJson = JSON.parse(whoText ?? ''); } catch { /* 下方按错误处理 */ }
console.log(JSON.stringify({
  server: server?.name,
  tools: count,
  whoami: whoJson,
  isError: whoResult?.isError,
}, null, 2));
if (whoResult?.isError !== false) throw new Error('whoami 工具错误：' + (whoText ?? JSON.stringify(who)));
if (!whoJson?.userId) throw new Error('whoami 结果缺少 userId：' + JSON.stringify(whoJson));
if (!['SHOP', 'ADMIN'].includes(whoJson?.userType)) throw new Error('账号角色不是 SHOP 或 ADMIN：' + JSON.stringify(whoJson));
if (count !== 163) throw new Error(`工具数为 ${count}，当前版本基线为 163；核对后端版本与端点`);
console.log('OK: flyfish_ttg_platform MCP 可用');
```

预期输出（值以实际账号为准）：

```json
{
  "server": "flyfish-ttg-platform",
  "tools": 163,
  "whoami": {
    "userId": "...",
    "nickname": "...",
    "userType": "SHOP"
  },
  "isError": false
}
```

```text
OK: flyfish_ttg_platform MCP 可用
```

判定标准：

- 脚本退出码为 `0`，最后一行是 `OK: flyfish_ttg_platform MCP 可用`。
- `server` 为 `flyfish-ttg-platform`，`tools` 为 `163`（当前版本）。数量不同说明后端版本或目标端点不同，先核对版本与地址。
- `whoami` 的 `isError` 为 `false`，`userId` 非空，`userType` 为 `SHOP` 或 `ADMIN`。

### 3.4 仓库自带冒烟脚本（会写数据）

本节只用于验证本仓库的本地冒烟环境，不是接入目标环境的地址来源。只有当用户明确要求验证本仓库冒烟时，才执行本节命令。目标环境连接仍必须使用第 2.0 节向用户索取的 URL。

`tools/smoke/mcp-handshake.mjs` 会新建、修改、启停、删除业务数据，只能对隔离的冒烟后端运行。

```powershell
.\start.ps1 -Smoke -Reset
$env:BASE = 'http://localhost:9091'
node tools/smoke/mcp-handshake.mjs
```

- `-Smoke` 使用独立库 `backend/data-smoke` 与端口 `9091`；`-Reset` 会先删除该冒烟库。
- `.\start.ps1 -Smoke -Reset` 会阻塞当前终端。必须用独立终端或后台任务启动，等后端就绪后再运行脚本。
- 你不得对生产后端或用户正在使用的开发库运行写冒烟。
- 该脚本以 `demo_shop` 登录，校验 163 个工具、三类标注、只读与写入落库。退出码 `0` 表示脚本内全部检查通过。
- 当前仓库实测（2026-12-29）：该脚本退出码为 `1`，255 项通过、3 项失败。3 项失败全部来自 `bind_npc_persona`：脚本使用 `smoke-persona-<sfx>` 作为人格 ID，该值不是真实本地人格，且长度超过 32 字符。现行服务端规则要求绑定真实、启用且已同步的本地人格。该脚本当前不得作为 MCP 连接成功的判据；连接验收以第 3.3 节的自检脚本为准。是否修复该冒烟脚本，由用户另行决定。

## 4. 调用工具的规则

### 4.1 工具范围

源码目录：`backend/src/main/java/com/flyfish/prd/mcp/`。

| 源码模块 | 工具数 | 覆盖内容 |
|---|---:|---|
| `McpTools.java` | 13 | `whoami`、基础只读、发现类查询 |
| `McpCreateTools.java` | 8 | `create_*` 新建（剧本、NPC、技能、物品等） |
| `McpContentTools.java` | 45 | 剧本、独立章节、世界观、书架、分享 |
| `McpPersonaTools.java` | 7 | 人格列表、详情、新建、更新、软删除、启停、同步 |
| `McpNpcTools.java` | 25 | NPC 改卡、启停、转让、授权、复制、物品、能力、属性、人格 |
| `McpMapTools.java` | 20 | 地图、格子、落位、格增减益、固定物、站位 |
| `McpBuildingTools.java` | 12 | 建筑改、启停、转让、授权、撤回、放弃、复制、删除 |
| `McpDefinitionTools.java` | 29 | 物品、技能、天赋、增减益改、启停、定价、发放与读辅助 |
| `McpPriceAssetTools.java` | 4 | 店铺价格表、管理员选店、图片上传 |

具体工具名、描述与入参 schema 一律以 `tools/list` 的实时返回为准，不得凭本表猜工具名。

### 4.2 入参有两种形态

查看 `tools/list` 返回的 `inputSchema.required`：

- `required` 包含 `"input"`：`arguments` 必须包一层 `{"input": {...}}`。
- `required` 是具体参数名或为空：参数平铺在 `arguments` 中。

```jsonc
// 扁平形态
{"name":"whoami","arguments":{}}
{"name":"list_races","arguments":{}}
{"name":"get_scenario","arguments":{"scenarioId":"s1"}}
{"name":"enable_item","arguments":{"itemId":"i1"}}

// input 形态
{"name":"update_scenario","arguments":{"input":{"scenarioId":"s1","scenarioName":"新名称"}}}
{"name":"upsert_map_cells","arguments":{"input":{"mapId":"m1","cells":[{"rowNo":0,"colNo":0,"cellType":"GRASS"}]}}}
{"name":"upload_image","arguments":{"input":{"fileName":"cover.png","contentBase64":"iVBOR..."}}}
```

写成错误形态时，工具报错「未找到所需属性"input"」。缺少内层必填字段时，工具返回错误，不会写入半条数据。

### 4.3 结果与错误

- 工具结果在 JSON-RPC 响应的 `result.content[0].text`，内容是字符串化的 JSON。你必须对这段文本再执行 `JSON.parse` 才能读取字段。
- 成功时 `result.isError` 为 `false`。`result.isError` 为 `true` 表示工具错误，不是传输失败。
- 玩家令牌调用任意工具均返回 `isError=true`，文案含 `40300`。
- 其他业务拒绝通常只在错误文案中给出原因，不一定带业务码。你必须读取文案，不得把 `isError=true` 当成功。
- 工具没有输出 schema。不得假设失败一定伴随哪种 HTTP 状态码；以 JSON-RPC 响应与工具结果为准。

### 4.4 写操作纪律

1. 读 `tools/list` 的 `annotations` 判断风险。`readOnlyHint=true` 为只读；`readOnlyHint=false` 且 `destructiveHint=false` 为非破坏性写；`destructiveHint=true` 会改动或删除既有记录。
2. 调用 `destructiveHint=true` 的工具前，你必须先向用户确认目标记录与动作。
3. 写操作成功后，必须用对应的 `get_*` 或 `list_*` 读回真实结果；不得编造 ID。
4. 写调用超时或连接中断时，结果未确认。不得盲目重发写请求；先用 `get_*` 或 `list_*` 查真实状态。
5. 整体替换语义：`update_item`、`update_skill`、`update_talent`、`update_buff`。必须先 `get_*`，再提交完整期望状态；未传的可选字段会清空或回默认值。
6. 部分更新语义：`update_scenario`、`update_chapter`、`update_worldview`、`update_map`、`update_building`、`update_npc_character`。传 `null` 或省略表示该字段不变。
7. `upload_image` 使用 Base64 文本入参，原图不得大于 2MB；返回上传 URL 后可写入封面、立绘、图标字段。

## 5. 身份、令牌与撤销

- 工具以令牌对应账号的身份执行。权限、归属、可见性、状态机与 REST 接口共用同一套 Service。你不需要也不得在入参中伪造 `creatorId`、`userId`、`ownerId`、`fromUserId`、`status` 等身份或状态字段。
- 手工登录令牌默认 12 小时有效；过期后向用户确认的登录接口基址重新调用 `POST /api/auth/login`。账号禁用或改密会使登录令牌立即失效。
- OAuth access token 默认 15 分钟有效，refresh token 默认 30 天有效；支持 OAuth 的宿主自动续期。
- 撤销 OAuth 授权：用户在前端「我的授权」页操作，或调用 `GET /api/oauth/my-authorizations`、`POST /api/oauth/my-authorizations/{authorizationId}/revoke`、`POST /api/oauth/my-authorizations/revoke-all`。管理员可在「OAuth 客户端」页禁用客户端，禁用会解除该客户端全部用户的授权。
- 撤销后旧 OAuth 令牌访问 `/mcp` 返回 401。需要继续使用时，必须由用户重新授权。

## 6. 故障排查

| 现象 | 原因 | 你的动作 |
|---|---|---|
| 命令报缺少 `FLYFISH_MCP_URL` 或 `FLYFISH_API_BASE` | 尚未向用户取得连接信息 | 按第 2.0 节向用户询问，把用户给出的 URL 填入对应环境变量；不得自行填默认地址 |
| `ECONNREFUSED` | 后端未启动，或用户给出的地址、端口不可达 | 核对用户给出的 URL 并向用户确认目标环境；仅当用户确认目标是本机开发环境时，可用 `.\start.ps1 -Demo` 后台启动；不得自行改用其他地址或端口 |
| HTTP 401，响应带 `WWW-Authenticate` | 令牌缺失、过期、被撤销，或 OAuth 令牌的 audience 不符 | 手工方式重新登录；OAuth 方式检查宿主是否完成授权与刷新；核对 `APP_OAUTH_ISSUER` 与 `APP_OAUTH_RESOURCE` |
| OAuth 客户端报资源标识或 issuer 不匹配 | 用户给出的 URL 与服务端 `APP_OAUTH_ISSUER`、`APP_OAUTH_RESOURCE` 配置不一致（例如服务端保留默认 `localhost:8001`，而 URL 为 `127.0.0.1` 或外部域名） | 不得自行改写 URL；向用户报告不一致，由部署方同步设置 `APP_OAUTH_ISSUER`、`APP_OAUTH_RESOURCE`；经用户同意，可改用有权限账号的手工登录令牌 |
| 握手返回 4xx | 缺少 `Accept: application/json, text/event-stream`、`Content-Type` 或令牌 | 补齐请求头；先用第 2.1 节匿名探查确认端点 |
| 工具返回 `isError=true`，文案含 `40300` | 令牌属于玩家账号 | 换用店家或管理员账号；玩家不能使用 MCP |
| 工具报错 `未找到所需属性"input"` | `inputSchema.required` 含 `input`，但参数写成扁平形态 | 按第 4.2 节包一层 `{"input": {...}}` |
| 工具调用成功，但解析结果失败 | 把 `content[0].text` 当对象使用，或未解析 SSE | 先解析 SSE 的 `data:` 行；再对工具文本做 `JSON.parse` |
| DSH 工具列表中没有 `mcp__flyfish_ttg_platform__*` | 配置包中的 URL 未替换为用户给出的地址、宿主环境变量未生效、后端不可达，或插件激活失败 | 核对配置包 `url` 与用户给出的 URL 一致；请用户在 DSH Host 环境设置 `FLYFISH_MCP_TOKEN` 并重启；检查宿主日志与插件激活结果；不要反复重装 |
| DSH 只能看到 `mcp__flyfish_ttg_platform__load_tools` | 开启了 `toolLoading: on-demand`，工具尚未加载 | 用 `mcp__flyfish_ttg_platform__load_tools` 按原始工具名加载；子 Agent 必须自行加载 |
| `tools/list` 数量不是 163 | 后端版本不同，或连到了别的端点 | 核对 `serverInfo.name`、后端版本与 URL；以目标环境实际返回为准 |
| OAuth 授权失败或令牌无人认 | `APP_OAUTH_ISSUER`、`APP_OAUTH_RESOURCE` 与服务端对外地址不一致，或反向代理漏转路径 | 向用户报告，由部署方把两个变量改为与用户给出的 URL 一致的外部可访问地址；代理覆盖 `/mcp`、`/oauth2/**`、`/.well-known/**` |
| OAuth 令牌刷新失败 | 用户已撤销授权，或管理员已禁用客户端 | 请用户重新授权；或改用有权限的店家账号手工登录令牌排查 |

## 7. 依据

- [MCP 适配层](MCP适配层.md)：端点、163 个工具分类、鉴权、安全边界、调用示例与验证命令。
- [部署与启动](部署与启动.md)：启动脚本、环境变量、`APP_OAUTH_ISSUER`、`APP_OAUTH_RESOURCE`、反向代理路径。
- [接口契约](接口契约.md)：匿名可达路径与 MCP、OAuth 的接口归属。
- `backend/src/main/resources/application.yml`：端口、MCP 传输与能力开关、JWT 与 OAuth 有效期默认值。
- `backend/src/main/java/com/flyfish/prd/oauth/OAuthProperties.java`：issuer 与 resource 默认值、401 元数据地址按 issuer 拼接。
- `backend/src/main/java/com/flyfish/prd/mcp/McpTools.java`：`whoami` 返回字段与角色闸门。
- `tools/smoke/mcp-handshake.mjs`：Streamable HTTP JSON-RPC 的参考实现与 163 个工具的校验口径。
- DSH 安装包内 `@deepseek-ai/dsh-mcp-client` 的 README、`src/tool-loading.ts` 与 `dsh-doc` 技能 MCP 模板：DSH 客户端字段、工具命名与 `load_tools` 入参口径。
