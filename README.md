# flyfish_prd

前后端分离系统。后端 Spring Boot + Maven + H2（文件模式）；前端 Vue 3 + Vite。

> **当前状态：三批全部交付**——后端表结构与 8 个业务模块、前端 15 个页面 + **图形化地图/建筑编辑器**都已跑通
> （后端 **274/274**，前端 `vite build` 通过 + **真浏览器冒烟 14/14**，三份独立验证报告，[验收单](docs/验收单.md) 已就绪）；
> **还没做**：开团（战役 / 场次 / 出勤）、战斗与移动消耗（Q-67）、真实跨域 CORS 验证（D3）。

**从哪读起**：业务规则与待确认问题 → [`docs/业务规则契约.md`](docs/业务规则契约.md)；
表结构 → [`docs/表设计总览.md`](docs/表设计总览.md)；还没做的事 → [`docs/待办事项.md`](docs/待办事项.md)。

---

## 目录结构

```
flyfish_prd/
├── backend/                         Spring Boot 后端（Maven）
│   ├── pom.xml
│   └── src/
│       ├── main/java/com/flyfish/prd/
│       │   ├── FlyfishPrdApplication.java
│       │   ├── common/                        统一响应 / 错误码 / 业务异常 / 全局异常出口 / 密码策略
│       │   ├── security/                      JWT 签发校验 / 角色常量 / 当前用户 / 安全配置
│       │   ├── user/                          用户实体·仓储·服务·接口 + 预设管理员引导
│       │   ├── scenario/                      剧本与章节（内容链，应用层校验第 16 条的落点）
│       │   ├── shelf/                          书架 / 上架 / 分享（应用层校验第 3、4、15 条的落点）
│       │   ├── character/                     NPC 角色卡（应用层校验第 13 条的落点；数值列本期留空）
│       │   ├── map/                           地图与地图格子（应用层校验第 21、22 条的落点）
│       │   ├── building/                      建筑 / 落位 / 授权复制（应用层校验第 23–26、28 条的落点）
│       │   ├── demo/DemoDataSeeder.java        演示数据（仅 app.demo.enabled=true 时生效）
│       │   ├── mcp/McpTools.java               MCP 适配层：暴露给 AI 客户端的只读工具
│       │   ├── config/WebCorsConfig.java      前后端分离的 CORS 白名单
│       │   └── web/HealthController.java      GET /api/health（统一响应包装 + 表数自检）
│       ├── main/resources/
│       │   ├── application.yml
│       │   └── schema.sql           ← 生成物，勿手工编辑
│       └── test/java/com/flyfish/prd/
│           ├── SchemaInitTest.java    设计→建库链路的可执行一致性检查
│           ├── AbstractApiTest.java   端到端接口测试的公共基座（真实 HTTP）
│           ├── AuthFlowTest.java      身份链路
│           ├── ScenarioFlowTest.java  内容链
│           ├── ShelfFlowTest.java     上架与授权
│           ├── CharacterFlowTest.java NPC 角色卡
│           ├── MapFlowTest.java       地图与格子
│           ├── BuildingFlowTest.java  建筑 / 落位 / 摧毁 / 撤下 / 授权复制
│           ├── HealthApiTest.java     健康检查的包装形状 + 表数与 schema.sql 一致
│           └── McpFlowTest.java       MCP 适配层（匿名必须 401）
├── frontend/                        前端（Vue 3 + TS + Vite + Element Plus）
│   ├── .npmrc                       pnpm store/cache 指到工作区内（本机沙箱要求）
│   ├── vite.config.ts               ★ dev/preview 的 /api 代理 + 显式绑 127.0.0.1（两个坑都在这）
│   ├── src/
│   │   ├── api/                     ★ 冻结契约：client（统一响应解包/401）/ types（后端 DTO 镜像）/
│   │   │                              endpoints（**唯一 URL 出口**）/ token
│   │   ├── stores/                  auth（登录态）/ dict（字典缓存，枚举中文的唯一来源）
│   │   ├── router/index.ts          路由表 + 守卫（public / adminOnly）
│   │   ├── layouts/AppLayout.vue    侧边菜单 + 头部
│   │   ├── components/              ★ 图形化编辑器：map/MapCanvasEditor（canvas）、building/BuildingShapeEditor
│   │   └── views/                   15 个页面：auth / admin / content / shelf / character / map / building
│   └── e2e/smoke.mjs                ★ 真浏览器冒烟（playwright-core + 本机 Edge，不下载浏览器）
├── tools/schema/                    ctdutil 接入点
│   ├── designs/*.json               表结构设计源（唯一真源）
│   ├── relations.json               ER 图的关系与基数声明（只生成文档，不产 DDL）
│   ├── manual/constraints.sql       逃生口：ctdutil 表达不了的约束（当前为空）
│   ├── seeds/dict.json              字典初始码值
│   ├── generate.mjs                 生成器（含 --check 漂移检查）
│   ├── ctdutil.lock.json            版本锚定
│   └── README.md                    ★ 改表结构看这里
├── start.ps1                         一键启动（见 docs/部署与启动.md）
├── docs/
│   ├── 业务规则契约.md               ★ 这个系统有谁、做什么、什么规则（待确认问题在这里）
│   ├── 表设计总览.md                 ★ 有哪些表、什么关系、为什么这么设计
│   ├── 接口契约.md                   ★ 提供哪些接口、怎么调、错了长什么样
│   ├── 部署与启动.md                 ★ 怎么跑起来、体验页、上线前必须做的事
│   ├── MCP适配层.md                  ★ 暴露给 AI 客户端的工具、以及为什么必须自己接鉴权
│   ├── 待办事项.md                   ★ 还没做的事的唯一清单
│   └── 环境约束清单.md               本机环境实测报告
├── .sandbox/settings.xml            本机沙箱构建用（其他机器不需要）
└── .gitignore
```

