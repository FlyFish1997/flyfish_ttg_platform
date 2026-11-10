# MCP 适配层

> 让 AI 客户端（Claude Desktop、IDE 里的 agent 等）能调用本系统的业务动作。
>
> 本文的每条结论都标了来源：**【实测】**＝本机跑出来的，**【文档】**＝官方文档原文，**【未验证】**＝没测过。

## 1. 现状

| 项 | 状态 |
|---|---|
| 依赖 | **已接入**，`spring-ai-starter-mcp-server-webmvc` 2.0.1 |
| 协议 | `STREAMABLE`（WebMVC） |
| 端点 | `POST /mcp` |
| 工具 | **20 个** = **12 个只读**（3 个既有 + 9 个发现）+ **8 个新建写入**（2026-11-09 用户拍板开放「新建」，其余写操作仍不开放，理由见第 6 节） |
| 鉴权 | **必须带令牌**；匿名实测 401 |
| 测试 | **12 条端到端**（`McpFlowTest`，本轮由 5 条扩到 12 条）+ 一个不依赖 SDK 的冒烟脚本（**17 项**断言，原 9 项）；用例名清单见第 7 节 |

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

**为什么选 webmvc 版**：本项目就是 Spring MVC，不是 WebFlux。

**为什么选 `STREAMABLE`**：
- 官方文档明确 SSE 自 2.0.0 起**已弃用**；
- `STATELESS` 虽在 WebMVC 里也有（`WebMvcStatelessServerTransport`），但它**不支持回问客户端**（elicitation / sampling），将来要用就换不回来。

**【文档】** Spring AI 官方 getting-started 页原话：*Spring AI 2.0.x supports Spring Boot 4.0.x and 4.1.x*。
本项目是 Boot **4.1.1**，正中。

**【实测】** 在 `parent = spring-boot-starter-parent:4.1.1` 下解析依赖树：BUILD SUCCESS。
所有 `org.springframework:*` 只有 **7.0.9** 一个版本、所有 `org.springframework.boot:*` 只有 **4.1.1** 一个版本——没有版本打架。
MCP SDK 用的是 **Jackson 3**（`mcp-json-jackson3`），与 Boot 4 自带的一致。

## 3. 暴露了哪些工具

**20 个，分三组**：3 个既有只读 → 9 个新增的「发现类」只读（让客户端先拿到建内容要用的 id）→ 8 个新增的「新建类」写入（2026-11-09 开放）。

### 3.1 既有只读（3 个）

| 工具 | 参数 | 说明 | 复用的 Service |
|---|---|---|---|
| `list_my_scenarios` | 无 | 当前身份创建的剧本（含状态） | `ScenarioService.listMine` |
| `list_scenario_chapters` | `scenarioId` | 某剧本下的章节（**不含正文**） | `ChapterService.listVisibleByScenario` |
| `list_shelvable_scenarios` | 无 | 我能上架的剧本 = 自己创作的 ∪ 别人分享给我的 | `BookshelfService.listShelvable` |

### 3.2 新增·发现类只读（9 个）

没有这 9 个，`create_*` 就是不可用的——建章节要 `scenarioId`、建地图要 `chapterId`、建 NPC 要 `raceId`，客户端必须先有办法读到这些 id。

| 工具 | 参数 | 说明 | 复用的 Service |
|---|---|---|---|
| `list_my_maps` | 无 | 当前身份创建的地图 | `MapService.listMine` |
| `list_my_buildings` | 无 | 当前身份创建的建筑 | `BuildingService.listMine` |
| `list_my_npc_characters` | 无 | 当前身份的 **NPC 卡**（不含玩家卡） | `CharacterService.listMine` |
| `list_items` | `itemType` / `status`（均可选） | 可见的物品定义 | `ItemService.list` |
| `list_skills` | `status`（可选） | 可见的技能定义 | `SkillService.list` |
| `list_talents` | `status`（可选） | 可见的天赋定义 | `TalentService.list` |
| `list_races` | `status`（可选） | 种族定义（含种族值） | `RaceService.list` |
| `list_professions` | `status`（可选） | 职业定义 | `ProfessionService.list` |
| `list_dicts` | `dictType`（可选） | 字典；不传类型返回分组后的全量 | `DictService.listGrouped` / `listByType` |

可见性 / `canManage` / 管理员判定全部按**调用者身份**算，实参与对应 Controller 同源（`CurrentUser.isShop()`、`Roles.ADMIN.equals(CurrentUser.type())`），不在这里另立判据。

### 3.3 新增·新建类写入（8 个）

**只新建**。每个工具都是「造一条新记录」，没有一个是改既有记录。参数一律不含 `creatorId` / `userId` / `ownerId` / `status` / `characterKind`——这些由服务端定。

