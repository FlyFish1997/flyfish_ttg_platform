# MCP 适配层

> 让 AI 客户端（Claude Desktop、IDE 里的 agent、自研 MCP 宿主等）调用本系统的业务动作。
>
> **本文只写当前版本的口径与用法**，不记开发过程。演进历史见 [`批次文档/`](./批次文档/README.md)。
> 边界与安全口径的契约正本见 [接口契约.md](./接口契约.md) **§86 / §87**。

## 1. 概况

| 项 | 值 |
|---|---|
| 依赖 | `spring-ai-starter-mcp-server-webmvc`（2.0.1，随 Spring AI BOM） |
| 传输 | `STREAMABLE`（Streamable HTTP；**不是** SSE，SSE 自 Spring AI 2.0 起已弃用） |
| 端点 | `POST /mcp` |
| 工具 | **21 个** = 13 个只读（`whoami` + 3 个既有 + 9 个发现类）+ 8 个新建写入（`create_*`） |
| 鉴权 | 必须带令牌：匿名 **401**，伪造令牌 **401**，玩家令牌 **40300**（工具只对店家 / 管理员开放） |
| 身份 | 一律取**调用者令牌**，不引入服务账号（见第 5 节） |
| 写能力 | **只有新建**；改 / 删 / 启停 / 转让 / 发布 / 上架 / 分享都不开放（见第 6 节） |
| 测试 | `McpFlowTest` **13 条**端到端 + `tools/smoke/mcp-handshake.mjs` **18 项**断言（不依赖 SDK） |

## 2. 依赖与版本

```xml
<dependencyManagement>
  <dependency>
    <groupId>org.springframework.ai</groupId>
    <artifactId>spring-ai-bom</artifactId>
    <version>2.0.1</version>
    <type>pom</type><scope>import</scope>
  </dependency>
</dependencyManagement>
<dependency>
  <groupId>org.springframework.ai</groupId>
  <artifactId>spring-ai-starter-mcp-server-webmvc</artifactId>
</dependency>
```

**为什么是 webmvc 版**：本项目是 Spring MVC，不是 WebFlux。

**为什么是 `STREAMABLE`**：SSE 自 2.0.0 起弃用；`STATELESS` 在 WebMVC 下虽然也有，但**不支持回问客户端**
（elicitation / sampling），将来要用就换不回来。

**版本配套**：Spring AI 2.0.x 支持 Spring Boot 4.0.x / 4.1.x，本项目 Boot **4.1.1**。
依赖树里所有 `org.springframework:*` 只有一个版本（7.0.9）、所有 `org.springframework.boot:*` 只有 4.1.1，
MCP SDK 用 Jackson 3（`mcp-json-jackson3`），与 Boot 4 自带的一致。

## 3. 暴露了哪些工具

**21 个，分四组**：1 个身份自检（whoami）→ 3 个既有只读 → 9 个发现类只读（让客户端先拿到建内容要用的 id）→ 8 个新建写入。

### 3.1 身份自检（1 个）

| 工具 | 参数 | 说明 |
|---|---|---|
| `whoami` | 无 | 返回当前令牌所属账号：`userId` / `nickname` / `userType`。建议客户端连接后先调一次 |

**为什么需要它**：OAuth 授权时身份由**浏览器里登录的账号**决定（协议里没有「选择店家」这一步），
客户端自己看不见是哪个账号。没有这个工具，客户端只能从 `list_my_*` 返回的内容反推身份，容易把
「当前授权账号」报错——尤其在**同一台机器给多个店家轮流授权**时（客户端按 server URL 存凭据，
后授权会覆盖前授权）。

只回三个字段：登录名与令牌原文不出 MCP（登录名属于账号凭据，MCP 侧没有理由外带）。
玩家令牌调它同样得到 `40300`（与其他工具同一道闸门）。

### 3.2 既有只读（3 个）

| 工具 | 参数 | 说明 |
|---|---|---|
| `list_my_scenarios` | 无 | 当前身份创建的剧本（含状态） |
| `list_scenario_chapters` | `scenarioId` | 某剧本下的章节（**不含正文**） |
| `list_shelvable_scenarios` | 无 | 我能上架的剧本 = 自己创作的 ∪ 别人分享给我的 |

### 3.3 发现类只读（9 个）

`create_*` 依赖的 id 都要从这里拿：建章节要 `scenarioId`、建地图要 `chapterId`、建 NPC 要 `raceId`。

| 工具 | 参数 | 说明 |
|---|---|---|
| `list_my_maps` | 无 | 当前身份创建的地图 |
| `list_my_buildings` | 无 | 当前身份创建的建筑 |
| `list_my_npc_characters` | 无 | 当前身份的 **NPC 卡**（不含玩家卡） |
| `list_items` | `itemType` / `status`（均可选） | 可见的物品定义 |
| `list_skills` | `status`（可选） | 可见的技能定义 |
| `list_talents` | `status`（可选） | 可见的天赋定义 |
| `list_races` | `status`（可选） | 种族定义（含种族值） |
| `list_professions` | `status`（可选） | 职业定义 |
| `list_dicts` | `dictType`（可选） | 字典；不传类型返回分组后的全量 |

