# AI 中心协议（v1.0，2026-10-25 冻结；2026-12-19 起为历史归档稿）

> **真源迁移（2026-12-19 用户拍板，推翻旧定论）**：AI 中心协议的唯一真源是 `flyfish_ttg_aicenter`，协议文档位于 `D:\DISK\CODE\dsh\flyfish_ttg_aicenter\docs\AI中心协议.md`。`flyfish_prd` 只引用真源，不得单方冻结或修改协议语义。
> 本文件仅保留为 `flyfish_prd` 批次 39 / 40 / 45 实现的历史参考，**不再是协议正本**。与真源冲突时，以真源为准。
> 旧口径「协议单方冻结、以项目为准、由对方改」自 2026-12-19 起作废。
> **已知过期**：本归档稿 §5 / §6 仍列 6 类动作；prd 运行代码只发 `SAY` / `NARRATE` / `END_TURN`。新开发不得依据本归档稿，必须依据真源后续发布的版本。
> 工程落点（表、项目侧接口、错误码）见 [接口契约.md](./接口契约.md) **§46**；业务口径见 [业务规则契约.md](./业务规则契约.md) **§18**。
>
> **2026-11-12 补注**（不改协议语义，版本仍 `1.0`）：§4 补快照根 `personaId` 与 `selfAttributes` 的实际字段；
> §7 补「建连超时」与「读超时」的项目侧区分。均为对**既有实现**的说明；新增字段按 §8 属可选，旧实现忽略即可。

## 1. 定位

- 项目是**客户端**，AI 中心是**服务端**；一次决策 = 一次同步 HTTP 请求。
- **AI 中心不回调项目**：项目不提供任何入站端点给 AI 中心。
- 项目始终是**事实真源与规则裁判**：AI 只能从项目给的 `legalActions` 里选，项目执行前仍要校验。

## 2. 传输与鉴权

| 项 | 值 |
|---|---|
| 方法与路径 | `POST {base-url}/v1/decisions` |
| 请求头 | `Content-Type: application/json`、`X-AI-Center-Secret: <共享密钥>`、`X-AI-Center-Protocol: 1.0` |
| 超时 | **5 秒**（项目侧配置项，默认 5000ms）；超时即本次调用失败 |
| 部署 | **本地 / 内网**；不接公网，不做 TLS 终止要求（由部署环境决定） |
| 幂等 | 按 `(requestId, attemptNo)` 去重；同一键重复请求返回同一回执 |

## 3. 请求体

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `protocolVersion` | string | 是 | 固定 `"1.0"` |
| `requestId` | string(32) | 是 | 项目生成的幂等键；同一请求的多次尝试共用 |
| `attemptNo` | int | 是 | 1..3；打回后 +1 |
| `campaignId` | string(32) | 是 | 战役 |
| `battleId` | string(32) \| null | 否 | 战斗内决策给值；叙事类为 `null` |
| `roundNo` | int \| null | 否 | 战斗回合号；叙事类为 `null` |
| `npc` | object | 是 | `{characterId, characterName, personaId}`；`personaId` 为空说明该 NPC 未绑定人格（项目不会发起） |
| `authoritySnapshot` | object | 是 | 见 §4，**已按 NPC 视角裁剪**，是 AI 唯一可用的事实 |
| `legalActions` | array | 是 | 本回合允许的动作，见 §5；AI **不得**越界 |
| `memoryHints` | object | 是 | `{maxTurns: 20, scopeKeys: [...]}`；记忆正文由 AI 中心自己持有，项目不传全量记忆 |
| `feedback` | string \| null | 否 | 打回原因；只有重试请求带 |

## 4. 感知快照 `authoritySnapshot`

| 字段 | 说明 |
|---|---|
| `actor` | `{characterId, characterName, row, col}` 行动者与其坐标（没有位置时 `row` / `col` 为 `null`） |
| `visibleCells` | 该 NPC 能看见的格子：`[{row, col, terrainCode, passable}]`；**缺省视野 6 格 + 遮挡** |
| `audibleEvents` | 该 NPC 听见的事件：`[{type, text, fromCharacterId}]`（`type` 取 `SAY` / `NARRATE` / `SOUND`） |
| `selfAttributes` | 自身数值与资源（13 个字段）：五项属性 `strength` / `constitution` / `spirit` / `agility` / `charm`；`healthPoint` / `maxHealthPoint` / `spiritPoint` / `maxSpiritPoint` / `staminaPoint` / `maxStaminaPoint`；`mindPoint`；`professionPoint`。**数值空值一律按 0**（项目侧读法，2026-11-11 起） |
| `knownTargets` | 可见的其它角色：`[{characterId, characterName, row, col, kind, combatStatus}]` |
| `scene` | `{mapId, mapName, locationDesc, timeDesc}`；不存在的项给 `null` |
| `personaId` | 该 NPC 绑定的人格 ID（与请求 `npc.personaId` 同值；旧实现可忽略，见 §8） |

**禁止外发**：其它角色的隐藏数值、主持人备注、未揭示的地图 / 建筑内部、其它 NPC 的私密记忆、玩家 OOC 信息。

## 5. 合法动作 `legalActions` 与参数约束

每个元素是 `{actionType, params}`，`params` 给出该动作允许的取值范围：

| `actionType` | `params` 约束 | 回执的 `params` |
|---|---|---|
| `SAY` | `{}` | `{}`；正文写 `dialogueText` |
| `NARRATE` | `{}` | `{}`；正文写 `dialogueText` |
| `MOVE` | `{allowedCells: [{row, col}]}` | `{row, col}`，必须在 `allowedCells` 内 |
| `ATTACK` | `{targets: [characterId], damageKinds: [...], itemIds: [...], skillIds: [...]}` | `{targetCharacterId, damageKind, characterItemId?, skillId?}` |
| `USE_ITEM` | `{items: [{characterItemId, itemName}], targets: [characterId]}` | `{characterItemId, targetCharacterId}` |
| `END_TURN` | `{}` | `{}` |