| 工具 | 参数（必填 / 可选） | 说明 | 复用的 Service |
|---|---|---|---|
| `create_scenario` | `scenarioName` / `scenarioSummary`、`worldviewId`、`coverUrl` | 新建剧本（草稿） | `ScenarioService.create` |
| `create_scenario_chapter` | `scenarioId`、`chapterNo`、`chapterName` / `chapterContent` | 在某剧本下新建章节 | `ChapterService.create` |
| `create_map` | `chapterId`、`mapName`、`rowCount`、`colCount`、`mapType` / `effectDesc` | 给某章节新建地图（含格子） | `MapService.create` |
| `create_building` | `buildingName`、`cells`（每格 `rowNo`/`colNo`/`cellType` 必填）/ `buildingDesc`、`destructible`、逐格 `passable`/`moveCost`/`effectDesc`/`isEntrance` | 新建建筑形状 | `BuildingService.create` |
| `create_npc_character` | `characterName`、`gender`、`raceId` / `professionId`、`portraitUrl`、`background`、`level` 与五项属性 | **只建 NPC 卡**（玩家卡不开放） | `CharacterService.create` |
| `create_item` | `itemName`、`itemType`、`volume` / 其余 17 项（`armorPart`、`capacity`、`weaponDamage`、`effects`、`buffs` …） | 新建物品定义 | `ItemService.create` |
| `create_skill` | `skillName`、`skillType`、`skillLevel` / 其余 13 项（`costPointType`、`useRange`、`effects`、`buffs` …） | 新建技能定义 | `SkillService.create` |
| `create_talent` | `talentName`、`talentType`、`talentLevel` / 其余 5 项（`effectDesc`、`firstStrike`、`iconUrl`、`effects`） | 新建天赋定义 | `TalentService.create` |

入参用**专用 record**（`McpToolInputs`）而不是直接复用业务 DTO，原因见**第 10 节**——这是本轮踩出来的硬约束，不是风格选择。

**这一层刻意做得很薄**：每个工具都是既有 Service 的一层包装，权限、可见性、状态机一条都不在这里重写。
理由：那套规则已经有**整套自动化测试**盯着（写这节时是 167 条，现随表增加而变多），
在这里再实现一遍就是第二套真源，早晚漂移。

## 4. 安全（这一节最要紧）

### 4.1 starter 自己不鉴权

**【文档】** 官方原文：

> The starters **do not apply any authentication or authorization on their own**...
> With the default configuration the MCP endpoint (`POST /mcp` by default) **accepts all requests**,
> allowing any network-accessible client to enumerate and invoke your registered tools.

也就是说：**光加依赖，等于把业务动作无鉴权地敞开**。

### 4.2 本项目怎么兜住的

`SecurityConfig` 里 `anyRequest().authenticated()` 本来就覆盖了 `/mcp`，
所以它默认就是受保护的。**但我还是显式写了一行**：

```java
.requestMatchers("/mcp", "/mcp/**").authenticated()
```

它是**冗余**的，写出来是为了：让这条边界**显式**、能被测试盯住、也不会被人误加进上面的 `permitAll` 名单。

**【实测】** 匿名 `initialize` → **HTTP 401**，响应体是项目统一的 `{"code":40100,...}` 包装。
伪造令牌同样 401（走的是 Spring Security 那套验签，MCP 层没有另开一条路）。

⚠️ **注意一个反直觉的点**：把 `/mcp` 改成 `permitAll`，**伪造令牌仍然会被拒**（资源服务器的过滤器先拦），
但**匿名就进去了**。所以「伪造令牌被拒」这条测试**照不到**这个回归——必须有一条专门的匿名测试。
这正是 `McpFlowTest.anonymousCannotReachMcpEndpoint` 存在的理由（见第 7 节的反向验证）。

### 4.3 上线前还要补的

| 事项 | 状态 |
|---|---|
| MCP 端点只在内网 / 反代白名单后面 | **未做** |
| 工具调用的审计日志 | **未做**（现在只有业务日志） |
| 按令牌限流 | **未做** |
| 客户端来源校验 | **未做** |

## 5. 身份模型：以**调用者令牌**行事

工具里取身份用 `CurrentUser`，读的是 Spring Security 上下文——也就是调用方在 `/mcp` 上出示的那张令牌。
所以**权限规则与 REST 接口完全一致**：玩家调 `list_shelvable_scenarios` 拿不到东西，调 `list_my_scenarios` 只看得到自己的。

**刻意不引入服务账号**：用一个高权限身份代跑，等于在业务规则旁边开一条后门，
而这条后门正是 MCP 最容易出的问题——**AI 客户端能做的事比调用者本人多**。

### 5.1 一个**实测**出来的结论

官方文档推荐用 `TransportContextExtractor` 把 `Authorization` 头捞进 `McpTransportContext`，
工具里再取出来。**本项目实测不需要**——

**【实测】** 在 `protocol=STREAMABLE`、`type=SYNC`、Servlet 线程模型下，
`SecurityContextHolder` **确实传播到了工具调用线程**，`CurrentUser.id()` 直接可用。
带令牌调用 `list_my_scenarios` 拿到了正确的结果。