可见性 / `canManage` / 管理员判定全部按**调用者身份**算，与对应 REST 端点同源
（`CurrentUser.isShop()`、`Roles.ADMIN.equals(CurrentUser.type())`），这里不另立判据。

### 3.4 新建类写入（8 个）

**只新建**：每个工具造一条新记录，没有一个是改既有记录。参数一律不含
`creatorId` / `userId` / `ownerId` / `status` / `characterKind`——这些由服务端定。

| 工具 | 必填 / 可选 | 说明 |
|---|---|---|
| `create_scenario` | `scenarioName` / `scenarioSummary`、`worldviewId`、`coverUrl` | 新建剧本（草稿） |
| `create_scenario_chapter` | `scenarioId`、`chapterNo`、`chapterName` / `chapterContent` | 在某剧本下新建章节 |
| `create_map` | `chapterId`、`mapName`、`rowCount`、`colCount`、`mapType` / `effectDesc` | 给某章节新建地图（含格子） |
| `create_building` | `buildingName`、`cells`（每格 `rowNo`/`colNo`/`cellType` 必填）/ `buildingDesc`、`destructible`、逐格 `passable`/`moveCost`/`effectDesc`/`isEntrance` | 新建建筑形状 |
| `create_npc_character` | `characterName`、`gender`、`raceId` / `professionId`、`portraitUrl`、`background`、`level`、`professionLevel` 与五项属性 | **只建 NPC 卡**（玩家卡不开放）。批次 97 / 契约 §90.4：`level` 须 ≥ 0；五项属性合计**不得超过**额度 `10 + 5 × max(0, 等级 − 1)`（超出 → `400/40010`）；**无职业（不传 `professionId`）不得传 `professionLevel`**（`400/40000`） |
| `create_item` | `itemName`、`itemType`、`volume` / 其余 17 项（`armorPart`、`capacity`、`weaponDamage`、`effects`、`buffs` …） | 新建物品定义 |
| `create_skill` | `skillName`、`skillType`、`skillLevel` / 其余 13 项（`costPointType`、`useRange`、`effects`、`buffs` …） | 新建技能定义 |
| `create_talent` | `talentName` / 其余 5 项（`talentDesc`、`effectDesc`、`firstStrike`、`iconUrl`、`effects`） | 新建天赋定义（批次 116 / 契约 §108：没有类型 / 等级） |

入参用**专用 record**（`McpToolInputs`）而不是业务 DTO，硬约束见第 10 节。

**这一层刻意做得很薄**：每个工具都是既有 Service 的一层包装，权限、可见性、状态机一条都不在这里重写——
那套规则已有整套自动化测试盯着，在这里再实现一遍就是第二套真源，早晚漂移。

## 4. 鉴权

### 4.1 starter 自己不鉴权

**【文档】** Spring AI 官方原文：

> The starters **do not apply any authentication or authorization on their own**...
> With the default configuration the MCP endpoint (`POST /mcp` by default) **accepts all requests**,
> allowing any network-accessible client to enumerate and invoke your registered tools.

也就是：光加依赖，等于把业务动作无鉴权地敞开。

### 4.2 本项目怎么兜住的

`SecurityConfig` 里 `anyRequest().authenticated()` 本来就覆盖 `/mcp`，另外显式写了一行：

```java
.requestMatchers("/mcp", "/mcp/**").authenticated()
```

它是**冗余**的，写出来是为了让这条边界显式、能被测试盯住、也不会被人误加进 `permitAll` 名单。

| 场景 | 结果 |
|---|---|
| 匿名 `initialize` | **HTTP 401**（项目统一包装 `{"code":40100,...}`） |
| 伪造令牌 | **HTTP 401**（走 Spring Security 验签，MCP 层没有另开一条路） |
| 玩家令牌调任何工具 | `isError=true` + 文案含 `40300`（工具第一行 `assertShopRole()`） |

⚠️ **一个反直觉的点**：把 `/mcp` 改成 `permitAll`，**伪造令牌仍然会被拒**（资源服务器过滤器先拦），
但**匿名就进去了**。所以「伪造令牌被拒」这条测试照不到这个回归，必须有一条专门的匿名测试
（`McpFlowTest.anonymousCannotReachMcpEndpoint`）。

### 4.3 上线前还要补的

| 事项 | 状态 |
|---|---|
| MCP 端点只在内网 / 反代白名单后面 | **未做** |
| 工具调用的审计日志 | **未做**（只有业务日志） |
| 按令牌限流 | **未做** |
| 客户端来源校验 | **未做** |

## 5. 身份模型：以调用者令牌行事

