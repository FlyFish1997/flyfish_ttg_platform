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
| 工具 | **3 个，全是只读**（写操作刻意没暴露，理由见第 6 节） |
| 鉴权 | **必须带令牌**；匿名实测 401 |
| 测试 | 5 条端到端（`McpFlowTest`）+ 一个不依赖 SDK 的冒烟脚本（9 项） |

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

| 工具 | 参数 | 说明 | 复用的 Service |
|---|---|---|---|
| `list_my_scenarios` | 无 | 当前身份创建的剧本（含状态） | `ScenarioService.listMine` |
| `list_scenario_chapters` | `scenarioId` | 某剧本下的章节（**不含正文**） | `ChapterService.listVisibleByScenario` |
| `list_shelvable_scenarios` | 无 | 我能上架的剧本 = 自己创作的 ∪ 别人分享给我的 | `BookshelfService.listShelvable` |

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

## 6. 为什么只暴露只读工具

写操作（建剧本、发布、上架、分享、**转让**）**一个都没暴露**。这是有意的：

| 动作 | 问题 |
|---|---|
| **转让** | **不可逆**且即刻生效（Q-54），没有任何二次确认 |
| **发布** | 改变对外可见性（Q-53 之前没人看得到，之后所有人看得到） |
| **撤回分享** | 影响别的店家已经上架的内容（Q-59 尚未定） |

该不该让 AI **直接调**这些，是产品判断，不是技术问题。等口径定了再逐个开。
技术通道已经跑通，开一个写工具就是加一个 `@McpTool` 方法。

> **AI 中心不走 MCP**（2026-10-17 口径）：NPC 托管的 AI 中心是一个**外部决策服务**，走项目侧的**专用出站决策通道**；
> 它产出的是「待审建议」，执行由项目校验并（默认）经主持人审核后落地。设计正本见 [`AI托管设计.md`](./AI托管设计.md)，
> 待办 **D28**。因此本节「只读」口径对 AI 中心**继续成立**，不需要为它开写工具。

## 7. 怎么验

### 7.1 自动化测试

```powershell
mvn -s .sandbox/settings.xml -f backend/pom.xml test
```

`McpFlowTest` 的 5 条：

| 用例 | 盯什么 |
|---|---|
| `anonymousCannotReachMcpEndpoint` | **匿名必须 401**（安全边界） |
| `forgedTokenIsRejected` | 伪造令牌也不行 |
| `authenticatedClientCanInitializeAndListTools` | 握手 + 三个工具都在 |
| `readOnlyToolsAreMarkedReadOnly` | 只读标注没被写丢 |
| `toolResultsObeyTheSameVisibilityRules` | 别人的草稿剧本，通过 MCP 也看不到 |

### 7.2 不依赖 SDK 的冒烟脚本

```powershell
.\start.ps1 -Demo          # 另开一个窗口把后端起起来
node tools/smoke/mcp-handshake.mjs
```

它手写 Streamable-HTTP 的 JSON-RPC，**不引任何 MCP 客户端 SDK**，9 项断言，退出码 0 表示全过。

**注意一个坑**：同一个端点有**两种响应形状**——
`initialize` 回 `application/json`，而 `tools/list` 与 `tools/call` 回 **`text/event-stream`**（`data: {...}` 行）。
只按 JSON 解析的话，后两个会静默拿到空串。测试与脚本里都做了兼容。

### 7.3 反向验证（本轮实际做过）

| 注入 | 结果 |
|---|---|
| 把 `/mcp` 加进 `permitAll` 名单 | `anonymousCannotReachMcpEndpoint` **红** |
| 去掉 `@McpTool.McpAnnotations(readOnlyHint=…)` | `readOnlyToolsAreMarkedReadOnly` **红**（默认变成 `destructiveHint=true`） |
| 还原 | 167/167 绿 |

## 8. 尚未验证 / 待办

| # | 事项 |
|---|---|
| 1 | **真实 MCP 客户端**（Claude Desktop / IDE agent）接进来没验过——只验到了协议层握手与工具调用 |
| 2 | 换 `type=ASYNC` 或 WebFlux 后，`CurrentUser` 是否还拿得到（第 5.1 节的作用域） |
| 3 | 写工具是否开放、开放哪些（第 6 节） |
| 4 | MCP 端点的加固：内网限制、审计日志、限流（第 4.3 节） |
| 5 | 工具返回的是**字符串化的 JSON**。对 AI 来说够用，但没有输出 schema（`generateOutputSchema` 没开） |

## 9. 相关文件

| 路径 | 说明 |
|---|---|
| `backend/src/main/java/com/flyfish/prd/mcp/McpTools.java` | 三个工具 |
| `backend/src/test/java/com/flyfish/prd/McpFlowTest.java` | 5 条端到端测试 |
| `tools/smoke/mcp-handshake.mjs` | 不依赖 SDK 的冒烟脚本 |
| `backend/src/main/java/com/flyfish/prd/security/SecurityConfig.java` | `/mcp` 的放行规则 |
| `backend/src/main/resources/application.yml` | `spring.ai.mcp.server.*` |