> ⚠️ **这条结论是有作用域的**：它成立于当前这套配置（SYNC + WebMVC + Streamable）。
> 若将来改成 `type=ASYNC`、换 WebFlux、或换传输方式，**必须重测**——
> 那时线程模型变了，`SecurityContextHolder` 可能拿不到。
> 重测方法就是 `node tools/smoke/mcp-handshake.mjs`。

## 6. 写操作开放到什么程度

**2026-11-09 用户拍板：开放「新建」8 项**（`create_scenario` / `create_scenario_chapter` / `create_map` /
`create_building` / `create_npc_character` / `create_item` / `create_skill` / `create_talent`），
用户原话范围是「新建章节、剧本、地图、建筑、角色、物品、技能、天赋」。**角色只开 NPC 卡**，玩家卡不开放。
**其余写操作一律不开放。**

### 6.1 开「新建」的理由

新建是**追加语义**：写成功只多一条新记录，不改动任何既有内容，最坏结果是多出一条垃圾数据——人可以删掉。
它不会让 AI 撤销不了什么，也不会让别人的东西变样。加上**入参里没有 `status` / 归属字段**，
新建出来的东西必然是「当前身份私有 + 初始状态」，可见性范围天然收窄。

`destructiveHint=false` 因此不是"忘了标"：**新建不毁既有数据**（第 7 节有专门用例盯这条标注）。

### 6.2 仍然不开放的写操作

| 动作 | 问题 |
|---|---|
| **转让** | **不可逆**且即刻生效（Q-54），没有任何二次确认 |
| **发布** | 改变对外可见性（Q-53 之前没人看得到，之后所有人看得到） |
| **撤回分享** | 影响别的店家已经上架的内容（Q-59 尚未定） |
| **上架** | 与发布同类的对外可见性变更，且影响书架与分享链 |
| **改** | 更新走的是**全量替换语义**（`PUT`）：AI 只要漏传一个字段，就等于把该字段改掉/清空，既有内容被悄悄覆盖 |
| **删** | 破坏性且不可逆；删的往往不是 AI 自己刚建的东西 |
| **启停** | 动的是**状态机**（如启用/停用定义、是否可购买），一次误调就让别人的内容消失或重新可见 |

**这几条该不该让 AI 直接调，是产品判断，不是技术问题。** 技术通道已经跑通，开一个写工具就是加一个 `@McpTool` 方法；
但每开一个就要它自己的理由，而不是"顺手一起开"。

> **AI 中心不走 MCP**（2026-10-17 口径）：NPC 托管的 AI 中心是一个**外部决策服务**，走项目侧的**专用出站决策通道**；
> 它产出的是「待审建议」，执行由项目校验并（默认）经主持人审核后落地。设计正本见 [`AI托管设计.md`](./AI托管设计.md)，
> 待办 **D28**。因此「不开放改 / 删 / 启停 / 转让 / 发布」的口径对 AI 中心**继续成立**，不需要为它开写工具。

## 7. 怎么验

### 7.1 自动化测试

```powershell
mvn -s .sandbox/settings.xml -f backend/pom.xml test
```

`McpFlowTest` 现共 **12 条**（原 5 条 + 本轮新增/改写 7 条）：

| 用例 | 盯什么 |
|---|---|
| `anonymousCannotReachMcpEndpoint` | **匿名必须 401**（安全边界） |
| `forgedTokenIsRejected` | 伪造令牌也不行 |
| `authenticatedClientCanInitializeAndListTools` | 握手 + 工具清单 `hasSize(20)` + 逐个点名 12 个 `list_*` 与 8 个 `create_*` |
| `listToolsAreMarkedReadOnly` | 拆自原 `readOnlyToolsAreMarkedReadOnly`：只对 12 个 `list_*` 断言 `readOnlyHint=true` |
| `createToolsAreMarkedNotDestructive` | **核心**：8 个 `create_*` 都是 `readOnlyHint=false` + `destructiveHint=false` + `idempotentHint=false`——把「新建不毁数据」的标注钉住 |
| `toolResultsObeyTheSameVisibilityRules` | 别人的草稿剧本，通过 MCP 也看不到 |
| `playerTokenIsRejectedByEveryReadTool` | 玩家令牌调**每一个** `list_*` → `isError=true` + `40300`（覆盖 12 个） |
| `playerTokenIsRejectedByEveryCreateTool` | 玩家令牌调**每一个** `create_*` → `isError=true` + `40300`（覆盖 8 个） |
| `shopTokenStillUsesEveryReadTool` | **正对照**：同一个招呼下 12 个 `list_*` 都正常返回（否则「玩家被拒」可能只是工具坏了） |
| `createScenarioViaMcpLandsInDatabase` | **核心**：MCP 建剧本 + 章节 → 再用 **REST** 读回核对名字 / `DRAFT` / `chapterNo=1` / `scenarioId`——「MCP 与 REST 是同一份数据」的直接证据 |
| `createToolsObeyTheSameBusinessRules` | 非法 `itemType` 调 `create_item` → MCP 侧被拒且**零落库**；**REST 侧同一个入参的 `code` 确实是 `40000`**，且 MCP 文案包含 REST 那句 `message`（见第 13 节为何不在 MCP 侧断言码） |
| `createToolsRespectOwnership` | 店家 B 往店家 A 的剧本里建章节 → MCP 被拒、零落库；**REST 侧同一个越权是 `40302`（`NOT_OWNER`）而不是 `40300`**，且两边 `message` 一致 |

