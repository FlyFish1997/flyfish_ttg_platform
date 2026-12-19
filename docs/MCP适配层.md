# MCP 适配层

> 让 AI 客户端（Claude Desktop、IDE 里的 agent、自研 MCP 宿主等）调用本系统的业务动作。
>
> **本文只写当前版本的口径与用法**，不记开发过程。演进历史见 [`批次文档/`](./批次文档/README.md)。
> 边界与安全口径的契约正本见 [接口契约.md](./接口契约.md) **§86 / §87 / §166**。

## 1. 概况

| 项 | 值 |
|---|---|
| 依赖 | `spring-ai-starter-mcp-server-webmvc`（2.0.1，随 Spring AI BOM） |
| 传输 | `STREAMABLE`（Streamable HTTP；**不是** SSE，SSE 自 Spring AI 2.0 起已弃用） |
| 端点 | `POST /mcp` |
| 工具 | **163 个** = **57 个只读** + **24 个非破坏性写**（新建 / 复制 / 发放 / 落位 / 上传 / upsert）+ **82 个改动既有记录的写**（2026-12-19 新增内容创作「人格」7 个：2 只读 + 1 新建 + 4 改动既有记录） |
| 范围 | **2026-12-19 口径（以本次为准）**：【内容创作】与【定义与价格】两个菜单下**店家能操作的全部功能**都已开放为 MCP 工具，含改 / 删 / 启停 / 发布 / 归档 / 转让 / 授权 / 撤回 / 定价 / 发放 / 上传；此前「只开新建」的口径被本次覆盖 |
| 鉴权 | 必须带令牌：匿名 **401**，伪造令牌 **401**，玩家令牌 **40300**（工具只对店家 / 管理员开放） |
| 身份 | 一律取**调用者令牌**，不引入服务账号（见第 5 节） |
| 测试 | `McpFlowTest` **15 条** + `McpDomainFlowTest` **5 条**端到端（新增 `personaToolsAreFullyOpenAndOwnerScoped`）；`tools/smoke/mcp-handshake.mjs` **258 项**断言（不依赖 SDK；本批只同步计数常量，未重跑真后端） |

**为什么范围这么大**：用户 2026-12-19 拍板「把【内容创作】和【定义与价格】菜单下的所有店家能操作的功能都开放成 MCP」。
所以 MCP 现在不再只是「发现 + 新建」——页面上店家点得到的每个动作都有同名工具（命名与映射见第 3 节）。
**同一道边界不变**：MCP 只是既有 Service 的又一层入口，权限、归属、可见性、状态机、全部业务校验都由 Service 判定，
MCP 层不重写规则、不借用服务账号、不接受请求体里的 `creatorId` / `ownerId` / `userId`（业务目标如 `toUserId` / `shopId` 除外）。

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

**为什么是 webmvc 版**：本项目是 Spring MVC，不是 WebFlux。**为什么是 `STREAMABLE`**：SSE 自 2.0.0 起弃用；
STATELESS 在 WebMVC 下不支持回问客户端（elicitation / sampling）。Spring AI 2.0.x 支持 Boot 4.0.x / 4.1.x（本项目 4.1.1）。

## 3. 暴露了哪些工具（163 个）

**入参形态**只有两种：

- **`input` 形态**：工具只收一个专用入参 record，`arguments` 写成 `{"input": {...}}`。所有 `create_*` / `update_*`、
  带嵌套数组或可选字段的写操作（如 `save_scenario_forbidden`、`upsert_map_cells`、`set_shop_price`、`upload_image`）都用这种。
- **扁平形态**：纯标量参数（无参、单个 id、或几个动作参数），`arguments` 直接写 `{"scenarioId":"..."}`。
  个别可选标量（如 `leave_map` 的 `mapId`、`unequip_npc_item` 的 `confirm`）在同一层标 `required=false`。

每张表里「形态」列标 `input` 的即 `{"input":{…}}`，标 `扁平` 的把列出的参数键直接放在 `arguments` 顶层。

### 3.1 内容创作 — 剧本（20 个）

| 工具 | 形态 | 说明 |
|---|---|---|
| `list_my_scenarios` | 扁平（无参） | 当前身份创建的剧本（含状态） |
| `get_scenario` | 扁平 `scenarioId` | 剧本详情（可见性同 REST：拥有者看全部，其他人只看到已发布） |
| `create_scenario` | input：`scenarioName` 必填；`scenarioSummary` / `worldviewId` / `coverUrl` 可选 | 新建剧本（草稿） |
| `update_scenario` | input：`scenarioId` 必填；`scenarioName` / `scenarioSummary` / `coverUrl` 可选 | **部分更新**：`null`/不传 = 不改；`coverUrl=""` = 清空自定义封面回默认 |
| `publish_scenario` | 扁平 `scenarioId` | 草稿 → 已发布（要求下属章节都已发布） |
| `unpublish_scenario` | 扁平 `scenarioId` | 已发布 → 草稿 |
| `archive_scenario` | 扁平 `scenarioId` | 已发布 → 已归档 |
| `unarchive_scenario` | 扁平 `scenarioId` | 已归档 → 已发布 |
| `transfer_scenario` | 扁平 `scenarioId`、`toUserId` | 转让已发布剧本（章节一并跟随；接收方须为店家） |
| `set_scenario_worldview` | 扁平 `scenarioId`、`worldviewId`（可为 null/不传 = 解挂） | 挂载 / 换挂 / 解挂世界观（首次发布后冻结） |
| `get_scenario_worldview` | 扁平 `scenarioId` | 剧本世界观区（`source` = `NONE` / `LIVE` / `SNAPSHOT`） |
| `get_scenario_forbidden` | 扁平 `scenarioId` | 三份禁用清单（技能 / 天赋 / 物品，带定义视图） |
| `list_scenario_forbidden_candidates` | 扁平 `scenarioId`、`forbiddenType`（`SKILL` / `TALENT` / `ITEM`） | 可加入清单的候选定义（服务端已按候选范围过滤） |
| `save_scenario_forbidden` | input：`scenarioId`、`talentIds`、`skillIds`、`itemIds` **四项均必填** | **整体替换**三份清单；清空某列必须显式传 `[]` |
| `list_scenario_shares` | 扁平 `scenarioId` | 该剧本的分享记录（含已撤回） |
| `share_scenario` | 扁平 `scenarioId`、`toUserId` | 分享给同组店家 |
| `revoke_scenario_share` | 扁平 `scenarioId`、`shareId` | 撤回分享 |
| `list_shares_to_me` | 扁平（无参） | 别人分享给我的剧本 |
| `create_scenario_chapter` | input：`scenarioId`、`chapterNo`、`chapterName` 必填；`chapterContent` 可选 | 在自有剧本下新建章节 |
| `list_scenario_chapters` | 扁平 `scenarioId` | 某剧本下的章节（不含正文，只有摘要） |

### 3.2 内容创作 — 独立章节（9 个）

| 工具 | 形态 | 说明 |
|---|---|---|
| `create_standalone_chapter` | input：`chapterName` 必填；`chapterContent` 可选 | 新建独立章节（未挂剧本） |
| `list_my_standalone_chapters` | 扁平（无参） | 我创建的、未挂载的独立章节 |
| `get_chapter` | 扁平 `chapterId` | 章节详情（含正文） |
| `update_chapter` | input：`chapterId` 必填；`chapterName` / `chapterContent` 可选 | 部分更新（`null` = 不改） |
| `attach_chapter` | input：`chapterId`、`scenarioId`、`chapterNo` 均必填 | 把独立章节挂到自有剧本 |
| `detach_chapter` | 扁平 `chapterId` | 摘成独立章节（已发布 / 已归档的剧本不允许摘） |
| `publish_chapter` | 扁平 `chapterId` | 草稿 → 已发布 |
| `unpublish_chapter` | 扁平 `chapterId` | 已发布 → 草稿 |
| `transfer_chapter` | 扁平 `chapterId`、`toUserId` | 单独转让**已发布的独立章节** |

### 3.3 内容创作 — 世界观（12 个）