工具里取身份用 `CurrentUser`，读的是 Spring Security 上下文——也就是调用方在 `/mcp` 上出示的那张令牌。
权限规则与 REST 完全一致：玩家调 `list_shelvable_scenarios` 拿不到东西，调 `list_my_scenarios` 只看得到自己的。

**刻意不引入服务账号**：用高权限身份代跑等于在业务规则旁边开一条后门，
而这条后门正是 MCP 最容易出的问题——**AI 客户端能做的事比调用者本人多**。

### 5.1 线程模型约束

在 `protocol=STREAMABLE` + `type=SYNC` + Servlet 线程模型下，`SecurityContextHolder` 会传播到工具调用线程，
`CurrentUser.id()` 直接可用，不需要 `TransportContextExtractor`。

⚠️ **这条结论有作用域**：换成 `type=ASYNC`、WebFlux 或别的传输方式后**必须重测**——
线程模型变了可能就拿不到。重测方法是 `node tools/smoke/mcp-handshake.mjs`。

## 6. 写操作开放到什么程度

**开放范围：只有「新建」8 项**（`create_scenario` / `create_scenario_chapter` / `create_map` /
`create_building` / `create_npc_character` / `create_item` / `create_skill` / `create_talent`）。
角色只开 NPC 卡，玩家卡不开放。**其余写操作一律不开放。**

### 6.1 为什么只开「新建」

新建是**追加语义**：写成功只多一条新记录，不改动任何既有内容，最坏结果是多出一条垃圾数据——人可以删掉。
它不会让 AI 撤销不了什么，也不会让别人的东西变样。加上入参里没有 `status` / 归属字段，
新建出来的东西必然是「当前身份私有 + 初始状态」，可见性范围天然收窄。

`destructiveHint=false` 因此是准确标注：**新建不毁既有数据**（`McpFlowTest.createToolsAreMarkedNotDestructive` 盯着这条）。

### 6.2 不开放的写操作与理由

| 动作 | 问题 |
|---|---|
| **转让** | 不可逆且即刻生效，没有二次确认 |
| **发布** | 改变对外可见性（发布前无人可见，发布后所有人可见） |
| **撤回分享** | 影响别的店家已经上架的内容 |
| **上架** | 与发布同类的对外可见性变更，且影响书架与分享链 |
| **改** | 更新是**全量替换语义**（`PUT`）：AI 漏传一个字段就等于把该字段改掉 / 清空 |
| **删** | 破坏性且不可逆；删的往往不是 AI 自己刚建的东西 |
| **启停** | 动的是状态机，一次误调就让别人的内容消失或重新可见 |

**这是产品判断，不是技术问题。** 技术通道已经跑通，开一个写工具就是加一个 `@McpTool` 方法；
但每开一个都要它自己的理由，而不是「顺手一起开」。

> **AI 中心不走 MCP**：NPC 托管的 AI 中心是外部决策服务，走项目侧的专用出站决策通道；
> 它产出的是「待审建议」，执行由项目校验并（默认）经主持人审核后落地。
> 设计正本见 [`AI托管设计.md`](./AI托管设计.md)。因此「不开放改 / 删 / 启停 / 转让 / 发布」的口径对 AI 中心继续成立。

## 7. 验证

### 7.1 自动化测试

```powershell
cd backend
mvn -B -ntp -s ../.sandbox/settings.xml test -Dtest=McpFlowTest
```

`McpFlowTest` 共 **13 条**：

| 用例 | 盯什么 |
|---|---|
| `anonymousCannotReachMcpEndpoint` | **匿名必须 401**（安全边界） |
| `forgedTokenIsRejected` | 伪造令牌也不行 |
| `authenticatedClientCanInitializeAndListTools` | 握手 + 工具清单 `hasSize(20)` + 逐个点名 12 个 `list_*` 与 8 个 `create_*` |
| `listToolsAreMarkedReadOnly` | 13 个只读工具（含 `whoami`）的 `readOnlyHint=true` |
| `createToolsAreMarkedNotDestructive` | 8 个 `create_*` 都是 `readOnlyHint=false` + `destructiveHint=false` + `idempotentHint=false` |
| `whoamiReportsTheTokenOwner` | `whoami` 三个字段与库/令牌对得上（`userId` = `T_USER.user_id`、`nickname`、`userType`） |
| `toolResultsObeyTheSameVisibilityRules` | 别人的草稿剧本，通过 MCP 也看不到 |
| `playerTokenIsRejectedByEveryReadTool` | 玩家令牌调**每一个** `list_*` → `isError=true` + `40300` |
| `playerTokenIsRejectedByEveryCreateTool` | 玩家令牌调**每一个** `create_*` → `isError=true` + `40300` |
| `shopTokenStillUsesEveryReadTool` | **正对照**：店家令牌下 13 个只读工具都正常返回 |
| `createScenarioViaMcpLandsInDatabase` | MCP 建剧本 + 章节 → 用 **REST** 读回核对名字 / `DRAFT` / `chapterNo=1` / `scenarioId` |
| `createToolsObeyTheSameBusinessRules` | 非法 `itemType` 调 `create_item` → MCP 侧被拒且**零落库**；REST 侧同入参 `code=40000` 且文案一致 |
| `createToolsRespectOwnership` | 店家 B 往店家 A 的剧本里建章节 → MCP 被拒、零落库；REST 侧是 `40302`（不是 `40300`） |

