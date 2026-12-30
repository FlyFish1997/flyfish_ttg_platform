# flyfish_ttg_platform

[![License: MITNC-1.1](https://img.shields.io/badge/License-MITNC--1.1-red.svg)](https://github.com/the-shop/mitnc/blob/v1.1/LICENSE)

flyfish 战棋桌游跑团系统的内容管理与战役运行平台。后端提供 REST 接口、权限与业务规则、AI 托管与规则问答、MCP 工具；前端提供店家/管理员工作台、玩家角色与战役桌面、3D/2D 棋盘。

## 角色与权限

| 角色 | 主要范围 |
|---|---|
| 玩家 `PLAYER` | 我的角色卡、我的战役与战役桌面、玩家仓库、商店与能力商店、交易 |
| 店家 `SHOP` | 内容创作、定义与价格、战役管理与主持人操作、店铺价格、玩家仓库查看 |
| 管理员 `ADMIN` | 店家与分组管理、基础数据、OAuth 客户端、平台级 AI 中心配置；管理员同时具备店家能力 |

权限在后端方法级校验，前端路由按角色分流。MCP 工具同样以令牌对应账号的身份执行，只对店家/管理员开放。

## 已实现功能

### 认证、权限与基础数据

- 注册、登录、退出、个人资料与密码修改；登录令牌为 HS256 JWT，默认 12 小时有效，禁用/改密通过令牌版本即时失效。
- 管理员维护店家账号、分组与基础数据；店家按分组隔离玩家与内容。
- 字典、图片上传与默认素材；上传目录可配置，单图业务上限 2MB。

### 世界观、剧本与书架

- 世界观创建、编辑、启停、同组授权与同组转让；可显式同步到 AI 中心。
- 剧本与独立章节管理、世界观挂靠与快照、禁用清单、章节顺序与发布/撤回；剧本在草稿/已发布/已归档间流转，支持恢复、转让与单向分享。
- 书架创建、上架/下架与停启；分享收件箱可接收或放弃他人分享的剧本；剧本内容不可复制。

### 地图与建筑

- 地图、格子类型、墙/地形/障碍/废墟等格子数据；地图编辑与 3D 预览。
- 建筑形状、出入口、启停、授权、复制、转让与删除；建筑与固定物建筑落位、废墟/恢复、撤下。
- 地图格增减益、角色站位与离场。

### 角色卡、能力与人格

- NPC 角色卡：身份、等级、职业等级、五项属性编辑，立绘与三态肖像，启停、授权、复制、转让，以及物品/装备/背包/技能/天赋配置。
- 玩家角色卡：注册玩家归属自己的卡；建卡为 1 级无职业，成长、升级与加点由卡主操作，店家/管理员不代改；卡进入未结束战役且在用期间，战役外相关写操作受限。
- 人格的创建、编辑、启停、软删除与同步 AI 中心；角色卡绑定本地有效人格，AI 托管使用其已同步的 AI 中心人格 ID。

### 物品、技能、天赋、增减益与价格

- 物品、技能、天赋、增减益定义及启停；技能消耗、范围类型、冷却与增减益效果。
- 物品/技能/天赋价格、店铺价格与管理员代定价；能力凭据发放（技能/天赋发给玩家后再授予到卡）。
- 玩家商店、能力商店、玩家仓库与玩家间交易；店家可查看玩家仓库。

### 战役、回合与战斗

- 战役创建、成员/场次/出勤、从角色卡拉入战役角色；玩家卡读写实际卡，NPC 拉入时生成战役镜像副本。战役状态为 `PREPARING→ONGOING⇄PAUSED→COMPLETED/CANCELLED`，支持暂停与恢复，暂停期间所有角色（含 AI）不能行动。
- 回合在战役层统一结算，无独立战斗回合；主持人开始战役后排出行动顺序，当前行动者显式结束回合后推进。
- 支持移动、武器攻击、技能施法、物品使用、对话、赠予、探索、结束回合等 9 类行动；每角色每回合受行动限次与资源约束。
- 命中判定、服务端确定性 1d20 骰值与即时回执；目标结果、治疗/伤害、增减益、技能冷却、探索记忆、建筑遮挡与阵营视野。
- 行动流水、角色事件、对话记录与气泡；主持人发放物品、落位与场上整理，玩家卡由卡主操作、主持人可显式代打并审计。

### 多人实时与对话隐私

- `GET /api/campaigns/{campaignId}/realtime?afterSeq=`：动作成功提交后发布事件，进程内每战役保留最近 200 条，不落库、不跨实例。
- 前端战役桌面约 350ms 短轮询：其他参与者的移动、骰子与动作反馈串行回放后刷新 `/board` 真值；AI 托管动作同样广播。
- 对话资格唯一由“操作者名下角色是否为说话者/对话对象/听者”决定；`/board` 气泡、`/dialogues`、`/actions` 中的 `SAY`、实时 `SAY` 事件按同一规则过滤，店家/管理员不会仅因管理权限看到私聊。

### 业务规则书与语义问答

- 内置《业务规则书》启动时幂等入库：8 卷 43 章；提供目录、章节正文与关键词模糊查询，均限店家/管理员。
- `POST /api/rule-book/qa`：本地 BM25 切片检索（中文二元组+英文数字词元、标题权重、Top-8、同章最多 2 条），模型只经 AI 中心 `/v2/rule-qa` 调用。
- 返回 `ANSWERED`（纯文本回答+可点击引用章节）、`NO_EVIDENCE`（真实候选章节，不展示模型解释）、`DEGRADED`（固定降级文案+派生关键词的原有搜索）。未配置、超时、模型/响应非法均降级，不阻断规则书查询。

### AI 托管战役行动 v2

- 战役级 AI 托管开关与 NPC 级托管指定；仅店家/管理员可操作，且限本战役店家或管理员。启用 NPC 托管需角色在用、非固定物普通 NPC、绑定的人格与所属世界观均已同步且有效。
- 回合驱动，不按秒轮询；同战役进程内单飞。每次按当前状态动态生成 8 类工具 `move/attack/use_item/use_skill/dialogue/explore/give_item/end_turn`，按真实规则校验后由行动引擎执行，操作者记 `SYSTEM`。
- 非法动作同一步最多 3 次尝试（首次+2 次带 feedback 重试）；连续 20 个非结束回合动作后降级；超时/连接/模型/响应非法直接降级。降级只清当前角色托管；人工接管、取消托管、关开关或暂停取消在途循环，迟到响应记 `ABANDONED`。
- 每次 HTTP 尝试写 `T_AI_ACTION_CALL`；提供只读调用记录页与 `/board` 的托管状态/失败原因/不可指定原因。

### AI 中心集成与 MCP

- AI 中心是独立服务。flyfish_ttg_platform 通过平台级单行配置 `T_AI_CENTER_ADMIN_CONFIG(admin_id='PLATFORM')` 保存地址、用户 ID 与加密 Bearer Token； worldview/persona 显式同步也复用该连接。
- MCP 端点 `POST /mcp`，Streamable HTTP；共 163 个工具：57 只读、24 非破坏性写、82 改动既有记录写。覆盖内容创作与定义/价格全部店家功能；支持 OAuth 2.1 或手工 Bearer 登录令牌。详见 [MCP 适配层](docs/MCP适配层.md)。

## 技术栈

| 层 | 选型 |
|---|---|
| 后端 | Java 26、Spring Boot 4.1.1、Spring Web/Security/Data JPA/Validation、H2 文件模式、Spring AI MCP Server 2.0.1、Spring Authorization Server 7.1.2 |
| 前端 | Vue 3.5.42、Vue Router 5.3.1、TypeScript 5.9.3、Vite 8.3.0、Element Plus 2.14.5、Three.js 0.186.1 |
| 数据库 | H2 文件库（`backend/data/flyfish`），启动时由 `SchemaMigrator` 执行版本化迁移 |
| 测试 | JUnit 5、Spring Boot Test、Playwright Core（本机 Edge/Chrome） |

## 目录结构

```text
flyfish_ttg_platform/
├─ backend/
│  ├─ pom.xml
│  └─ src/main/
│     ├─ java/com/flyfish/prd/       # user/security/oauth、scenario/shelf/worldview、
│     │                              # character/ability/item/skill/talent/buff/trade/warehouse、
│     │                              # map/building/campaign/battle/dialogue、rulebook、ai、mcp 等
│     └─ resources/
│        ├─ application.yml
│        ├─ schema.sql               # 目标结构，由 tools/schema 生成
│        ├─ db/migration/            # V1..Vn 版本化迁移脚本
│        ├─ rulebook/rulebook.json   # 内置业务规则书
│        └─ assets/defaults/         # 默认图片素材
├─ frontend/
│  ├─ package.json / vite.config.ts
│  ├─ e2e/                           # 真浏览器冒烟脚本
│  └─ src/
│     ├─ api/                        # 统一请求封装、类型与端点
│     ├─ components/                 # 战役桌面、地图、3D 棋盘等组件
│     ├─ layouts/ / router/
│     └─ views/                      # 登录、内容、角色、战役、商店、规则书与管理页面
├─ tools/
│  ├─ schema/                        # 表设计 generate.mjs / migration-draft.mjs
│  ├─ rulebook/build.mjs             # 规则书构建与 --check
│  ├─ demo/                          # 演示与验收数据脚本
│  └─ smoke/                         # demo-smoke.mjs、mcp-handshake.mjs
├─ docs/                             # 接口/部署/迁移/表设计/MCP 文档
├─ start.ps1 / stop.ps1              # 开发环境一键启停
└─ README.md
```

## 开发启动

环境：JDK 26、Maven 3.9+、Node 24、pnpm。

### 一键脚本（PowerShell）

```powershell
# 默认只启动后端：127.0.0.1:8001，使用 backend\data
.\start.ps1

# 同时后台启动前端开发服务器：http://127.0.0.1:9090
.\start.ps1 -WithFrontend

# 造演示数据并以默认前端/后端启动
.\start.ps1 -Demo -WithFrontend

# 停止本仓库的普通/冒烟进程；不删库
.\stop.ps1
.\stop.ps1 -Smoke
.\stop.ps1 -All
```

常用参数：`-Demo` 造演示数据；`-Acceptance` 只造验收数据集（隐含 `-Demo`）；`-Smoke` 使用独立库 `backend\data-smoke` 与端口 9091/5174（隐含 `-Demo`）；`-Reset` 先删对应数据目录再启动（仅用于确认空库重建，脚本先做端口占用检查）；`-Port` / `-FrontendPort` 改端口，`-WithFrontend` 时自动设置 Vite 代理目标。缺少 `.sandbox/settings.xml` 时使用默认 Maven 仓库；缺少前端依赖时 `-WithFrontend` 自动执行 `pnpm install --frozen-lockfile`，安装失败才降级为仅启动后端。详细参数与生产部署见 [部署与启动](docs/部署与启动.md)。

### 手动启动

```powershell
# 后端（仓库根目录）
mvn -B -ntp -f backend/pom.xml spring-boot:run

# 前端（另开终端）
cd frontend
pnpm install
pnpm run dev
```

开发期前端 `127.0.0.1:9090`，Vite 将 `/api` 代理到 `http://127.0.0.1:8001`，可用 `VITE_PROXY_TARGET` 改代理目标。只启动后端时访问 `http://127.0.0.1:8001/` 返回 401 属正常，界面由前端提供。

## 构建与测试

```powershell
# 后端全量测试
cd backend
mvn -B -ntp clean test

# 后端生产 jar
mvn -B -ntp -f backend/pom.xml package -DskipTests

# 前端类型检查/构建（VITE_API_BASE 为空时走同源代理）
cd frontend
pnpm run type-check
pnpm run build

# 结构/内置数据检查
node tools/schema/generate.mjs --check
node tools/rulebook/build.mjs --check

# 真浏览器冒烟（需先启动 -Smoke -Reset -WithFrontend）
$env:E2E_BASE='http://127.0.0.1:5174'; node frontend/e2e/smoke.mjs
```

定向测试：`cd backend; mvn -B -ntp test -Dtest=McpFlowTest,McpDomainFlowTest`；AI 托管与多端专项脚本见 `frontend/e2e/ai-hosting-smoke.mjs`、`int01-real-chain.mjs`、`multiplayer-live.mjs`。

## 关键环境变量

完整表见 [部署与启动](docs/部署与启动.md)。

| 变量 | 作用/默认 |
|---|---|
| `SERVER_PORT` | 后端端口，默认 8001 |
| `APP_JWT_SECRET` | 登录 JWT 签名密钥，至少 32 字节；生产必须改为随机值 |
| `APP_BOOTSTRAP_ADMIN_PASSWORD` | 首次创建管理员 `admin` 的密码；不覆盖已有账号 |
| `APP_CORS_ALLOWED_ORIGINS` | 跨域前端源白名单，逗号分隔、含端口，默认仅本机 9090 |
| `APP_ASSETS_UPLOAD_DIR` / `APP_SCHEMA_MIGRATION_BACKUP_ENABLED` | 上传目录（默认 `./data/uploads`）；迁移前自动备份（默认 true） |
| `APP_AI_CENTER_TOKEN_KEY` / `APP_AI_CENTER_TOKEN_KEY_FILE` / `APP_AI_CENTER_SYNC_TIMEOUT_MS` | AI 中心 Token 加密主密钥/密钥文件/同步超时（默认 8000ms） |
| `APP_AI_DECISION_TIMEOUT_MS` / `APP_AI_RULE_QA_TIMEOUT_MS` | 决策请求超时默认 60000ms；规则问答请求超时默认 35000ms |
| `APP_OAUTH_ISSUER` / `APP_OAUTH_RESOURCE` | MCP OAuth 授权服务器 issuer 与资源标识；默认指向本机 8001 及 `/mcp` |

## 文档索引

- [接口契约](docs/接口契约.md)：REST 接口、错误码、权限、AI 托管与规则问答等现行接口口径。
- [业务规则](docs/业务规则.md)：当前已实现的核心业务规则，供运营、主持与验收参考。
- [部署与启动](docs/部署与启动.md)：依赖、生产构建/启动、一键脚本、环境变量、CORS、AI 中心连接/同步、备份与验证边界。
- [数据库迁移](docs/数据库迁移.md)：`SchemaMigrator` 机制、迁移脚本、备份、校验与开发流程。
- [表设计总览](docs/表设计总览.md)：公开表、字段、约束与设计说明。
- [MCP 适配层](docs/MCP适配层.md)：MCP 接入、163 个工具分类、OAuth/令牌、安全边界与调用示例。
- [Agent 连接 MCP 指南](docs/Agent连接MCP指南.md)：面向 Agent 的连接步骤、OAuth 与手工令牌、DSH 配置、直连自检、工具调用规则与故障排查。

## 许可协议

本项目采用 [MIT + No Capture License (MITNC-1.1)](LICENSE)，SPDX 标识符为 `LicenseRef-MITNC-1.1`。

MITNC-1.1 是源码可用（source-available）许可证，不是 OSI 开源许可证。非排除方的商业使用、修改与再分发按许可证条款允许；排除方及排除用途受第 2 条限制。完整条款以根目录 [LICENSE](LICENSE) 为准。