| 工具 | 形态 | 说明 |
|---|---|---|
| `list_my_worldviews` | 扁平（无参） | 我创建的世界观（含停用） |
| `list_shared_worldviews` | 扁平（无参） | 有效授权给我的世界观 |
| `list_attachable_worldviews` | 扁平（无参） | 可挂载候选（我创建的 ∪ 被授权的，仅启用） |
| `get_worldview` | 扁平 `worldviewId` | 详情（创建者或被授权者） |
| `create_worldview` | input：`worldviewTitle` 必填；`worldviewContent` / `coverUrl` 可选 | 新建 |
| `update_worldview` | input：`worldviewId` 必填；`worldviewTitle` / `worldviewContent` / `coverUrl` 可选 | 部分更新；`coverUrl=""` 清空自定义封面 |
| `enable_worldview` / `disable_worldview` | 扁平 `worldviewId` | 启用 / 停用（幂等） |
| `list_worldview_shares` | 扁平 `worldviewId` | 授权记录（含已撤回，仅创建者） |
| `share_worldview` | 扁平 `worldviewId`、`toUserId` | 授权同组店家 |
| `revoke_worldview_share` | 扁平 `worldviewId`、`shareId` | 撤回授权 |
| `transfer_worldview` | 扁平 `worldviewId`、`toUserId` | 转让给同组店家（管理员不接、不能发起） |

### 3.4 内容创作 — 书架 / 别人分享给我的（9 个）

| 工具 | 形态 | 说明 |
|---|---|---|
| `list_my_bookshelves` | 扁平（无参） | 我的书架 |
| `get_bookshelf` | 扁平 `bookshelfId` | 书架详情（含上架条目） |
| `create_bookshelf` | 扁平 `bookshelfName` | 新建书架 |
| `update_bookshelf` | 扁平 `bookshelfId`、`bookshelfName` | 重命名 |
| `enable_bookshelf` / `disable_bookshelf` | 扁平 `bookshelfId` | 启用 / 停用（幂等） |
| `shelve_scenario` | 扁平 `bookshelfId`、`scenarioId` | 上架剧本（仅已发布且我能上架的） |
| `delist_scenario` | 扁平 `bookshelfId`、`scenarioId` | 下架条目 |
| `list_shelvable_scenarios` | 扁平（无参） | 我能上架的剧本 = 自创 ∪ 别人分享的（已发布） |

### 3.5 内容创作 — NPC 角色卡（26 个）

| 工具 | 形态 | 说明 |
|---|---|---|
| `list_my_npc_characters` | 扁平（无参） | 我名下的 NPC 线角色卡（NPC + 固定物建筑模板，不含玩家卡） |
| `get_npc_character` | 扁平 `characterId` | NPC 卡详情 |
| `create_npc_character` | input：`characterName` 必填；`gender` / `raceId`（**NPC 必填**，固定物建筑卡可不填）、`characterKind`（缺省 `NPC`，可 `FIXED_BUILDING`）、`professionId`、`portraitUrl`、`portraitLowUrl`、`portraitDeadUrl`、`background`、`level`、`professionLevel`、五项属性可选 | 只建 NPC 线卡（玩家卡不开放）。等级 ≥ 0；属性合计 ≤ 额度 `10 + 5 × max(0, 等级−1)`；无职业不得给职业等级（服务层判） |
| `update_npc_character` | input：`characterId` 必填；`characterName` / `gender` / `raceId` / `professionId` / `portraitUrl` / `portraitLowUrl` / `portraitDeadUrl` / `background` / `level` / `professionLevel` / 五项属性 均可选 | **只改非空项**；`portraitLowUrl` / `portraitDeadUrl` 传空串清空回默认；数值校验与派生重算在服务层 |
| `enable_npc_character` / `disable_npc_character` | 扁平 `characterId` | 启用 / 停用 |
| `transfer_npc_character` | 扁平 `characterId`、`toUserId` | 转让给店家 |
| `list_copyable_npc_characters` | 扁平（无参） | 被授权给我复制的 NPC（授权 ACTIVE） |
| `share_npc_character` | 扁平 `characterId`、`toUserId` | 授权同组店家 |
| `list_npc_shares` | 扁平 `characterId` | 授权记录 |
| `revoke_npc_share` | 扁平 `characterId`、`shareId` | 撤回授权 |
| `copy_npc_character` | 扁平 `characterId` | 复制卡（卡主自复制不占授权；被授权者复制后授权置 USED） |
| `get_npc_items` | 扁平 `characterId` | 持有物品列表 + 汇总 |
| `add_npc_item` | 扁平 `characterId`、`itemId`、`quantity`（可选，缺省 1） | 加物品（新行散放；先装备背包才能散放非背包物品——服务层判） |
| `equip_npc_item` | 扁平 `characterId`、`characterItemId`、`equipSlot` | 装备到指定槽 |
| `unequip_npc_item` | 扁平 `characterId`、`characterItemId`、`confirm`（可选 Boolean，缺省 false） | 卸下回散放；已装备背包且卡上有散放物品时须 `confirm=true` |
| `remove_npc_item` | 扁平 `characterId`、`characterItemId`、`confirm`（可选） | 移除（状态 REMOVED 并清槽）；确认口径同上 |
| `get_npc_abilities` | 扁平 `characterId` | 卡上天赋 / 技能面板（含 `characterTalentId` / `characterSkillId`） |
| `grant_character_talent` | 扁平 `characterId`、`talentId` | 授予天赋（即装配，定义须启用） |
| `revoke_character_talent` | 扁平 `characterId`、`characterTalentId` | 解除授予（幂等） |
| `grant_character_skill` | 扁平 `characterId`、`skillId` | 授予技能（即装配，受职业技能槽上限约束） |
| `revoke_character_skill` | 扁平 `characterId`、`characterSkillId` | 解除授予（幂等，腾出槽位） |
| `refresh_character_abilities` | 扁平 `characterId` | 刷新同步（按种族 / 职业自带清单补行并授予；MANUAL 行不动） |
| `get_character_effective_attrs` | 扁平 `characterId` | 有效属性（基础 + 天赋 / 被动技能 / 物品 / 状态） |
| `get_npc_persona` | 扁平 `characterId` | 读 AI 人格绑定 |
| `bind_npc_persona` | 扁平 `characterId`、`personaId`（必填 String；**空串 = 解绑**） | 绑定 / 解绑人格（只有 NPC 可绑） |

### 3.6 内容创作 — 地图（21 个）