`ATTACK.damageKind` 取 `WEAPON_DAMAGE` / `SKILL_DAMAGE`（对应既有战斗行动）；`itemIds` / `skillIds` 为空数组表示该路线本回合不可用。

## 6. 回执体

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `protocolVersion` | string | 是 | 固定 `"1.0"` |
| `requestId` / `attemptNo` | string / int | 是 | 与请求一致；不一致按非法回执处理 |
| `actionType` | string | 是 | 必须是请求 `legalActions` 里的某一项，且属于 `SAY` / `NARRATE` / `MOVE` / `ATTACK` / `USE_ITEM` / `END_TURN` |
| `params` | object | 是 | 按 §5 的约束；越界 → 项目判 `params 非法` |
| `dialogueText` | string \| null | 否 | 台词或叙述正文（`SAY` / `NARRATE` 必填，最长 4000 字） |
| `reason` | string | 是 | 一句话理由（给主持人看，也进审计，最长 500 字） |
| `confidence` | number \| null | 否 | 0~1，供主持人排序 |
| `selfView` | object \| null | 否 | AI 认为的 NPC 状态摘要，仅用于排错 |

**回执判定为非法**（项目侧 `50202`，该次尝试置 `FAILED`）：HTTP 非 2xx、JSON 不可解析、缺必填字段、`actionType` 不在 6 类内或不在 `legalActions` 内、`params` 越界、`requestId` / `attemptNo` 与请求不一致。

## 7. 失败与重试口径

| 情况 | 项目行为 |
|---|---|
| 连接失败 / 非 2xx / 回执非法 | 该次尝试置 `FAILED`，返回项目错误码（`50200` / `50202`）；主持人可打回重试或代打 |
| 超过 5 秒 | 本次调用取消，置 `FAILED`，`50201` |
| 回执合法但内容不可执行 | 走人审：主持人打回（带反馈）后 `attemptNo + 1`，**最多 3 次**，第 4 次必须代打 |

**双方都不设 token / 金额预算**（2026-10-18 用户口径）：本协议没有 `budget` 字段，AI 中心也不得依赖项目传预算。

**超时的两种含义**（项目侧错误码，2026-10-27 补注）：TCP **建连**超时 → `50200`（连接失败，典型是端口不通 / 主机不可达）；**`50201` 只表示请求已发出后的读超时**。两者对 AI 中心的影响相同（本次调用失败），实现方只需保证 **5 秒内**返回。

## 8. 兼容规则

- **允许**新增可选字段（旧实现忽略未知字段即可）；**禁止**破坏性变更（改名、改类型、删字段、改语义）。
- `protocolVersion` 保持 `"1.0"` 直到发生破坏性变更；破坏性变更必须新开版本号并同步项目侧。
- 项目不校验未知字段；AI 中心的额外字段不会导致失败。

## 9. 示例

请求：

```json
{
  "protocolVersion": "1.0",
  "requestId": "9f1c0a7d2b8e4c6aa3f5d1e0b7c24918",
  "attemptNo": 1,
  "campaignId": "c1a2b3c4d5e6f708192a3b4c5d6e7f80",
  "battleId": "b1a2b3c4d5e6f708192a3b4c5d6e7f80",
  "roundNo": 3,
  "npc": { "characterId": "d1a2...", "characterName": "守门人", "personaId": "persona-gatekeeper-01" },
  "authoritySnapshot": {
    "actor": { "characterId": "d1a2...", "characterName": "守门人", "row": 4, "col": 7 },
    "visibleCells": [{ "row": 4, "col": 8, "terrainCode": "GRASS", "passable": 1 }],
    "audibleEvents": [{ "type": "SAY", "text": "你站住。", "fromCharacterId": "e9..." }],
    "selfAttributes": { "strength": 8, "agility": 6, "healthPoint": 12, "maxHealthPoint": 12 },
    "knownTargets": [{ "characterId": "e9...", "characterName": "旅人", "row": 5, "col": 8, "kind": "PLAYER", "combatStatus": "FIGHTABLE" }],
    "scene": { "mapId": "m1...", "mapName": "城门", "locationDesc": "城门内侧", "timeDesc": "黄昏" }
  },
  "legalActions": [
    { "actionType": "SAY", "params": {} },
    { "actionType": "MOVE", "params": { "allowedCells": [{ "row": 5, "col": 7 }] } },
    { "actionType": "END_TURN", "params": {} }
  ],
  "memoryHints": { "maxTurns": 20, "scopeKeys": ["npc:persona-gatekeeper-01", "campaign:c1a2b3c4"] },
  "feedback": null
}
```

回执：

```json
{
  "protocolVersion": "1.0",
  "requestId": "9f1c0a7d2b8e4c6aa3f5d1e0b7c24918",
  "attemptNo": 1,
  "actionType": "SAY",
  "params": {},
  "dialogueText": "站住。城门在日落之后不开。",
  "reason": "守门人按岗位规矩先喝止陌生人。",
  "confidence": 0.82,
  "selfView": { "mood": "戒备" }
}
```

## 10. 效力边界

- 只支持**一次同步请求 → 一次回执**；不支持流式、推送、回调、批量。
- 协议不含任何**模型选择 / 温度 / 提示词**约定：那些属于 AI 中心内部实现。
- 协议不含**记忆正文**：项目只给范围键（`memoryHints.scopeKeys`），记忆存储与摘要由 AI 中心负责。
- 协议**不承诺** AI 回执一定合法或可执行；合法性由项目校验，处置由主持人决定。