### 7.2 不依赖 SDK 的冒烟脚本

```powershell
.\start.ps1 -Demo          # 另开一个窗口把后端起起来
node tools/smoke/mcp-handshake.mjs
```

它手写 Streamable-HTTP 的 JSON-RPC，**不引任何 MCP 客户端 SDK**，退出码 0 表示全过。
原有 9 项断言，本轮扩充为 **17 项**：「20 个工具都在且逐个点名 + 12 个 `list_*` 只读 + 8 个 `create_*` 非破坏性 +
真建一个剧本/章节并用 `list_my_scenarios` 读回」。

**注意两个坑**（都实测过，见第 12 节）：同一个端点有**两种响应形状**——
`initialize` 回 `application/json`，而 `tools/list` 与 `tools/call` 回 **`text/event-stream`**；
而且那条流的**首行是 `id:<uuid>`**、响应头**不带 charset**。只按 JSON 解析会静默拿到空串，
按 `String` 解码会把中文读成乱码。测试与脚本里都做了兼容。

### 7.3 反向验证（本轮实际做过）

| 注入 | 结果 |
|---|---|
| 把 `/mcp` 加进 `permitAll` 名单 | `anonymousCannotReachMcpEndpoint` **红** |
| 去掉 `@McpTool.McpAnnotations(readOnlyHint=…)` | 只读标注用例 **红**（默认变成 `destructiveHint=true`） |
| 把 `create_*` 的 `destructiveHint` 改成 `true` | `createToolsAreMarkedNotDestructive` **红** |
| 还原 | **见验收单读数**（本文件不复述未经复跑的绿数） |

## 8. 尚未验证 / 待办

| # | 事项 |
|---|---|
| ~~1~~ | ~~真实 MCP 客户端接进来没验过~~ → **2026-11-09 已验证**：用 **MCP 官方 SDK 客户端**（`@modelcontextprotocol/sdk` 1.32.2，`StreamableHTTPClientTransport`，与 Claude Desktop / IDE agent 同一套实现）连真实后端，**14/14 通过**：`tools/list` 拿到 20 个工具、标注正确，`tools/call` 完成 `list_races` → `create_scenario` → `create_scenario_chapter` → `list_my_scenarios` 全链路。**仍未验**：具体的 Claude Desktop / Cursor 等**产品客户端**内的 UI 层行为（配置界面能否保存自定义 header、AI 会不会主动调工具）。接入步骤见第 14 节 |
| 2 | 换 `type=ASYNC` 或 WebFlux 后，`CurrentUser` 是否还拿得到（第 5.1 节的作用域） |
| 3 | **改 / 删 / 启停类写工具是否开放**（新建已开放，2026-11-09；其余仍不开放，见第 6 节） |
| 4 | MCP 端点的加固：内网限制、审计日志、限流（第 4.3 节） |
| 5 | 工具返回的是**字符串化的 JSON**。对 AI 来说够用，但没有输出 schema（`generateOutputSchema` 没开） |
| 6 | **MCP 的错误结果不带业务码**（只有文案，见第 13 节）。第三方 AI 客户端只能按文案分支，不能按码分派 |
| 7 | `create_*` 的入参是嵌套的 `{"input":{…}}`（见第 11 节），与 `list_*` 的扁平形状并存 |
| 8 | **令牌 12 小时后过期，客户端配置是静态的**（见第 14.4 节）——必须手工换令牌，否则会突然 401 |

## 9. 相关文件

| 路径 | 说明 |
|---|---|
| `backend/src/main/java/com/flyfish/prd/mcp/McpTools.java` | 12 个只读工具（3 既有 + 9 发现） |
| `backend/src/main/java/com/flyfish/prd/mcp/McpCreateTools.java` | 8 个新建类写工具（`create_*`） |
| `backend/src/main/java/com/flyfish/prd/mcp/McpToolInputs.java` | 新建工具的**专用入参 record**（逐组件标 `required`，见第 10 节） |
| `backend/src/test/java/com/flyfish/prd/McpFlowTest.java` | 端到端测试（既有 5 条 + 本轮扩充，条数见验收单） |
| `tools/smoke/mcp-handshake.mjs` | 不依赖 SDK 的冒烟脚本 |
| `backend/src/main/java/com/flyfish/prd/security/SecurityConfig.java` | `/mcp` 的放行规则 |
| `backend/src/main/resources/application.yml` | `spring.ai.mcp.server.*` |