| 工具 | 形态 | 说明 |
|---|---|---|
| `list_my_maps` | 扁平（无参） | 我名下章节的地图元信息 |
| `create_map` | input：`chapterId`、`mapName`、`rowCount`、`colCount`、`mapType` 必填；`effectDesc` 可选 | 建图（一次性生成 n×m 格） |
| `get_map` | 扁平 `mapId` | 地图元信息（不含格子） |
| `update_map` | input：`mapId` 必填；`mapName` / `mapType` / `effectDesc` 可选 | 改属性（尺寸不可改；`null` = 不改） |
| `delete_map` | 扁平 `mapId` | 物理删除地图并级联清理（格子 / 落位 / 格增减益 / 探索记忆；位置行离场；战役快照不动） |
| `list_map_cells` | 扁平 `mapId` | 全部格子（含 `mapCellId`） |
| `upsert_map_cells` | input：`mapId` 必填；`cells` 必填数组，每项 `rowNo` / `colNo` 必填，`cellType` / `passable` / `moveCost` / `effectDesc` 可选 | 批量 upsert 格子，返回 `{updated:N}` |
| `list_map_characters` | 扁平 `mapId` | 图上角色标记（`status = ON_MAP` 的位置行） |
| `list_map_cell_buffs` | 扁平 `mapId` | 该图全部格增减益挂靠 |
| `attach_map_cell_buff` | input：`mapId`、`mapCellId`、`buffId` 必填；`durationRounds` 可选（1~99，缺省取定义值） | 格挂靠增减益（幂等：重复挂靠 = 刷新持续回合） |
| `remove_map_cell_buff` | 扁平 `mapId`、`mapCellId`、`buffId` | 取消挂靠（对不存在的挂靠幂等成功） |
| `list_map_buildings` | 扁平 `mapId` | 该图建筑落位列表（含物化格） |
| `place_map_building` | input：`mapId`、`buildingId`、`originRow`、`originCol` 均必填 | 建筑落位（游戏建筑模板，物化格子） |
| `remove_map_building` | 扁平 `mapId`、`mapBuildingId` | 撤下落位（让位、露出底色） |
| `destroy_map_building` | 扁平 `mapId`、`mapBuildingId` | 整栋摧毁（格子降级为废墟） |
| `ruin_map_building_cell` | input：`mapId`、`mapBuildingId`、`rowNo`、`colNo` 必填；`passable` 可选 Integer（缺省 0） | 逐格变废墟；**`rowNo` / `colNo` 是地图绝对坐标** |
| `restore_map_building_cell` | input：`mapId`、`mapBuildingId`、`rowNo`、`colNo` 必填 | 逐格恢复（地图绝对坐标） |
| `restore_map_building` | 扁平 `mapId`、`mapBuildingId` | 整栋复原（只允许 `DESTROYED` 的落位，写操作日志） |
| `place_fixed_building` | input：`mapId`、`characterId`、`rowNo`、`colNo` 均必填 | 在地图编辑里放置固定物建筑卡（每次调用从模板新建一个实例） |
| `place_character_on_map` | input：`characterId`、`mapId`、`rowNo`、`colNo` 均必填 | 放置 / 移动角色到地图（自动判定进出建筑） |
| `leave_map` | 扁平 `characterId`、`mapId`（可选；不传 = 所有地图离场） | 角色离场（状态 `OFF_MAP`，行保留） |

### 3.7 内容创作 — 建筑（14 个）

| 工具 | 形态 | 说明 |
|---|---|---|
| `list_my_buildings` | 扁平（无参） | 我创建的、未删除的建筑元信息 |
| `create_building` | input：`buildingName`、`cells` 必填；`buildingDesc` / `destructible` 可选；每格 `rowNo` / `colNo` / `cellType` 必填，`passable` / `moveCost` / `effectDesc` / `isEntrance` 可选 | 新建建筑形状（服务层校验：至少一个出入口、出入口在边缘且相连可通行格等） |
| `get_building` | 扁平 `buildingId` | 建筑详情（含逐格） |
| `update_building` | input：`buildingId` 必填；`buildingName` / `buildingDesc` / `destructible` 可选 | 改属性（形状不可改；`null` = 不改） |
| `enable_building` / `disable_building` | 扁平 `buildingId` | 启用 / 停用（幂等） |
| `transfer_building` | 扁平 `buildingId`、`toUserId` | 转让给店家 |
| `list_copyable_buildings` | 扁平（无参） | 被授权给我复制的建筑（含 `shareId`） |
| `share_building` | 扁平 `buildingId`、`toUserId` | 授权同组店家复制（持久授权） |
| `list_building_shares` | 扁平 `buildingId` | 授权记录 |
| `revoke_building_share` | 扁平 `buildingId`、`shareId` | 作者撤回授权 |
| `abandon_building_share` | 扁平 `buildingId`、`shareId` | 被授权者放弃授权（已复制副本不受影响） |
| `copy_building` | 扁平 `buildingId` | 复制成自己的新建筑（须有有效授权） |
| `delete_building` | 扁平 `buildingId` | 删除（状态 `DELETED`；有生效落位时被拒 `40907`） |

### 3.8 定义与价格 — 物品定义（6 个）

| 工具 | 形态 | 说明 |
|---|---|---|
| `list_items` | 扁平 `itemType`（可选）、`status`（可选 `ENABLED` / `DISABLED`） | 可见的物品定义（含 effects / buffs） |
| `get_item` | 扁平 `itemId` | 物品详情（任意状态可读） |
| `create_item` | input：`itemName`、`itemType`、`volume` 必填；`armorPart`、`capacity`、`itemDesc`、`effectDesc`、`healAmount`、`weaponDamage`、`handHoldMode`、`stackable`、`isCurrency`、`firstStrike`、`reviveEffect`、`attackRange`、`useRange`、`effectRange`、`iconUrl`、`effects[{attrCode,numValue}]`、`buffs[{buffId,durationRounds,targetType,timingType}]` 可选 | 新建物品（恒启用，创建者 = 当前身份） |
| `update_item` | input：`itemId` 必填 + 与 `create_item` 相同的全部字段 | **整体替换**（PUT）：先 `get_item` 读当前完整值再提交完整期望状态；未传的可选字段会被清空 |
| `enable_item` / `disable_item` | 扁平 `itemId` | 启用 / 停用（幂等；店家只能动自己创建的，管理员不限） |

### 3.9 定义与价格 — 技能（11 个）

| 工具 | 形态 | 说明 |
|---|---|---|
| `list_skills` | 扁平 `status`（可选） | 可见的技能定义 |
| `get_skill` | 扁平 `skillId` | 技能详情 |
| `create_skill` | input：`skillName`、`skillType` 必填；`damageValue`、`skillDesc`、`effectDesc`、`costDesc`、`costs[{costType,costAmount,amountMode,itemId,itemType}]`、`buffDurationRounds`、`firstStrike`、`reviveEffect`、`useRange`、`effectRange`、`iconUrl`、`effects[{attrCode,numValue}]`、`buffs[{buffId,durationRounds,targetType}]`、`rangeType`（`SINGLE` / `AREA`，缺省按 effectRange 推断）、`cooldownRounds`（0~99，缺省 0）可选 | 新建技能（恒启用） |
| `update_skill` | input：`skillId` 必填 + 与 `create_skill` 相同的全部字段（含 `rangeType`、`cooldownRounds`） | **整体替换**：先 `get_skill` 再提交完整状态 |
| `enable_skill` / `disable_skill` | 扁平 `skillId` | 启用 / 停用（幂等） |
| `grant_skill_to_players` | 扁平 `skillId`、`playerIds`（List<String>，1~200） | 把技能发放给玩家 → 落入玩家的「我已拥有」PENDING 凭据（不直接装卡、不扣货币；店家只能发给同组玩家） |
| `list_skill_prices` | 扁平 `skillId` | 该技能的全部价格行（含下架） |
| `set_skill_price` | input：`skillId`、`currencyItemId`、`price` 均必填（price 1..999999） | upsert 定价并置 `ENABLED` |
| `enable_skill_price` / `disable_skill_price` | 扁平 `skillId`、`currencyItemId` | 上架 / 下架价格行（幂等；不物理删除） |

### 3.10 定义与价格 — 天赋（11 个）

| 工具 | 形态 | 说明 |
|---|---|---|
| `list_talents` | 扁平 `status`（可选） | 可见的天赋定义 |
| `get_talent` | 扁平 `talentId` | 天赋详情 |
| `create_talent` | input：`talentName` 必填；`talentDesc`、`effectDesc`、`firstStrike`、`iconUrl`、`effects[{attrCode,numValue}]` 可选 | 新建天赋（没有类型 / 等级 / 增减益行） |
| `update_talent` | input：`talentId`、`talentName` 必填；`talentDesc` / `effectDesc` / `firstStrike` / `iconUrl` / `effects` 可选 | **整体替换**：未传的可选字段会被清空 / 回默认 |
| `enable_talent` / `disable_talent` | 扁平 `talentId` | 启用 / 停用（幂等） |
| `grant_talent_to_players` | 扁平 `talentId`、`playerIds`（List<String>，1~200） | 把天赋发放给玩家（同技能的发放口径） |
| `list_talent_prices` | 扁平 `talentId` | 该天赋的全部价格行 |
| `set_talent_price` | input：`talentId`、`currencyItemId`、`price` 均必填 | upsert 定价并置 `ENABLED` |
| `enable_talent_price` / `disable_talent_price` | 扁平 `talentId`、`currencyItemId` | 上架 / 下架价格行 |

### 3.11 定义与价格 — 增减益（6 个）