## 技术栈（均为本机实测版本）

| 层 | 选型 | 版本 |
|---|---|---|
| JDK | Oracle OpenJDK | 26.0.2.1（Spring Boot 4.1.1 官方支持 17–26） |
| 构建 | Maven | 3.9.16 |
| 后端 | Spring Boot / Hibernate | 4.1.1 / 7.4.5 |
| 数据库 | H2 文件模式 | 2.4.240 |
| 建表脚本生成 | ctdutil | 2.2.0（H2 分支） |
| 前端（待建） | Vue 3 + TS + Vite + Element Plus | 见 `docs/环境约束清单.md` |

## 快速开始（后端）

```powershell
# 一键：生成 schema.sql → 重建开发库 → 起后端（带演示数据）
.\start.ps1 -Demo -Reset

# 本机（PowerShell 5.1 + 执行策略全为 Undefined）请用这行，否则报「因为在此系统上禁止运行脚本」
powershell -ExecutionPolicy Bypass -File .\start.ps1 -Demo -Reset
```

> ⚠️ `start.ps1` **必须带 UTF-8 BOM**：PowerShell 5.1 会把无 BOM 的 UTF-8 当 ANSI 读，中文被毁的同时
> **吞掉引号**导致解析失败（2026-10-11 实测并已修复）。改这个文件请保持带 BOM，详见 [`部署与启动.md`](docs/部署与启动.md) §3。

起来后打开 **http://localhost:8080/** —— 那是一个**开发期临时体验页**，
能把内容链点一遍（建剧本 → 加章节 → 发布 → 上架 → 分享）。
演示账号：`demo_shop` / `demo_player`，密码都是 `Demo12345`。

> **完整说明见 [`docs/部署与启动.md`](docs/部署与启动.md)**：
> 一键启动的四个开关、手动分步、**改过表结构必须重建开发库**、
> H2 控制台、生产打包形态（已实测）、上线前必须做的 6 件事、排错表。

手动跑：

```bash
cd backend
mvn spring-boot:run          # 服务 http://127.0.0.1:8080
mvn test                     # 跑测试
```

> 本机沙箱内构建需带 `-s`：`mvn -s ../.sandbox/settings.xml test`
> （原因见 `docs/环境约束清单.md` 第 4 节；你自己的机器上直接用 `mvn test` 即可）

## 快速开始（前端）

```powershell
cd frontend
pnpm.cmd install                     # store/cache 由 frontend/.npmrc 指到工作区内（本机沙箱要求）
pnpm.cmd run dev                     # http://127.0.0.1:5173（/api 走 Vite 代理到 8080，同源不涉及 CORS）
pnpm.cmd run build                   # vue-tsc --noEmit && vite build
pnpm.cmd run preview                 # 用构建产物起服务（preview.proxy 已配，别再踩 404 那个坑）
```

**真浏览器冒烟**（需要后端带演示数据在跑）：