## 10. 入参 schema 的一个硬约束

**【实测】** Spring AI **2.0.1** 的 MCP schema 生成器里，常量 `PROPERTY_REQUIRED_BY_DEFAULT = true`——
也就是说：**入参 record 的每一个组件默认都是「必填」**，`tools/list` 回出来的 `inputSchema.required` 会把它全列进去。
只有显式标了 `@McpToolParam(description = "…", required = false)` 的组件才会变成可选。

**后果（不说就必踩）**：直接拿业务 DTO 当工具入参，几乎所有可选字段都会被宣告成必填——
客户端（或 AI）只传业务上真正必需的那两三个字段，就会被 schema 校验拒掉，看起来像"工具坏了"，其实是入参契约错了。
而且业务 DTO 常带 `creatorId` / `status` / `ownerId` 这类**不该由调用方决定**的字段，
把它们暴露成工具参数，等于把身份与状态机的入口交给 AI。

**本项目因此的规矩**：

1. **新加工具必须写专用入参 record**（现在集中在 `McpToolInputs.java`），**不复用业务 DTO**；
   每组 `create_*` 一个 record，与业务 DTO 之间由工具方法显式转换。
2. **每个组件都要显式写 `required`**：该填的标 `required = true`，业务上可缺省的标 `required = false`。
   不标 = 必填，这个默认值**对本项目是反的**，别依赖它。
3. 嵌套 record（如建筑的格子 `cells`、物品/技能的 `effects` / `buffs` 行）**里层组件也要逐个标**，
   外层标了必填不等于里层组件可以省。
4. 入参 record 里凡是"没传 ≠ 0"的数值一律用**包装类型**（`Integer` 而不是 `int`），
   否则缺省会被解码成 `0`，与「缺省 = 不填」的业务口径冲突。
5. 入参 record **只放业务入参**：不放 `creatorId` / `userId` / `ownerId` / `status` / `characterKind`。

> 这条是本轮踩出来的，不是风格偏好。加工具前先看一眼 `McpToolInputs.java` 现有写法，照抄即可。

## 11. 调用形状：record 入参是**嵌套**的

**【实测】** `create_*` 的 `tools/call` arguments 必须写成 **`{"input": {...}}`**，**不是扁平**。

```jsonc
// ✅ 对
{"name": "create_scenario", "arguments": {"input": {"scenarioName": "灯塔之夜"}}}

// ❌ 错：被 schema 校验当场拦下（见下），不会执行到工具内部
{"name": "create_scenario", "arguments": {"scenarioName": "灯塔之夜"}}
```

**【实测·2026-11-09 用真实 MCP 客户端复核】** 写扁平时客户端报的是**入参校验失败**，不是工具内 NPE：

```
Tool (create_scenario) input validation failed: Validation failed:
  JSON schema validation errors: [: 未找到所需属性"input"]
```

反过来，把 `input` 的值写成字符串而不是对象，报：

```
JSON schema validation errors: [/input: 已找到 string，必须是 object]
```

> 这两条都是**客户端侧**（MCP 客户端按 `inputSchema` 先校验）拦的，报文干净、指向明确。
> 早期版本的本节曾写「不会被 schema 拒、会变成工具内 NPE」——**那句是错的**，已按实测订正。
> 真正会导致工具内 NPE 的是另一件事：`input` 传了对象但漏必填字段（如漏 `scenarioName`），
> 此时 schema 校验能过（漏的是内层必填），才是工具侧的问题。

**为什么是 `input`**：`tools/list` 回的 `inputSchema` 是 `{"properties":{"input":{…}},"required":["input"]}`；
反编译 `AbstractMcpToolMethodCallback#buildMethodArguments` 可见它对每个方法参数取
`Parameter.getName()` 当键去 `arguments` 里查。`McpCreateTools.createScenario(McpToolInputs.CreateScenarioInput input)`
的编译期参数名就是 `input`（`javac -parameters` 已开，Maven 编译日志里有 `[debug parameters release 26]`）。

**`list_*` 不同**：它们的方法参数是**扁平标量**（`String status`），所以 arguments 直接写成
`{"status":"DISABLED"}`，没有外层 `input`。两种形状并存是**参数个数决定的**，不是风格不统一。

> 想让 record 入参变成"扁平"，唯一办法是把 record 拆成多个标量参数——那会丢掉嵌套结构（如建筑 `cells` 数组无法表达），
> 所以本项目接受 `{"input":{...}}` 这一层。

## 12. 两个只在真链路上才暴露的坑

两条都是本轮写测试时实测到的，**文档不写后人必再踩一次**。

### 12.1 SSE 响应不带 `charset`，按 ISO-8859-1 解码必乱码

`/mcp` 的 `tools/list` / `tools/call` 回 `text/event-stream`，但**响应头里没有 `charset`**。
用 Spring 的 `RestClient(...).toEntity(String.class)` 会退到 **ISO-8859-1**，中文断言拿到
`åªè½ä¿®...`——看起来像业务错了，其实是读端解码错了。