| 工具 | 形态 | 说明 |
|---|---|---|
| `list_buffs` | 扁平 `status`（可选 `ENABLED` / `DISABLED`；缺省只出启用项） | 可见的增减益定义（含 effects） |
| `get_buff` | 扁平 `buffId` | 增减益详情 |
| `create_buff` | input：`buffName`、`buffCategory`、`effects` 必填；`buffDesc`、`durationRounds`（1~99，缺省 1）、`effectDesc`、`affectBuilding` 可选；`effects` 每项 `effectTarget`、`effectValue` 必填、`attrCode` 可选（`ATTR` 目标必填） | 新建增减益（恒启用） |
| `update_buff` | input：`buffId` 必填 + 与 `create_buff` 相同字段 | **整体替换**（effects 先删后插）；先 `get_buff` 再提交完整状态 |
| `enable_buff` / `disable_buff` | 扁平 `buffId` | 启用 / 停用（幂等） |

### 3.12 定义与价格 — 价格表（3 个）

| 工具 | 形态 | 说明 |
|---|---|---|
| `list_shop_prices` | 扁平 `shopId`（可选） | 该店家的全部店铺价格行。不传 / 空白 = 当前登录账号自己的店；管理员可传任意 SHOP 的 userId（目标非 SHOP → `40000`）；店家查别人的店 → `40302` |
| `set_shop_price` | input：`shopId`（可选，同上缺省 = 自己的店）、`itemId`、`currencyItemId`、`price`（1..999999）均其他必填 | upsert 一条价（改价即覆盖、无删除）。物品须启用、货币须 `isCurrency=1`（服务层判）；店家只能改自己（`40302`） |
| `list_pricing_shops` | 扁平（无参） | **仅管理员**：列出可代定价的 SHOP 账号（与价格表页「选择店家」下拉同源 `GET /api/admin/users?userType=SHOP`）；普通店家调用 → `40300` |

### 3.13 通用 / 只读辅助 / 上传（8 个）

| 工具 | 形态 | 说明 |
|---|---|---|
| `whoami` | 扁平（无参） | 当前令牌账号：`userId` / `nickname` / `userType`（不回登录名与令牌）。建议连接后先调 |
| `list_races` | 扁平 `status`（可选） | 种族定义（含种族值），建 NPC 取 `raceId` |
| `list_professions` | 扁平 `status`（可选） | 职业定义，建 NPC 取 `professionId` |
| `list_race_attrs` | 扁平（无参） | 各种族五项数值（建卡表单的「种族值」） |
| `list_dicts` | 扁平 `dictType`（可选） | 字典码值；不传返回全部分组，传则返回该类型数组 |
| `list_shop_players` | 扁平（无参） | 本组玩家名单（发放技能 / 天赋弹窗的玩家下拉） |
| `list_cell_type_stamina` | 扁平（无参） | 格类型体力表（地图编辑页显示用） |
| `upload_image` | input：`fileName`、`contentBase64` 均必填 | 上传图片到 `/api/assets/uploads/<fileId>` 并返回 `{url}`；支持 PNG / JPEG / WebP、≤2MB（与 `POST /api/assets/images` 同一套 `AssetStorage.store` 校验；Base64 可带 `data:image/png;base64,` 前缀）。上传后的 URL 可填进 `coverUrl` / `portraitUrl` / `portraitLowUrl` / `portraitDeadUrl` / `iconUrl` |

**可见性 / `canManage` / 管理员判定全部按调用者身份算**，与对应 REST 端点同源（`CurrentUser.isShop()`、`Roles.ADMIN.equals(CurrentUser.type())`），这里不另立判据。
`list_pricing_shops` 是唯一带「仅管理员」附加闸门的工具（REST 同端点就是 `hasRole('ADMIN')`），普通店家调用得到 `40300`。

### 3.14 内容创作 — 人格（7 个，2026-12-19 新增）

> 这里的「人格」是 PRD 本地人格配置（`T_PERSONA`），与 NPC 角色卡的 AI 人格绑定（`get_npc_persona` / `bind_npc_persona`，外部 AI 中心人格 ID 字符串）是两回事、互不覆盖。

| 工具 | 形态 | 说明 |
|---|---|---|
| `list_personas` | 扁平 `keyword`（可选 ≤200，多词 AND）、`status`（可选 `ENABLED` / `DISABLED`） | 列出当前身份创建的未删除人格，按更新时间倒序 |
| `get_persona` | 扁平 `personaId` | 人格详情；只有创建者本人可读（他人 40302；不存在 / 已删除 40435） |
| `create_persona` | input：`personaName`、**`worldviewId` 必填**；`title` / **`description`（人格介绍）** / `tags` 可选；**无 systemPrompt** | 新建人格，固定 `ENABLED` 起步，`creatorId` 取当前令牌；`worldviewId` 必须存在且当前身份可见（沿用世界观可见性，40425 / 空白 40000）；tags 去重归一；description ≤4000 字是唯一人格内容 |
| `update_persona` | input：`personaId` 必填；`personaName` / **`worldviewId`** / `title` / **`description`（人格介绍）** / `tags` 可选；**无 systemPrompt** | **部分更新**：null / 不传 = 不改；可选文本空串 = 清空；`personaName` / `worldviewId` 传空白报 40000；`worldviewId` 非 null 时必须可见（不可清空、改挂不清 aiCenterPersonaId）；停用可编辑 |
| `delete_persona` | 扁平 `personaId` | **软删除**：状态置 `DELETED` 留痕（不物理删行）；之后列表不可见、详情 / 启停 / 再删除 40435；返回 `PersonaView`（status=DELETED） |
| `enable_persona` / `disable_persona` | 扁平 `personaId` | 启用 / 停用（幂等）；只有创建者本人可操作，返回更新后的 `PersonaView` |

7 个工具第一行都过 `assertShopRole()`（玩家 40300）；返回 `PersonaView` / 数组与 REST `data` 同形（含 `worldviewId` / `worldviewName` / `aiCenterPersonaId`）。人格「同步到 AI 中心」走独立 REST `POST /api/personas/{id}/sync-ai-center`（创建者本人或 ADMIN 可调，使用平台级 AI 中心连接），不开放为 MCP 工具（与世界观同步一致）。

## 4. 鉴权

### 4.1 starter 自己不鉴权

**【文档】** Spring AI 官方原文：The starters **do not apply any authentication or authorization on their own**...
With the default configuration the MCP endpoint (`POST /mcp` by default) **accepts all requests**。

### 4.2 本项目怎么兜住的

`SecurityConfig` 的 `anyRequest().authenticated()` 本来就覆盖 `/mcp`，另外显式写了 `.requestMatchers("/mcp", "/mcp/**").authenticated()`。
它是冗余的，写出来是为了让这条边界显式、能被测试盯住、也不会被人误加进 `permitAll` 名单。

| 场景 | 结果 |
|---|---|
| 匿名 `initialize` | **HTTP 401**（项目统一包装 `{"code":40100,...}`） |
| 伪造令牌 | **HTTP 401**（走 Spring Security 验签，MCP 层没有另开一条路） |
| 玩家令牌调任何工具 | `isError=true` + 文案含 `40300`（**全部 163 个工具第一行 `assertShopRole()`**；`McpFlowTest.playerTokenIsRejectedByEveryRegisteredTool` 按 `tools/list` + inputSchema 生成占位参数逐个真调） |

### 4.3 上线前还要补的

| 事项 | 状态 |
|---|---|
| MCP 端点只在内网 / 反代白名单后面 | **未做** |
| 工具调用的审计日志 | **未做**（只有业务日志；各业务的写操作留痕沿用 Service 既有逻辑） |
| 按令牌限流 | **未做** |
| 客户端来源校验 | **未做** |

## 5. 身份模型：以调用者令牌行事

工具里取身份用 `CurrentUser`，读的是 Spring Security 上下文——也就是调用方在 `/mcp` 上出示的那张令牌。
权限规则与 REST 完全一致。**刻意不引入服务账号**：用高权限身份代跑等于在业务规则旁边开一条后门，
而这条后门正是 MCP 最容易出的问题——**AI 客户端能做的事比调用者本人多**。