```powershell
node frontend/e2e/smoke.mjs           # 13 条：登录/错密码/7 个页面无异常/管理员守卫/刷新保登录/退出
```

> 它用 **playwright-core 驱动本机已安装的 Edge/Chrome**（`E2E_BROWSER` 可指定路径），**不下载浏览器**；
> 截图落在 `.probe/e2e-shots/`。**为什么必须真浏览器**：HTTP 级断言证明不了 Vue 挂载、路由守卫、
> Element Plus 渲染与控制台异常——而这正是本次踩到两个坑（preview 不继承 proxy、IPv6 绑定）的地方。

## 改表结构

**不要直接改 `schema.sql`**（它是生成物）。走设计源：

```bash
# 1) 改 tools/schema/designs/*.json
# 2) 重新生成
node tools/schema/generate.mjs
# 3) 补/改 backend/src/test/.../SchemaInitTest.java 的结构断言
# 4) 验证
cd backend && mvn test
```

详见 [`tools/schema/README.md`](tools/schema/README.md)。

⚠️ 改字段后，**已有的 H2 文件库不会自动变更**（幂等脚本对已存在的表会跳过）。开发期请删掉 `backend/data/` 下的库文件重建。

## 已验证 / 未验证

**已实测通过：**

- `mvn clean test` → **274/274**，退出码 0（90 表结构 + 21 身份 + 50 内容 + 22 上架与授权 + 5 MCP
  + **24 NPC 角色卡 + 15 地图 + 36 建筑与落位 + 9 字典 + 2 健康检查**）
- **批次 2（前端 + 字典接口）已落地**：
  - 后端新增 `GET /api/dicts` / `GET /api/dicts/{dictType}`：只返回启用项、组内按 `sortNo` + `itemCode` 升序、
    未知类型返回**空数组不是 404**（前端下拉框与枚举文案的唯一来源，约定 6 不写死中文）
  - 前端 `frontend/`：Vue 3.5 + TS 5.9 + Vite 8.3 + Element Plus 2.14 + Vue Router，**15 个页面**
    （登录 / 注册 / 建店家 / 剧本 / 章节 / 独立章节 / 书架 / 上架 / 分享收件箱 / NPC / 地图 / 建筑 / 落位操作），
    `vue-tsc --noEmit` + `vite build` **exit 0**
  - **真浏览器冒烟**（`frontend/e2e/smoke.mjs`，playwright-core 驱动**本机 Edge**，**不下载浏览器**）**14/14**：
    登录页渲染、错密码被拒且不跳转、登录后进主界面、刷新保登录、7 个页面**零未捕获异常**、管理员守卫、
    **失效令牌首次导航即被送回登录页**、退出登录
- **批次 3（图形化编辑器 + 验收单）已完成**：
  - **地图画布编辑器** `frontend/src/components/map/MapCanvasEditor.vue`：**canvas 渲染**（200×200 实测
    **958ms 出画布、`.el-main` 仅 285 个 DOM 节点**——不是一格一 DOM）；画笔 / 擦除 / 矩形填充 / 摆放建筑 / 选择；
    点与拖动连续绘制；落位覆盖层（完好描边 + ▲ 出入口、**已摧毁用 `dict.color('MAP_CELL_TYPE','RUINS')` + 斜纹**、
    已撤下只画虚线）；待保存改动有独立标记；**只提交改动过的格子**（实测请求体 14 格）
  - **建筑形状编辑器** `frontend/src/components/building/BuildingShapeEditor.vue`：点格子画形状 / 标出入口 / 擦除，
    显示包围盒与出入口数，**无出入口时报警**（40002），`readonly` 供详情页复用
  - **验收单** [`docs/验收单.md`](docs/验收单.md)：环境 → 自动化 → 构建 → 真浏览器冒烟 → 功能链路 → 不变式 →
    **效力边界** → 签字栏
  - **独立验证** [`docs/批次3-验证报告.md`](docs/批次3-验证报告.md)：25 条判据 + 2 条注入式（保存退化成"提交全部格"
    → 请求体 14→400 格变红；配色硬编码 → 像素判据变红）+ 32 文件 SHA256 还原。
    **它抓到 1 个真缺陷**：形状编辑器「标出入口」单击会**多画一格**（无出入口报警消失 → 网格上移 48px →
    指针下换成另一格被 `mouseenter` 当成拖动）→ 修复用**三道闸**：报警固定高度槽位 +
    `ev.buttons === 1` + **指针相对按下点真实位移 ≥1px**（第三道才是治本：慢点击时 `buttons` 仍为 1）；
    复验给出正面与反面证据（C17e 慢点击 +1、C17f 真实拖动 +4/+3），并证明**没有误伤正常拖动**