### 7.2 不依赖 SDK 的冒烟脚本

```powershell
.\start.ps1 -Demo          # 另一个窗口把后端起起来
node tools/smoke/mcp-handshake.mjs
```

它手写 Streamable-HTTP 的 JSON-RPC，不引任何 MCP 客户端 SDK，退出码 0 表示全过。
**18 项断言**（脚本里 `check(` 调用 18 处）：21 个工具都在且逐个点名 + 13 个只读工具（含 `whoami`）的只读标注 + 8 个 `create_*` 非破坏性标注 +
`whoami` 返回当前账号 + 真建一个剧本 / 章节并用 `list_my_scenarios` 读回。

**注意两种响应形状**（详见第 12 节）：`initialize` 回 `application/json`，
而 `tools/list` 与 `tools/call` 回 **`text/event-stream`**；那条流的**首行是 `id:<uuid>`**、
响应头**不带 charset**。只按 JSON 解析会静默拿到空串，按 `String` 解码会把中文读成乱码。

## 8. 已知限制

| # | 限制 |
|---|---|
| 1 | 具体的**产品客户端**（Claude Desktop / Cursor 等）内的 UI 层行为未逐个验证（配置界面能否保存自定义 header、模型是否主动调工具）；协议层已用官方 SDK 客户端验通 |
| 2 | 换 `type=ASYNC` 或 WebFlux 后 `CurrentUser` 是否还拿得到（第 5.1 节的作用域） |
| 3 | 改 / 删 / 启停类写工具未开放（第 6 节） |
| 4 | MCP 端点加固未做：内网限制、审计日志、限流（第 4.3 节） |
| 5 | 工具返回**字符串化的 JSON**，没有输出 schema（`generateOutputSchema` 没开） |
| 6 | MCP 的错误结果**不带业务码**，只有文案（第 13 节）；客户端只能按文案分支 |
| 7 | `create_*` 入参嵌套 `{"input":{…}}`，与 `list_*` 的扁平形状并存（第 11 节） |
| 8 | 手工令牌 **12 小时过期**，客户端配置是静态的（第 14.4 节）；正路是 OAuth 自动续期（第 15 节） |

## 9. 相关文件

| 路径 | 说明 |
|---|---|
| `backend/src/main/java/com/flyfish/prd/mcp/McpTools.java` | 13 个只读工具（`whoami` + 3 既有 + 9 发现）+ `assertShopRole()` |
| `backend/src/main/java/com/flyfish/prd/mcp/McpCreateTools.java` | 8 个新建类写工具（`create_*`） |
| `backend/src/main/java/com/flyfish/prd/mcp/McpToolInputs.java` | 新建工具的专用入参 record（逐组件标 `required`，见第 10 节） |
| `backend/src/test/java/com/flyfish/prd/McpFlowTest.java` | 端到端测试（13 条） |
| `tools/smoke/mcp-handshake.mjs` | 不依赖 SDK 的冒烟脚本（18 项） |
| `backend/src/main/java/com/flyfish/prd/security/SecurityConfig.java` | `/mcp` 的鉴权规则、双算法验签、`aud` 校验、吊销查库 |
| `backend/src/main/resources/application.yml` | `spring.ai.mcp.server.*`、`app.jwt.ttl-minutes`、`app.oauth.*` |

## 10. 入参 schema 的硬约束

Spring AI 2.0.1 的 MCP schema 生成器里常量 `PROPERTY_REQUIRED_BY_DEFAULT = true`：
**入参 record 的每个组件默认都是「必填」**，`tools/list` 回出来的 `inputSchema.required` 会全部列进去。
只有显式标 `@McpToolParam(description = "…", required = false)` 的组件才变成可选。

**后果**：直接拿业务 DTO 当工具入参，几乎所有可选字段都会被宣告成必填——客户端只传业务上必需的字段，
就会被 schema 校验拒掉，看起来像「工具坏了」，其实是入参契约错了。业务 DTO 还常带
`creatorId` / `status` / `ownerId` 这类不该由调用方决定的字段，暴露出去等于把身份与状态机入口交给 AI。

**本项目的规矩**：

1. 新加工具必须写**专用入参 record**（集中在 `McpToolInputs.java`），不复用业务 DTO；
2. 每个组件显式写 `required`：该填的 `true`，可缺省的 `false`。不标 = 必填，这个默认值**对本项目是反的**；
3. 嵌套 record（建筑的 `cells`、物品 / 技能的 `effects` / `buffs`）**里层组件也要逐个标**；
4. 「没传 ≠ 0」的数值一律用**包装类型**（`Integer` 而非 `int`），否则缺省会被解码成 `0`；
5. 入参 record 只放业务入参：不放 `creatorId` / `userId` / `ownerId` / `status` / `characterKind`。