### 5.1 线程模型约束

在 `protocol=STREAMABLE` + `type=SYNC` + Servlet 线程模型下，`SecurityContextHolder` 会传播到工具调用线程，
`CurrentUser.id()` 直接可用，不需要 `TransportContextExtractor`。换成 `type=ASYNC`、WebFlux 或别的传输方式后**必须重测**。

## 6. 写操作开放口径（2026-12-19 起，以本次为准）

**开放范围 =【内容创作】与【定义与价格】两个菜单下店家能操作的全部功能**，共 163 个工具（新增「人格」7 个）：

| 分类 | 数量 | 标注 |
|---|---|---|
| 只读 | 57 | `readOnlyHint=true, destructiveHint=false, idempotentHint=true, openWorldHint=false` |
| 非破坏性写（新建 / 复制 / 发放 / 落位 / 上传 / upsert） | 24 | `readOnlyHint=false, destructiveHint=false`（新建类 `idempotentHint=false`） |
| 改动既有记录的写（改 / 删 / 启停 / 发布 / 归档 / 转让 / 授权 / 撤回 / 定价 / 绑定 / 结算动作） | 82 | `readOnlyHint=false, destructiveHint=true`（幂等性按各 Service 语义如实标注） |

**与旧口径的关系**：批次 89 的「只开放新建 8 项，改 / 删 / 启停 / 转让 / 发布 / 上架 / 分享一律不开放」已被本次用户指令覆盖；
旧 21 个工具名全部保留（`create_*` 的入参有同步扩展：`create_npc_character` 增 `characterKind` / `portraitLowUrl` / `portraitDeadUrl`，
`create_skill` 增 `rangeType` / `cooldownRounds`），并新增 135 个工具。

**靠什么兜底**——不是靠「不开工具」，而是靠结构与既有规则：

1. **权限同源**：每个工具第一行 `assertShopRole()`；之后所有归属 / 可见性 / 管理员放行 / 状态机都由既有 Service 判定（`requireOwnedBy`、`canManage`、组闸等），MCP 层不重写；
2. **身份不可伪造**：`creatorId` / `ownerId` / `userId` / `fromUserId` / `status` / `characterKind`（除建卡时显式选种类）等一律不由请求体决定；只有业务目标（`toUserId`、`shopId`、`currencyItemId`）是入参，目标合法性由 Service 判；
3. **标注如实**：82 个会改动既有记录的工具都标 `destructiveHint=true`，AI 宿主据此决定是否先询问用户；`idempotentHint` 按 Service 文档如实标注；
4. **整体替换有警告**：`update_item` / `update_skill` / `update_talent` / `update_buff` 是 PUT 全量替换语义，description 明确警告「先 `get_*` 读当前完整值，再提交完整期望状态；未传的可选字段会被清空 / 回默认」；`save_scenario_forbidden` 四个字段全必填（清空必须显式 `[]`，防漏传误清空）；
5. **部分更新语义如实描述**：`update_scenario` / `update_chapter` / `update_worldview` / `update_map` / `update_building` / `update_npc_character` 是部分更新（`null` = 不改），description 写明；
6. **`destructiveHint=false` 只给真正不毁既有数据的写**：新建 / 复制 / 发放凭据 / 落位 / 上传 / upsert；其余一律 `true`。
7. **失败原因可读**：异常一律外抛，由 MCP 转成 `isError=true` 可读文本；权限闸门文案带 `40300`（其他业务码不进文案，见第 13 节）。

> **AI 中心仍不走 MCP**：NPC 托管的 AI 中心是外部决策服务，走项目侧的专用出站决策通道；
> 它产出的是「待审建议」，执行由项目校验并（默认）经主持人审核后落地。设计正本见 [`AI托管设计.md`](./AI托管设计.md)。
> MCP 工具开放的是**店家本人**（令牌身份）能做的动作，不改变 AI 中心的通道口径。

## 7. 验证

### 7.1 自动化测试

```powershell
cd backend
mvn -B -ntp -s ../.sandbox/settings.xml test -Dtest=McpFlowTest,McpDomainFlowTest
```

`McpFlowTest` 共 **15 条**：

| 用例 | 盯什么 |
|---|---|
| `anonymousCannotReachMcpEndpoint` / `forgedTokenIsRejected` | 匿名 / 伪造令牌 401 |
| `authenticatedClientCanInitializeAndListTools` | 握手 + `tools/list` 得到的工具集合与三张清单（57 只读 + 24 非破坏性写 + 82 改动既有记录的写 = 163）**完全一致**（不抽样） |
| `listToolsAreMarkedReadOnly` / `createToolsAreMarkedNotDestructive` / `everyToolHasTruthfulAnnotations` | 所有 163 个工具的 `readOnlyHint` / `destructiveHint` 标注与分类一致 |
| `whoamiReportsTheTokenOwner` | `whoami` 三字段与库 / 令牌对得上 |
| `toolResultsObeyTheSameVisibilityRules` | 别人的草稿剧本通过 MCP 也看不到 |
| `playerTokenIsRejectedByEveryReadTool` / `playerTokenIsRejectedByEveryCreateTool` | 玩家令牌调旧 13 个只读 + 8 个新建 → `isError=true` + `40300` |
| `playerTokenIsRejectedByEveryRegisteredTool` | **全部 163 个工具**：按 `tools/list` 的 inputSchema 递归生成满足 required 的占位参数逐个真调 → 每个都必须到达 `assertShopRole()` 拿到 `40300` |
| `shopTokenStillUsesEveryReadTool` | 店家令牌下核心只读工具正常返回（正对照） |
| `createScenarioViaMcpLandsInDatabase` / `createToolsObeyTheSameBusinessRules` / `createToolsRespectOwnership` | 新建落库 + REST 回读、业务码与文案同源、归属 `40302` |

`McpDomainFlowTest` 共 **5 条**（含本批新增人格域，按页面业务链真调并 REST 回读）：

| 用例 | 覆盖 |
|---|---|
| `contentCreationToolsAreFullyOpen` | 世界观建/改/查/授权/撤回/停启/转让；剧本建/改/挂解挂世界观/禁用清单候选与保存/分享与撤回/发布/撤回/归档/恢复/转让；章节建/改/发布/撤回；独立章建/改/挂/摘/发布/转让；书架建/改/上下架/停启/详情 |
| `definitionAndPriceToolsAreFullyOpen` | 物品建/读/改/停启；技能建（含 rangeType/cooldownRounds）/读/改/定价/上架下架/停启/发放给玩家；天赋建/读/改/定价/发放/停启；增减益建/读/列表/改/停启；玩家名单；店铺价格读写与管理员代定价；`upload_image`；`list_pricing_shops` 仅管理员 |
| `npcToolsAreFullyOpen` | 建卡（含三态立绘与种类）/读/改身份与 7 项数值/停启/转让；人格读绑定解绑；有效属性；种族数值；物品加（背包前置）/装备/卸下/移除；天赋与技能授予/解除/刷新；授权/撤回/可复制列表/复制给同组店家 |
| `mapAndBuildingToolsAreFullyOpen` | 地图建/读/改/格子 upsert/列表/图上角色/格增减益挂靠与取消；建筑建/读/改/停启/授权/撤回/放弃/复制/转让/删除；落位/废墟与恢复/摧毁与整栋复原/撤下；固定物建筑建卡与落位；角色站位与离场；删除地图 |
| `personaToolsAreFullyOpenAndOwnerScoped` | 人格建（带 worldviewId）/ 列表 / 关键词与状态过滤 / 详情 / 部分更新（空串清空 + 改挂第二个可见世界观）/ 停用 / 启用 / 软删除；REST 回读 worldviewName 与数据库状态核对；他人列表不可见、跨用户更新按归属规则拒绝（非 40300） |

### 7.2 不依赖 SDK 的冒烟脚本

```powershell
.\start.ps1 -Smoke -Reset     # 独立冒烟库 data-smoke，端口 9091，演示数据
$env:BASE='http://localhost:9091'
node tools/smoke/mcp-handshake.mjs
```