- **验收期间发现并修复 3 个缺陷**（都由用户点出来的；每个都补了回归判据，避免"修好又漂回去"）：
  1. **身份与退出按钮漂在页面左侧中部**——`AppLayout` 的**内层** `el-container` 被错绑成窄屏方向，
     宽屏下 `el-header` 变成「侧栏与内容之间的一列」；修为内层恒 vertical，并在冒烟里新增
     「顶部身份栏在右上角」判据（量 `boundingBox`，因为既有判据只断言"能渲染、无异常"，照不到几何位置）。
  2. **已撤下的落位仍列在列表里**——改为默认只显示「完好 + 已摧毁」（废墟还在图上、仍占格子），
     「已撤下」收进「显示已撤下（历史）」开关；**数据一行不少**（约定 2：状态不是删除，verifier 查库交叉验证过）；
     顺带修掉过滤后操作列 `placements[$index]` **会点错行**的隐藏 bug（verifier 用"隐藏行先建"的夹具专门打过这个靶子）。
  3. **废墟的「可通行 / 不可通行」在画布上分不出来**——落位覆盖层画在"不可通行叉"之后把它盖住了；
     改为**最后**按生效值补画通行性与消耗标记（跨表决策 29 的"这一格现在能不能走"）。
     注入实验（把叉挪回覆盖层之前）使判据立刻变红 → 判据不是空转通过。
- **批次 2 的独立验证**（[`docs/批次2-验证报告.md`](docs/批次2-验证报告.md)，含复验章节）：验证者在**新构建**上自跑
  `pnpm build`（exit 0）、我方冒烟 14/14、**它自己的真浏览器探针 19/19**（Edge 141 + playwright-core，
  全程 `pageerror` = 0）、后端 274/274（沿用——后端源码本轮未变）；**2 条注入式验证**
  （把 `dict.label` 改成返回码值 → B3 红；去掉 `adminOnly` → B5a/B5b 红）之后
  **30 个文件 SHA256 全量一致**才认定还原。
  **它抓到一个真缺陷、已修**：失效令牌**首次**导航会被放行到受保护页（要第二次导航才回登录页）——
  修法是路由守卫在 `refreshMe()` 之后**重判一次登录态**，并把该场景固化成冒烟第 14 条（修复后 B8b 红→绿）。
  效力边界（报告里写明）：**无**像素级视觉验收、**无**多浏览器矩阵、**无**性能压测、写入成功路径未逐条点击、
  **真实跨域 CORS 仍未验**（D3 仍开放）。
- **两条环境坑（实测，都已修）**：① `vite preview` **不继承** `server.proxy`——少了 `preview.proxy`，
    preview 模式下 `/api` 全 404、登录必失败；② Vite 默认绑 `localhost` 在本机**只落 IPv6**，
    `http://127.0.0.1:5173` 拒连（第一轮冒烟 13 条全 FAIL 的真因）→ 已显式 `host: '127.0.0.1'`
- **批次 1（NPC 角色卡 / 地图 / 建筑与落位）已落地**，共 29 个接口、75 条端到端用例：
  - **NPC 角色卡**：只落身份类字段（数值列不写、不进响应），卡主与 `kind=NPC` 由服务端填；
    别人的卡 40406、非卡主 40302、玩家写接口 40300；数值列零写入由查库断言钉住
  - **地图**：建图**一次性生成 n×m 行**、格子**批量 upsert**（越界 40003、字段 40000、尺寸越界 40005）、
    归属跟着**章节归属方**走（含「剧本转让后地图归属跟着走」这条用例）
  - **建筑与落位**：形状不可改、缺出入口 40002；落位**服务端物化**、越界 40004、与 INTACT 落位重叠 40905；
    **摧毁**→ 整栋状态 DESTROYED 且格子降级为 `RUINS`（其余列逐格不变，jdbc 断言）；**撤下**→ REMOVED
    且格子一格不动、露出地图底色；授权复制（40304/40408 分档）、转让**不影响已落位**（Q-65）
  - 判法总纲落地：**不可见 → 404，看得见但不许写 → 403**（地图 40407 / 建筑 40408 / 可见非我 40302）