## 11. 调用形状：record 入参是嵌套的

`create_*` 的 `tools/call` arguments 必须写成 **`{"input": {...}}`**，**不是扁平**。

```jsonc
// ✅ 对
{"name": "create_scenario", "arguments": {"input": {"scenarioName": "灯塔之夜"}}}

// ❌ 错：客户端侧 schema 校验当场拦下，不会执行到工具内部
{"name": "create_scenario", "arguments": {"scenarioName": "灯塔之夜"}}
```

写扁平时报的是**客户端侧入参校验失败**，不是工具内 NPE：

```
Tool (create_scenario) input validation failed: Validation failed:
  JSON schema validation errors: [: 未找到所需属性"input"]
```

把 `input` 的值写成字符串而不是对象则报：

```
JSON schema validation errors: [/input: 已找到 string，必须是 object]
```

> 真正会导致工具侧 NPE 的是另一件事：`input` 是对象但**漏了内层必填字段**（如漏 `scenarioName`），
> 这时 schema 校验能过（漏的是内层必填），才轮到工具内报错。

**为什么是 `input`**：`tools/list` 回的 `inputSchema` 是 `{"properties":{"input":{…}},"required":["input"]}`。
Spring AI 对每个方法参数取 `Parameter.getName()` 当键去 `arguments` 里查，
`McpCreateTools.createScenario(McpToolInputs.CreateScenarioInput input)` 的参数名就是 `input`
（`javac -parameters` 已开）。

**`list_*` 不同**：方法参数是扁平标量（`String status`），arguments 直接写 `{"status":"DISABLED"}`，
没有外层 `input`。两种形状并存是**参数个数决定的**，不是风格不统一。

## 12. 客户端实现的两个坑（自己写客户端时才会遇到）

### 12.1 响应不带 `charset`，按 ISO-8859-1 解码必乱码

`/mcp` 的 `tools/list` / `tools/call` 回 `text/event-stream`，但**响应头里没有 `charset`**。
按 ISO-8859-1 解码会把中文读成乱码，看起来像业务错了。

**修法**：取 `byte[]`，自己 `new String(body, StandardCharsets.UTF_8)`。

### 12.2 SSE 首行是 `id:<uuid>`，不是 `event:` / `data:`

同一条流的第一行是 **`id:<uuid>`**（Streamable HTTP 恢复用），后面才是 `event:` / `data:` 行。

**修法**：判「首字符是 `{` 才算 JSON，否则按 SSE 逐行取 `data:`」。用「是否以 `event:` / `data:` 开头」
判断响应类型会失败（报 `Unrecognized token 'id'`）。

## 13. 错误码不会出现在 MCP 的错误文案里

Spring AI 的 `createErrorMessage` 只做 `"Error invoking method: " + throwable.getMessage()`
（`createSyncErrorResult` 再拼根因 message）。工具抛 `BizException(PARAM_INVALID)` 时，
客户端只拿到业务文案，**拿不到 `40000`**。

**唯一例外**：权限闸门 `assertShopRole()` 刻意把码写进文案——`"没有权限（40300）：…"`，
所以玩家令牌被拒时客户端能读到 `40300`。这是有意为之，别把它「统一」掉。

**影响**：第三方 AI 客户端只能按**文案**分支，不能按错误码分支。若将来要按码分派，
得在 MCP 层把错误包成带码的结构化结果。

## 14. 客户端接入

### 14.1 端点与传输

端点固定 `POST http://<后端地址>:8080/mcp`（本机 `http://localhost:8080/mcp`），
传输方式必须选 **Streamable HTTP**（选成 SSE 的表现是「连上了但工具列表为空」）。

```powershell
.\start.ps1 -Demo
```

启动日志里应看到 **`Registered tools: 20`**。看不到这行就是没生效。

### 14.2 认证：两种方式，优先 OAuth

| 方式 | 客户端要填什么 | 适用 |
|---|---|---|
| **OAuth（推荐）** | **只填 URL**，其余客户端自己走（发现 → 动态注册 → 开浏览器授权 → 自动续期） | 支持 MCP 2025-06-18 Authorization 的客户端。细节见第 15 节 |
| **手工令牌** | URL + 请求头 `Authorization: Bearer <令牌>` | 老客户端、排查、CI / 冒烟脚本 |

手工令牌取自登录接口（代表该账号，所有工具按这个身份判权限）：

```powershell
# 取令牌（node fetch；PowerShell 7 下也可直接用 Invoke-RestMethod）
node -e "fetch('http://localhost:8080/api/auth/login',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({loginName:'demo_shop',password:'Demo12345'})}).then(r=>r.json()).then(j=>console.log(j.data.token))"
```

### 14.3 三种常见配置形态

**A. 通用 JSON 配置**（Claude Desktop / Cursor / Cline / Windsurf 等大多接受这一种）