它手写 Streamable-HTTP 的 JSON-RPC，不引任何 MCP 客户端 SDK，退出码 0 表示全过。
**258 项断言**：匿名 401 + WWW-Authenticate、握手、163 个工具与标注（57 只读 / 106 写 / 9 个 `create_*` 非破坏性 / 写工具 `destructiveHint` 如实，计数常量已同步，本批未重跑脚本）、`whoami`、旧只读、
以及本轮新工具的真后端实调（内容 / 定义 / 定价 / 上传 / NPC / 地图 / 建筑逐项读写回读）。

**注意两种响应形状**（详见第 12 节）：`initialize` 回 `application/json`，而 `tools/list` 与 `tools/call` 回 **`text/event-stream`**；
首行是 `id:<uuid>`、响应头不带 charset。

## 8. 已知限制

| # | 限制 |
|---|---|
| 1 | 具体的**产品客户端**（Claude Desktop / Cursor 等）内的 UI 层行为未逐个验证（配置界面能否保存自定义 header、模型是否主动调工具）；协议层已用官方 SDK 客户端验通 |
| 2 | 换 `type=ASYNC` 或 WebFlux 后 `CurrentUser` 是否还拿得到（第 5.1 节的作用域） |
| 3 | MCP 端点加固未做：内网限制、审计日志、限流（第 4.3 节） |
| 4 | 工具返回**字符串化的 JSON**，没有输出 schema（`generateOutputSchema` 没开） |
| 5 | MCP 的错误结果**不带业务码**，只有文案（第 13 节）；客户端只能按文案分支。`40300`（权限闸门）是唯一例外 |
| 6 | `input` 形态与扁平形态并存（第 11 节）；以 `tools/list` 的 `inputSchema` 为准 |
| 7 | 手工令牌 **12 小时过期**，客户端配置是静态的（第 14.4 节）；正路是 OAuth 自动续期（第 15 节） |
| 8 | `update_item` / `update_skill` / `update_talent` / `update_buff` 是整体替换：忘记回传的可选字段会被清空。AI 必须按 description 的警告先读后写 |
| 9 | `upload_image` 走 Base64 文本入参（≤2MB 原图），比浏览器 multipart 上传更占上下文；大图建议先压缩 |
| 10 | 帧率 / 实时战斗桌面（回合行动、地图移动以外）不在本次两个菜单范围内，未新增对应工具 |

## 9. 相关文件

| 路径 | 说明 |
|---|---|
| `backend/src/main/java/com/flyfish/prd/mcp/McpTools.java` | 旧只读：`whoami` + 3 既有 + 9 发现类（13 个） |
| `backend/src/main/java/com/flyfish/prd/mcp/McpCreateTools.java` | 8 个 `create_*` 新建工具（入参已扩展：NPC 种类与三态立绘、技能 rangeType / cooldownRounds） |
| `backend/src/main/java/com/flyfish/prd/mcp/McpToolInputs.java` | 8 个新建工具的专用入参 record |
| `backend/src/main/java/com/flyfish/prd/mcp/McpContentTools.java` + `McpContentInputs.java` | 内容创作：剧本 / 独立章节 / 世界观 / 书架 / 分享（45 个） |
| `backend/src/main/java/com/flyfish/prd/mcp/McpPersonaTools.java` + `McpPersonaInputs.java` | 内容创作 · 人格：列表 / 详情 / 新建 / 更新 / 软删除 / 启停（7 个） |
| `backend/src/main/java/com/flyfish/prd/mcp/McpNpcTools.java` + `McpNpcInputs.java` | NPC 角色卡：改卡 / 启停 / 转让 / 授权 / 复制 / 物品 / 能力 / 有效属性 / 人格（25 个） |
| `backend/src/main/java/com/flyfish/prd/mcp/McpMapTools.java` + `McpMapInputs.java` | 地图：格子 / 地图落位 / 格增减益 / 固定物 / 站位 / 删除（20 个） |
| `backend/src/main/java/com/flyfish/prd/mcp/McpBuildingTools.java` + `McpBuildingInputs.java` | 建筑：改 / 启停 / 转让 / 授权 / 撤回 / 放弃 / 复制 / 删除（12 个） |
| `backend/src/main/java/com/flyfish/prd/mcp/McpDefinitionTools.java` + `McpDefinitionInputs.java` | 物品 / 技能 / 天赋 / 增减益的改、启停、定价、发放与读辅助（29 个） |
| `backend/src/main/java/com/flyfish/prd/mcp/McpPriceAssetTools.java` + `McpPriceAssetInputs.java` | 店铺价格表（查 / 改 / 管理员选店）与图片上传（4 个） |
| `backend/src/test/java/com/flyfish/prd/McpFlowTest.java` | 协议 / 鉴权 / 标注 / 发现新建（15 条，覆盖全部 163 个工具的清单、标注与玩家闸门） |
| `backend/src/test/java/com/flyfish/prd/McpDomainFlowTest.java` | 五域写操作端到端 + REST 回读（5 条，含人格） |
| `tools/smoke/mcp-handshake.mjs` | 不依赖 SDK 的冒烟脚本（258 项；本批同步计数常量 163 / 57 与人格工具名，未真跑） |
| `backend/src/main/java/com/flyfish/prd/security/SecurityConfig.java` | `/mcp` 的鉴权规则、双算法验签、`aud` 校验、吊销查库 |
| `backend/src/main/resources/application.yml` | `spring.ai.mcp.server.*`、`app.jwt.ttl-minutes`、`app.oauth.*` |

工具数与来源核对（源码 `@McpTool(name=...)` 计数）：`McpTools` 13 + `McpCreateTools` 8 + `McpContentTools` 45 + `McpPersonaTools` 7 + `McpNpcTools` 25 + `McpMapTools` 20 + `McpBuildingTools` 12 + `McpDefinitionTools` 29 + `McpPriceAssetTools` 4 = **163**。

## 10. 入参 schema 的硬约束

Spring AI 2.0.1 的 MCP schema 生成器里常量 `PROPERTY_REQUIRED_BY_DEFAULT = true`：
**入参 record 的每个组件默认都是「必填」**，`tools/list` 回出来的 `inputSchema.required` 会全部列进去。
只有显式标 `@McpToolParam(description = "…", required = false)` 的组件才变成可选。

**本项目的规矩**（本轮新工具全部遵守，`McpFlowTest.playerTokenIsRejectedByEveryRegisteredTool` 会按 schema 造参数验每个工具的 schema 可满足）：

1. 新加工具必须写**专用入参 record**，不复用业务 DTO；标量工具参数也逐个 `@McpToolParam`；
2. 每个组件显式写 `required`：该填的 `true`，可缺省的 `false`。不标 = 必填，这个默认值**对本项目是反的**；
3. 嵌套 record（建筑的 `cells`、物品 / 技能的 `effects` / `buffs` / `costs`、地图的 `cells`、增减益的 `effects`）**里层组件也要逐个标**；
4. 「没传 ≠ 0」的数值一律用**包装类型**（`Integer` 而非 `int`），否则缺省会被解码成 `0`；
5. 入参 record 只放业务入参：不放 `creatorId` / `userId` / `ownerId` / `status`（业务目标 `toUserId` / `shopId` 除外）。

## 11. 调用形状：两种并存

**`input` 形态**（一个专用 record 入参，参数名 `input`）：

```jsonc
// ✅ 对
{"name": "update_scenario", "arguments": {"input": {"scenarioId": "s1", "scenarioName": "灯塔之夜改"}}}
{"name": "upsert_map_cells", "arguments": {"input": {"mapId": "m1", "cells": [{"rowNo": 0, "colNo": 0, "cellType": "GRASS"}]}}}
{"name": "upload_image", "arguments": {"input": {"fileName": "cover.png", "contentBase64": "iVBOR..."}}}

// ❌ 错：客户端侧 schema 校验当场拦下
{"name": "update_scenario", "arguments": {"scenarioId": "s1", "scenarioName": "灯塔之夜改"}}
```

写扁平时报 `未找到所需属性"input"`；`input` 写成字符串报 `/input: 已找到 string，必须是 object`。