- **批次 1 的独立验证**（`docs/批次1-验证报告.md`，验证者自己重跑、不采信开发成员转述）：
  两次 `clean test` 均 263/0/0、独立探针 **152 条断言 151 条与契约一致**（唯一红线是**验证者自己的判据写错**，
  复核后未改代码）、**2 条注入式验证**（摘掉尺寸上限、摘掉 RUINS 降级 → 对应用例精确变红）→
  **130 个源文件 SHA256 全量比对一致**后还原、复跑全绿；报告写明效力边界与未覆盖项
- **验证者报的 3 条非阻断问题全部处理**：① 契约补「转让接收方是玩家 → 40000」；② §7.2 坐标措辞纠正；
  ③ **`/api/health` 原先返回裸 body**（与 §1.1 冲突且**零测试覆盖**——263 全绿证明不了它）——
  已改为统一包装，并新增 `HealthApiTest` 钉住「包装形状」与「`publicTables` == `schema.sql` 建表语句数」
  （后者会在「改了设计源但开发库没重建」时变红）
- 30 张表 / **364 个字段**（字典 / 用户 / 剧本 / 章节 / 角色卡 / 种族 / 职业 / 职业等级经验 / 物品 /
  天赋 / 技能 / 角色持有物品 / 角色天赋 / 角色技能 / 战役角色卡 / 书架 / 书架剧本 / 战役 / 战役成员 /
  场次 / 出勤 / 剧本分享 / **地图 / 地图格子 / 建筑 / 建筑格子 / 建筑落位 / 落位格子 / 建筑授权 / 属性值**）
  由 `designs/*.json` 经 ctdutil 2.2.0 生成，在 H2 2.4.240 上落地：列类型/长度/精度全对，中文注释逐字一致
  （其中角色卡 `T_CHARACTER` **32 列**）
- **ctdutil 升级 2.1.0 → 2.2.0 已复核**：版本锚定触发 → 自测 520/520 → 对已有 6 张表的输出**逐字节未变**
  （只多出战役表段落）→ `unique: true` 在 H2 2.4.240 上实测生效 → 才更新锚定
- 字典种子 82 条按「不存在才插入」落库；并已反向验证——改成覆盖式写入时该测试立刻变红
- 战役「进度」按口径**只从最新场次推导**：战役表里已无 `current_chapter_id`（有守卫断言其不存在，
  实测把它加回去测试立刻变红）；查进度走「场次号最大的那一场」
- 战役名单可用：成员表 join 用户表能读出玩家昵称
- 唯一约束写进设计源后**新路径也验过**：把 `"unique": true` 改成 false → 生成的变普通索引 → 重复加入测试立刻变红
- **唯一约束真的拦得住**，且每条都做过反向验证（抽掉约束 → 对应测试变红）：
  - 字典 `(类型, 代码)`、用户 `登录账号`、章节 `(剧本, 章节序号)`、书架 `(书架, 剧本)`
  - 角色持有物品 `(角色, 装备槽)`、角色天赋 `(角色, 天赋)`、角色技能 `(角色, 技能)`
- **同时防「约束加过头」**，五条反向守卫都验证过：不同剧本同章节序号、不同书架同剧本、
  同一店家多个书架、同一手机号多账号、同一份天赋/技能被不同角色分别拥有 —— 偷加约束它们会变红
- 章节内容长度受控：正好 20000 字能存，20001 字被库拦下（**不会静默截断**）
- 脚本幂等：连续执行两次不报错；并已反向验证——拆掉 `if not exists` 后测试确实变红
- **角色卡 `T_CHARACTER` 是「卡主名下的全局资产」（明确口径：可跨战役复用）**，三条守卫都反向验证过：
  把 `campaign_id` 列加回设计源 / 给 `user_id` 加唯一约束 / 把 `backpack_item_id` 或 `exp_to_next`
  加回卡上，对应测试**立刻变红**（详见 `docs/表设计总览.md` 跨表决策第 11、12、15 条）
- **六个装备位置走关联表 + 字典槽位**（不是卡上的六列），且「背包里可以散放任意多件」这条设计所依赖的
  H2 语义**已实测**：唯一索引里多行 NULL 互不相等（`manyLooseItemsCanSitInBackpack`）