```jsonc
{
  "mcpServers": {
    "flyfish-prd": {
      "type": "http",
      "url": "http://localhost:8080/mcp",
      "headers": {
        "Authorization": "Bearer <把令牌粘这里>"
      }
    }
  }
}
```

用 OAuth 的客户端通常只需要 `type` + `url`，`headers` 留空。

Claude Desktop 配置文件（Windows）：`%APPDATA%\Claude\claude_desktop_config.json`。
改完**必须完全退出再启动**（托盘也要退），它不是热加载的。

**B. 官方 Inspector 手点**（最适合先确认通不通）

```powershell
npx -y @modelcontextprotocol/inspector
```

浏览器打开它给的地址 → Transport 选 **`Streamable HTTP`** → URL 填 `http://localhost:8080/mcp` →
**Headers** 里加 `Authorization: Bearer <令牌>` → Connect → `List Tools` 应看到 21 个。

**C. 命令行一次跑完**（脚本化 / CI）

```powershell
$tok = '<令牌>'
npx -y @modelcontextprotocol/inspector --cli --transport http `
  --server-url http://localhost:8080/mcp `
  --header "Authorization: Bearer $tok" `
  --method tools/list
```

### 14.4 手工令牌 12 小时过期

`app.jwt.ttl-minutes: 720`。客户端配置是**静态**的，令牌一过期，所有工具调用立刻变 401，
客户端通常只报一句含糊的连接失败。

| 做法 | 适用 |
|---|---|
| 过期后重新取令牌、改配置、重启客户端 | 临时调试 |
| 调大 `app.jwt.ttl-minutes` 后再启动 | 长期自用（令牌越长越不该外泄） |
| **改用 OAuth 自动授权** | **对外使用的正路**（第 15 节） |

### 14.5 调用形状速查

```jsonc
// 只读：参数是扁平的
{"name": "list_races", "arguments": {}}
{"name": "list_items", "arguments": {"status": "DISABLED"}}

// 新建：必须包一层 input
{"name": "create_scenario", "arguments": {"input": {"scenarioName": "灯塔之夜"}}}
```

写错时客户端会当场报 schema 校验失败，不会静默：`未找到所需属性"input"`
或 `/input: 已找到 string，必须是 object`。完整说明见第 11 节。

### 14.6 第一次接入的验收顺序

0. `whoami` —— 先确认「这枚令牌是谁的」（`nickname` / `userType`）；账号不对就先解除授权、换账号重来；
1. `list_races` —— 无参、只读，通了说明令牌与传输都对；
2. `list_my_scenarios` —— 确认身份映射正确（看到的是自己的剧本）；
3. `create_scenario` —— 传 `{"input":{"scenarioName":"测试"}}`，确认写能力；
4. `list_my_scenarios` —— 读回上一步建的剧本，确认真的落库。

四步都过再让 AI 接手。AI 客户端不会自己按这个顺序试，可能一上来就调错形状。

### 14.7 故障对照

| 现象 | 原因 | 对应节 |
|---|---|---|
| 客户端连不上 / 401 | 没带令牌，或令牌已过期 | 14.2 / 14.4 |
| 看到的内容是别人的 / 建的东西不在自己名下 | 授权账号不对（浏览器里登的是另一个账号）→ 调 `whoami` 确认，解除授权后用正确账号重新授权 | 3.1 / 14.2 / 15.2 |
| 连上了但工具列表是空 | 传输类型选错（选成 SSE） | 14.1 |
| `未找到所需属性"input"` | `create_*` 参数写成扁平 | 11 / 14.5 |
| `/input: 已找到 string，必须是 object` | `input` 的值当成了字符串 | 11 / 14.5 |
| 工具调用报 `40300` | 用的是玩家令牌（工具只对店家 / 管理员开放） | 4.2 / 6 |
| 报「只能修改自己创建的内容」 | 往别人的内容里建子项（`40302`） | 13 |
| 中文返回乱码 | 客户端按 ISO-8859-1 解码了 | 12.1 |

## 15. OAuth 接入方式

手工令牌是**兜底**：取一枚 JWT 粘进配置，12 小时后重来。OAuth 是**正路**：
客户端自己走授权流程拿令牌并自动续期。两种方式并存（手工令牌没被删，前端与 `/api/auth/login` 一字未改）。

### 15.1 客户端侧不需要手工做任何事

符合 MCP 2025-06-18 Authorization 章的客户端自己完成整条链：

1. 无令牌请求 `/mcp` → **401**，响应头带
   `WWW-Authenticate: Bearer resource_metadata="http://localhost:8080/.well-known/oauth-protected-resource/mcp"`
   （带资源路径的是 RFC 9728 §3.1 的**规范地址**；根形式 `…/oauth-protected-resource` 同样可读，两份内容逐字段一致）