**修法**：测试侧 `toEntity(byte[].class)`，自己 `new String(body, StandardCharsets.UTF_8)`。

### 12.2 SSE 首行是 `id:<uuid>`，不是 `event:` / `data:`

同一条流的第一行是 **`id:<uuid>`**（Streamable HTTP 恢复用的），后面才是 `event:` / `data:` 行。
原 `jsonRpcPayload` 用「是否以 `event:` / `data:` 开头」判断响应是不是 SSE——首行是 `id:` 时
判定失败，整段 SSE 被当 JSON 交给解析器，报 `Unrecognized token 'id'`。

**修法**：改成「首字符是 `{` 才算 JSON，否则按 SSE 逐行取 `data:`」。

## 13. 错误码**不会**出现在 MCP 的错误文案里

**【实测】** Spring AI 的 `createErrorMessage` 只做 `"Error invoking method: " + throwable.getMessage()`
（`createSyncErrorResult` 再拼上根因 message）。所以工具抛 `BizException(PARAM_INVALID)`
时，客户端只会拿到业务文案，**拿不到 `40000`**。

这让「用 `contains("40000")` 断言」变成**永远红的假判据**。本项目的处理方式：

1. **权限闸门**（唯一一处）：`assertShopRole()` 刻意把码写进文案——`"没有权限（40300）：…"`，
   所以玩家令牌被拒时客户端**能**读判 `40300`。这是有意为之，别把它"统一"掉。
2. **其余业务错误**：MCP 侧断**文案**，错误码归**REST 侧**证明——同一个非法入参打到 REST，
   读响应体的 `code`，再断言 MCP 文本 `contains` REST 的那句 `message`。
   两截合起来才等于「同一个 BizException，没有被 MCP 层替换」。

> ⚠️ 对第三方 AI 客户端的影响：它从 MCP 只能按**文案**分支，不能按错误码分支。
> 若将来要按码分派，得在 MCP 层把错误包成带码的结构化结果——那是另一批的事（见第 8 节）。

## 14. 怎么让真实 MCP 客户端接入（2026-11-09 实测）

本节是**操作步骤**，不是原理。原理见第 2 / 4 / 5 节。

### 14.1 前置：把后端起起来

端点固定 `POST http://localhost:8080/mcp`，**协议 `STREAMABLE`（HTTP，不是 SSE）**。

```powershell
# 仓库根
.\start.ps1 -Demo
```

启动日志里应看到 **`Registered tools: 20`**（`McpServerAutoConfiguration` 打的）。看不到这行就是没生效。

### 14.2 取令牌（**必须手工做，没有 OAuth**）

本系统用的是自己签发的 JWT，**不是** MCP 规范里的 OAuth 授权流程。所以客户端配置里要**直接写死一个令牌**。

```powershell
# 用 node 取（本机 PS 5.1 不要用 Invoke-RestMethod，会弹安全提醒框）
node -e "fetch('http://localhost:8080/api/auth/login',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({loginName:'demo_shop',password:'Demo12345'})}).then(r=>r.json()).then(j=>console.log(j.data.token))"
```

输出那串 236 字符左右的就是令牌。**它代表 demo_shop（店家）**——所有 MCP 工具都按这个身份判权限。

### 14.3 客户端配置（三种常见形态）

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

Claude Desktop 的配置文件路径（Windows）：
`%APPDATA%\Claude\claude_desktop_config.json`。改完**必须完全退出 Claude Desktop 再启动**（托盘也要退），
它不是热加载的。

**B. 用官方 Inspector 的 Web UI 手点**（最适合先确认通不通）

```powershell
npx -y @modelcontextprotocol/inspector
```

浏览器打开它给的地址 → Transport 选 **`Streamable HTTP`** → URL 填 `http://localhost:8080/mcp` →
在 **Headers** 里加一行 `Authorization: Bearer <令牌>` → Connect → 点 `List Tools` 应看到 20 个。

**C. 命令行一次跑完（脚本化 / CI 用，本节就是用它验的）**

```powershell
$tok = '<令牌>'
npx -y @modelcontextprotocol/inspector --cli --transport http `
  --server-url http://localhost:8080/mcp `
  --header "Authorization: Bearer $tok" `
  --method tools/list
```

### 14.4 ⚠️ 令牌 12 小时过期，这是接入的头号坑

`app.jwt.ttl-minutes: 720`（`application.yml` 第 83 行）。客户端配置是**静态**的，
令牌一过期，**所有工具调用立刻变 401**，客户端通常只报一句含糊的连接失败。

三种处理方式，按场景选：

| 做法 | 适用 |
|---|---|
| 过期了重新取令牌、改配置文件、重启客户端 | 临时调试（最简单） |
| 调大 `app.jwt.ttl-minutes` 后再启动 | 长期自用（注意：令牌越长越不该外泄） |
| **改用 OAuth 自动授权** | **已实现（批次 90 / D112，契约 §87）**：客户端自己走授权流程、自动续期，见**第 15 节**。这是对外使用的正路 |