**扁平形态**（标量参数直接放 `arguments` 顶层）：

```jsonc
{"name": "get_scenario", "arguments": {"scenarioId": "s1"}}
{"name": "share_scenario", "arguments": {"scenarioId": "s1", "toUserId": "u2"}}
{"name": "leave_map", "arguments": {"characterId": "c1"}}          // mapId 可省
{"name": "update_bookshelf", "arguments": {"bookshelfId": "b1", "bookshelfName": "新名"}}
```

**以 `tools/list` 返回的 `inputSchema` 为准**：`required` 里是 `["input"]` 就是 `input` 形态；是参数名就是扁平形态。

> 真正会导致工具侧 NPE 的是另一件事：`input` 是对象但**漏了内层必填字段**（如漏 `scenarioId`），
> 这时 schema 校验能过（漏的是内层必填），才轮到工具内报错。

## 12. 客户端实现的两个坑（自己写客户端时才会遇到）

### 12.1 响应不带 `charset`，按 ISO-8859-1 解码必乱码

`/mcp` 的 `tools/list` / `tools/call` 回 `text/event-stream`，但**响应头里没有 `charset`**。按 ISO-8859-1 解码会把中文读成乱码。
**修法**：取 `byte[]`，自己 `new String(body, StandardCharsets.UTF_8)`。

### 12.2 SSE 首行是 `id:<uuid>`，不是 `event:` / `data:`

同一条流的第一行是 **`id:<uuid>`**（Streamable HTTP 恢复用），后面才是 `event:` / `data:` 行。
**修法**：判「第一个非空白字符是 `{` 才算 JSON，否则按 SSE 逐行取 `data:`」。用「是否以 `event:` / `data:` 开头」判断响应类型会失败。

## 13. 错误码不会出现在 MCP 的错误文案里

Spring AI 的 `createErrorMessage` 只做 `"Error invoking method: " + throwable.getMessage()`（`createSyncErrorResult` 再拼根因 message）。
工具抛 `BizException(PARAM_INVALID)` 时，客户端只拿到业务文案，**拿不到 `40000`**。

**唯一例外**：权限闸门 `assertShopRole()` 刻意把码写进文案——`"没有权限（40300）：…"`，所以玩家令牌被拒时客户端能读到 `40300`。
`list_pricing_shops` 的「仅管理员」文案也带 `40300`。这是有意为之，别把它「统一」掉。

## 14. 客户端接入

### 14.1 端点与传输

端点固定 `POST http://<后端地址>:8080/mcp`（本机 `http://localhost:8080/mcp`；`-Smoke` 是 9091）。
传输方式必须选 **Streamable HTTP**（选成 SSE 的表现是「连上了但工具列表为空」）。

启动日志里应看到 **`Registered tools: 163`**。看不到这行就是没生效。

### 14.2 认证：两种方式，优先 OAuth

| 方式 | 客户端要填什么 | 适用 |
|---|---|---|
| **OAuth（推荐）** | **只填 URL**，其余客户端自己走（发现 → 动态注册 → 开浏览器授权 → 自动续期） | 支持 MCP 2025-06-18 Authorization 的客户端。细节见第 15 节 |
| **手工令牌** | URL + 请求头 `Authorization: Bearer <令牌>` | 老客户端、排查、CI / 冒烟脚本 |

手工令牌取自登录接口（代表该账号，所有工具按这个身份判权限）：

```powershell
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
      "headers": { "Authorization": "Bearer <把令牌粘这里>" }
    }
  }
}
```

**B. 官方 Inspector 手点**：`npx -y @modelcontextprotocol/inspector` → Transport 选 `Streamable HTTP` → URL 填 `http://localhost:8080/mcp` → Headers 加 `Authorization: Bearer <令牌>` → Connect → `List Tools` 应看到 **163 个**。

**C. 命令行一次跑完**：`npx -y @modelcontextprotocol/inspector --cli --transport http --server-url http://localhost:8080/mcp --header "Authorization: Bearer $tok" --method tools/list`

### 14.4 手工令牌 12 小时过期

`app.jwt.ttl-minutes: 720`。客户端配置是**静态**的，令牌一过期所有工具调用立刻变 401。过期后重新取令牌改配置，或改用 OAuth 自动续期（第 15 节）。

### 14.5 调用形状速查

```jsonc
// 只读 / 标量动作：扁平
{"name": "get_item", "arguments": {"itemId": "i1"}}
{"name": "enable_item", "arguments": {"itemId": "i1"}}
{"name": "list_items", "arguments": {"status": "DISABLED"}}

// 新建 / 改 / 带嵌套数组的写：包一层 input
{"name": "create_scenario", "arguments": {"input": {"scenarioName": "灯塔之夜"}}}
{"name": "update_scenario", "arguments": {"input": {"scenarioId": "s1", "scenarioName": "新名"}}}
{"name": "update_item", "arguments": {"input": {"itemId": "i1", "itemName": "新名", "itemType": "OTHER", "volume": 1}}}
```

### 14.6 第一次接入的验收顺序

0. `whoami` —— 确认当前令牌账号；
1. `list_races` —— 无参、只读，通说明令牌与传输都对；
2. `list_my_scenarios` —— 确认身份映射正确；
3. `create_scenario` → `update_scenario` → `get_scenario` —— 确认写与改都能通；
4. `list_my_scenarios` —— 读回上一步改后的名字，确认真的落库。

### 14.7 故障对照

| 现象 | 原因 | 对应节 |
|---|---|---|
| 客户端连不上 / 401 | 没带令牌，或令牌已过期 | 14.2 / 14.4 |
| 看到的内容是别人的 / 建的东西不在自己名下 | 授权账号不对 → 调 `whoami` 确认、解除授权后重新授权 | 3.13 / 15.2 |
| 连上了但工具列表是空 | 传输类型选错（选成 SSE） | 14.1 |
| `未找到所需属性"input"` | 该工具是 `input` 形态，参数写成扁平 | 11 / 14.5 |
| `/input: 已找到 string，必须是 object` | `input` 的值当成了字符串 | 11 / 14.5 |
| 工具调用报 `40300` | 玩家令牌，或普通店家调了仅管理员的 `list_pricing_shops` | 4.2 / 6 |
| 报「只能修改自己创建的内容」 | 动别人的内容（`40302`） | 13 |
| `update_item` / `update_*` 后某些字段没了 | 整体替换语义：未传的可选字段被清空 | 3.8–3.11 / 6 |
| 中文返回乱码 | 客户端按 ISO-8859-1 解码了 | 12.1 |

## 15. OAuth 接入方式

手工令牌是**兜底**；OAuth 是**正路**：客户端自己走授权流程拿令牌并自动续期。两种方式并存。

### 15.1 客户端侧不需要手工做任何事

符合 MCP 2025-06-18 Authorization 章的客户端自己完成：无令牌请求 `/mcp` → 401 + `WWW-Authenticate: Bearer resource_metadata="…/.well-known/oauth-protected-resource/mcp"` → 读 PRM（`authorization_servers` / `scopes_supported`）→ 读 AS 元数据（`token_endpoint_auth_methods_supported` 含 `none`）→ `POST /oauth2/register` 动态注册（可带 `scope`，落库归一化为 `mcp`）→ 打开 `/oauth2/authorize`（**强制 PKCE**）→ 同意页点「同意」→ 换 access token（**15 分钟**）+ refresh token（**30 天**）→ 自动续期；解除授权后立刻失效。

### 15.2 用户要做的只有两件

| 场景 | 动作 |
|---|---|
| 第一次接入 | 在浏览器里**登录并点「同意」** |
| 想撤销某个客户端的访问 | 「我的授权」页 →「解除授权」；管理员可在「OAuth 客户端」页禁用整个客户端 |

> 「我的授权」只对**店家 / 管理员**开放：MCP 工具只给他们用，玩家没有「授权」这回事。

### 15.3 安全边界