2. 读该元数据 → 拿到 `authorization_servers` 与 `scopes_supported`
3. 读 `/.well-known/oauth-authorization-server`（RFC 8414）→ 拿到各端点地址与 `token_endpoint_auth_methods_supported`（**含 `none`**，MCP 注册成公钥客户端）
4. `POST /oauth2/register` 动态注册，拿到 `client_id`（RFC 7591，无需人工建客户端）；**可以带 `scope`**（官方 SDK 会带），服务端落库时归一化为 `mcp`
5. 打开浏览器 → `/oauth2/authorize`（**强制 PKCE**）→ 用户在同意页点「同意」
6. 换到 access token（**15 分钟**）+ refresh token（**30 天**）
7. 之后自动用 refresh 续期；解除授权后立刻失效

### 15.2 用户要做的只有两件

| 场景 | 动作 |
|---|---|
| 第一次接入 | 在浏览器里**登录并点「同意」**（OAuth 的意义：不让客户端接触密码） |
| 想撤销某个客户端的访问 | 「我的授权」页 →「解除授权」；管理员可在「OAuth 客户端」页禁用整个客户端 |

> 「我的授权」只对**店家 / 管理员**开放：MCP 工具只给他们用，玩家没有「授权」这回事。

### 15.3 安全边界

| 项 | 口径 |
|---|---|
| 令牌存储 | 服务端**只存 SHA-256 摘要**，不存原文——库被读走也无法冒用 |
| 签名算法 | OAuth access token = **RS256**（公钥经 `/oauth2/jwks` 公开）；登录令牌仍是 **HS256** |
| 签名密钥 | 启动时生成、进程内持有、**不落盘**：重启后重启前签发的 access token 验签失败（最多 15 分钟内的事，客户端用 refresh 换新的即可） |
| 解除授权粒度 | 到「授权」=「一个用户 × 一个客户端」，不提供「撤销单枚令牌」 |
| 留痕 | 同意 / 用户解除 / 管理员解除 / 客户端被禁用四种动作都留痕（操作人、IP、UA、连带吊销令牌数）；**只增不改不删** |
| 动态注册 | 开放（RFC 7591）。这是**有意**的：MCP 客户端无法预知本服务器地址，不开放就得让用户手工填 `client_id`。风险由「授权时必须用户点同意」与「管理员可禁用客户端」兜住 |
| 玩家账号 | 同意页对玩家显示「无法授权」；REST 授权管理端点对玩家 `40300`；即使拿到令牌，每个工具也会 `40300` |

### 15.4 什么时候还用 14 节的手工令牌

- 排查时想绕开浏览器流程直接打 `/mcp`
- 客户端不支持 MCP 的 OAuth 发现流程（老客户端）
- CI / 脚本里跑冒烟（`tools/smoke/mcp-handshake.mjs` 就是这条）

> ⚠️ 手工令牌与 OAuth 令牌**都能过 `/mcp`**，但吊销路径不同：手工令牌靠改密 / 禁用账号（`ver` 机制），
> OAuth 令牌靠解除授权（查 `T_OAUTH_TOKEN`）。排查「令牌突然失效」先分清是哪种。

## 16. 给客户端模型的提示词（通用，不绑定某个具体产品）

客户端**不一定是 Claude Desktop**：任何支持 MCP 的宿主（Cursor、Cline、Windsurf、自研 agent、
Inspector 之类）都能接。**宿主只负责转发工具调用**，它是否会用对工具，取决于你给它的一段说明。
本节的提示词就是这段说明。

### 16.1 通用提示词（复制进宿主的「系统提示 / 自定义指令 / 项目说明」）

> 粘贴位置因产品而异：有的叫 custom instructions，有的叫 system prompt，有的读项目里的
> `AGENTS.md` / `CLAUDE.md`。**无论哪个入口，内容都用下面这一段**——它不依赖具体产品。