- **生命值 / 精神值各有「当前 + 上限」两个字段**（业务规则契约 Q-07 口径）：把 `max_health_point`
  故意改成字符型，`characterColumnTypesMatchDesign` 立刻变红（退出码 1）
- **「战役 × 角色卡」关联表 `T_CAMPAIGN_CHARACTER` 已落地**：玩家的卡与 NPC 共用一张表。
  两条被否掉的设计都有守卫——关联表上不该有卡主快照、`T_CAMPAIGN_MEMBER` 上不该有 `active_character_id`；
  实测各加一条回去，测试立刻变红（**两条断言分别独立验过**：一次注入只红到第一条就停了，单独再跑才验到第二条）
- **职业等级经验曲线表 `T_PROFESSION_LEVEL_EXP` 已落地**：唯一约束 `(职业, 职业等级)` 拦得住重复；
  反向验证：抽掉该约束 → 重复插入测试变红。**反过来的守卫**也验过——不同职业各有「1 级」曲线不会被拦
- **背包容量按体积算，所以物品也必须有体积**：`T_ITEM` 加了 `volume` / `capacity` 两列；
  反向验证：把 `volume` 故意改成字符型 → `itemVolumeAndCapacityAreIntegers` 立刻变红（退出码 1）
- **身份链路已跑通并做了反向验证**（Spring Security 7 + 无状态 JWT，真实 HTTP 打到随机端口）：
  12 条端到端用例，其中三条是"必须被拒"（密码错、账号不存在、无令牌）；
  反向验证两组——把 `Roles.SHOP_OR_ADMIN` 退回 `hasRole('SHOP')` → **管理员放行那条红**；
  去掉 resource-server 的 401 出口 → **无效令牌那条红**（而缺失令牌那条仍过，说明两处出口各管一段，只改一处会漏一半）
- 密码 BCrypt 落库（测试断言 `password_hash` 以 `$2` 开头且不等于明文）；
  **账号不存在与密码错误返回逐个字段相同**的响应，防账号枚举
- **密码强度策略已落地**（Q-49：9~13 位、字母+数字、无特殊字符）：
  7 条子规则各有独立用例（只测一个"非法密码"的话，删掉任一条检查都可能还是绿的）；
  反向验证**两条子规则各验一次**——去掉「字母+数字」判定 → 报「只有字母，没有数字」；
  去掉「特殊字符」判定 → 报「含特殊字符」；还原后复绿
- **预设管理员与店家账号已落地**（Q-48）：启动引导「不存在才创建，绝不覆盖」；
  管理员建店家账号。
  反向验证两组——去掉存在性判断 → 引导第二次运行直接抛「登录账号已被占用」；
  把接口权限从 `hasRole('ADMIN')` 放宽成「店家也能建」→ 「只有管理员能建店家账号」那条红
- **「手机号登录」口径已撤回**（Q-50：它与「一个手机号可绑多个账号」不可能同时成立）。
  手机号仍是可重复的联系方式——**盯着"不许给 phone 加唯一约束"的反向守卫一行代码都没改**，
  并补了一条端到端用例证明撤回没被扩大成"顺手把 phone 也改了"
- **内容链已跑通**（剧本 / 章节，20 条端到端用例），**应用层校验第 16 条首次真正落地**：
  「只有店家（含管理员）能创建内容」写在接口上，「店家也不能改别人的内容」写在服务层（错误码 40302 与 40300 分开）。
  反向验证三组——去掉 `@PreAuthorize` → 玩家能建剧本（红）；去掉归属判定 → 能改别人的剧本（红）；
  去掉唯一约束的错误翻译 → 重复章节序号变成 **500 而不是 409**（红）
- **测试基座抽出来了**（`AbstractApiTest`）：所有端到端测试共用同一个 Spring 上下文，
  内容链那 20 条用例只花 5.8 秒；后面还有四个模块，不必再复制一遍 HTTP 辅助方法
- **MCP 适配层已接入**（Spring AI 2.0.1 + `spring-ai-starter-mcp-server-webmvc`，协议 `STREAMABLE`，端点 `POST /mcp`）：
  暴露 **3 个只读工具**，全部是既有 Service 的一层包装，**规则不重写**。
  官方文档明确这个 starter **自己不提供任何鉴权**（默认"任何能连到端口的客户端都能调用全部工具"），
  所以鉴权由 `SecurityConfig` 兜住——实测**匿名 401**。
  反向验证一条：把 `/mcp` 加进 `permitAll` 名单 → `anonymousCannotReachMcpEndpoint` **红**。
  值得记的是**伪造令牌那条测试照不到这个回归**（资源服务器先拦了），只有匿名那条能抓到。
  详见 [`docs/MCP适配层.md`](docs/MCP适配层.md)