| 项 | 口径 |
|---|---|
| 令牌存储 | 服务端只存 SHA-256 摘要，不存原文 |
| 签名算法 | OAuth access token = RS256（公钥经 `/oauth2/jwks` 公开）；登录令牌 = HS256 |
| 签名密钥 | 启动时生成、进程内持有、不落盘：重启后旧 access token 验签失败（客户端用 refresh 换新的） |
| 解除授权粒度 | 到「授权」=「一个用户 × 一个客户端」，不提供撤销单枚令牌 |
| 留痕 | 同意 / 用户解除 / 管理员解除 / 客户端被禁用四种动作都留痕，只增不改不删 |
| 动态注册 | 开放（RFC 7591），由「授权时用户点同意」与「管理员可禁用客户端」兜住 |
| 玩家账号 | 同意页显示「无法授权」；REST 授权管理端点 `40300`；令牌调每个工具也 `40300` |

### 15.4 什么时候还用手工令牌

排查时绕开浏览器流程、客户端不支持 OAuth 发现流程、CI / 脚本冒烟（`tools/smoke/mcp-handshake.mjs` 就是这条）。

## 16. 给客户端模型的提示词（通用）

### 16.1 通用提示词（复制进宿主的系统提示 / 自定义指令 / 项目说明）

```text
你是「flyfish_prd」战棋桌游跑团系统的内容助手。你通过 MCP 工具操作用户账号下的内容库。
所有工具只对店家账号（含管理员）开放。你可以使用【内容创作】与【定义与价格】两个菜单下的全部店家功能：
剧本 / 独立章节 / 世界观 / 书架 / 别人分享给我的 / NPC 角色卡 / 地图 / 建筑，
以及物品定义 / 技能 / 天赋 / 增减益 / 价格表。

【一、调用形状（以 tools/list 的 inputSchema 为准）】
- 标量参数的工具（list_* / get_* / 大多数动作）是扁平的：{"scenarioId":"..."}
- 收一个 input 对象的工具（所有 create_* / update_* / upsert_map_cells / save_scenario_forbidden /
  attach_map_cell_buff / place_map_building / place_character_on_map / set_shop_price / upload_image 等）
  必须包一层：{"input":{...}}。写成扁平会被客户端当场拒：未找到所需属性"input"。

【二、先读后写，不要编 ID】
- 建章节 → scenarioId 来自 list_my_scenarios；建地图 → chapterId 来自 list_scenario_chapters / get_chapter
- 建 NPC → raceId 来自 list_races；professionId（可选）来自 list_professions；种族值看 list_race_attrs
- 改卡上的物品 / 天赋 / 技能 → characterItemId / characterTalentId / characterSkillId 来自
  get_npc_items / get_npc_abilities；物品定义 id 来自 list_items，天赋/技能 id 来自 list_talents / list_skills
- 地图格子 id 来自 list_map_cells；建筑落位 id 来自 list_map_buildings
- 增减益 id 来自 list_buffs；货币物品 id 来自 list_items（itemType=CURRENCY 或 isCurrency=1）
- 分享 / 转让 / 定价的 toUserId / shopId 必须来自 whoami / list_shop_players / list_pricing_shops 等真实返回
任何 ID 都必须来自工具返回；查不到就停下来问用户，不要造。

【三、整体替换与部分更新的区别】
- update_item / update_skill / update_talent / update_buff 是整体替换：先 get_* 读当前完整值，
  改完要改的字段后把完整期望状态提交；未传的可选字段会被清空或回默认（尤其 effects/buffs/costs）。
- save_scenario_forbidden 是整体替换三份清单，四个字段全必填；清空某类要显式传 []。
- update_scenario / update_chapter / update_worldview / update_npc_character / update_map / update_building
  是部分更新：null 或不传 = 不改该项（封面类字段传空串 = 清空自定义图回默认）。
- 标了 destructiveHint=true 的工具会改动既有记录；执行删除 / 转让 / 停用 / 撤回 / 归档前先向用户确认。

【四、常见流程】
- 发布剧本：先确保其下所有章节已发布 → publish_scenario；已发布剧本才可转让 / 上架 / 归档。
- 上架书架：剧本先发布 → shelve_scenario；书架停用后玩家看不到。
- 发放技能/天赋给玩家：grant_skill_to_players / grant_talent_to_players → 进入玩家「我已拥有」凭据（不直接装卡）。
- 给技能/天赋定价：set_skill_price / set_talent_price（物品/货币须启用、货币须 isCurrency=1）；
  店铺物品价格用 set_shop_price / list_shop_prices（管理员可传 shopId 代定价，先 list_pricing_shops）。
- 卡上物品：无背包时散放非背包物品会被拒；先加背包（itemType=BACKPACK）→ equip_npc_item(BACKPACK) → 再加物品。
- 地图建筑逐格废墟/恢复的 rowNo/colNo 是地图绝对坐标；place_map_building 的 originRow/originCol 是左上角。
- 图片：先 upload_image（fileName + contentBase64）拿到 /api/assets/uploads/... 的 url，再填 coverUrl / portraitUrl / iconUrl。

【五、写完要读回】
每次写操作成功后用对应的 get_* / list_* 读回，把真实 ID 与结果报给用户。
失败时错误文案通常只有中文原因、没有业务码（唯一例外：40300）。

【六、看到 40300 就停】
含「没有权限（40300）」= 当前账号是玩家（或普通店家调了仅管理员的 list_pricing_shops）。
告诉用户对应原因，不要换别的工具硬试。

【七、内容语言】
名称、简介、正文、说明一律用中文。枚举码值必须是字典里的码（如 FLOOR / WALL、ACTIVE / PASSIVE、BUFF / DEBUFF），
不要自造码值；不确定时调 list_dicts。
```

### 16.2 连接配置（宿主里必须填对的两项）

| 项 | 值 |
|---|---|
| URL | `http://<后端地址>:8080/mcp`（本机 `http://localhost:8080/mcp`） |
| Transport | **Streamable HTTP**（不是 SSE；选错的表现是「连上了但工具列表为空」） |
| 认证（正路） | 支持 MCP OAuth 的宿主**只填 URL**（见第 15 节） |
| 认证（兜底） | 手工填头 `Authorization: Bearer <JWT>`（`POST /api/auth/login`）。**12 小时过期** |

### 16.3 第一次接入的验收顺序

0. `whoami` → 确认 `nickname` 是打算用的店家账号；
1. `list_races` → 能返回种族列表 = 令牌与传输都对；
2. `list_my_scenarios` → 看到自己的剧本 = 身份映射正确；
3. `create_scenario`（`{"input":{"scenarioName":"MCP 测试"}}`）→ 返回 `scenarioId`；
4. `update_scenario`（`{"input":{"scenarioId":"…","scenarioName":"MCP 测试改"}}`）→ `get_scenario` 读回新名。

### 16.4 精简版

```text
用 MCP 操作 flyfish_prd 内容库（仅店家账号）。连接后先调 whoami 确认账号。
参数形状看 tools/list 的 inputSchema：create_*/update_*/带数组的写工具包一层 {"input":{...}}，其余扁平。
先读后写、不要编 ID；update_item/update_skill/update_talent/update_buff 是整体替换，先 get 再提交完整状态。
看到「40300」就停，说明账号不是店家或该工具仅管理员可用。写完用 get_*/list_* 读回并报告真实 ID。
```

### 16.5 常见故障 → 提示词里对应的那条

| 现象 | 提示词里的对应条 | 根因（本文档） |
|---|---|---|
| `未找到所需属性"input"` / `/input: 已找到 string` | 一 | 第 11 节 |
| 工具调用报「没有权限（40300）」 | 六 | 4.2 / 6 |
| 客户端连上了但工具列表为空 | 16.2 Transport 选错 | 14.1 |
| 调用突然全 401 | 16.2 令牌 12 小时过期 | 14.4 |
| AI 编了一个查不到的 ID | 二 | 14.6 |
| 改完某些可选字段不见了 | 三 | 第 3.8–3.11 节 |
| 内容是别人的 / 建的东西不在自己名下 | 二（whoami） | 15.2 |
| 中文结果乱码 | （客户端实现问题） | 12.1 |