### 14.5 调用形状：`list_*` 扁平，`create_*` 嵌套

这是**最容易配错**的地方（第 11 节有完整说明）：

```jsonc
// 只读：参数是扁平的
{"name": "list_races", "arguments": {}}
{"name": "list_items", "arguments": {"status": "DISABLED"}}

// 新建：必须包一层 input
{"name": "create_scenario", "arguments": {"input": {"scenarioName": "灯塔之夜"}}}
```

写错了**客户端会当场报 schema 校验失败**，不会静默：
`未找到所需属性"input"` 或 `/input: 已找到 string，必须是 object`。
看到这两句就是参数形状问题，不是服务端坏了。

### 14.6 第一次接入的推荐顺序

1. `list_races` —— 无参、只读，最简单。通了说明令牌与传输都对。
2. `list_my_scenarios` —— 确认身份映射正确（看到的是 demo_shop 自己的剧本）。
3. `create_scenario` —— 传 `{"input":{"scenarioName":"测试"}}`，确认写能力。
4. `list_my_scenarios` —— 读回上一步建的剧本，确认写入真的落库。

四步都过再让 AI 接手。**AI 客户端不会自己按这个顺序试**，它可能一上来就调错形状。

### 14.7 怎么自查「通到哪一步了」

| 现象 | 原因 | 对应节 |
|---|---|---|
| 客户端连不上 / 401 | 没带令牌，或令牌已过期 | 14.2 / 14.4 |
| 连上了但工具列表是空 | 协议类型选错（选成 SSE） | 14.1（必须 `STREAMABLE` / HTTP） |
| `未找到所需属性"input"` | `create_*` 参数写成扁平 | 14.5 |
| `/input: 已找到 string，必须是 object` | `input` 的值当成了字符串 | 14.5 |
| 工具调用报 `40300` | 用的是玩家令牌（工具只对店家/管理员开放） | 第 4.2 / 6 节 |
| 报「只能修改自己创建的内容」 | 往别人的内容里建子项（`40302`） | 第 13 节 |
| 中文返回乱码 | 你自己写的客户端按 ISO-8859-1 解码了 | 第 12.1 节 |

### 14.8 本节结论的证据

**【实测 2026-11-09】** 用 `@modelcontextprotocol/sdk` **1.32.2** 的 `Client` +
`StreamableHTTPClientTransport`（与 Claude Desktop 同一套实现）连真实后端：

```
已连接（真实 MCP SDK 客户端 + Streamable HTTP）
  ok    工具总数 = 20
  ok    12 个 list_*            ok  8 个 create_*
  ok    12 个 list_* 都 readOnlyHint=true
  ok    8 个 create_* 都 readOnlyHint=false 且 destructiveHint=false
  ok    list_races 调用成功      ok  list_races 返回真实种族数据（含 raceId）
  ok    create_scenario 调用成功（嵌套 input 形状正确）
  ok    返回体含 scenarioId      ok  返回的剧本名就是提交的名字
  ok    新建剧本状态 = DRAFT
  ok    create_scenario_chapter 用上一步的 scenarioId 成功
  ok    章节返回 chapterNo = 1
  ok    list_my_scenarios 读得到刚用 MCP 建的剧本
结果：14 通过 / 0 失败
```

**边界**：验的是 **SDK 客户端**（协议层完整），不是 Claude Desktop 的 **UI 层**（配置界面能否保存 header、
模型是否愿意调工具）。后者与 MCP 服务端无关，取决于具体产品。

## 15. OAuth 接入方式（批次 90 / D112，契约 §87）

第 14 节讲的是**手工令牌**接入：取一枚 JWT 粘进客户端配置，12 小时后重来。
本节讲**自动授权**接入：客户端自己走 OAuth 2.1 拿令牌并自动续期。两种方式**并存**
（手工令牌没被删，`/api/auth/login` 与既有前端一字未改）。

### 15.1 客户端侧不需要你手工做任何事

符合 MCP 2025-06-18 Authorization 章的客户端会自己完成整条链：

1. 无令牌请求 `/mcp` → 收到 **401**，响应头带
   `WWW-Authenticate: Bearer resource_metadata="http://localhost:8080/.well-known/oauth-protected-resource"`
2. 读该元数据 → 拿到 `authorization_servers`
3. 读 `/.well-known/oauth-authorization-server`（RFC 8414）→ 拿到各端点地址
4. `POST /oauth2/register` 动态注册，拿到 `client_id`（RFC 7591，无需人工建客户端）
5. 打开浏览器 → `/oauth2/authorize`（**强制 PKCE**）→ 你在同意页点「同意」
6. 换到 access token（**15 分钟**）+ refresh token（**30 天**）
7. 之后自动用 refresh 续期；你在「我的授权」页解除授权后立刻失效