- **内容的可见性与状态机已落地**（Q-52 / Q-53）：拥有者看得到全部、其他人只看得到「已发布」，
  **不可见返回 404 而不是 403**（403 等于承认这东西存在）；状态在相邻状态间**双向可走**（草稿 ←→ 已发布 ←→ 已归档）。
  反向验证**分两层各验一次**——去掉剧本层可见性判定 → 3 条红；去掉章节层过滤 → 另 2 条红
  （只验一次的话，另一层是否生效是不知道的）
- **内容转让已落地**（Q-51 / Q-54）：只有已发布的可转让、即刻生效、接收方须是店家、
  **章节随剧本一并跟随**。这里抓到一个**假通过**并修掉了：章节的权限判定本来就看剧本的创建者，
  所以「新拥有者可改章节」这条权限断言**照不到**章节 `creator_id` 有没有同步更新；
  改成查库断言后，禁掉同步逻辑立刻变红（详见 `ContentTransferService` 的注释）
- **独立章节已落地**（Q-55 / Q-56）：章节可以**先于剧本创建**（`scenario_id`、`chapter_no` 都为空），
  之后**挂到**某个剧本上、也能**摘下来**变回独立章节；**未构成剧本时可以单独转让**。
  由此章节的归属分成两支——构成剧本时看**剧本的创建者**，独立章节看**自己的 `creator_id`**。
  反向验证：Q-55 四组（去掉独立章节那一支 → 7 条红；去掉挂载目标归属校验、去掉"已挂载不能再挂"、
  去掉"已构成剧本不能单独转让"各 1 条红）；Q-56 一组（同时去掉归属校验、状态前提与序号清空 → 3 条红）
- **「章节主键改递增 ID」的提议经实测后撤回**：ctdutil 源码里**根本没有自增支持**；
  H2 虽能事后 `ALTER`，但四种写法里**只有 `SET GENERATED BY DEFAULT` 是语义幂等的**，
  另外三种会让应用**第二次启动时静默把自增计数器打回起点**。
  完整复核记录在 [tools/schema/README.md](tools/schema/README.md) 的约定 1 下，探测脚本 `.probe/IdentityProbe.java` 可复跑
- **上架与授权已落地**（应用层校验第 **15、3、4** 条）：
  剧本**已发布才能上架**；能上架的 = **自己创作的 ∪ 别人分享给他的**；
  分享的**分享者必须是剧本当前作者**。
  三条里最值钱的是**分层**：第 4 条在**读取时**判定，所以「剧本转让后旧分享自动失效」
  不依赖转让时有没有清理数据。转让时确实会顺手把旧分享标成已撤回，但那是**数据卫生**——
  **删掉它，权限用例照样全绿**。
  于是反向验证分了四层各打一次（见下），并专门加了一条
  `transferEnforcementDoesNotDependOnCleanup`（人为把清理结果改回去）来逼出「读取时判定」那一层
- **契约 Q 清单有了可执行的一致性检查**：`node tools/docs/check-q.mjs`。
  它核对照「声明条数 == 清单实际条数」「不重复」「同一条不会既已答又留在清单里」
  「已答 ∪ 待确认 == 1..最大编号（连续无缺号）」。
  固化它的理由很具体：这类错误**已经犯过两次**（重写文档时丢掉 Q-14、把 Q-55 标成已答却忘删行），
  而用临时手敲的命令来查本身也会错——固化前那条手敲命令就把变更日志里的 `**Q-55**` 当成了清单项，报出一个假红。
  脚本本身也做了反向验证：删掉一条已答的 Q，它报「编号不连续，缺：15」并退出码 1