```text
你是「flyfish_prd」战棋桌游跑团系统的内容助手。你通过 MCP 工具操作用户账号下的内容库。
所有工具只对店家账号（含管理员）开放。

【一、调用形状】
- list_* 的参数是扁平的：{"status":"ENABLED"}
- create_* 的参数必须包一层 input：{"input":{"scenarioName":"灯塔之夜"}}
  写成扁平会被客户端当场拒：未找到所需属性"input"。这是形状问题，不是服务端坏了。

【二、先读后写，不要编 ID】
建内容前先用 list_* 拿真实 ID：
- 建章节 → scenarioId 来自 list_my_scenarios
- 建地图 → chapterId 来自 list_scenario_chapters
- 建 NPC → raceId 来自 list_races；professionId（可选）来自 list_professions
- 枚举码值 → list_dicts（ITEM_TYPE / SKILL_TYPE / TALENT_TYPE / MAP_TYPE / MAP_CELL_TYPE / GENDER / CHAR_ATTR 等）
任何 ID 都必须来自工具返回；查不到就停下来问用户，不要造。
需要确认「我是谁」时调 whoami（userId / nickname / userType）；建议连接后先调一次，把账号报给用户确认。

【三、能做什么 / 不能做什么】
能新建：剧本、章节、地图、建筑、NPC 角色卡、物品、技能、天赋。
不能：修改、删除、启用/停用、发布、上架、分享；也不能建玩家角色卡。
用户要求这些时，直接说「当前 MCP 只开放新建」，不要假装已经改好。

【四、必填字段】
create_scenario：scenarioName
create_scenario_chapter：scenarioId、chapterNo、chapterName
create_map：chapterId、mapName、rowCount、colCount、mapType
create_building：buildingName、cells（每格 rowNo / colNo / cellType）
create_npc_character：characterName、gender、raceId
create_item：itemName、itemType、volume
create_skill：skillName、skillType、skillLevel
create_talent：talentName
其余字段可选。不要传 creatorId / userId / ownerId / status / characterKind（由服务端定）。

【四之二、create_npc_character 的数值口径】（批次 97 / 契约 §90.4）
level 必须 ≥ 0（为负 → 40000）。
五项属性要传就五项一起传；合计不得超过额度 10 + 5 × max(0, 等级 − 1)（等级不传按 0 → 额度 10），
超出 → 400/40010。少于额度是允许的（后端宽松，界面才会要求刚好用完）。
professionLevel 只有传了 professionId 时才能传（无职业给职业等级 → 400/40000）。

【五、写完要读回】
每次 create_* 成功后，用对应的 list_* 读一遍，把返回的**真实 ID 与名称**报给用户。
失败时错误文案通常只有中文原因、没有业务码（唯一例外见下）。

【六、看到 40300 就停】
工具返回含「没有权限（40300）」= 当前账号是玩家，不是店家。
告诉用户「MCP 只对店家账号开放」，不要换别的工具硬试。

【七、内容语言】
名称、简介、正文、说明一律用中文。枚举码值必须是字典里的码（如 FLOOR / WALL、ACTIVE / PASSIVE），
不要自造码值。
```

### 16.2 连接配置（提示词之外，宿主里必须填对的两项）

| 项 | 值 |
|---|---|
| URL | `http://<后端地址>:8080/mcp`（本机 `http://localhost:8080/mcp`） |
| Transport | **Streamable HTTP**（不是 SSE；选错的表现是「连上了但工具列表为空」） |
| 认证（正路） | 支持 MCP OAuth 的宿主**只填 URL**：首次调用会 401 → 读 `/.well-known/oauth-protected-resource` → 自动注册 → 开浏览器让你登录并点「同意」（见第 15 节） |
| 认证（兜底） | 老客户端 / 排查：手工填头 `Authorization: Bearer <JWT>`，取自 `POST /api/auth/login`。**12 小时过期**，过期后所有调用变 401（见 14.2 / 14.4） |

### 16.3 第一次接入的验收顺序

宿主里先让模型按这个顺序做，都过再交给它自由发挥：

0. `whoami` → 返回的 `nickname` 就是你打算用的那个店家账号；不对就先换账号重新授权；
1. `list_races`（无参、只读）→ 能返回种族列表 = 令牌与传输都对；
2. `list_my_scenarios` → 看到的是你自己的剧本 = 身份映射正确；
3. `create_scenario`，参数 `{"input":{"scenarioName":"MCP 测试"}}` → 返回 `scenarioId` = 写能力通；
4. `list_my_scenarios` → 能读到刚建的剧本 = 写入真的落库。

### 16.4 精简版（宿主上下文很小、塞不下 16.1 时用）

```text
用 MCP 操作 flyfish_prd 内容库（仅店家账号）。连接后先调 whoami 确认当前账号。
create_* 参数必须包一层 input，例如 {"input":{"scenarioName":"..."}}；list_* 参数是扁平的。
建东西前先用 list_* 拿真实 ID（章节要 scenarioId、地图要 chapterId、NPC 要 raceId），不要编 ID。
只能新建（剧本/章节/地图/建筑/NPC/物品/技能/天赋），不能改 / 删 / 发布 / 上架 / 分享。
写完用 list_* 读回，把真实 ID 报给我。看到「40300」就停，说明账号不是店家。
```

### 16.5 常见故障 → 提示词里对应的那条

| 现象 | 提示词里的对应条 | 根因（本文档） |
|---|---|---|
| `未找到所需属性"input"` | 一 | 第 11 节（`create_*` 嵌套形状） |
| `/input: 已找到 string，必须是 object` | 一 | 第 11 节 |
| 工具调用报「没有权限（40300）」 | 六 | 4.2 / 6（工具只对店家开放） |
| 客户端连上了但工具列表为空 | 16.2 Transport 选错 | 14.1 |
| 调用突然全 401 | 16.2 令牌 12 小时过期 | 14.4 |
| AI 编了一个查不到的 ID | 二 | 14.6（AI 不会自己按顺序试） |
| 内容是别人的 / 建的东西不在自己名下 | 二（whoami 那句） | 3.1 / 14.2（授权账号不对） |
| 中文结果乱码 | （客户端实现问题） | 12.1（响应头无 `charset`） |