### 15.2 你（用户）要做的只有两件

| 场景 | 动作 |
|---|---|
| 第一次接入 | 在浏览器里**登录并点「同意」**（这是 OAuth 的意义：不让客户端接触你的密码） |
| 想撤销某个客户端的访问 | 「我的授权」页 →「解除授权」；管理员可在「OAuth 客户端」页禁用整个客户端 |

### 15.3 安全边界（本项目自己定的，写在这里免得被当成缺陷）

| 项 | 口径 |
|---|---|
| 令牌存储 | 服务端**只存 SHA-256 摘要**，不存令牌原文——库被读走也无法冒用 |
| 签名算法 | OAuth access token = **RS256**（公钥经 `/oauth2/jwks` 公开）；既有登录令牌仍是 **HS256** |
| 签名密钥 | **启动时生成、进程内持有、不落盘**：重启后重启前签发的 access token 验签失败（最多 15 分钟内的事，客户端用 refresh 换新的即可）。落盘待单独一批 |
| 解除授权的粒度 | 到「授权」=「一个用户 × 一个客户端」。不提供「撤销单枚令牌」 |
| 留痕 | 同意 / 用户解除 / 管理员解除 / 客户端被禁用 **四种动作都留痕**，含操作人、IP、UA、连带吊销令牌数；**只增不改不删** |
| 动态注册 | 开放（RFC 7591 的 `openRegistrationAllowed`）。⚠️ 这是**有意**的：MCP 客户端无法预知本服务器地址，不开放就得让用户手工填 `client_id`。风险由「授权时必须用户点同意」与「管理员可禁用客户端」兜住 |

### 15.4 什么时候还用第 14 节的手工令牌

- 你在**做排查**，想绕开浏览器流程直接打 `/mcp`
- 你的客户端**不支持** MCP 的 OAuth 发现流程（老客户端）
- CI / 脚本里跑冒烟（`tools/smoke/mcp-handshake.mjs` 就是这条）

> ⚠️ 手工令牌与 OAuth 令牌**都能过 `/mcp`**，但吊销路径不同：手工令牌靠改密/禁用账号（`ver` 机制），
> OAuth 令牌靠解除授权（查 `T_OAUTH_TOKEN`）。排查「为什么令牌突然失效」时先分清是哪种。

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
create_talent：talentName、talentType、talentLevel
其余字段可选。不要传 creatorId / userId / ownerId / status / characterKind（由服务端定）。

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
| 认证（正路） | 支持 MCP OAuth 的宿主**只填 URL**：首次调用会 401 → 读 `/.well-known/oauth-protected-resource` → 自动注册 → 开浏览器让你登录并点「同意」（见 §15） |
| 认证（兜底） | 老客户端 / 排查：手工填头 `Authorization: Bearer <JWT>`，取自 `POST /api/auth/login`。**12 小时过期**，过期后所有调用变 401（见 §14.2 / §14.4） |

### 16.3 第一次接入的验收顺序（别让 AI 自己摸）

宿主里先让模型按这个顺序做，四步都过再交给它自由发挥：

1. `list_races`（无参、只读）→ 能返回种族列表 = 令牌与传输都对；
2. `list_my_scenarios` → 看到的是你自己的剧本 = 身份映射正确；
3. `create_scenario`，参数 `{"input":{"scenarioName":"MCP 测试"}}` → 返回 `scenarioId` = 写能力通；
4. `list_my_scenarios` → 能读到刚建的剧本 = 写入真的落库。

### 16.4 精简版（宿主上下文很小、塞不下 16.1 时用）

```text
用 MCP 操作 flyfish_prd 内容库（仅店家账号）。
create_* 参数必须包一层 input，例如 {"input":{"scenarioName":"..."}}；list_* 参数是扁平的。
建东西前先用 list_* 拿真实 ID（章节要 scenarioId、地图要 chapterId、NPC 要 raceId），不要编 ID。
只能新建（剧本/章节/地图/建筑/NPC/物品/技能/天赋），不能改 / 删 / 发布 / 上架 / 分享。
写完用 list_* 读回，把真实 ID 报给我。看到「40300」就停，说明账号不是店家。
```

### 16.5 常见故障 → 提示词里对应的那条

| 现象 | 提示词里的对应条 | 根因（本文档） |
|---|---|---|
| `未找到所需属性"input"` | 一 | §11（`create_*` 嵌套形状） |
| `/input: 已找到 string，必须是 object` | 一 | §11 |
| 工具调用报「没有权限（40300）」 | 六 | §4.2 / §6（工具只对店家开放） |
| 客户端连上了但工具列表为空 | 16.2 Transport 选错 | §14.1 |
| 调用突然全 401 | 16.2 令牌 12 小时过期 | §14.4 |
| AI 编了一个查不到的 ID | 二 | §14.6（AI 不会自己按顺序试） |
| 中文结果乱码 | （客户端实现问题） | §12.1（响应头无 `charset`） |