- **地图与建筑 7 张表已落地**（跨表决策 25–31）：`T_MAP` / `T_MAP_CELL` / `T_BUILDING` / `T_BUILDING_CELL` /
  `T_MAP_BUILDING` / `T_MAP_BUILDING_CELL` / `T_BUILDING_SHARE`；角色卡 `T_CHARACTER` 加 `max_stamina_point`
  （体力点拆成当前 + 上限）。四条明确口径：**一章一张地图**、**落位即逐格物化**（改建筑模板不影响已落位）、
  **整栋一起被摧毁**（状态记在落位 `T_MAP_BUILDING` 上，不逐格）、移动消耗**逐格不同**（落在格子的 `move_cost`）。
  注入式反向验证**一次打 6 处回退**，恰好红到对应的 6 条守卫（外加 2 条注释守卫连带）：
  抽掉 `uq_t_map_chapter` → `oneChapterHasExactlyOneMap` 红；把 `map_id` 加回建筑 → `buildingIsReusableAcrossMaps` 红；
  把 `building_id` 加回地图格子 → `mapCellCarriesNoBuildingColumns` 红；把 `map_id` 加回落位格子 →
  `materializedCellDoesNotDuplicateMapId` 红；把 `max_mind_point` 加回角色卡 → `onlyStaminaPointGotSplitInThisRound` 红；
  给落位加「一张图一个建筑」唯一约束 → `oneBuildingCanBePlacedManyTimes` 红（这条防的是**约束加过头**）
- **Q-60 ~ Q-66 一次拍完并落地**：新增通用属性值子表 `T_ATTR_VALUE`
  （`owner_type` + `owner_id` + `attr_code` + `num_value`；属性走字典 `MAP_ATTR`，**加属性不用迁移表**）、
  字典 `ATTR_OWNER_TYPE`（地图 / 地图格子 / 建筑格子 / 落位格子）、`MAP_CELL_TYPE` 加「**废墟**」。
  四条口径：**同图可摆多份**（Q-64）、**转让不影响已落位的落位——它归地图方**（Q-65）、
  **免消耗先用文本**（Q-66）、**移动消耗不进属性表**（否则与 `move_cost` 两个来源）。
  拍板后待确认净减 5 条（42 → **38**），并发现一处新空白：**战斗规则本身还没定义** → 登记 **Q-67**
- **这一轮的反向验证（4 处注入，先 `clean`）**，恰好红到 4 条目标守卫 + 1 条注释守卫连带：
  抽掉 `uq_t_attr_value` → `oneValuePerSubjectAndAttribute` 红；给属性表加 `map_cell_id` 列 →
  `attrValueUsesPolymorphicOwnerInsteadOfFourColumns` 红；给 `MAP_ATTR` 加 `MOVE_COST` 码值 →
  `movementCostIsNotAnAttributeCode` 红；从 `MAP_CELL_TYPE` 抽掉「废墟」→ `dictSeedRowsAreLoaded` 红
- **反向验证必须先 `clean`**：这次注入第一次跑是 `Errors: 85`，根因是
  `comment on column public.t_building.map_id` 报 `Column "MAP_ID" not found`——
  因为 `create table if not exists` **不会给已存在的表加列**（同一个坑，本文件下面「改表结构」一节也写了）。
  第二次带 `clean` 重建库，才拿到上面那 6 条精确变红
- `generate.mjs --check` 漂移检查（并已反向验证：注入漂移 → 退出码 1）
- 沙箱约束（工作区外写入被拒；`-Dmaven.repo.local` 实测**未能**覆盖 settings.xml 的 `<localRepository>`，必须用 `-s`）见环境清单第 4 节

**尚未验证 / 未做：**见 [`docs/待办事项.md`](docs/待办事项.md)——**还没做的事只有那一份清单**
（A 等拍板 / B 等规则文档 / C 写代码时落地 / D 工程交付 / E 本机环境）。本文不再各记一份，
免得几处清单慢慢对不上、而读者不知道信哪一份。

属于**设计约束**（不是待办，留在这里）：

- 19 条唯一约束写在各设计源里（`"unique": true`；地图与建筑那一轮加了 5 条、属性值表加了 1 条，实测计数）；
  `manual/constraints.sql` 保留为空逃生口。
  迁移时顺手清掉了 `T_DICT_ITEM` 上一处**同列重复索引**的既有冗余
- **不使用外键**（项目口径，见 `tools/schema/README.md` 约定 7）。表之间的关系全部由应用层保证

## 遗留的临时目录（均已 gitignore，可随时删除）

`.env-probe/`（环境实测最小闭环）、`.ctdutil-probe/`（ctdutil 早期探针产物）、`.m2repo/`（沙箱用 Maven 本地仓库）、`.sandbox/`。
