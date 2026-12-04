/**
 * 后端 DTO 的前端镜像（本项目的「契约 = 文档 + 共享类型 + 可执行检查」里的**共享类型**）。
 *
 * 真源是后端 `*Dtos.java` 的 record 与 [`docs/接口契约.md`](../../../docs/接口契约.md)：
 * **改后端出参就要改这里**，否则页面会因为读不到字段而静默显示空白——这类错最难查。
 * 名字与后端逐字对齐（含 `null` 字段：后端没值就是 `null`，所以可选字段用 `| null`）。
 */

// ---------- 身份 ----------

/** `POST /api/auth/login` 的出参。**注意没有过期时间字段**（后端现未返回）。 */
export interface TokenResponse {
  token: string
  userId: string
  userType: UserType
  nickname: string
}

/** 字典 `USER_TYPE`。管理员是**特殊的店家**（跨表决策 24）。 */
export type UserType = 'PLAYER' | 'SHOP' | 'ADMIN'

export interface UserProfile {
  userId: string
  userType: UserType
  loginName: string
  nickname: string | null
  phone: string | null
  avatarUrl: string | null
  gender: string | null
  intro: string | null
  status: string | null
  lastLoginAt: string | null
  createdAt: string | null
  /**
   * 所属店家组（契约 §29.2 / ）：`T_USER.group_id` **可空**，管理员恒为 `null`；
   * 历史账号（本批之前创建的）也可能为 `null`（兼容口径：两侧 group 都为 NULL 视为同组）。
   */
  groupId: string | null
  /** 组名（后端 join 带出；未分组 / 组被停用时仍按 `group_id` 显示，取不到就是 `null`）。 */
  groupName: string | null
}

/**
 * `PUT /api/users/me` 的请求体（后端 `UserDtos.UpdateProfileRequest`，契约 §48.2）。
 *
 * **三个字段全部可选**，缺省或 `null` = **不改该字段**（部分更新）：
 * - `nickname`：trim 后 1~100 字，**不可清空**（空串 / 全空格 → `40000`）；
 * - `avatarUrl`：≤ 500 字，**传空串 = 清空**（后端落 `NULL`）；
 * - `intro`：≤ 1000 字，**传空串 = 清空**（后端落 `NULL`）。
 *
 * 长度上限由后端按 **trim 后**的长度判（不是原始值），所以超长直接 `40000`；前端另有 `maxlength` 拦一道。
 */
export interface UpdateProfileRequest {
  nickname?: string | null
  avatarUrl?: string | null
  intro?: string | null
}

/**
 * 管理员视角的账号视图（后端 `UserDtos.AdminUserView`）。
 *
 * 与 {@link UserProfile} 的区别**只在两个组字段**：`/api/admin/users` 与
 * `POST /api/admin/shops` 用它给人看「这个店 / 这个玩家属于哪个组」；
 * 而 `/api/users/me`（自己的资料）形状不变、仍是 {@link UserProfile}。
 * 名字与后端逐字对齐，改后端出参就同步改这里。
 */
export interface AdminUserView {
  userId: string
  userType: UserType
  loginName: string
  nickname: string | null
  phone: string | null
  avatarUrl: string | null
  gender: string | null
  intro: string | null
  status: string | null
  lastLoginAt: string | null
  createdAt: string | null
  groupId: string | null
  groupName: string | null
}

// ---------- 店家分组（契约 §29）----------

/**
 * 注册页用的组摘要：匿名 `GET /api/shop-groups` 的返回项，**只返回启用组**，只有两个字段。
 *
 * 与下面的 {@link ShopGroupView} 分开：注册是**匿名**入口，不需要也不能看到 `status` / 时间戳。
 */
export interface ShopGroupBriefView {
  groupId: string
  groupName: string
}

/** 管理员分组视图：`GET /api/admin/shop-groups` 返回**全部分组（含停用）**。 */
export interface ShopGroupView {
  groupId: string
  groupName: string
  /** 字典 `ENABLE_STATUS`：`ENABLED` / `DISABLED`。**停用组仍占名**（同名校验不区分状态）。 */
  status: string
  createdAt: string | null
  updatedAt: string | null
}

// ---------- 内容：剧本与章节 ----------

export interface ScenarioView {
  scenarioId: string
  scenarioName: string
  scenarioSummary: string | null
  /**
   * （契约 §2.2）：**生效**封面地址（自定义或默认图地址），**永不为 `null`**。
   *
   * 为什么给生效值而不是给「用户填了什么」：列表 / 详情都要直接画一张图，
   * 让每个调用方自己拼默认图路径就等于把 `DefaultAssets` 抄 N 遍（§1.3「唯一实现」）。
   */
  coverUrl: string
  /** `true` = 这个剧本**没有**自定义封面，`coverUrl` 是服务端补的默认图。 */
  coverIsDefault: boolean
  /** （契约 §42）：挂载的世界观；未挂为 null。剧本发布后锁死。 */
  worldviewId: string | null
  creatorId: string
  status: string
  createdAt: string | null
  updatedAt: string | null
}

/** 列表用：**不含正文**，只给长度。 */
export interface ChapterSummary {
  chapterId: string
  scenarioId: string | null
  chapterNo: number | null
  chapterName: string
  status: string
  contentLength: number
  updatedAt: string | null
}

export interface ChapterView {
  chapterId: string
  scenarioId: string | null
  chapterNo: number | null
  chapterName: string
  chapterContent: string | null
  creatorId: string
  status: string
  createdAt: string | null
  updatedAt: string | null
}

// ---------- 上架与授权 ----------

export interface BookshelfView {
  bookshelfId: string
  shopId: string
  bookshelfName: string
  status: string
  createdAt: string | null
  updatedAt: string | null
}

export interface ShelfItemView {
  bookshelfScenarioId: string
  bookshelfId: string
  scenarioId: string
  scenarioName: string | null
  status: string
  createdAt: string | null
  updatedAt: string | null
}

/** 书架详情：书架本身 + 它上面的条目（平铺成两个字段，不是嵌套资源）。 */
export interface BookshelfDetailView {
  bookshelf: BookshelfView
  items: ShelfItemView[]
}

/** `source` 就是应用层校验第 3 条「自己创作的 ∪ 别人分享给我的」的直接体现。 */
export interface ShelvableScenarioView {
  scenarioId: string
  scenarioName: string
  creatorId: string
  source: 'OWN' | 'SHARED'
}

export interface ShareView {
  shareId: string
  scenarioId: string
  fromUserId: string
  toUserId: string
  status: string
  createdAt: string | null
  updatedAt: string | null
}

export interface SharedToMeView {
  shareId: string
  scenarioId: string
  scenarioName: string | null
  fromUserId: string
  status: string
}

// ---------- 世界观 ----------

/** 世界观：店家自建、纯文本（允许 Markdown，前端按纯文本展示）。 */
export interface WorldviewView {
  worldviewId: string
  worldviewTitle: string
  worldviewContent: string | null
  /** （契约 §3.2）：**生效**封面地址（自定义或默认图，永不为 `null`），口径同 {@link ScenarioView.coverUrl}。 */
  coverUrl: string
  /** `true` = 没有自定义封面（用的是默认图）。三个列表（我创建的 / 授权给我的 / attachable）共用本视图。 */
  coverIsDefault: boolean
  creatorId: string
  status: string
  createdAt: string | null
  updatedAt: string | null
}

/** 世界观授权记录（只给创建者看）。 */
export interface WorldviewShareView {
  shareId: string
  worldviewId: string
  toUserId: string
  status: string
  createdAt: string | null
}

/**
 * 剧本的世界观视图：**有快照 → `SNAPSHOT`**（含已回退草稿的剧本，冻结不与剧本状态机联动）；
 * 无快照且已挂 → `LIVE`（实时）；未挂 → `NONE`。快照之后世界观怎么改都不影响这里（契约 §42.4.3 / §42.4.4）。
 */
export interface ScenarioWorldviewView {
  source: 'NONE' | 'LIVE' | 'SNAPSHOT'
  worldviewId: string | null
  worldviewTitle: string | null
  worldviewContent: string | null
  creatorId: string | null
  versionTime: string | null
}

// ---------- 剧本禁用清单（· 接口契约 §69 / 业务规则 §27）----------

/**
 * 禁用类型（字典 `FORBIDDEN_TYPE` 的三个码值，§69.2）。
 *
 * 为什么写成联合类型而不是 `string`：三个端点的 `forbiddenType` 参数、三段清单的
 * 表格列、`data-testid` 后缀都用它当**同一个**键——用 `string` 就等于把这层对应关系
 * 交给调用方各自拼，拼错只有到了运行时才暴露（后端对非法值回 `40000`）。
 */
export type ForbiddenType = 'SKILL' | 'TALENT' | 'ITEM'

/**
 * 禁用清单里的**一行**（§69.3.1 / §69.3.2 的 `ForbiddenEntryView`）。
 *
 * `targetName` **永不为 `null`**：定义被物理删掉的脏行后端直接不返回（§69.3.1 第 2 条），
 * 所以前端拿到行就一定有名字可显示，不用再造一套「名字缺失」兜底文案。
 */
export interface ForbiddenEntryView {
  /** 被禁用的定义 ID（按 `forbiddenType` 指向技能 / 天赋 / 物品定义）。 */
  targetId: string
  targetName: string
  /** 定义创建者；历史定义的 `creator_id` 可能为空（§69.2 候选范围里「空归属」那一支）。 */
  creatorId: string | null
  /**
   * **定义自身**的状态（字典 `ENABLE_STATUS`：`ENABLED` / `DISABLED`），不是清单行的状态。
   *
   * 停用的定义**仍留在清单里**（§69.3.1 第 3 条：清单是剧本口径，不因定义停用而自动清掉），
   * 界面据此打「已停用」角标——**不**自动移出，否则用户每存一次清单就静默丢数据。
   */
  definitionStatus: string
}

/**
 * 剧本的三份禁用清单（`GET /api/scenarios/{scenarioId}/forbidden`，§69.3.1）。
 *
 * 三份分开给（而不是一个 `entries[]` + `forbiddenType` 字段）：三段是三个**固定**标题，
 * 平铺后前端还要按类型分组一次——那是把后端的结构信息丢掉再自己拼回来。
 */
export interface ForbiddenView {
  scenarioId: string
  talents: ForbiddenEntryView[]
  skills: ForbiddenEntryView[]
  items: ForbiddenEntryView[]
}

/**
 * 保存三份禁用清单的请求体（`PUT /api/scenarios/{scenarioId}/forbidden`，§69.3.3）。
 *
 * **整体替换**语义：三个数组就是保存后的完整清单，不在此列的定义全部被删掉。
 * `null` 与空数组都按「清空」——所以前端**不要自己攒增量**（先 GET 再算差异再 PUT 的写法
 * 会在并发编辑时把对方刚加的项删掉，且与种族 / 职业自带清单的整体替换取法不一致）。
 */
export interface SaveForbiddenRequest {
  talentIds: string[]
  skillIds: string[]
  itemIds: string[]
}

// ---------- NPC 角色卡 ----------

/**
 * NPC 角色卡（契约 §5 + **§25.4** 的 17 个数值字段）。
 *
 * 数值字段的读法：
 * - **（批次 95 / §88.2 起）读出 NULL 一律按 0**：等级 / 职业等级 / 经验 / 职业经验 / 五项属性 /
 *   生命 / 精神 / 体力 / 心灵点 / 职业点 的当前值与上限，后端都以 `0` 返回；派生 `attrCap` /
 *   `expToNextLevel` / `professionExpToNextLevel` 同样空按 0。所以前端展示一律显示 0，
 *   不再把 `null` 当「没读到」显示「—」。
 * - 唯一例外：`actionPoint` 维持「NULL 按上限读」（它是「满值」语义，不是空值展示）。
 * - **批次 96 / 契约 §89**：生命 / 精神上限改按公式重算后**写入列**（读侧继续读列），值会变大；
 *   新字段 `maxMindPoint`（心灵点上限 = `floor(max(0, 等级) / 10)`，批次 105 起）是**推导值、不落库**，读侧恒给 ≥ 0（不返回 null）。
 *   前端一律展示接口返回值，**不在前端算上限公式**（唯一实现在后端 `CharacterCapService`）。
 * - 类型仍保留 `number | null`：兼容字段未落地 / 老后端，前端格式化函数同时兜底 0。
 */
export interface NpcCharacterView {
  // ---- 身份类 12 字段 ----
  characterId: string
  userId: string
  characterKind: string
  characterName: string
  gender: string | null
  raceId: string | null
  professionId: string | null
  /**
   * （契约 §4.2）：**生效**立绘地址，**永不为 `null`**。
   *
   * 读侧解析（§4.3）：`T_CHARACTER.portrait_url` 仍是「用户填了什么」，没填时由服务端补默认立绘，
   * 所以历史卡没填立绘也能直接画；以后改默认图，历史卡会跟着变。
   */
  portraitUrl: string
  /** （契约 §4.2）：`true` = 用的是**默认立绘**（用户没填 `portrait_url`）。 */
  portraitIsDefault: boolean
  /** （D165 / 契约 §135）残血立绘**生效值**：自定义或默认残血图，永不为 `null`。 */
  portraitLowUrl: string
  /** `true` = 没上传残血立绘，上面是默认图。 */
  portraitLowIsDefault: boolean
  /** （D165 / 契约 §135）死亡立绘**生效值**：自定义或默认死亡图（鬼魂图），永不为 `null`。 */
  portraitDeadUrl: string
  /** `true` = 没上传死亡立绘，上面是默认图。 */
  portraitDeadIsDefault: boolean
  background: string | null
  status: string
  createdAt: string | null
  updatedAt: string | null
  /**
   * **视野距离**（批次 148 / 契约 §140.1；业务规则 §84 R1）：桌面能看多远，缺省 5、空按 5。
   * **只读**：建卡不填、详情页只展示不给编辑控件、MCP 不暴露。
   * ⚠️ **可选**：后端字段落地前是 `undefined`，消费方一律 `?? 5`。
   */
  visionRange?: number | null
  // ---- 数值类 17 字段（§25.4，全部可空；批次 95 / §88.2 起读出 NULL 一律按 0）----
  /** 等级；空按 0 读（§88.2 第 3 条，原「战斗按 1 读」已废止）。 */
  level: number | null
  /** 职业等级；空按 0 读。 */
  professionLevel: number | null
  exp: number | null
  professionExp: number | null
  strength: number | null
  constitution: number | null
  spirit: number | null
  agility: number | null
  charm: number | null
  healthPoint: number | null
  maxHealthPoint: number | null
  spiritPoint: number | null
  maxSpiritPoint: number | null
  staminaPoint: number | null
  maxStaminaPoint: number | null
  mindPoint: number | null
  professionPoint: number | null
  // ---- 派生字段 3 项（契约 §45.3，只读、不落库）----
  /** 属性上限 = `level × 10`（五项共用；等级空按 0 → 0）。展示按 0；**批次 95 起服务端也用它拦写入**。 */
  attrCap: number | null
  /** 角色轨「从当前等级升下一级所需」= `100 × level`（等级空按 0 → 0）。 */
  expToNextLevel: number | null
  /** 职业轨「从当前职业等级升下一级所需」；**无职业 / 曲线缺失 → 0**（§88.2 第 1 条）。 */
  professionExpToNextLevel: number | null
  // ---- （批次 86 / D108）行动点 2 项（契约 §83）。**只展示**：本批不消耗、不拦截任何动作 ----
  /**
   * **当前行动点**。
   *
   * 列值 `NULL` 时后端**已回填上限**（「还没发过点 / 历史卡」一律按满值读，**不是 0**）；
   * 前端仍建议按 `actionPoint ?? actionPointCap` 兜底（老后端字段未落地时不至于显示 `null`）。
   * 每战役回合推进时全体在用角色回满；本批没有任何动作扣点。
   */
  actionPoint: number | null
  /**
   * **行动点上限**（派生值、不落库）= `floor(等级 / 10) + floor(职业等级 / 10) + 1`。
   *
   * 等级 `NULL` 按 **0** 读（批次 95 / §88.2 第 3 条修订，原按 1）；职业等级 `NULL` / 无职业
   * （`professionId` 空）职业项按 **0**；整数除法向下取整，结果恒 ≥ 1。
   * 例：等级 15 + 职业等级 5 → `1 + 0 + 1 = 2`。
   *
   * ⚠️ 与 `attrCap`（等级 × 10）不是一个东西：行动点上限是**每回合回满的少量点数**，
   * 不参与战斗命中 / 伤害 / 先手公式。
   */
  actionPointCap: number | null
  /**
   * **心灵点上限**（批次 96 / 契约 §89.3 / 业务规则 §41 R3；批次 105 起改公式）：
 * `floor(max(0, 等级) / 10)`（≥ 0，恒非空）。
   *
   * 推导值、**不建列**：NPC / 玩家卡共用，无职业无关（职业等级不参与）。
   * **0 就是 0**（不表示「没有上限」）；等级空按 0 → 上限 0。
   * 心灵点当前值增加时按本上限封顶、扣减不低于 0；本批**不发放点数、不回满**。
   * 前端只展示「当前 / 上限」，不自己算公式（唯一实现在后端 `CharacterCapService#mindCapOf`）。
   */
  maxMindPoint: number | null
  /**
   * **职业点上限**（批次 121 / 业务规则 §4.2 / Q-09）：`floor(max(0, 职业等级) / 10) + 1
   * + 天赋修正 + 物品修正`（两项修正当前恒 0；**下限 1**；职业等级空 / 负按 0 → 上限 1）。
   *
   * 旧公式「等级 × 10」已废止（批次 121 用户口径：按职业等级每 10 级 +1 点）。
   *
   * 推导值、**不建列**；唯一实现在后端 `CharacterCapService#professionCapOf`。
   * 前端只展示「当前 / 上限」，不自己算公式（详情页曾只给当前值，看不出还能发多少）。
   */
  maxProfessionPoint: number | null
  /**
   * **这张玩家卡是否被战役锁住**（批次 99 第二部分 / D122 / 契约 §91.9）：
   * `true` = 该卡在**未结束战役**（`PREPARING` / `ONGOING`）里有一行 `ACTIVE`。
   *
   * 前端据此禁用「我的角色卡」的 **编辑（立绘）/ 物品 / 天赋·技能** 入口并显示「战役中」标记；
   * 服务端仍会独立拒绝（`40960`），本字段只用于「点不出必然失败的操作」。
   * **NPC 卡恒 `false`**（店家 / 管理员不受限）。
   */
  campaignLocked?: boolean
  /**
   * **未分配属性点**（批次 106 / 契约 **§98.1-a** 追加第 1 项；`attr_point` 列，`NULL` 按 0，
   * 与 §88.2 同一口径）。
   *
   * 用处唯一：「我的角色卡」详情页的「升级与属性点」区块要显示它，否则只能等点完升级 /
   * 加点拿到回执才知道有多少点（§98.3 要求区块里直接显示）。
   * 老后端字段未落地时是 `undefined`，界面按 0 兜底。
   */
  attrPoint?: number | null
  /**
   * **角色轨现在可升**（批次 106 / 契约 **§98.1-a** 追加第 2 项）：`exp ≥ 累计门槛`
   * （唯一实现 `CharacterProgressService#roleLevelUpAvailable`，与 `/board` 同一口径）。
   *
   * 详情页据此把「升级」按钮置灰；`undefined`（老后端）时**不禁用**、由后端 `40958` 兜底。
   * 职业轨不参与：玩家卡固定「无职业」（§80.1 / §36 R2），所以详情页不比职业轨的标记。
   */
  roleLevelUpAvailable?: boolean
}

/**
 * NPC 复制授权（契约 §43）。
 * **一次性**：复制成功 → `USED`（`usedAt` 落库）；用掉后可再次授权（复用同一行 → `ACTIVE`）。
 */
export interface CharacterShareView {
  shareId: string
  characterId: string
  toUserId: string
  status: string
  usedAt: string | null
  createdAt: string | null
}

/** 「可复制的 NPC」：别人授权给我、且授权 `ACTIVE`。 */
export interface CopyableNpcView {
  characterId: string
  characterName: string
  ownerId: string
  shareId: string
}

/**
 * NPC 建卡请求体（契约 §5 的身份字段 + **§25.2 的数值字段** + **§90.1 的 `professionLevel`**）。
 *
 * 数值字段**建卡时可选**；改卡（`PUT /api/npc-characters/{id}`）自批次 95 / §88.1 起也收
 * **7 个可选数值字段**（见 {@link UpdateNpcCharacterRequest}），所以这张类型只给 `npcApi.create` 用。
 *
 * 服务端校验顺序（§25.2 的 1–7 条，批次 97 / **§90.1** 起第 7 条改成「超额度」）：
 * 等级为负 → `40000`；职业等级为负 → `40000`；无职业却给职业等级 → `40000`；
 * 五项属性只给一部分 → `40000`；任一项为负 → `40000`；任一项低于种族值 → `40010`；
 * `Σ(属性 − 种族值) > 额度` → `40010`，额度 = `10 + 5 × max(0, 等级 − 1)`（等级空按 0）。
 * **后端宽松**：少于额度**不拒**（业务规则 §42 R2）；**前端严格**（必须恰好用完）。
 * 请求体里**没有**上限与资源点当前值字段（§25.2 末段）。
 */
export interface NpcCharacterCreateRequest {
  /**
   * 角色种类（D164 / 契约 §134）：`NPC`（缺省）或 `FIXED_BUILDING`。
   *
   * 传 `FIXED_BUILDING` 时 `gender` / `raceId` 都可不传（后端按种类判必填，
   * 缺省性别 `U`、种族空）；建出来的卡**直接是「启用」**。
   */
  characterKind?: 'NPC' | 'FIXED_BUILDING'
  characterName: string
  /**
   * （契约 §4.1）：**必填**（`@NotBlank`）；缺失 / 空白 → `400/40000`。
   *
   * 为什么要收紧：默认立绘按「种族 × 性别」选图（§1.3），性别空着就只能一律走兜底图，
   * 「人类女精灵男各不相同」这个交付要求根本表达不出来。改卡（PUT）仍可空。
   *
   * （D164 / 契约 §134）**按种类判**：`characterKind = FIXED_BUILDING` 时不要求（可省略）。
   */
  gender?: string
  /**
   * （契约 §4.1）：**必填**（`@NotBlank`），理由同上（默认立绘按种族选图）。
   *
   * ⚠️ 与 `GET /api/race-attrs` 的读法无关：种族值仍按 `raceId` 精确匹配、匹配不到一律按 0
   * （§25.1），这里只是把这个 ID 变成必填。
   *
   * （D164 / 契约 §134）同性别：`FIXED_BUILDING` 时不要求。
   */
  raceId?: string
  professionId?: string
  portraitUrl?: string
  /** （D165 / 契约 §135）残血立绘；不传 = 用默认残血立绘。 */
  portraitLowUrl?: string
  /** （D165 / 契约 §135）死亡立绘；不传 = 用默认死亡立绘。 */
  portraitDeadUrl?: string
  background?: string
  /** 等级；不填 → 后端存 `null`（读出按 0 读，§88.2）。**不得为负**（`400/40000`，业务规则 §42 R4）。 */
  level?: number
  /**
   * 职业等级（批次 97 / **契约 §90.1**）：整数、可选、**不得为负**；
   * **`professionId` 为空（无职业）时不得提交**，否则 `400/40000`（业务规则 §42 R4）。
   * 只影响派生（职业经验进度、生命 / 精神 / 行动点上限的职业项），**不发放属性点**。
   */
  professionLevel?: number
  /** 五项属性**同给同省**：给了就必须五项都给，且每项 ≥ 该种族族值（缺行 / NULL 按 0）。 */
  strength?: number
  constitution?: number
  spirit?: number
  agility?: number
  charm?: number
}

/**
 * 改 NPC 角色卡请求体（契约 **§88.1**，批次 95 / D117）。
 *
 * 在既有 6 个身份类字段之后新增 **7 个可选数值字段**：等级 / 职业等级 / 五项属性。
 * 仍是「**只改非空项**」：没传的字段保持原样；传 `null` 与没传同义。
 *
 * 服务端校验（任一不过即拒、整笔不写；错误码复用既有）：
 * 1. `level < 0` → `400/40000`；
 * 2. `professionLevel < 0` → `400/40000`；
 * 3. 传了 `professionLevel` 但该卡无职业（`professionId` 为空）→ `400/40000`；
 * 4. 五项属性**只给一部分** → `400/40000`；
 * 5. 任一项 `< 该种族值`（缺行 / NULL 按 0）→ `400/40010`；
 * 6. 任一项 `> 等级 × 10`（等级空按 0）→ `400/40000`；
 * 7. `Σ(属性 − 种族值) > 10 + 5 × max(0, 等级 − 1)` → `400/40000`（额度不足）；
 * 8. 只改等级 / 职业等级、不传属性时，若卡已有属性且任一项 > 新等级 × 10 → `400/40000`。
 *
 * 判断里的「等级」= 本次传了用本次值，否则用库里的当前值；两者都空按 0。
 * 属性五项同时传时服务端按 §25.3 公式重算三项上限并**回满**当前值；批次 96 / §89 起生命 / 精神上限
 * 按新公式落列（体质×10 + 等级 + floor(职业等级/2) + 种族族值 + 常驻修正），数值会变大但仍由服务端算。
 */
export interface UpdateNpcCharacterRequest {
  // ---- 身份类 6 项（只改非空项；清空仍无口径）----
  characterName?: string
  gender?: string
  raceId?: string
  professionId?: string
  portraitUrl?: string
  /** （D165 / 契约 §135）残血立绘：空串 = 清空回默认；未传 = 不改。 */
  portraitLowUrl?: string
  /** （D165 / 契约 §135）死亡立绘：空串 = 清空回默认；未传 = 不改。 */
  portraitDeadUrl?: string
  background?: string
  // ---- 数值类 7 项（批次 95 / §88.1；只改非空项）----
  /** 等级：整数、**不得为负**；空按 0 读（§88.2）。 */
  level?: number
  /** 职业等级：整数、**不得为负**；**无职业时不得提交**（`400/40000`）。 */
  professionLevel?: number
  /** 力量（属性最终值，含种族值）；五项**同给同省**。 */
  strength?: number
  /** 体质（生命周期输入项；生命上限 = 体质×10 + 等级 + floor(职业等级/2) + 种族体质族值 + 常驻修正，§89）。 */
  constitution?: number
  /** 精神（生命周期输入项；精神上限与生命上限同式，种族族值取精神，§89）。 */
  spirit?: number
  /** 敏捷（体力上限 = 等级×2 + 敏捷）。 */
  agility?: number
  /** 魅力。 */
  charm?: number
}

/** 改 NPC 卡的**数值子集**（便于页面只传这 7 项时复用类型）。 */
export type UpdateNpcNumbersPatch = Pick<
  UpdateNpcCharacterRequest,
  'level' | 'professionLevel' | 'strength' | 'constitution' | 'spirit' | 'agility' | 'charm'
>

// ---------- 玩家角色卡 / 开团 ----------

/**
 * 玩家角色卡：**与 `NpcCharacterView` 完全同构**（同一张 `T_CHARACTER`，靠 `characterKind` 区分）。
 *
 * 起数值字段进了共享视图；**（§28.2 / D35）修订**：玩家卡建卡**也会写数值**——
 * 请求给了数值就填；没给 → 列仍是 `null`，但**读出按 0**（批次 95 / §88.2）。
 * 改卡接口仍不收数值（§28.2 末段）；本批**不给玩家卡加数值编辑入口**（§88.1 效力边界）。
 */
export type PlayerCharacterView = NpcCharacterView

/**
 * 玩家建卡请求体（契约 §14.2 的身份字段 + **§28.2 / D35 的数值字段**）。
 *
 * 数值字段**只在建卡时能填**：`PUT /api/characters/{id}` 不收它们（§28.2 末段），
 * 所以这张类型只给 `characterApi.create` 用。
 *
 * 服务端校验与 NPC 建卡**完全一致**（§25.2 的 1–5 条，批次 97 / §90.1 改成「超额度」）：
 * 等级为负 / 五项属性只给一部分 / 任一项为负 → `40000`；任一项低于种族值 →
 * `40010`；`Σ(属性 − 种族值) > 额度` → `40010`（额度 = `10 + 5 × max(0, 等级 − 1)`；
 * 本接口等级固定 1，故额度恒 10，且**只拦超出、少于不拒**，业务规则 §42 R2）；
 * 五项都不给 → 数值全 `null`。请求体里没有上限与资源点当前值字段（由服务端推导，§25.3）。
 * **不收 `professionLevel`**（§90.1 末段：玩家卡职业固定「无职业」、等级固定 1，§80.1 不变）。
 */
export interface PlayerCharacterCreateRequest {
  characterName: string
  /** （契约 §4.1）：**必填**，与 NPC 建卡同一规则（理由见 {@link NpcCharacterCreateRequest.gender}）。 */
  gender: string
  /** （契约 §4.1）：**必填**，与 NPC 建卡同一规则。改卡（PUT）仍可空。 */
  raceId: string
  professionId?: string
  portraitUrl?: string
  /** （D165 / 契约 §135）残血立绘；不传 = 用默认残血立绘。 */
  portraitLowUrl?: string
  /** （D165 / 契约 §135）死亡立绘；不传 = 用默认死亡立绘。 */
  portraitDeadUrl?: string
  background?: string
  /** 等级；不填 → 后端存 `null`（读出按 0 读，§88.2 第 3 条）。**不得为负**。 */
  level?: number
  /** 五项属性**同给同省**：给了就必须五项都给，且每项 ≥ 该种族族值（缺行 / NULL 按 0）。 */
  strength?: number
  constitution?: number
  spirit?: number
  agility?: number
  charm?: number
}

// ---------- 种族数值（契约 §25.5）----------

/**
 * `GET /api/race-attrs` 的返回项：一个种族 + 五项种族值。
 *
 * **无行或列为 `NULL` → `null`**（§25.1）——前端按 **0** 读（`views/character/attrRules.ts`
 * 的 `raceNumbersOf` 是唯一读法），不要把 `null` 当"未知"再猜。
 */
export interface RaceAttrView {
  raceId: string
  /** 取自 `T_RACE`，方便前端显示；理论上不空，写成可空以防后端省略。 */
  raceName: string | null
  strength: number | null
  constitution: number | null
  spirit: number | null
  agility: number | null
  charm: number | null
}

/**
 * `PUT /api/race-attrs/{raceId}` 的请求体（管理员维护；**批次 87 / D109 起有界面消费方**）。
 *
 * **整体替换**（契约 §25.5 / 后端 `RaceAttrDtos.ReplaceRaceAttrRequest`）：五项**原样上送**，
 * 缺省 / `null` 一律写入 `NULL` = **未配置**——读口（建卡校验）再按 0 读（§25.1）。
 *
 * 取值：整数 **≥ 0**；负数 / 非整数 → `40000`。界面按冻结稿把五项全部显式上送（空 = `null`），
 * 不靠「缺省」表达清空。
 */
export interface ReplaceRaceAttrsRequest {
  strength?: number | null
  constitution?: number | null
  spirit?: number | null
  agility?: number | null
  charm?: number | null
}

// ---------- 种族 / 职业定义（契约 §27）----------

/**
 * 种族**定义**（`GET /api/races` 列表项 / `GET /api/races/{raceId}` 详情）。
 *
 * 与上面的 {@link RaceAttrView} 不是一回事：那个是种族**值**（五项属性修正），这个是种族本身的
 * 名称 / 说明 / 启停状态。前端**只读**（建卡下拉 + 列表 / 详情显示名称）； 起
 * 管理员的写入口在「基础数据维护」页（`views/admin/BaseDataView.vue`），请求体见 {@link RaceUpsertRequest}。
 *
 * 响应字段按契约 §27.3「`raceId`、名称、说明、`status`、`createdAt`、`updatedAt`」——
 * 名称 / 说明取与请求字段同名的 `raceName` / `raceDesc`（`T_RACE` 的列名也是这两个，
 * 与 `ItemView.itemName` / `itemDesc` 同一套命名习惯）。
 *
 * `raceName` 契约里是**必填**（≤ 200），但显示处一律按「名称取不到回退 ID」写
 * （见各页的 `raceNameOf`），所以不假设它一定有值。
 */
export interface RaceView {
  raceId: string
  raceName: string
  raceDesc: string | null
  /** 字典 `ENABLE_STATUS`：ENABLED / DISABLED。列表**默认只返回启用项**（§27.1）。 */
  status: string
  createdAt: string | null
  updatedAt: string | null
}

/** 职业**定义**（契约 **§27.2 / §27.3**），字段形状与 {@link RaceView} 一一对应。 */
export interface ProfessionView {
  professionId: string
  professionName: string
  professionDesc: string | null
  /** 字典 `ENABLE_STATUS`；列表默认只返回启用项。 */
  status: string
  /**
   * 同时装配技能数量上限（契约 **§36.3**「`ProfessionView` 形状变更」，-a）：
   * 整数 **0~99**，**0 = 不能装配技能**；库内为空时后端**按 3 返回**。
   */
  skillSlotLimit: number
  createdAt: string | null
  updatedAt: string | null
}

/**
 * 新建 / 修改种族请求体（契约 **§27.3**， 起管理员界面开始消费）：
 * `POST /api/races` 与 `PUT /api/races/{raceId}` **同一套字段**。
 *
 * 校验：`raceName` 必填、≤200（空白串 → `40000`）；`raceDesc` 可选、≤2000。
 * **PUT 不收 `status`**（启停走 `enable` / `disable`）。
 */
export interface RaceUpsertRequest {
  raceName: string
  raceDesc?: string | null
}

/**
 * 新建 / 修改职业请求体，与 {@link RaceUpsertRequest} 一一对应（`/api/professions`）。
 *
 * （契约 §36.3）追加可选 `skillSlotLimit`：**缺省 = 3**、越界（不在 0~99）→ `40000`。
 */
export interface ProfessionUpsertRequest {
  professionName: string
  professionDesc?: string | null
  /** 同时装配技能数量上限（0~99）；不传 = 后端按 3 处理。 */
  skillSlotLimit?: number | null
}

// ---------- 天赋 / 技能定义 + 自带能力清单（契约 §36，-a）----------

/**
 * 一条**效果数值行**（后端 `T_ATTR_VALUE`，`owner_type = TALENT / SKILL`；契约 §36.3 的
 * `effects:[{attrCode, numValue}]` 元素）。
 *
 * `attrCode` 取字典 **`CHAR_ATTR`** 的**启用**码值；`numValue` 整数、**可负**。
 * 本批只存不算（§36.6 效力边界③：角色 / 战斗里天赋 / 技能修正仍按 0 计，D42 再改公式）。
 */
export interface AbilityEffectsView {
  attrCode: string
  numValue: number
}

/**
 * 天赋定义（契约 **§36.3** `TalentView`，-a）。
 *
 * 批次 116 / 契约 §108 起天赋**没有类型、没有等级**：`talentType` / `talentLevel` 已删。
 * **只停用不删除**（§36.1 不做删除）。
 */
export interface TalentView {
  talentId: string
  /**
   * 创建人（`T_TALENT.creator_id`，契约 **§68.2 / §68.3**）：存 `T_USER.user_id`；
   * `null` = 本批之前的历史天赋（只有管理员能维护）。
   *
   * 前端只用它做**显示层**收窄（行内「编辑 / 停用 / 启用 / 定价」= `isAdmin || creatorId === 我的 userId`）；
   * 真正的防线在后端（店家改别人的 → `40302`）。与 `ItemView.creatorId` 同一口径（§53.3）。
   */
  creatorId: string | null
  talentName: string
  talentDesc: string | null
  effectDesc: string | null
  effects: AbilityEffectsView[]
  /**
   * **天赋图标**（默认素材通用规则 **§25 R3 / R4** 的读侧解析结果）：
   * 库里只存用户填的值，这里给的是**生效值**，**永不为 `null`**
   * （没自定义图标时由服务端补 `/api/assets/defaults/talent-icon.png`）。
   *
   * 所以前端**不要**拿它做「有没有自定义图标」的判断，那是 `iconIsDefault` 的活。
   */
  iconUrl: string
  /**
   * 图标是不是默认图（默认素材通用规则 §25 R4）：`true` = 没有自定义图标、显示的是默认天赋图标。
   *
   * 新建 / 编辑表单回填要用它把「默认图」还原成**空串**（见 `ImageUploadField` 头注释第 2 条），
   * 否则用户保存一次就把默认图地址固化成了自定义值，以后换默认图历史天赋不跟着变。
   */
  iconIsDefault: boolean
  /**
   * 必然先手（契约 **§52.2 / §52.3**）：`1` = 声明必然先手、`0`（缺省）= 不声明。
   *
   * 先手结算第 1 步读它（角色**持有该天赋行且生效** + 定义启用才算）；`0/1` 两态，非 0/1 → `40000`。
   * 后端按 0/1 返回；`undefined` / `null` / `true` 都按「不声明 / 声明」归一（见各页 `firstStrikeOf`）。
   */
  firstStrike?: number | boolean | null
  /** 字典 `ENABLE_STATUS`。公开列表默认只出启用项；管理员列表含停用项。 */
  status: string
  createdAt: string | null
  updatedAt: string | null
}

// ---------- 技能 / 物品的「增减益行」（契约 §78.2，批次 81 / D102）----------
//
// 定义层子表（业务规则契约 §35 R1）：一个技能零个及以上行（一行 = 增减益 + 作用回合数 + 作用对象），
// 一个物品再加「作用时点」。**增删改只嵌在既有保存接口里**（`POST` / `PUT /api/skills|items`），
// 没有独立维护端点；`PUT` 是整体替换（不传 / `null` = 空数组 = 清空全部行）。

/**
 * **技能增减益行**（契约 §78.2 `SkillBuffView`，8 项；表 `T_SKILL_BUFF`）。
 *
 * 读侧按 `buffId` 升序（确定性，编辑回显与列表稳定）；`effects` 是按增减益定义展开的
 * {@link BuffEffectView}（与 §70.3 同一形状）。
 */
export interface SkillBuffView {
  buffId: string
  /** 增减益定义名（定义一定存在，读侧正常不为 `null`）。 */
  buffName: string | null
  /** 字典 `BUFF_CATEGORY`：`BUFF` 增益 / `DEBUFF` 减益（**只是展示分类**，§28 R3）。 */
  buffCategory: string | null
  /** 类别的字典中文（服务端拼好）；字典没加载时退回码值原文。 */
  buffCategoryLabel: string | null
  /**
   * **作用回合数**（契约 §78.1，**原样返回**）：
   * `-1` = **无限回合**（只有「作用对象 = 自身且技能类型 = 被动」允许）；主动技能的行恒 `1~99`。
   */
  durationRounds: number
  /** 字典 `SKILL_BUFF_TARGET`：`SELF` 自身 / `CAST_TARGET` 被施放对象。 */
  targetType: string
  /** `targetType` 的字典中文（服务端拼好）。 */
  targetTypeLabel: string | null
  effects: BuffEffectView[]
}

/**
 * **物品增减益行**（契约 §78.2 `ItemBuffView`，10 项 = `SkillBuffView` 的 8 项 + 作用时点 2 项；
 * 表 `T_ITEM_BUFF`）。物品**没有无限回合**（`durationRounds` 恒 `1~99`）。
 */
export interface ItemBuffView extends SkillBuffView {
  /** 字典 `ITEM_BUFF_TIMING`：`HOLD` 持有 / `USE` 使用。 */
  timingType: string
  /** `timingType` 的字典中文（服务端拼好）。 */
  timingTypeLabel: string | null
}

/**
 * 技能增减益行的**保存项**（契约 §78.2 `SaveSkillBuffItem`）。
 *
 * `durationRounds` 可空（后端缺省取增减益定义的默认值，空按 1）；**被动技能**的行前端不给输入框、
 * 后端把 `durationRounds` **归一为 `-1`**（§78.2 校验第 7 条，不报错）。
 * `targetType` 可空，缺省 `SELF`。
 */
export interface SaveSkillBuffItem {
  buffId: string
  durationRounds?: number | null
  targetType?: string | null
}

/**
 * 物品增减益行的**保存项**（契约 §78.2 `SaveItemBuffItem`）。
 *
 * 物品 `targetType = USE_TARGET` 时后端把 `timingType` **归一为 `USE`**（§78.2 校验第 9 条）；
 * `timingType` 可空、缺省 `HOLD`。`timingType = USE` 的行只允许出现在**消耗品**上（校验第 10 条）。
 */
export interface SaveItemBuffItem extends SaveSkillBuffItem {
  timingType?: string | null
}

/**
 * 一条**技能消耗明细**（契约 **§39.6** `SkillCostView`）：类型 + 数量 +（物品消耗时的）物品定位。
 *
 * - `costType` 取字典 `SKILL_COST_TYPE`：`HEALTH` 生命值 / `SPIRIT` 精神值 /
 *   `PROFESSION` 职业点 / `MIND` 心灵点 / `ITEM` 物品；
 * - `amountMode` 是**数量口径**（字典 `SKILL_COST_MODE`，契约 **§107**）：`FIXED` 固定数量 /
 *   `PERCENT` 按上限比例；读侧空值已归一成 `FIXED`，历史行不会给 `null`；
 * - `costAmount`：`FIXED` 时 1~999（件数 / 点数）；`PERCENT` 时 1~100（上限的百分比）。
 *   `PERCENT` **只有** `HEALTH` / `SPIRIT` 允许（其它类型给了 → `40000`）；
 * - `itemId` / `itemName` 只在「按具体物品」时有值；`itemType`（字典 `ITEM_TYPE`）
 *   只在「按物品类型」时有值。两者同时为空 = 资源消耗（物品行恒 `FIXED`）；
 * - `sortNo` 是行序，读侧按它升序返回。
 */
export interface SkillCostView {
  skillCostId: string
  costType: string
  costAmount: number
  amountMode: string | null
  itemId: string | null
  itemName: string | null
  itemType: string | null
  sortNo: number
}

/**
 * 保存技能时的一条消耗入参（契约 **§39.6** `SaveSkillCostItem`）：
 * `costType` 必填；`costAmount` 与 `amountMode` 联动（契约 **§107**）——
 * `amountMode` **可空、缺省 / 空 = `FIXED`**；`FIXED` 时 `costAmount` 1~999、
 * `PERCENT`（只有 `HEALTH` / `SPIRIT` 允许）时 `costAmount` 是 1~100 的百分比；
 * `itemId` / `itemType` **只在 `ITEM` 时允许且二选一**。前端始终显式提交 `amountMode`。
 */
export interface SaveSkillCostItem {
  costType: string
  costAmount: number
  amountMode?: string | null
  itemId?: string | null
  itemType?: string | null
}

/**
 * 技能定义（契约 **§36.3** `SkillView`，-a）：比天赋多**消耗明细**（`costs`）与消耗说明。
 *
 * `costs` 是**多条消耗明细**（§39.6）：无消耗 = 空数组（不是 `null`），按 `sortNo` 升序。
 * 旧的单条 `costPointType` / `costAmount` 已删除。
 *
 * （§39.2 / §39.3）加 `buffDurationRounds`：战斗内施放时生成的增益持续回合（0/空 = 不产生增益）。
 *
 * 批次 **81**（§78.2）：末尾追加 `buffs`（21 → 22 项）——技能挂的增减益行。
 *
 * 批次 **115**（契约 **§107**）：**删除 `skillLevel`**（技能不再有等级、也不再套用类型字典的
 * `num_value` 等级上限），同位置换成 `damageValue`（技能基础伤害，0~999 的整数，历史 `NULL` → `0`）。
 */
export interface SkillView {
  skillId: string
  /**
   * 创建人（`T_SKILL.creator_id`，契约 **§68.2 / §68.3**）：语义与 {@link TalentView.creatorId} 一致——
   * `null` = 历史技能（只有管理员能维护）；行内写操作按 `isAdmin || creatorId === 我的 userId` 显示。
   */
  creatorId: string | null
  skillName: string
  skillDesc: string | null
  skillType: string
  /**
   * **技能基础伤害**（契约 **§107**，批次 115）：**0~999** 的整数；读侧把历史 `NULL` 归一成 `0`。
   *
   * 只在战役内的「**技能伤害**」行动（`SKILL_DAMAGE`）生效；「施放技能」（`SKILL_CAST`）
   * **不产伤害**（它只扣消耗、施加增减益 / 角色状态）。
   */
  damageValue: number
  effectDesc: string | null
  costDesc: string | null
  /**
   * **消耗明细**（契约 **§39.6**）：无消耗 = **空数组**（不是 `null`），按 `sortNo` 升序。
   * 每条是 {@link SkillCostView}（类型 + 数量 + 物品定位）。
   */
  costs: SkillCostView[]
  /**
   * 施放后增益的持续回合（契约 **§39.2 / §39.3**）：`0` / `null` = 不产生增益；
   * `1~99`；**战斗内**施放按此值生成一条 `T_BATTLE_BUFF`（`remaining_rounds`）。
   */
  buffDurationRounds: number | null
  /**
   * **技能冷却时长**（回合；表设计总览 `T_SKILL.cooldown_rounds`）：`0` = 可连续施放（同一战役回合
   * 可再次施放）；`1` = 下个战役回合才能再施放；取值 `0~99`。读侧把历史 `NULL` 归一成 `0`。
   *
   * 冷却按（战役角色卡, 技能）独立计算（`T_CAMPAIGN_SKILL_COOLDOWN`）：A 冷却不影响 B。
   * 施放被冷却拦住时后端回 `409 / 40965`（`SKILL_ON_COOLDOWN`）；前端只用
   * `GET .../skill-cooldowns` 的查询结果禁选 / 禁按钮，**不做本地推算**。
   */
  cooldownRounds: number | null
  /**
   * 必然先手（契约 **§52.2 / §52.3**）：`1` = 声明必然先手、`0`（缺省）= 不声明。
   * 先手结算第 1 步读它（角色**已装配**该技能 + 定义启用才算，主动 / 被动都算）。
   */
  firstStrike?: number | boolean | null
  /**
   * 是否拥有**复活效果**（契约 **§75.2 / §75.3**，业务规则 **§32 R4**）：`1` = 有、`0`（缺省）= 无。
   *
   * 读侧由后端把 `NULL`（历史行 / 未填）归一成 `0`。语义：生命值归 0 的角色**只能**被拥有复活效果的
   * 技能 / 物品加血；技能当前没有「加血」实现路径，这一列在技能上只落库 / 可维护（契约 §75.6）。
   */
  reviveEffect: number
  /**
   * **技能释放距离**（格；契约 **§59.1 / §59.2**，批次 80 起 **§77.2**）：`0~99`；空 / `null` = 1。
   *
   * `0` 是**合法值不是空值**：**0 = 只可以作用于自身**（目标只能是施放者本人、释放点只能是
   * 施放者所在格）；任何距离 ≥ 1 的释放点 / 目标后端回 `40949`。
   * 判定口径是「**切比雪夫距离 ≤ useRange**」（§60.1 把距离算法从曼哈顿换成切比雪夫）；
   * 目标是自己时距离按 0 算、恒合法（§59.1 第 2 条）。
   * 与 {@link effectRange} **互不否决**：`0` 只限制目标 / 释放点的选择，作用集合仍按释放点扩散。
   */
  useRange?: number | null
  /**
   * **作用距离**（格；契约 **§76.2 / §76.5**，业务规则 **§33 R1**）：`0~99` 的整数。
   *
   * 读侧由后端把 `NULL`（历史行 / 未填）归一成 `0`，所以这里恒为数字。
   * 作用范围 = 以**释放点**为中心的**切比雪夫距离 ≤ effectRange** 的地图格；
   * **`0` = 只作用释放点那一格**（= 旧单目标行为）；`1` = 3×3、`2` = 5×5，依此类推。
   * 受它影响的动作只有 `SKILL_DAMAGE` / `SKILL_CAST` / `ITEM_USE`（§76.3 第 1 条）。
   */
  effectRange: number
  /**
   * **范围类型**（契约 **§109**）：`SINGLE` 单体 / `AREA` 范围。
   *
   * 读侧恒有值：后端把历史行的 `NULL` 按作用距离推断（0 → 单体、> 0 → 范围）。
   * 单体：只能选角色作为施放目标、作用距离恒 0、伤害由该目标全额承受；
   * 范围：可选地图格或角色作为施放点，伤害由作用范围内全部目标分摊（向上取整）。
   */
  rangeType: 'SINGLE' | 'AREA'
  /**
   * **技能图标**（默认素材通用规则 **§25 R3 / R4**，`DefaultAssets.skillIconUrl` 的解析结果；
   * 接口落点 接口契约 §66.3）：
   * 库里只存用户填的值，这里给的是**生效值**，**永不为 `null`**
   * （没自定义图标时由服务端补 `/api/assets/defaults/skill-icon.png`）。
   *
   * 所以前端**不要**拿它做「有没有自定义图标」的判断，那是 `iconIsDefault` 的活。
   */
  iconUrl: string
  /**
   * 图标是不是默认图（默认素材通用规则 §25 R4）：`true` = 没有自定义图标、显示的是默认技能图标。
   *
   * 新建 / 编辑表单回填要用它把「默认图」还原成**空串**（见 `ImageUploadField` 头注释第 2 条），
   * 否则用户保存一次就把默认图地址固化成了自定义值，以后换默认图历史技能不跟着变。
   */
  iconIsDefault: boolean
  effects: AbilityEffectsView[]
  /** 字典 `ENABLE_STATUS`。 */
  status: string
  createdAt: string | null
  updatedAt: string | null
  /**
   * **技能的增减益行**（契约 **§78.2**，批次 81）：无行 = **空数组**（不返回 `null`），按 `buffId` 升序。
   *
   * 与 {@link effects}（旧属性效果行，只存不算）是**两条独立链路**（§78.8）：本字段驱动战役内的
   * 挂载 / 结算（业务规则契约 §35），旧链路逐字不变。
   */
  buffs: SkillBuffView[]
}

/**
 * 新建 / 修改天赋请求体（契约 §36.3 `SaveTalentRequest`：`POST` 与 `PUT` 同一套字段）。
 *
 * `PUT` 是**整体替换**：名称 / 描述 / 效果说明都必须传（可空字段传 `null` = 清空；
 * 批次 116 起没有 `talentType` / `talentLevel`）；
 * **`effects` 不传 = 清空**；**不收 `status`**（启停走 `enable` / `disable`）。新建恒 `status = ENABLED`。
 */
export interface SaveTalentRequest {
  talentName: string
  talentDesc?: string | null
  effectDesc?: string | null
  /**
   * 必然先手（契约 **§52.5**）：**可选、缺省 0**，只收 0 / 1（其它值 → `40000`）。
   * 前端始终显式提交 0 / 1——`PUT` 是整体替换，漏字段等于把已开的开关关掉。
   */
  firstStrike?: number
  /**
   * **天赋图标**（默认素材通用规则 **§25 R3 / R5**）：**可选、≤ 500 字符**；空串与 `null` 同等视为「用默认天赋图标」。
   *
   * §25 R5 把「必须上传图标或使用默认图标」交给前端控件保证（`ImageUploadField` 恒带默认图预览），
   * 所以这里的「空」是**合法**的常态，不是缺值。超长 → `40000`。
   *
   * 字段位置与后端 `TalentDtos.SaveTalentRequest` 一致（`firstStrike` 之后、`effects` 之前）。
   */
  iconUrl?: string | null
  effects?: AbilityEffectsView[]
}

/** 新建 / 修改技能请求体（契约 §36.3 `SaveSkillRequest`），除公共字段外多**消耗明细** `costs`；
 *  （§39.2）再加 `buffDurationRounds`（0~99，`PUT` 整体替换时不传会退回 0）。
 *
 *  `costs` 可选：`null` / 不传 = 清空（`PUT` 是整体替换，所以前端始终显式提交，空数组 = 不消耗）。
 *
 * 批次 **115**（契约 **§107**）：**删除 `skillLevel`**；新增 `damageValue`（可选、缺省 0、0~999）。
 * 另加**类型与消耗联动**：`PASSIVE` 的 `costs` 必须为空；非 `PASSIVE`（主动）必须至少一条，
 * 否则 `40000`。前端在提交前按同一口径先拦（见技能维护页的校验）。
 */
export interface SaveSkillRequest {
  skillName: string
  skillDesc?: string | null
  skillType: string
  /**
   * **技能基础伤害**（契约 **§107**）：**可选、缺省 0**，0~999 的整数（越界 → `40000`）。
   * `PUT` 是整体替换，所以前端始终显式提交（缺省发 `0`）。
   */
  damageValue?: number | null
  effectDesc?: string | null
  costDesc?: string | null
  /**
   * 消耗明细（§39.6 / §107）：每行必填 `costType` / `costAmount`；
   * `amountMode` 可空（缺省 `FIXED`），`PERCENT` 只有 `HEALTH` / `SPIRIT` 允许且数量 1~100；
   * 只有 `ITEM` 行带 `itemId` 或 `itemType`（二选一）。**被动技能必须为空数组、主动技能不能为空**。
   */
  costs?: SaveSkillCostItem[] | null
  buffDurationRounds?: number | null
  /**
   * **技能冷却时长（回合）**：可选、缺省 0，`0~99` 的整数；`0` = 可连续施放、
   * `1` = 下个战役回合才能再施放（越界 → `40000`）。
   * `PUT` 是整体替换，不传会退回 0，所以前端**始终显式提交**（缺省发 `0`）。
   */
  cooldownRounds?: number | null
  /**
   * **技能释放距离**（格；契约 **§59.1 / §59.2**，批次 80 起 **§77.2**）：`0~99` 的整数；空 / `null` = 1（后端口径）。
   *
   * **`0` 是合法值**（= 只可以作用于自身），不是「空」：它只限制目标 / 释放点的选择，
   * 与 {@link effectRange} 互不否决。越界后端回 `400 / 40000`。
   * `PUT` 是整体替换——不传会退回「空 = 1」，所以前端始终显式提交（空就提交 `null`，`0` 原样提交 `0`）。
   */
  useRange?: number | null
  /**
   * **作用距离**（格；契约 **§76.2 / §76.5**，业务规则 **§33 R1**）：`0~99` 的整数；
   * 空 / 不传 = `0`（`0` = 只作用释放点那一格）。越界后端回 `400 / 40000`。
   *
   * `PUT` 是整体替换——不传会退回 `0`，所以前端**始终显式提交**（缺省就发 `0`）。
   */
  effectRange?: number | null
  /**
   * **范围类型**（契约 **§109**）：`SINGLE` / `AREA`，可选。
   * 不传 = 按 `effectRange` 推断（0 → 单体、> 0 → 范围）；单体 + `effectRange > 0` → `40000`。
   */
  rangeType?: 'SINGLE' | 'AREA' | null
  /**
   * **技能图标**（默认素材通用规则 **§25 R3 / R5**）：**可选、≤ 500 字符**；空串与 `null` 同等视为「用默认图标」。
   *
   * §25 R5 把「必须上传图标或使用默认图标」交给前端控件保证（`ImageUploadField` 恒带默认图预览），
   * 所以这里的「空」是**合法**的常态，不是缺值。超长 → `40000`。
   */
  iconUrl?: string | null
  /** 必然先手（契约 **§52.5**）：可选、缺省 0，只收 0 / 1；前端始终显式提交。 */
  firstStrike?: number
  /**
   * 是否拥有**复活效果**（契约 **§75.3**）：**可选、缺省 0**，只收 0 / 1（其它值 → `40000`）。
   *
   * `PUT` 是整体替换，前端始终显式提交 0 / 1——漏字段等于把已开的开关关掉。
   * 语义见 {@link SkillView.reviveEffect}（业务规则 §32 R4）。
   */
  reviveEffect?: number
  effects?: AbilityEffectsView[]
  /**
   * **技能的增减益行**（契约 **§78.2**，批次 81）：**可选**；缺省 / `null` = **空数组**
   * （`PUT` 是整体替换，等于清空全部行）。
   *
   * 校验（判序即优先级，§78.2）：行数 ≤ 50、`buffId` 必填且不重复、增减益定义存在且启用、
   * `targetType` 属于字典 `SKILL_BUFF_TARGET`、`durationRounds` 1~99（空 → 取定义默认）、
   * **被动技能的行只允许 `SELF`**（`durationRounds` 后端归一为 `-1`）、主动技能不允许 `-1`。
   */
  buffs?: SaveSkillBuffItem[] | null
}

/**
 * 种族**自带能力清单**（契约 §36.3 `GET /api/races/{raceId}/abilities`）：
 * 只含清单行 `status = ENABLED` 的项；**定义本身可能已停用**，按定义原状态返回（§36.3）。
 */
export interface RaceAbilitiesView {
  raceId: string
  talents: TalentView[]
  skills: SkillView[]
}

/** 职业**自带能力清单**（契约 §36.3 `GET /api/professions/{professionId}/abilities`），与种族一一对应。 */
export interface ProfessionAbilitiesView {
  professionId: string
  talents: TalentView[]
  skills: SkillView[]
}


/** `GET /api/players?keyword=` 的返回项（选人下拉用：玩家转让自己的卡、店家拉人）。 */
export interface PlayerBriefView {
  userId: string
  loginName: string
  nickname: string | null
}

/** 出勤四项计数。**一处定义两处用**：战役历史概况、玩家自己的历史出勤。 */
export interface AttendanceSummary {
  present: number
  late: number
  absent: number
  leave: number
}

/** 字典 `CAMPAIGN_STATUS`：PREPARING 筹备中 / ONGOING 进行中 / COMPLETED 已完结 / CANCELLED 已取消。 */
export interface CampaignView {
  campaignId: string
  campaignName: string
  shopId: string
  scenarioId: string
  /** 派生：后端 join 带出（**本批禁止前端自己拼装**）。 */
  scenarioName: string | null
  status: string
  startDate: string | null
  endDate: string | null
  playerLimit: number | null
  summary: string | null
  /** 派生：在团成员数。 */
  memberCount: number
  /** 派生：场次数。 */
  sessionCount: number
  /** 派生：下一场计划开始时间最早的一个；没有则 null。 */
  nextSessionAt: string | null
  /**
   * **当前进度章节序号**（/ 契约 **②.5**）：`T_CAMPAIGN.current_chapter_no` 的原值，从 1 起。
   *
   * 为什么由 `CampaignView` 带：管理页「推进章节」要按它筛候选章节（`chapterNo > currentChapterNo`），
   * 而 `/board` 那个聚合带着整张地图的格子（最大 4 万格），为一个章节号去拉它不值。
   *
   * ⚠️ **过渡期可缺失**：后端字段落地前这里是 `undefined`，前端一律走
   * 「`currentChapterNo ?? 按最新场次进度推`」的兜底（见 `CampaignDetailView` 的 `effectiveCurrentChapterNo`）。
   */
  currentChapterNo?: number | null
  createdAt: string | null
  updatedAt: string | null
}

/** `GET /api/campaigns/history`：在 `CampaignView` 之上补「出勤概况」。 */
export interface CampaignHistoryView extends CampaignView {
  attendanceSummary: AttendanceSummary
}

/** 字典 `CAMPAIGN_MEMBER_STATUS`：ACTIVE 在团 / LEFT 已退团。 */
export interface CampaignMemberView {
  memberId: string
  campaignId: string
  userId: string
  loginName: string | null
  nickname: string | null
  status: string
  createdAt: string | null
  updatedAt: string | null
}

/** 字典 `SESSION_STATUS`：PLANNED 计划中 / FINISHED 已结束 / CANCELLED 已取消。**没有「进行中」**。 */
export interface CampaignSessionView {
  sessionId: string
  campaignId: string
  sessionNo: number
  progressChapterId: string | null
  /** 派生：章节名（可空）。 */
  progressChapterName: string | null
  plannedStartAt: string | null
  plannedEndAt: string | null
  actualStartAt: string | null
  actualEndAt: string | null
  status: string
  summary: string | null
  createdAt: string | null
  updatedAt: string | null
}

/**
 * 字典 `ATTENDANCE_STATUS`：PRESENT 到场 / LATE 迟到 / ABSENT 缺席 / LEAVE 请假。
 * `status = null` 表示**这一场还没记这个人**（列表仍会把他列出来）。
 */
export interface SessionAttendanceView {
  attendanceId: string | null
  sessionId: string
  userId: string
  loginName: string | null
  nickname: string | null
  status: string | null
  createdAt: string | null
  updatedAt: string | null
}

/** 玩家侧「我参加的战役」/「历史对局」。 */
export interface JoinedCampaignView {
  campaignId: string
  campaignName: string
  status: string
  scenarioId: string
  /** 名字可见、**内容不可见**（玩家不能调剧本接口）。 */
  scenarioName: string | null
  shopId: string
  shopName: string | null
  memberCount: number
  sessionCount: number
  startDate: string | null
  endDate: string | null
  nextSessionAt: string | null
  /** **只有 `/joined/history` 有值**；进行中的列表里为 null。 */
  myAttendance: AttendanceSummary | null
}

/** 玩家看自己的单场出勤。 */
export interface MyAttendanceView {
  sessionId: string
  sessionNo: number
  status: string | null
  plannedStartAt: string | null
}

// ---------- 战役桌面（契约 §54.5）----------

/**
 * 桌面聚合里的一格**地形**（`T_MAP_CELL` 原值；契约 §54.5「地形」）。
 *
 * 与 {@link PositionMapCellView} 同口径但**不带** `effectDesc`：桌面画布只用
 * 「能不能走 / 走一格花几点体力」，多带一列说明只会让 4 万格的响应白白变大。
 */
export interface CampaignBoardCellView {
  rowNo: number
  colNo: number
  cellType: string | null
  passable: number | null
  moveCost: number | null
}

/**
 * 桌面聚合里**一格挂了增减益实例**（契约 **§73** / 批次 76；`/board` 的稀疏顶层数组 `cellBuffs`）。
 *
 * 为什么是**顶层稀疏数组**、不塞进 {@link CampaignBoardCellView}：桌面画布 200×200 最多 4 万格，
 * `cells[]` 只带「能不能走 / 走一格花几点」；逐格带说明文本会把响应打爆（体积纪律，§54.5 / §73.1）。
 * 只有**挂了实例行**的格子才有元素，大多数战役这个数组是空的 `[]`（不是 `null`）。
 *
 * 只含 `target_type = MAP_CELL` 的战役实例行（`T_CAMPAIGN_BUFF`）；角色实例行走
 * `GET /campaigns/{id}/buffs`，**不在这里**。
 */
export interface CampaignBoardCellBuffView {
  /** 0 起（与桌面坐标口径一致）。 */
  rowNo: number
  colNo: number
  buffId: string
  /** 取不到定义名时为 `null`（前端回落 `buffId`）。 */
  buffName: string | null
  /** 字典 `BUFF_CATEGORY`：`BUFF` / `DEBUFF`。**只是展示分类**（§28 R3）。 */
  buffCategory: string | null
  /** 剩余回合（实例层字段，**不是**模板层的 `durationRounds`）；正常读到的都 ≥ 1。 */
  remainingRounds: number | null
  /** 读取时按定义展开的效果行（与 {@link CampaignBuffView.effects} 同一份口径）。 */
  effects: BuffEffectView[]
}

/** 桌面聚合里的一栋**落位建筑**（`REMOVED` 不返回；`isEntrance === 1` 画出入口 ▲）。 */
export interface CampaignBoardBuildingCellView {
  rowNo: number
  colNo: number
  isEntrance: number | null
}

export interface CampaignBoardBuildingView {
  mapBuildingId: string
  buildingName: string | null
  /** 字典 `MAP_BUILDING_STATUS`：`INTACT` / `DESTROYED`。 */
  status: string
  cells: CampaignBoardBuildingCellView[]
}

/**
 * 桌面上的一个**战役角色卡**（含位置；没放位时 `rowNo` / `colNo` 都是 `null`）。
 *
 * `characterId` 是**角色卡主键**（不是 `campaignCharacterId`）：站位 / 体力这些接口按它走。
 */
export interface CampaignBoardCharacterView {
  campaignCharacterId: string
  characterId: string
  /** 该角色当前所在地图（批次 132）；没有位置行 → null。 */
  mapId?: string | null
  /**
   * **视野距离**（批次 148 / 契约 §140.3；业务规则 §84 R1）：桌面能看多远，缺省 5。
   *
   * NPC / 固定物建筑读镜像副本、玩家卡读实际卡；**空按 5**。
   * ⚠️ **可选**：后端字段落地前是 `undefined`，消费方一律 `?? 5`。
   */
  visionRange?: number | null
  /**
   * **视野是否共享给玩家**（批次 148 / 契约 §140.3）：`1` = 店家已开共享，`0` = 未开。
   * 只对 NPC / 固定物建筑有意义，玩家卡恒 `0`。
   * ⚠️ **可选**：后端字段落地前是 `undefined`，消费方一律 `?? 0`。
   */
  visionSharedToPlayers?: number | null
  characterName: string | null
  /** 字典 `CHARACTER_KIND`：`NPC` / `PLAYER`。 */
  characterKind: string | null
  /**
   * （契约 §5）：**生效**立绘地址（口径同角色卡 `portraitUrl`，永不为 `null`）。
   *
   * 为什么由 `/board` 带：桌面上的棋子**全部角色都画**（NPC 与玩家角色），
   * 而角色卡详情只对卡主可见——店家替玩家卡画棋子时，那个端点根本读不到。
   */
  portraitUrl: string
  /** （契约 §5）：`true` = 用的是默认立绘。 */
  portraitIsDefault: boolean
  /**
   * **鬼魂态**（契约 **§75.3**，业务规则 **§32 R1**）：`true` = 生效生命值 ≤ 0。
   *
   * 派生值、不另存：生命值 > 0 后立即恢复原立绘；`healthPoint` 为 `null` **不算**鬼魂态
   * （「未初始化」与「真的是 0」必须分得开）。
   *
   * 处于鬼魂态时后端把 {@link portraitUrl} 换成 `/api/assets/defaults/portrait-ghost.png`、
   * {@link portraitIsDefault} 置 `false`（正在展示的不是「默认立绘」），所以 3D 桌面自动换图。
   * 鬼魂态角色**本回合只能结束回合**（契约 §75.4 第 2 条 → `409 / 40916`）。
   */
  ghost: boolean
  ownerUserId: string | null
  /** 字典 `CAMPAIGN_COMBAT_STATUS`：`FIGHTABLE` / `UNFIGHTABLE`。 */
  combatStatus: string | null
  /** 字典 `CAMPAIGN_CHARACTER_STATUS`：`ACTIVE` / `INACTIVE`。 */
  status: string
  rowNo: number | null
  colNo: number | null
  /**
   * **剩余体力**（交付期追加，Lead 已批准）：可达格 BFS 的唯一输入。
   *
   * 为什么必须由 `/board` 带：`GET /characters/{id}/position` 只给**卡主**（非卡主 `40302`），
   * 而店家要替 NPC、也要看到「玩家卡轮到行动时可走到哪」——只靠那个端点就永远没有高亮。
   *
   * ⚠️ **可选**：后端字段落地前这里是 `undefined`。前端一律按「board 优先、位置接口兜底」
   * 取值（见 `CampaignWorkbenchView` 的 `boardStaminaOf`），**不要**把它当必填来断言。
   */
  staminaPoint?: number | null
  /**
   * 体力上限（同上，可空）。
   *
   * **（契约 §60.1 第 2 条）起是推导值**：`等级 × 2 + 有效敏捷`（基础 + 天赋 EFFECTIVE +
   * 已装配被动技能 + 已装备物品；**不含**临时状态 / 战斗增益）。`T_CHARACTER.max_stamina_point`
   * 只作落点列，读侧一律按公式算。
   */
  maxStaminaPoint?: number | null
  /**
   * **战役层行动顺序**（契约 **§57.6**）：`1` 最小、先行动；`null` = 未结算。
   * 与 `T_BATTLE_PARTICIPANT.initiative_order` 同语义，结算先手时同步写入。
   */
  turnOrder?: number | null

  // ---------- （契约 §60.1 第 3 条：`/board` 的 CharacterView 扩字段）----------
  //
  // 全部**可选**：后端字段落地前是 `undefined`，界面按「无值显示 —」处理（状态页 §60 字段）。
  // 数据全部由这一条聚合给出，**不新增接口**、前端也不去 join 角色卡详情。

  /** 卡主昵称（`T_USER.nickname`；悬空 / 无卡主时 `null`）。 */
  ownerNickname?: string | null
  /**
   * 角色介绍 / 背景故事（`T_CHARACTER.background`；批次 118 起由 `/board` 直接带出）。
   *
   * 右键「查看详情（角色）」抽屉展示；空值 / 老后端字段未落地 → `null` / `undefined`，界面显示「—」。
   */
  background?: string | null
  /** 角色等级（字典外的整型列）。 */
  level?: number | null
  /** 职业 ID（`T_PROFESSION`；无职业 `null`）。 */
  professionId?: string | null
  /** 职业名（后端一次查询带出；无职业 `null`）。 */
  professionName?: string | null
  /** 职业等级。 */
  professionLevel?: number | null
  /** 角色经验。 */
  exp?: number | null
  /** 职业经验。 */
  professionExp?: number | null
  /** 生命值（当前）。 */
  healthPoint?: number | null
  /** 生命值上限。 */
  maxHealthPoint?: number | null
  /** 精神值（当前）。 */
  spiritPoint?: number | null
  /** 精神值上限。 */
  maxSpiritPoint?: number | null
  /** 职业点（当前）。 */
  professionPoint?: number | null
  /** 职业点上限。 */
  maxProfessionPoint?: number | null
  /** 心灵点（当前）。 */
  mindPoint?: number | null
  /**
   * 心灵点上限（批次 96 / 契约 §89.3 / 业务规则 §41 R3；批次 105 起改公式）：
 * `floor(max(0, 等级) / 10)`。
   *
   * 由「恒 `null`」改为**公式值**（推导值、不落库）；等级取**战役生效卡面**（NPC 读副本 / 玩家读实际卡）。
   * 0 就是 0（不表示无上限）；老后端字段未落地（`undefined`）时状态页降级为只显示当前值（不再显示「—」）。
   */
  maxMindPoint?: number | null

  // ---------- （契约 §81 / 批次 84：`/board` 的 CharacterView 再扩 11 个成长字段）----------
  //
  // 全部是**战役生效值**（NPC 读战役镜像副本、玩家卡读实际卡），与上面的数值段同一份
  // `CampaignSnapshotReader.EffectiveStats`。同样**全部可选**：后端字段落地前是 `undefined`，
  // 界面按「无值显示 —」处理，不要把可选字段当必填来断言。

  /** 五项**基础**属性 · 力量（`T_CHARACTER.strength` / 副本同名列）。 */
  strength?: number | null
  /** 五项**基础**属性 · 体质。 */
  constitution?: number | null
  /** 五项**基础**属性 · 精神。 */
  spirit?: number | null
  /** 五项**基础**属性 · 敏捷。 */
  agility?: number | null
  /** 五项**基础**属性 · 魅力。 */
  charm?: number | null
  /** **未分配属性点**（`attr_point` 列；`NULL` 按 0 读，界面按 0 展示）。 */
  attrPoint?: number | null
  /** **属性上限** = `等级(空按 0 读) × 10`（五项共用；恒非空）。 */
  attrCap?: number | null
  /** 角色轨「从当前等级升下一级所需」= `100 × 等级(空按 0 读)`（§45.3 同语义）。 */
  expToNextLevel?: number | null
  /** 职业轨「从当前职业等级升下一级所需」；无职业 / 曲线空 → `null`（§45.3 同语义）。 */
  professionExpToNextLevel?: number | null
  /** 角色轨**现在可升**（`exp ≥ 累计门槛`；`true` 才允许点「升级」）。 */
  roleLevelUpAvailable?: boolean
  /** 职业轨**现在可升**（有职业 + 曲线非空 + 累计门槛满足）。 */
  professionLevelUpAvailable?: boolean

  // ---------- （批次 86 / D108：`/board` 的 CharacterView 追加行动点 2 项）----------
  //
  // 与上面两段同口径：**全部可选**（后端字段落地前是 `undefined`），界面按「无值显示 —」处理。
  // 读的是**战役生效卡面**（NPC 读副本行 / 玩家卡读实际卡），与数值段同一份 EffectiveStats；
  // **只展示**：本批不消耗、不拦截动作。

  /** **当前行动点**（生效卡面）；列值 `NULL` 时后端已回填上限（历史卡按满值读，**不是 0**）。 */
  actionPoint?: number | null
  /**
   * **行动点上限**（生效卡面等级 / 职业等级推导；等级 `NULL` 按 1、职业等级 `NULL` / 无职业职业项按 0）：
   * `floor(等级 / 10) + floor(职业等级 / 10) + 1`。每战役回合推进时回满。
   */
  actionPointCap?: number | null

  // ---------- 批次 147 / 契约 §139：角色头顶对话气泡（**派生值，不落库**）----------

  /**
   * 头顶气泡里那句话；`null` = 现在没有气泡。
   *
   * 后端口径（批次 147 / 契约 §139）：**本回合该角色最后一条行动是 `SAY`** 时给那句台词，
   * 否则 `null`。所以「说了一句、接着又行动」天然变回 `null`（气泡随下一次行动消失）——
   * 前端**不要**自己维护气泡状态、也不要缓存上一轮的文本，一律以这一次 `/board` 的返回为准。
   */
  speechBubbleText: string | null
  /**
   * 气泡对应的战役回合号（与 {@link speechBubbleText} 同生同灭）。
   *
   * 只在有气泡时有意义；不落库、不参与任何判定，留给界面做「这一枪是哪一回合说的」这类展示。
   */
  speechBubbleRoundNo: number | null

  // ---------- （契约 §61.1 第 1 条：`/board` 的 CharacterView 再扩两个数组）----------
  //
  // 形状与 `GET /api/characters/{id}/abilities` 的 `talents[]` / `skills[]` **完全一致**
  // （直接复用上面的 {@link CharacterTalentView} / {@link CharacterSkillView}，不另造形状）。
  // **包含全部行**：未装配技能（UNEQUIPPED）与失效天赋（INVALID）也会返回，`status` 反映真实状态，
  // 供桌面状态页区分展示。数据与 abilities 端点**同源**（§61.1 第 3 条），前端不另算一份。
  //
  // ⚠️ 声明为必填（契约已冻结）；运行期仍按 `?? []` 兜底，老后端 / 字段未落地时不会报错。

  /** 该角色卡拥有的**天赋**（含失效行）。 */
  talents: CharacterTalentView[]
  /** 该角色卡拥有的**技能**（含已拆下行）。 */
  skills: CharacterSkillView[]
}

/** 进行中战斗的一个**参战者**（位置由后端拼好，前端不再 join 位置表）。 */
export interface CampaignBoardParticipantView {
  participantId: string
  campaignCharacterId: string
  characterName: string | null
  characterKind: string | null
  /**
   * （契约 §5）：**生效**立绘地址（永不为 `null`）。
   *
   * 参战者块**只加生效值、不加 `portraitIsDefault`**——桌面只需要能画，不需要区分默认 / 自定义。
   */
  portraitUrl: string
  ownerUserId: string | null
  combatStatus: string | null
  /** 字典 `BATTLE_PARTICIPANT_STATUS`：`ACTIVE` / `LEFT`。 */
  participantStatus: string | null
  /** 先手顺序；未结算先手为 `null`（§54.3：此时不强制顺序）。 */
  initiativeOrder: number | null
  rowNo: number | null
  colNo: number | null
  /** 剩余体力（同 {@link CampaignBoardCharacterView.staminaPoint}；参战者块也带一份）。 */
  staminaPoint?: number | null
  /** 体力上限（同上）。 */
  maxStaminaPoint?: number | null
}

/** 桌面上的**进行中战斗**（没有进行中战斗时整个字段为 `null`）。 */
export interface CampaignBoardBattleView {
  battleId: string
  status: string
  roundNo: number | null
  /**
   * 当前行动者（§54.3 的「严格回合」）：参战者里本回合**尚未行动**、按 `initiativeOrder`
   * 升序的第一个；**先手未结算 / 全员已行动时可能是 `null`**——前端据此提示，不要自己猜。
   */
  currentActorParticipantId: string | null
  participants: CampaignBoardParticipantView[]
}

/**
 * 桌面章节下拉里的一项（契约 **§64.2**，`/board` 的 `chapters[]`）。
 *
 * **口径在服务端**：清单只含 `1..currentChapterNo`（即第 1 章 ~ 当前进度章节），
 * 所以前端**不要再按「剧本有几章」「进度到第几章」自己算一遍范围**——两处算就是两个真源，
 * 而且「第 X 章以后不能切」的后端硬拦截是 `40952`，前端多算必然露馅。
 */
export interface BoardChapterView {
  chapterNo: number
  chapterId: string
  chapterName: string
  /** 该章是否已有地图。**无图的章仍会出现在清单里**（能切过去，桌面显示空态，不是错误）。 */
  hasMap: boolean
  /** 是否可切换：恒为 true（清单里只放 1..currentChapterNo）。 */
  switchable: boolean
  /**
   * 是否是**当前进度章节**（`T_CAMPAIGN.current_chapter_no`）。
   *
   * ⚠️ 批次 85（D107）起它**不再等于「默认展示的那一章」**：`/board` 不传 `chapterNo` 时
   * 默认跟随**当前回合行动者**所在地图（可能还停在旧章），正是靠这个字段判断「行动者在旧章」。
   */
  isCurrent: boolean
}

/**
 * `/board` 的 `mapSource`（契约 §82 / 批次 85 D107）：这次展示的地图是**怎么选出来的**。
 *
 * - `ACTOR`：跟随当前回合行动者所在地图（默认；行动者可能还停在旧章）；
 * - `ACTOR_FALLBACK`：行动者为空 / 没有位置行 / 位置指向的图不可用 → 回退**当前进度章节**地图；
 * - `CHAPTER`：显式 `?chapterNo=n` 手动查看第 n 章（战役层动作判定**不受**它影响）。
 */
export type CampaignBoardMapSource = 'ACTOR' | 'ACTOR_FALLBACK' | 'CHAPTER'

/**
 * 战役桌面聚合（`GET /api/campaigns/{campaignId}/board`，契约 **§54.5**）。
 *
 * 口径（照抄 §54.5 / §82，别在这里另解释）：
 * - 地图 = **当前回合行动者所在地图**（批次 85 / D107 起；行动者为空 / 没位置 / 图不可用 →
 *   回退**当前进度章节**地图；具体是哪种看 {@link CampaignBoardView.mapSource}）；
 *   显式 `?chapterNo=n` 仍看第 n 章（`mapSource = CHAPTER`）；该章无图 → `mapId = null`
 *   （整块地图字段一起用不到）；
 * - **派生字段由服务端拼好**，前端**不做多接口 join**（`characterName` / `currentActorParticipantId`
 *   这些都在这里，别再自己按 id 去查）；
 * - 角色、参战者的位置都是 `T_CHARACTER_POSITION` 的真值：没放位就是 `null`。
 */
export interface CampaignBoardView {
  campaignId: string
  campaignName: string
  /** 字典 `CAMPAIGN_STATUS`。 */
  status: string
  progressChapterId: string | null
  progressChapterName: string | null
  /** 本次展示的地图（来源见 {@link CampaignBoardView.mapSource}）；**该章还没有图 → `null`**（界面给「这一节还没有地图」空态）。 */
  mapId: string | null
  mapName: string | null
  rowCount: number | null
  colCount: number | null
  /** 字典 `MAP_TYPE`。 */
  mapType: string | null
  cells: CampaignBoardCellView[]
  buildings: CampaignBoardBuildingView[]
  characters: CampaignBoardCharacterView[]
  battle: CampaignBoardBattleView | null
  /**
   * **战役层回合号**（契约 **§57.6**）：回合的唯一真源，从 1 起。
   * 无论有没有进行中的战斗都照常显示「第 N 回合」。
   */
  roundNo: number | null
  /**
   * **战役层当前行动者**（契约 **§57.6**）：本战役「在用 + 可战斗 + 已结算先手」里
   * 本回合尚无 `END_TURN` 记录的第一个（`campaignCharacterId`）。先手未结算时可能为 `null`。
   */
  currentActorCampaignCharacterId: string | null

  // ---------- （契约 §64.2：桌面章节切换）----------

  /**
   * **本次展示的地图所在章节号**（批次 85 / D107 起语义收窄）：手动 `?chapterNo=n` → n；
   * 跟随行动者 → 行动者地图的章节号（**可能早于**当前进度章节，旧章也跟随）；
   * 回退 → 当前进度章节号。
   *
   * ⚠️ 这是**查看参数**，不落库：两个人可以同时看不同章的地图，互不影响（契约 §64.9）。
   * 它与 `progressChapterId` / `progressChapterName`（**永远是当前进度章节**）不是一回事。
   */
  chapterNo: number | null
  /** 本战役**可切换**的章节清单（按 `chapterNo` 升序；第 1 章 ~ 当前进度章节）。 */
  chapters: BoardChapterView[]

  // ---------- （契约 §73：地图格详情 / 批次 76）----------

  /**
   * **本章地图上已物化的格增减益实例**（稀疏顶层数组；契约 **§73.1**）。
   *
   * - 排序：`rowNo` 升序 → `colNo` 升序 → `buffId` 升序（稳定、可断言）；
   * - 无地图（`mapId = null`）或没有实例行 → 空数组，**绝不 `null`**；
   * - 物化时机沿用 §70.8（建战役 / 开章时从 `T_MAP_CELL_BUFF` 模板复制，之后挂模板不回溯）。
   *
   * ⚠️ **可选**：后端字段落地前这里是 `undefined`，消费方一律 `?? []`，不要当必填来断言。
   */
  cellBuffs?: CampaignBoardCellBuffView[]

  // ---------- （契约 §82 / 批次 85 D107：地图跟随当前行动者）----------

  /**
   * **这次展示的地图是怎么选出来的**（契约 §82）：`ACTOR` / `ACTOR_FALLBACK` / `CHAPTER`，
   * 见 {@link CampaignBoardMapSource}。界面按它给「地图跟随当前行动者 / 地图回退：当前进度章节 /
   * 手动查看第 N 章」提示。
   *
   * ⚠️ **可选**：本字段与默认地图口径是同批后端改动，旧响应里是 `undefined`——
   * 消费方只能降级为「按前端选择模式说明」，**不要猜**服务端来源。
   */
  mapSource?: CampaignBoardMapSource

  // ---------- （契约 §140 / 批次 148：视野距离 + 迷雾 + 视野共享）----------

  /**
   * **视野块**（契约 §140.3）：玩家视角给「当前可见 / 已探索」两张按行位掩码表；主持人 `enabled = false`。
   *
   * 为什么是掩码：200×200 的图探索记忆最多 4 万格，坐标数组会把响应打爆（§54.5 / §73.1 的体积纪律）。
   * 解码与三态分类的**唯一实现**在 `components/campaign/visionFog.ts`（2D / 3D 共用）。
   *
   * ⚠️ **可选**：后端字段落地前是 `undefined`，消费方按「没有迷雾」降级，**不要猜**。
   */
  vision?: CampaignBoardVisionView
}

/** `/board.vision` 的一行位掩码：`mask` 第 `c` 个字符对应 `colNo = c`，`'1'` = 命中。 */
export interface CampaignBoardVisionRowView {
  rowNo: number
  mask: string
}

/** 战役桌面的视野块（契约 §140.3）。 */
export interface CampaignBoardVisionView {
  /** 玩家 = `true`（画迷雾）；主持人 = `false`（看全图、不受限）。 */
  enabled: boolean
  /** 本次参与计算的视野距离（恒 5）。 */
  visionRange: number
  /** 当前可见格。 */
  visibleRows: CampaignBoardVisionRowView[]
  /** 已探索记忆（含当前可见）。 */
  exploredRows: CampaignBoardVisionRowView[]
  /** 店家已开共享的战役角色卡。 */
  sharedCampaignCharacterIds: string[]
}

/** `POST /api/campaigns/{id}/vision/explore` 的回执（契约 §140.4）。 */
export interface CampaignVisionExploreView {
  /** 本次新写入记忆的格数（幂等：重复调用为 0）。 */
  newlyExplored: number
  /** 本战役 × 本图已探索的总格数。 */
  exploredCount: number
}

// ---------- 地图 ----------

export interface MapView {
  mapId: string
  chapterId: string
  mapName: string
  rowCount: number
  colCount: number
  mapType: string
  effectDesc: string | null
  status: string
  createdAt: string | null
  updatedAt: string | null
}

export interface MapCellView {
  mapCellId: string
  mapId: string
  rowNo: number
  colNo: number
  cellType: string | null
  passable: number | null
  moveCost: number | null
  effectDesc: string | null
  status: string
  createdAt: string | null
  updatedAt: string | null
}

/** 一个格子的写入意图：除行列号外**都可选**，`null`/不传 = 这一项不改。 */
export interface CellUpsert {
  rowNo: number
  colNo: number
  cellType?: string | null
  passable?: number | null
  moveCost?: number | null
  effectDesc?: string | null
}

export interface UpsertCellsResponse {
  updated: number
}

/**
 * **格类型默认图片**地址表（批次 **134 / D158**；接口契约 §63.5 / §66.4 同一套「默认素材」口径）。
 *
 * `GET /api/assets/defaults/cell-types`（**匿名**）的 data：`{ "GRASS": "/api/assets/defaults/cell-grass.png", ... }`。
 *
 * - 键 = 字典 `MAP_CELL_TYPE` 的码值（批次 134 起 8 类：GRASS / SOIL / STONE / WOOD / SWAMP /
 *   WATER / RUINS / OBSTACLE）；
 * - 值 = 该类型默认图的**服务端地址**（前端直接 `drawImage` / 当贴图用，不拼路径、不 import 图片）。
 *
 * 前端**必须**把它当「锦上添花」：请求失败、某个码值没有条目、图片本身 404，
 * 都要静默回退到字典色（见 `stores/cellImages.ts`），不得留空洞或碎图。
 */
export type MapCellTypeImageMap = Record<string, string>

/**
 * **格类型体力**一行（契约 **§59.1 第 5 条 / §59.2**；**§62.1** 改为**按字典动态列出**）：
 * `T_CELL_TYPE_STAMINA`（键 = 字典 `MAP_CELL_TYPE` 码值，唯一）的 `{cellType, cellTypeLabel, status, staminaCost}`。
 *
 * - 行 = 字典 `MAP_CELL_TYPE` 的**全部码值**（含停用；停用的也返回，维护页要能看到），
 *   按字典 `sortNo` 排序；**不硬编码类型清单**——新增类型自动出现
 *   （批次 134 / D158 把字典改成 8 码值：GRASS / SOIL / STONE / WOOD / SWAMP / WATER / RUINS / OBSTACLE，
 *   FLOOR 与 WALL 已废止）；
 * - 消耗取值：库中有行用行值；无行按默认（**1**；`WATER` = 2 是种子数据里的行值），
 *   **其它新增码值 = 1**；
 * - `staminaCost` 0~99：**建图 / 地图编辑器落笔**时每格 `move_cost` 取这个值（§62.1 第 4 条）。
 */
export interface CellTypeStaminaView {
  /** 字典 `MAP_CELL_TYPE` 的码值（动态，如 `GRASS` / `WATER` / 新增的 `LAVA`）。 */
  cellType: string
  /**
   * 字典里该码值的**中文标签**（后端带出，含停用类型）。
   *
   * 可选：老后端还没带这个字段时前端退回 `dict.label('MAP_CELL_TYPE', cellType)`，再退回码值原文。
   */
  cellTypeLabel?: string | null
  /**
   * 该类型在字典里的**启停状态**（停用类型也返回，维护页要能看到）。
   *
   * ⚠️ 后端返回值与字典表同口径：**`1` = 启用 / `0` = 停用**（`DictItemView.status` 也是数字）；
   * 这里同时兼容 `'ENABLED'` / `'DISABLED'` 字符串（历史 / 未来口径差异），页面统一归一后再展示。
   */
  status?: number | string
  /** 进入该类型格的体力消耗（0~99）。 */
  staminaCost: number
}

// ---------- 建筑与落位 ----------

export interface BuildingCellView {
  buildingCellId: string
  rowNo: number
  colNo: number
  cellType: string | null
  passable: number | null
  moveCost: number | null
  effectDesc: string | null
  isEntrance: number | null
  status: string
}

/** 建筑形状的一个格子（**局部坐标**，从 0 起）。 */
export interface CellSpec {
  rowNo: number
  colNo: number
  cellType?: string | null
  passable?: number | null
  moveCost?: number | null
  effectDesc?: string | null
  isEntrance?: number | null
}

export interface BuildingView {
  buildingId: string
  ownerId: string
  buildingName: string
  buildingDesc: string | null
  destructible: number | null
  status: string
  createdAt: string | null
  updatedAt: string | null
}

/** 详情：元信息 + 形状 `cells`（**平铺**，不是 `{ building: {...} }`）。 */
export interface BuildingDetailView extends BuildingView {
  cells: BuildingCellView[]
}

export interface BuildingShareView {
  shareId: string
  buildingId: string
  fromUserId: string
  toUserId: string
  status: string
  createdAt: string | null
  updatedAt: string | null
}

/** 「被授权给我复制」的建筑：带 `shareId` 方便直接撤回。 */
export interface CopyableBuildingView {
  buildingId: string
  buildingName: string
  buildingDesc: string | null
  ownerId: string
  destructible: number | null
  status: string
  shareId: string
}

/** 落位（**不含物化格子**）。 */
export interface MapBuildingView {
  mapBuildingId: string
  mapId: string
  buildingId: string
  /**
   * 建筑名与说明（新增，`docs/接口契约.md` §13.3）。
   *
   * **为什么放在落位视图里**：落位归地图方，而建筑可以被转让——前端按 `buildingId` 再去查
   * 建筑详情会查不到（对当前用户不可见）。所以由后端在落位查询里带出来。
   * 用途：地图列表与**画布悬浮**显示"这是哪栋楼、它是什么"。
   */
  buildingName: string | null
  buildingDesc: string | null
  originRow: number
  originCol: number
  status: MapBuildingStatus
  createdAt: string | null
  updatedAt: string | null
}

/** 字典 `MAP_BUILDING_STATUS`：完好 / 已摧毁 / 已撤下。 */
export type MapBuildingStatus = 'INTACT' | 'DESTROYED' | 'REMOVED'

/** 落位物化出来的一格（**地图上的绝对坐标**）。 */
export interface MapBuildingCellView {
  mapBuildingCellId: string
  rowNo: number
  colNo: number
  cellType: string | null
  passable: number | null
  moveCost: number | null
  effectDesc: string | null
  isEntrance: number | null
  status: string
}

/** 落位详情：落位 + 物化格子。`GET /api/maps/{mapId}/buildings` 每项都是这个形状。 */
export interface MapBuildingDetailView extends MapBuildingView {
  cells: MapBuildingCellView[]
}

// ---------- 角色位置（契约 §12.4 / §15；§33.2 的两个只读端点）----------

/**
 * 角色位置（`GET /api/characters/{id}/position?mapId=`，契约 §12.4）。
 *
 * - `status` 取字典 `POSITION_STATUS`：`ON_MAP` 在图上 / `OFF_MAP` 已离场（行保留，不物理删）；
 * - `insideBuilding` 与 `mapBuildingId` 是**派生值**（服务端按落位 + 物化格判定），不是入参；
 * - `staminaPoint` / `maxStaminaPoint` 取自角色卡（移动会扣体力，扣了要可见）。
 */
export interface PositionView {
  positionId: string
  characterId: string
  mapId: string
  rowNo: number | null
  colNo: number | null
  mapBuildingId: string | null
  insideBuilding: boolean
  status: string
  enteredAt: string | null
  createdAt: string | null
  updatedAt: string | null
  staminaPoint: number | null
  maxStaminaPoint: number | null
}

/**
 * 站位面板的**可选地图列表**一项（`GET /api/characters/{id}/position/maps`，§33.2 第一行）。
 *
 * 按调用者类型分派：**玩家** → 在团且战役未结束的战役所挂剧本章节下的图（带 `campaignId` /
 * `campaignName`）；**店家 / 管理员** → 自己名下的图（这两个字段为 `null`）。独立章节的图
 * `scenarioName` 为 `null`。
 */
export interface PositionMapOptionView {
  mapId: string
  mapName: string
  rowCount: number
  colCount: number
  chapterId: string | null
  chapterName: string | null
  scenarioName: string | null
  campaignId: string | null
  campaignName: string | null
}

/**
 * （批次 74 / D94）图上角色标记（`GET /api/maps/{mapId}/characters`）：
 * 地图编辑页画 ◆ / 「放 NPC」用的最小字段集；`status = ON_MAP` 的行才会出现。
 */
export interface MapCharacterView {
  characterId: string
  characterName: string
  rowNo: number | null
  colNo: number | null
  status: string
}

/** 站位面板里的地图元信息（只要画布需要的四项 + 类型）。 */
export interface PositionMapSummaryView {
  mapId: string
  mapName: string
  rowCount: number
  colCount: number
  mapType: string
}

/** 站位面板里的一格**地形**（`T_MAP_CELL` 原值，不与落位格合并）。 */
export interface PositionMapCellView {
  rowNo: number
  colNo: number
  cellType: string | null
  passable: number | null
  moveCost: number | null
  effectDesc: string | null
}

/** 站位面板里一个**生效落位**的物化格（绝对坐标；`isEntrance === 1` 画出入口 ▲）。 */
export interface PositionPlacementCellView {
  rowNo: number
  colNo: number
  cellType: string | null
  isEntrance: number | null
  passable: number | null
}

/** 站位面板里的一栋**生效落位**（`INTACT` ∪ `DESTROYED`；`REMOVED` 不返回，§33.3）。 */
export interface PositionPlacementView {
  mapBuildingId: string
  buildingName: string | null
  status: string
  cells: PositionPlacementCellView[]
}

/**
 * 站位面板整包数据（`GET .../position/maps/{mapId}`，§33.2 第二行）。
 *
 * `cells` 与 `placements` 是**两份并列数据**：前端按「生效落位覆盖地形」画（跨表决策 29），
 * 服务端不合并。`position` 没有记录时为 `null`（还没放位不是错误）。
 */
export interface PositionMapDetailView {
  map: PositionMapSummaryView
  cells: PositionMapCellView[]
  placements: PositionPlacementView[]
  position: PositionView | null
}

// ---------- 物品与装备（契约 §26）----------

/**
 * 物品的一条数值效果（契约 §26.2 的 `effects` 元素）。
 *
 * `attrCode` 取字典 **`CHAR_ATTR`**（力量 / 体质 / 精神 / 敏捷 / 魅力）——**不是** `MAP_ATTR`
 * （§5.4 第 1 条：属性码值按 `owner_type` 分流；物品是 `ITEM`）。`numValue` 是整数、**可负**。
 *
 * 本批**只存不算**（§5.4 第 9 条）：界面上只做展示与录入，不参与战斗计算。
 */
export interface ItemEffectView {
  attrCode: string
  numValue: number
}

/**
 * 物品定义（`T_ITEM` 的一行；契约 §26.2 的响应体）。
 *
 * 字段与后端 DTO 逐字对齐；`null` 的语义与全站一致：**不适用就是 `null`，不要当 0**：
 * - `armorPart` 只有 `itemType = ARMOR` 才有值；
 * - `capacity` 只有 `itemType = BACKPACK` 才有值。
 */
export interface ItemView {
  itemId: string
  /**
   * 创建人（`T_ITEM.creator_id`，契约 **§53.2 / §53.3 / §53.5**）：存创建者的 `user_id`。
   *
   * `null` = **本批之前创建的历史物品**，只有管理员能维护（店家调写接口回 `40302`）。
   * 它只决定**谁能改**（编辑 / 启停：`isAdmin || creatorId === 当前用户 userId`），
   * 不改变「物品定义是全局库」：读列表 / 发放到仓库 / 定价 / 给角色加物品的既有口径全不变（§53.10）。
   */
  creatorId: string | null
  itemName: string
  /** 字典 `ITEM_TYPE`：WEAPON / ARMOR / BACKPACK / CONSUMABLE / MATERIAL / OTHER。 */
  itemType: string
  /** 字典 `ARMOR_PART`：HEAD / BODY / LEG；非防具为 `null`。 */
  armorPart: string | null
  /** 每件占用体积（≥ 0）。 */
  volume: number
  /** 可容纳体积上限（仅背包有值，其余 `null`）。 */
  capacity: number | null
  /**
   * 使用消耗品时恢复的生命值（契约 **§39.2 / §39.3**）：
   * `0` / `null` = 不治疗；`1~999`；**仅 `itemType = CONSUMABLE` 可 > 0**，其它类型必须 0 / 空。
   */
  healAmount: number | null
  /**
   * 武器自身提供的伤害修正值（契约 **§44.2 / §44.4**）：`0` / `null` = 无加成；
   * `0~999`；**仅 `itemType = WEAPON` 可 > 0**，其它类型必须 0 / 空。
   * 只被 `WEAPON_DAMAGE` 行动读取（§44.3 第 6 步），不并入有效属性。
   */
  weaponDamage: number | null
  /**
   * 手持方式（契约 **§49.2**）：字典 `HAND_HOLD_MODE` 的 `ONE_HAND`（单手）/ `TWO_HAND`（双手）。
   *
   * 视图口径：**武器恒为 `ONE_HAND` / `TWO_HAND`**（落库 NULL 也归一成 `ONE_HAND`），
   * **非武器恒 `null`**（「不适用」不是「单手」）。双手武器占左右两个手部槽：
   * 装备时两槽都必须空，装上后另一手不能再装任何武器（§49.3 / 校验第 65 条）。
   */
  handHoldMode: 'ONE_HAND' | 'TWO_HAND' | null
  /**
   * **武器攻击距离**（格；契约 **§59.1 / §59.2**）：`1~99`；空 / `null` = 1。
   *
   * **仅武器可填**，非武器必须为空（否则后端 `40000`）。判定口径「**切比雪夫距离** ≤ attackRange」
   * （§60.1 把距离算法从曼哈顿换成切比雪夫）；空手（未装备武器）= 1。
   * 超距后端回 `40949`（语义已改为「目标超出距离」）。
   */
  attackRange: number | null
  /**
   * **物品使用距离**（格；契约 **§59.1 / §59.2**，批次 80 起 **§77.2**）：`0~99`；空 / `null` = 1。
   *
   * `0` 是**合法值不是空值**：**0 = 只可以作用于自身**（目标只能是使用者本人）；
   * 任何距离 ≥ 1 的目标后端回 `40949`。
   * 判定口径「**切比雪夫距离** ≤ useRange」（§60.1）；目标是自己时距离按 0 算、恒合法。
   * 与 {@link effectRange} **互不否决**：`0` 只限制目标的选择，作用集合仍按释放点扩散。
   */
  useRange: number | null
  /**
   * **作用距离**（格；契约 **§76.2 / §76.5**，业务规则 **§33 R1**）：`0~99` 的整数。
   *
   * 读侧由后端把 `NULL`（历史行 / 未填）归一成 `0`，所以这里恒为数字。
   * 作用范围 = 以**释放点**为中心的**切比雪夫距离 ≤ effectRange** 的地图格；
   * **`0` = 只作用释放点那一格**（= 旧单目标行为）；`1` = 3×3、`2` = 5×5，依此类推。
   * 受它影响的动作只有 `SKILL_DAMAGE` / `SKILL_CAST` / `ITEM_USE`（§76.3 第 1 条）。
   */
  effectRange: number
  /**
   * **物品图标**（默认素材通用规则 **§25 R3 / R4** 的读侧解析结果）：
   * 库里只存用户填的值，这里给的是**生效值**，**永不为 `null`**
   * （没自定义图标时由服务端按 `itemType` 补对应的默认物品图标）。
   *
   * 所以前端**不要**拿它做「有没有自定义图标」的判断，那是 `iconIsDefault` 的活。
   */
  iconUrl: string
  /**
   * 图标是不是默认图（默认素材通用规则 §25 R4）：
   * `true` = 没有自定义图标、显示的是**该物品类型**的默认物品图标。
   *
   * 新建 / 编辑表单回填要用它把「默认图」还原成**空串**（见 `ImageUploadField` 头注释第 2 条），
   * 否则用户保存一次就把默认图地址固化成了自定义值，以后换默认图历史物品不跟着变。
   */
  iconIsDefault: boolean
  /**
   * 必然先手（契约 **§52.2 / §52.3**）：`1` = 声明必然先手、`0`（缺省）= 不声明。
   * 先手结算第 1 步读它（角色**已装备**该物品 + 定义启用才算：`HELD` + 槽位非空）。
   */
  firstStrike?: number | boolean | null
  /**
   * 是否拥有**复活效果**（契约 **§75.2 / §75.3**，业务规则 **§32 R4**）：`1` = 有、`0`（缺省）= 无。
   *
   * 读侧由后端把 `NULL`（历史行 / 未填）归一成 `0`。语义：目标生命值 ≤ 0 时，**只有**
   * `reviveEffect = 1` 的物品能给它**增加**生命值（契约 §75.4 第 4 条）；生命值 > 0 时不看这一列。
   */
  reviveEffect: number
  itemDesc: string | null
  effectDesc: string | null
  /** `0` 不可堆叠 / `1` 可堆叠。 */
  stackable: number
  /**
   * 是否货币（`T_ITEM.is_currency`，契约 §32.2 / D41）：`1` = 货币物品。
   *
   * 契约冻结的不变式（校验 47）：`is_currency = 1 ⟺ item_type = CURRENCY`，且货币体积 0、
   * 可堆叠、不可装备。后端可能把该列作为可选字段返回；**判断「是不是货币」时优先用它，
   * 拿不到就回退 `itemType === 'CURRENCY'`**（见 `ShopView` / 价格表里的 `isCurrencyOf`）。
   */
  isCurrency?: number | null
  /** 字典 `ENABLE_STATUS`：ENABLED / DISABLED。 */
  status: string
  effects: ItemEffectView[]
  createdAt: string | null
  updatedAt: string | null
  /**
   * **物品的增减益行**（契约 **§78.2**，批次 81）：无行 = **空数组**（不返回 `null`），按 `buffId` 升序。
   *
   * 物品没有「无限回合」（`durationRounds` 恒 1~99）；带作用时点（`timingType` = 持有 / 使用），
   * 与 {@link effects}（旧属性效果行）是两条独立链路（§78.8）。
   */
  buffs: ItemBuffView[]
}

/**
 * 建 / 改物品定义的请求体（契约 §26.2：POST 与 PUT **同一套字段**）。
 *
 * 两条前端必须自己先拦的规则（后端同样会拦，`40000`）：
 * 1. `armorPart` **仅**防具必填、其它类型必须为空；
 * 2. `capacity` **仅**背包必填、其它类型必须为空。
 * 此后起多一条（§39.2）：
 * 3. `healAmount` **仅**消耗品可 > 0（1~999）；其它类型必须 0 / 空。
 * 所以这里对两个「不适用」字段用 `null` 显式提交（不是省略）——省略在"只改非空项"的语义下
 * 会留下旧值，而契约要求这两个字段**随类型变化清空**。
 */
export interface ItemUpsertRequest {
  itemName: string
  itemType: string
  armorPart?: string | null
  volume: number
  capacity?: number | null
  /** 治疗量（契约 §39.2）：仅 `itemType = CONSUMABLE` 可 > 0（1~999）；其它类型提交 0。 */
  healAmount?: number | null
  /**
   * 武器伤害修正值（契约 §44.4）：仅 `itemType = WEAPON` 可 > 0（0~999）；
   * 其它类型提交 0。缺省归一化为 0。
   */
  weaponDamage?: number | null
  /**
   * 手持方式（契约 §49.2）：字典 `HAND_HOLD_MODE` 的 `ONE_HAND` / `TWO_HAND`。
   * **仅 `itemType = WEAPON` 可填**；缺省 / 空归一成 `ONE_HAND`，非武器必须提交 `null`
   * （否则后端 `40000`）。PUT 是整体替换，非武器要显式 `null` 才不会留下旧值。
   */
  handHoldMode?: 'ONE_HAND' | 'TWO_HAND' | null
  /**
   * **武器攻击距离**（格；契约 **§59.1 / §59.2**）：`1~99`；空 / `null` = 1（后端口径）。
   * **仅武器可填**，非武器必须提交 `null`（否则后端 `40000`）；`PUT` 整体替换，非武器要显式 `null`。
   */
  attackRange?: number | null
  /**
   * **物品使用距离**（格；契约 **§59.1 / §59.2**，批次 80 起 **§77.2**）：`0~99`；空 / `null` = 1（后端口径）。
   *
   * **`0` 是合法值**（= 只可以作用于自身），不是「空」；越界后端回 `400 / 40000`。
   * `PUT` 整体替换——不传会退回「空 = 1」，所以前端始终显式提交（空就提交 `null`，`0` 原样提交 `0`）。
   */
  useRange?: number | null
  /**
   * **作用距离**（格；契约 **§76.2 / §76.5**，业务规则 **§33 R1**）：`0~99` 的整数；
   * 空 / 不传 = `0`（`0` = 只作用释放点那一格）。越界后端回 `400 / 40000`。
   *
   * `PUT` 是整体替换——不传会退回 `0`，所以前端**始终显式提交**（缺省就发 `0`）。
   */
  effectRange?: number | null
  /**
   * **物品图标**（默认素材通用规则 **§25 R3 / R5**）：**可选、≤ 500 字符**；
   * 空串与 `null` 同等视为「用默认物品图标」。
   *
   * §25 R5 把「必须上传图标或使用默认图标」交给前端控件保证（`ImageUploadField` 恒带默认图预览），
   * 所以这里的「空」是**合法**的常态，不是缺值。超长 → `40000`。
   *
   * 默认图由服务端按 `itemType` 挑（`DefaultAssets.itemIconFile`）——所以**空串**才是
   * 「跟随物品类型」的表达：表单里绝不写默认图地址（见 `ImageUploadField` 头注释第 2 条）。
   */
  iconUrl?: string | null
  /**
   * 必然先手（契约 **§52.5**）：可选、缺省 0，只收 0 / 1（其它值 → `40000`）；
   * 与物品类型无关（先手判定只看「已装备 + 定义启用 + 值 = 1」）。前端始终显式提交 0 / 1。
   */
  firstStrike?: number
  /**
   * 是否拥有**复活效果**（契约 **§75.3**）：**可选、缺省 0**，只收 0 / 1（其它值 → `40000`）。
   *
   * `PUT` 是整体替换，前端始终显式提交 0 / 1。语义见 {@link ItemView.reviveEffect}（业务规则 §32 R4）。
   */
  reviveEffect?: number
  itemDesc?: string | null
  effectDesc?: string | null
  stackable?: number
  effects?: ItemEffectView[]
  /**
   * 是否货币（契约 §32.2）：`1` = 货币物品，缺省按 `0`；与 `itemType` 构成
   * **双条件**（校验 47：`isCurrency = 1 ⟺ itemType = CURRENCY`），是货币时体积必须 0、可堆叠、
   * 无部位 / 容量。
   *
   * 前端「物品定义」页由**类型推导**这个值（选 CURRENCY → 1，其它 → 0）并锁定体积 0 / 可堆叠 1；
   * 请求体里始终显式带上它，避免后端 PUT 整体替换时漏字段被拒 `40000`。
   */
  isCurrency?: number
  /**
   * **物品的增减益行**（契约 **§78.2**，批次 81）：**可选**；缺省 / `null` = **空数组**
   * （`PUT` 是整体替换，等于清空全部行）。
   *
   * 校验（判序即优先级，§78.2）：行数 ≤ 50、`buffId` 必填且不重复、增减益定义存在且启用、
   * `targetType` 属于字典 `ITEM_BUFF_TARGET`、`timingType` 属于字典 `ITEM_BUFF_TIMING`、
   * `durationRounds` 1~99（空 → 取定义默认）、`USE_TARGET` 的行 `timingType` 后端归一为 `USE`、
   * **`timingType = USE` 的行只允许出现在消耗品上**。
   */
  buffs?: SaveItemBuffItem[] | null
}

/**
 * 角色持有物品的一行（`T_CHARACTER_ITEM` + 物品定义里界面要显示的几列，契约 §26.3）。
 *
 * 状态与槽位是**两个维度**（§5.1 第 4 条）：`status` 是「还拥有吗」（字典 `HOLD_STATUS`：
 * HELD / REMOVED），`equipSlot` 是「装在哪」（字典 `EQUIP_SLOT`；`null` = 散放在背包里）。
 */
export interface CharacterItemView {
  characterItemId: string
  characterId: string
  itemId: string
  itemName: string | null
  itemType: string | null
  armorPart: string | null
  volume: number | null
  capacity: number | null
  stackable: number | null
  quantity: number | null
  /** 字典 `EQUIP_SLOT`；`null` = 散放（新加的行一律散放）。 */
  equipSlot: string | null
  /** 字典 `HOLD_STATUS`：HELD / REMOVED。 */
  status: string
  createdAt: string | null
  updatedAt: string | null
  /**
   * **物品图标（生效值）**（批次 101 / 契约 §93.2；默认素材通用规则 §25 R3）。
   *
   * 与 {@link ItemView.iconUrl} 同一条口径：没自定义图标时由服务端按 `itemType` 补默认物品图，
   * 所以它**永不为 `null`**——装备区的六个槽直接用它画图，不必逐行再查
   * `GET /api/items/{itemId}`（N+1 次请求）。
   *
   * ⚠️ 不要拿它做「有没有自定义图标」的判断，那是 {@link iconIsDefault} 的活。
   */
  iconUrl?: string | null
  /**
   * 图标是不是默认图（默认素材通用规则 §25 R4）：`true` = 没自定义图标、显示的是该**物品类型**的默认图。
   *
   * 装备区据此给一个「默认」小标（与物品定义页的图标列同一个做法），不再自己推断。
   */
  iconIsDefault?: boolean | null
}

/**
 * 角色物品面板的一次读（契约 §26.3 的「持有列表 + 汇总」；形状与后端
 * `ItemDtos.CharacterItemsView` 逐字对齐）。
 *
 * 汇总两个数由**后端**算（§5.4 第 6 条：`Σ(volume × quantity) ≤ capacity`），
 * 前端只显示、不自己再算一遍——两处算法就是两个真源。
 *
 * 注意持有列表**只含 `status = HELD` 的行**（后端按持有中过滤）：移除成功后该行直接消失，
 * 界面不必（也拿不到）显示「已移除」的历史行。
 */
export interface CharacterItemsView {
  /** 已装备背包的 `capacity`；**没有装备背包时是 `null`**（不是 0——「没背包」与「容量 0」是两件事）。 */
  backpackCapacity: number | null
  /** 散放物品体积之和（`Σ volume × quantity`），即占用了多少背包容量。 */
  looseVolume: number
  /** 持有中的行（按创建时间升序；每行带它引用的物品定义的展示字段）。 */
  items: CharacterItemView[]
}

// ---------- 角色卡天赋 / 技能（契约 §37.3，-b）----------

/**
 * 角色卡上的一条**天赋**（`CharacterTalentView`，契约 §37.3，§94.2 加图标 / 描述）。
 *
 * - `status` 取字典 **`TALENT_HOLD_STATUS`**：`EFFECTIVE` 已授予（生效）/ `INVALID` 已解除授予；
 * - `sourceType` 取字典 **`ABILITY_SOURCE`**：`RACE` 种族自带 / `PROFESSION` 职业自带 / `MANUAL` 手动授予；
 *   `sourceId` 在 RACE 时是 `raceId`、PROFESSION 时是 `professionId`、MANUAL 为 `null`；
 * - `effects` 与定义同形（`T_ATTR_VALUE`，本批只存不算）；
 * - `iconUrl` 是**生效值**（契约 §25 R4：没自定义就是默认天赋图标，**永不为 `null`**），
 *   `iconIsDefault` 说它是不是默认图——前端不按类型拼文件名（那是第二份映射）。
 */
export interface CharacterTalentView {
  characterTalentId: string
  talentId: string
  /** 定义名（定义物理缺失时后端给 `null`——本批不提供删除，属数据问题；界面回退显示 `talentId`）。 */
  talentName: string | null
  effectDesc: string | null
  effects: AbilityEffectsView[]
  sourceType: string
  sourceId: string | null
  status: string
  createdAt: string | null
  updatedAt: string | null
  /** 图标**生效值**（§25 R4；定义缺失时是默认天赋图标）。 */
  iconUrl: string
  /** `true` = 没有自定义图标。 */
  iconIsDefault: boolean
  /** 天赋描述（详情抽屉用；定义缺失时 `null`）。 */
  description?: string | null
}

/**
 * 角色卡上的一条**技能**（`CharacterSkillView`，契约 §37.3，§94.2 加图标 / 描述 / 距离）。
 *
 * - `status` 取字典 **`SKILL_HOLD_STATUS`**：`EQUIPPED` 已授予（装配即授予）/ `UNEQUIPPED` 已解除授予；
 * - 消耗明细 `costs` 与技能定义同口径（§39.6）：无消耗 = 空数组，按 `sortNo` 升序；
 * - `iconUrl` 是**生效值**（没自定义就是默认技能图标，永不为 `null`）。
 */
export interface CharacterSkillView {
  characterSkillId: string
  skillId: string
  /** 定义名（定义物理缺失时后端给 `null`；界面回退显示 `skillId`）。 */
  skillName: string | null
  skillType: string | null
  /**
   * **技能基础伤害**（契约 **§107**，批次 115 用本字段替换原 `skillLevel`）：0~999；
   * 定义物理缺失时为 `null`。只在「技能伤害」行动生效，「施放技能」不产伤害。
   */
  damageValue: number | null
  effectDesc: string | null
  /** 消耗明细（契约 §39.6）：无消耗 = 空数组，按 `sortNo` 升序。 */
  costs: SkillCostView[]
  /**
   * 技能定义上的**增益持续回合**（契约 §39.3）：`0` / `null` = 不产生增益；
   * 面板据此显示「增益 N 回合」，战斗页「施放技能」也据此提示。
   */
  buffDurationRounds: number | null
  /**
   * 技能定义的**冷却时长**（回合）：`0 / null` = 可连续施放（历史 `NULL` 按 0 读）；
   * 定义物理缺失时也按 `0` 读。冷却按（战役角色卡, 技能）独立计算。
   */
  cooldownRounds: number | null
  effects: AbilityEffectsView[]
  sourceType: string
  sourceId: string | null
  status: string
  createdAt: string | null
  updatedAt: string | null
  /** 图标**生效值**（§25 R4；定义缺失时是默认技能图标）。 */
  iconUrl: string
  /** `true` = 没有自定义图标。 */
  iconIsDefault: boolean
  /** 技能描述（详情抽屉用；定义缺失时 `null`）。 */
  description?: string | null
  /** 释放距离（`0` = 只作用于自身；定义缺失时 `null`）。 */
  useRange?: number | null
  /** 作用距离（`0` = 只作用释放点那一格）。 */
  effectRange?: number | null
  /** 必然先手 `0/1`。 */
  firstStrike?: number | null
}

/**
 * 角色卡天赋 / 技能面板的一次读（契约 §37.3 / §94.3）。
 *
 * `skillSlotLimit` 取**卡当前职业**的 `skill_slot_limit`（库内空 / 无职业 → **3**）；
 * `equippedSkillCount` 由后端算（已授予的技能行数，契约 §94 起 = 占槽行数）；
 * 授予时超上限 → `40933`。
 *
 * `skippedSkills`：**只有刷新同步（refresh）会填**，GET 恒空数组——自带技能因剩余槽位不足
 * 没有授予的那些，界面据此点名提示（契约 §94.3 第 4 条）。
 */
export interface CharacterAbilitiesView {
  characterId: string
  skillSlotLimit: number
  equippedSkillCount: number
  talents: CharacterTalentView[]
  skills: CharacterSkillView[]
  skippedSkills?: SkippedSkillView[]
}

/** 刷新同步时因槽位不足没有授予的自带技能（契约 §94.3）。 */
export interface SkippedSkillView {
  skillId: string
  skillName: string | null
}

/**
 * 一条**仍在冷却中**的技能行（`GET /api/campaigns/{campaignId}/characters/{campaignCharacterId}/skill-cooldowns`）。
 *
 * 端点只返回 `remainingRounds >= 1` 的行：`readyRoundNo` = 最早可再次施放的战役回合号（含），
 * `remainingRounds` = 还需等几个回合。冷却按（战役角色卡, 技能）独立计算。
 */
export interface CampaignSkillCooldownView {
  skillId: string
  /** 定义名（定义物理缺失时后端给 `null`；界面回退显示 `skillId`）。 */
  skillName: string | null
  /** 技能的冷却时长（回合；正常恒 >= 1，0 = 可连续施放不会出现在冷却列表里）。 */
  cooldownRounds: number
  /** 最早可再次施放的战役回合号（含）。 */
  readyRoundNo: number
  /** 还需等几个回合（>= 1）。 */
  remainingRounds: number
}

/** 战役内技能冷却查询响应（同一端点）：`roundNo` = 当前战役回合号。 */
export interface CampaignSkillCooldownsView {
  campaignId: string
  campaignCharacterId: string
  roundNo: number
  cooldowns: CampaignSkillCooldownView[]
}

// ---------- 仓库（契约 §31.4）----------

/**
 * 玩家仓库里的一行（`T_WAREHOUSE_ITEM` + 物品定义的展示字段；`GET /api/warehouse` 的 `items[]`）。
 *
 * 与 {@link CharacterItemView} 的差别：**仓库行没有装备槽**（`equipSlot`）——仓库只是存放地，
 * 「装在哪」是角色卡上才有的维度。`quantity` 是这一行的数量（可堆叠物品合并单行）。
 */
export interface WarehouseItemView {
  warehouseItemId: string
  itemId: string
  itemName: string | null
  itemType: string | null
  armorPart: string | null
  /** 每件占用体积（≥ 0）；已占体积 = `Σ(volume × quantity)`，由后端算。 */
  volume: number | null
  /** 可容纳体积上限（仅背包有值，其余 `null`）。 */
  capacity: number | null
  /** `0` 不可堆叠 / `1` 可堆叠。 */
  stackable: number | null
  quantity: number
  createdAt: string | null
  updatedAt: string | null
}

/**
 * 本人仓库（玩家侧 `GET /api/warehouse`，§31.4）。
 *
 * `capacity` 是体积上限（默认 100，店家 / 管理员可调 0~999）；`usedVolume` 是
 * `Σ(volume × quantity)`——**两个数都由后端算/给**，前端只显示，不自己再算一遍。
 */
export interface WarehouseView {
  warehouseId: string
  userId: string
  capacity: number
  usedVolume: number
  /** 只含 `status = HELD` 的仓库行（按创建时间升序）。 */
  items: WarehouseItemView[]
}

/**
 * 目标玩家仓库摘要（店家 / 管理员 `GET /api/warehouse/{userId}`，§31.4；**不含明细**）。
 *
 * 容量调整（`PUT .../capacity`）与发放（`POST .../items`）的响应也是这个形状。
 */
export interface WarehouseSummaryView {
  userId: string
  capacity: number
  usedVolume: number
}

// ---------- 货币与交易（契约 §32）----------

/**
 * 商店里一件物品在**某一种货币**下的本组最低价（`GET /api/shop/prices` 的行内 `prices[]`）。
 *
 * 「最低价」= 本组内状态正常的店家、组启用的店家、对同一 `(itemId, currencyItemId)` 的最小单价。
 */
export interface ShopPriceEntryView {
  currencyItemId: string
  currencyName: string | null
  /** 单价（1..999999）；购买按它乘数量，出售回收价 = `floor(unitPrice × 50%)`。 */
  unitPrice: number
}

/**
 * 玩家商店里的一件可买物品（`GET /api/shop/prices`，§32.4）。
 *
 * 只含**启用物品 / 启用货币**，**无价不出现**——所以「未定价」的负控在页面上的表现是
 * **这件物品根本不在列表里**（不是列表里显示 0 元）。
 */
export interface ShopItemView {
  itemId: string
  itemName: string | null
  itemType: string | null
  /** 每件占用体积（货币为 0，不占容量）。 */
  volume: number | null
  /** `0` 不可堆叠 / `1` 可堆叠。 */
  stackable: number | null
  prices: ShopPriceEntryView[]
}

/**
 * 店家价格表的一行（`GET /api/shop/{shopId}/prices`；`PUT .../prices/{itemId}/{currencyItemId}`
 * 的响应也是这个形状，§32.4）。
 *
 * `shop_id` 必须是 SHOP 账号；`(shop_id, item_id, currency_item_id)` 唯一（校验 48），
 * 改价即覆盖、无历史版本（§32.9 效力边界）。
 */
export interface ShopPriceRowView {
  priceId: string
  itemId: string
  itemName: string | null
  currencyItemId: string
  currencyName: string | null
  /** 单价（1..999999）。 */
  price: number
  createdAt: string | null
  updatedAt: string | null
}

/**
 * 交易明细的一行（`T_TRADE_DETAIL`）：`direction` 取字典 `TRADE_DIRECTION`，
 * **方向相对发起人**——`OUT` = 发起人给出、`IN` = 发起人收到。
 */
export interface TradeDetailView {
  direction: string
  itemId: string
  itemName: string | null
  quantity: number
}

/**
 * 一次交易（`T_TRADE` + 明细，§32.4 的「交易响应形状」；购买 / 出售 / 发起 / 确认 / 拒绝共用）。
 *
 * - `tradeType` 取字典 `TRADE_TYPE`：BUY / SELL / P2P；
 * - `status` 取字典 `TRADE_STATUS`：PENDING / COMPLETED / REJECTED；
 * - `counterpartyUserId` 对购买 / 出售为 `null`（系统方）。
 */
export interface TradeView {
  tradeId: string
  tradeType: string
  status: string
  initiatorUserId: string
  counterpartyUserId: string | null
  createdAt: string | null
  updatedAt: string | null
  details: TradeDetailView[]
}

/**
 * 待确认 P2P 请求（`GET /api/trade/requests?direction=incoming|outgoing`）。
 *
 * 契约 §32.4 原文写「含对方昵称 / userId 与明细」，但没冻结昵称字段名；这里按**可选**收，
 * 页面在展示时按「哪个有值用哪个，都没有回退 userId」处理（见 `TradeView` 的 `peerLabel`），
 * 不让前端猜成一个必填字段把整页打成空白。
 */
export interface TradeRequestView extends TradeView {
  /** 相对当前调用方的「对方」昵称（后端若给就优先用）。 */
  peerNickname?: string | null
  /** 兼容「对方 = 发起人」时的昵称命名。 */
  initiatorNickname?: string | null
  /** 兼容「对方 = 接收方」时的昵称命名。 */
  counterpartyNickname?: string | null
}

/** 发起 P2P 的一行物品（`give` / `receive` 用；`quantity ≥ 1`）。 */
export interface TradeItemSpec {
  itemId: string
  quantity: number
}

// ---------- 字典 ----------

export interface DictItemView {
  dictId: string
  dictType: string
  itemCode: string
  itemLabel: string
  itemShort: string | null
  sortNo: number | null
  status: number | null
  colorValue: string | null
  numValue: number | null
  parentCode: string | null
  remark: string | null
}

export interface DictGroupView {
  dictType: string
  items: DictItemView[]
}

/**
 * 新建码值请求体（契约 **§35.2**：`POST /api/dicts/{dictType}`）。
 *
 * - `itemCode` 必须匹配 `^[A-Z][A-Z0-9_]{0,63}$`（否则 `40000`）；同类型下重复 → `40932`（**停用项也占名**）；
 * - `sortNo` 缺省 0（`0..9999`）；`colorValue` 缺省 `null`（`#RRGGBB`）；
 * - **新建恒 `status = 1`（启用）**——请求体里没有 `status`（DTO 不认，容器忽略未知字段）。
 */
export interface DictItemCreateRequest {
  itemCode: string
  itemLabel: string
  sortNo?: number | null
  colorValue?: string | null
}

/**
 * 修改码值请求体（契约 **§35.2**：`PUT /api/dicts/{dictType}/items/{dictId}`）。
 *
 * **整体替换**：`sortNo` 缺省 0、`colorValue` 缺省 `null`（= 清空）；
 * **不收 `itemCode`、不收 `status`**（代码列只读、启停走独立端点）。
 */
export interface DictItemUpdateRequest {
  itemLabel: string
  sortNo?: number | null
  colorValue?: string | null
}

// ---------- 战役角色卡（契约 §18，前端首次消费）----------

/**
 * 战役角色卡的一行（**§18.2 冻结的 11 个字段**，三个读口子与两个写口子共用这一个形状）。
 *
 * ⚠️ **不要自己再 join 一次**：`characterName` / `characterKind` / `ownerUserId` / `ownerNickname`
 * 都是后端**批量拼好**的（§18.2）。
 * `ownerNickname` 取不到时是 `null`（不是空串）。
 */
export interface CampaignCharacterView {
  campaignCharacterId: string
  campaignId: string
  characterId: string
  characterName: string | null
  characterKind: string | null
  ownerUserId: string | null
  ownerNickname: string | null
  /** 字典 `CAMPAIGN_CHARACTER_STATUS` 的码值：`ACTIVE`（在用）/ `INACTIVE`（已停用）。**文案走字典**。 */
  status: string
  /** 字典 `CAMPAIGN_COMBAT_STATUS`：`FIGHTABLE` / `UNFIGHTABLE`（此后起由战斗写）。 */
  combatStatus: string | null
  createdAt: string | null
  updatedAt: string | null
}

/**
 * 调整固定物建筑生命值后的回执（D164 追加 / 契约 §136）。
 *
 * `healthPoint` 是写入后的生效生命值；`maxHealthPoint` 是生效上限（≤ 0 表示上限未配置）；
 * `combatStatus` 是字典 `CAMPAIGN_COMBAT_STATUS` 的码值（归 0 → `UNFIGHTABLE`）。
 */
export interface FixedBuildingHealthView {
  campaignCharacterId: string
  healthPoint: number
  maxHealthPoint: number
  combatStatus: string
}

// ---------- 战斗（契约 §16，前端首次消费）----------

/**
 * 一场战斗（§16.2）。
 *
 * `randomSeed` 进响应是有意的（测试要能读到它）：界面上只读展示，**不要让用户编辑**。
 * 「不适用的字段一律 `null`」是后端纪律，所以这里的整型全部可空。
 */
export interface BattleView {
  battleId: string
  campaignId: string
  mapId: string
  /** 字典 `BATTLE_STATUS` 的码值（文案走字典）。 */
  status: string
  roundNo: number | null
  randomSeed: number | null
  startedAt: string | null
  endedAt: string | null
  /**
   * 结果（契约 **§38.3**）：字典 `BATTLE_RESULT` 的码值
   * （`NPC_WIN` / `PLAYER_WIN` / `DRAW` / `ABORTED`）；**进行中为 `null`**。
   */
  result: string | null
  createdAt: string | null
  updatedAt: string | null
}

/**
 * 参战者（§16.2 + §38.3）：`characterName` 与 `combatStatus` 由后端派生；
 * `initiativeOrder` 结算先手前为 `null`。
 */
export interface BattleParticipantView {
  participantId: string
  battleId: string
  campaignCharacterId: string
  characterName: string | null
  combatStatus: string | null
  initiativeOrder: number | null
  /**
   * 加入时的回合号（§38.3）：`0` = 战斗开始前就在名单里（第 1 回合即可行动）；
   * `N` = 第 N 回合中途加入（**从第 N+1 回合起**可行动，本回合发起行动 → `40936`）。
   */
  joinRound: number | null
  /** 参战状态，字典 `BATTLE_PARTICIPANT_STATUS`：`ACTIVE` 在战 / `LEFT` 已退出。 */
  participantStatus: string | null
  /** 退出时的回合号；未退出为 `null`。 */
  leftRound: number | null
  createdAt: string | null
}

/**
 * 一条战斗增益（契约 **§38.3** `BattleBuffView`）。
 *
 * 口径（§38.4）：`remainingRounds > 0` 才参与「有效属性」计算；`= 0` 的行**不生效、行保留**
 * （不物理删除）。`attrCode` 取字典 `CHAR_ATTR`（只作用于五项属性，不是生命 / 精神 / 体力点数）。
 * （契约 §52.3 第 4 路 / §52.5）：多一个 `firstStrike`——本场 `remainingRounds > 0` 且
 * `firstStrike = 1` 的增益行，会让该参战者在**先手重算**时进入「必然先手」组。
 */
export interface BattleBuffView {
  buffId: string
  battleId: string
  participantId: string
  campaignCharacterId: string
  characterName: string | null
  /** 字典 `CHAR_ATTR`：STRENGTH / CONSTITUTION / SPIRIT / AGILITY / CHARM。 */
  attrCode: string
  /** 修正值（整数、带符号；非 0 且绝对值 ≤ 999）。 */
  modifierValue: number
  /** 字典 `BATTLE_BUFF_SOURCE`：`SKILL` 技能 / `ITEM` 物品。 */
  sourceType: string
  /** 来源定义 ID（技能 ID / 物品 ID，必须真实存在且启用）。 */
  sourceId: string
  /** 剩余回合（1~99；每次进入新回合递减，下限 0）。 */
  remainingRounds: number
  /** 必然先手（契约 §52.3 第 4 路）：`1` = 本增益声明必然先手、`0`（缺省）= 不声明。 */
  firstStrike?: number | boolean | null
  createdAt: string | null
}

/** 给一场战斗里的在战参战者施加一条增益的请求体（契约 §38.3 的 body；加 `firstStrike`）。 */
export interface BattleBuffApplyRequest {
  targetCampaignCharacterId: string
  attrCode: string
  modifierValue: number
  sourceType: string
  sourceId: string
  remainingRounds: number
  /** 必然先手（契约 **§52.5**）：可选、缺省 0，只收 0 / 1；前端始终显式提交。 */
  firstStrike?: number
}

/**
 * 一条经验结算结果（契约 §38.3 `ExpAwardView`）。
 *
 * （批次 84 / 契约 §81.1）起经验到账**不再自动升级**：`levelsGained` / `professionLevelsGained`
 * 恒为 `0`，等级不变；升级改由战役桌面「状态」页的手动「升级」按钮触发（见 {@link CharacterGrowthView}）。
 */
export interface ExpAwardView {
  campaignCharacterId: string
  characterId: string
  characterName: string | null
  /** 本次发放的经验（含等级差修正；`max(0, 基数 + 修正)`）。 */
  expAwarded: number
  /** 结算后的角色经验（`T_CHARACTER.exp`）。 */
  expNow: number
  /** 结算后的角色等级（批次 84 起不再自动升级，所以 = 结算前的等级）。 */
  levelAfter: number
  /** 本次自动升级了几级（批次 84 起恒 `0`）。 */
  levelsGained: number
  /** 结算后的职业等级；**无职业 → `null`**。 */
  professionLevelAfter: number | null
  /** 职业轨自动升了几级（批次 84 起恒 `0`）/ **无职业 → `null`**。 */
  professionLevelsGained: number | null
}

/**
 * 结束战斗的响应（契约 **§38.3** `BattleFinishView` = `BattleView` 全部字段 + `expAwards`）。
 *
 * `expAwards` 是**结算时在战（ACTIVE）的全部参战者**每人一行；`ABORTED` 不结算 → 空数组。
 * 自动判定（§38.6）在同一事务里结束战斗，但它的响应仍是 `BattleActionView`——
 * 所以页面**只有本页结束**时才拿得到这个字段。
 */
export interface BattleFinishView extends BattleView {
  expAwards: ExpAwardView[]
}

/**
 * 手动经验补发（只加）的响应（契约 §38.3 `ExpAdjustView`）。
 *
 * （批次 84 / 契约 §81.1）起只累加经验、不升级：`levelsGained` / `professionLevelsGained` 恒 `0`。
 */
export interface ExpAdjustView {
  campaignCharacterId: string
  characterId: string
  characterName: string | null
  /** 本次补发量（**正整数**；此后起 `amount ≤ 0` → `40000`，恒等于请求的 `amount`）。 */
  expAwarded: number
  /** 补发后的角色经验（`expBefore + amount`，此后起不再夹取）。 */
  expNow: number
  /** 本次到账后的角色等级（批次 84 起经验到账**不再自动升级**，所以恒等于 `levelBefore`）。 */
  levelAfter: number
  /** 本次自动升级了几级（批次 84 起恒 `0`；升级只能去战役桌面「状态」页手动点）。 */
  levelsGained: number
  /** 本次到账后的职业等级；**无职业 → `null`**。 */
  professionLevelAfter: number | null
  /** 职业轨自动升了几级（批次 84 起恒 `0` / 无职业 `null`）。 */
  professionLevelsGained: number | null
}

// ---------- （契约 §81 / 批次 84：手动升级 + 属性点加点）----------

/**
 * 五项基础属性的**增量**（加点请求体；契约 §81.2 / 批次 84 冻结稿 §4.2）。
 *
 * 每一项可空；**给了就必须是 ≥ 1 的整数**；**至少给一项**（全空 / 0 / 负数 / 非整数 → `40000`）。
 * 五项基础属性必须**全部已初始化**（都不为 `NULL`），否则同样 `40000`（「该角色卡没有数值，不能加点」）。
 */
export interface AttributeDeltas {
  strength?: number
  constitution?: number
  spirit?: number
  agility?: number
  charm?: number
}

/** 五项基础属性的**快照**（`CharacterGrowthView.attrsBefore` / `attrsAfter`；可空按 `null`）。 */
export interface BaseAttrsView {
  strength: number | null
  constitution: number | null
  spirit: number | null
  agility: number | null
  charm: number | null
}

/**
 * 手动升级 / 属性点加点的回执（契约 **§81.3 / §81.4**；两个端点**同一形状**）。
 *
 * 两个端点都是「一次性写一笔」，回执把**前后值**都带回来：界面据此报
 * 「等级 A → B（+N 级）」与「未分配属性点 X → Y」，**不需要**在收到回执后再猜一次。
 * 无职业时职业轨三项为 `null`（不要当 0）。
 */
export interface CharacterGrowthView {
  campaignCharacterId: string
  characterId: string
  characterName: string | null
  /** 升级后的角色等级（= {@link levelAfter}，兼容字段）。 */
  level: number | null
  levelBefore: number | null
  levelAfter: number | null
  /** 角色轨本次升了几级（手动升级一次最多 1 级；状态页显示据此写「+N 级」）。 */
  levelsGained: number
  /** 职业轨三项：**无职业 → 三项都是 `null`**（所以职业轨升级文案也要据此整行不显示）。 */
  professionLevelBefore: number | null
  professionLevelAfter: number | null
  professionLevelsGained: number | null
  /** 升级后的经验（升级**不扣减**经验；只加不减）。 */
  exp: number | null
  professionExp: number | null
  /** 未分配属性点前后值（`NULL` 按 0 读）。 */
  attrPointBefore: number | null
  attrPointAfter: number | null
  /** 五项基础属性前后快照（加点回执里两者不同；升级回执里通常相同）。 */
  attrsBefore: BaseAttrsView
  attrsAfter: BaseAttrsView
  /** 属性上限 = `等级(空按 0 读) × 10`（五项共用）。 */
  attrCap: number | null
  /** 升级 / 加点后按 §4.2 重算的三项上限（**当前值不变**，这里只有上限）。 */
  maxHealthPoint: number | null
  maxSpiritPoint: number | null
  maxStaminaPoint: number | null
}

/**
 * **玩家卡战役外**升级 / 加点的回执（契约 **§98.1**，批次 106；接口数 252 → 254）。
 *
 * 字段与 {@link CharacterGrowthView}（§81.3，战役内那两个端点）**逐项同形**，只把首项
 * `campaignCharacterId` 换成 `characterId`——因为这两个端点作用在**实际角色卡**上，
 * 不在战役上下文里（没有 `campaignId` 参数，操作日志的 `target_type` 也是 `CHARACTER`）。
 *
 * 两处为什么分成两个 interface 而不是一个泛型：回执首项的名字就是「这张卡是哪种身份」的
 * 唯一判据，界面据此决定「刷新本页数值」还是「让父层重拉 `/board`」；合成一个带可选字段的
 * 形状会让两边都要写「哪个字段可能没有」，反而更容易读错。
 */
export interface CharacterProgressView {
  /** 实际角色卡 id（对应 {@link CharacterGrowthView.campaignCharacterId} 的位置）。 */
  characterId: string
  characterName: string | null
  /** 升级后的角色等级（= {@link levelAfter}，兼容字段）。 */
  level: number | null
  levelBefore: number | null
  levelAfter: number | null
  /** 角色轨本次升了几级（手动升级一次最多 1 级）。 */
  levelsGained: number
  /** 职业轨三项：**无职业 → 三项都是 `null`**（所以职业轨文案也要据此整行不显示）。 */
  professionLevelBefore: number | null
  professionLevelAfter: number | null
  professionLevelsGained: number | null
  /** 升级后的经验（升级**不扣减**经验；只加不减）。 */
  exp: number | null
  professionExp: number | null
  /** 未分配属性点前后值（`NULL` 按 0 读）。 */
  attrPointBefore: number | null
  attrPointAfter: number | null
  /** 五项基础属性前后快照（加点回执里两者不同；升级回执里通常相同）。 */
  attrsBefore: BaseAttrsView
  attrsAfter: BaseAttrsView
  /** 属性上限 = `等级(空按 0 读) × 10`（五项共用）。 */
  attrCap: number | null
  /** 升级 / 加点后按 §4.2 重算的三项上限（**当前值不变**，这里只有上限）。 */
  maxHealthPoint: number | null
  maxSpiritPoint: number | null
  maxStaminaPoint: number | null
}

/** 战斗详情 = 战斗（10 个字段摊平）+ 参战者。 */
export interface BattleDetailView extends BattleView {
  participants: BattleParticipantView[]
}

/**
 * 一次移动**途经格触发的增减益**（契约 **§2 / 批次 77 D97**；MOVE 回执 `triggeredBuffs[]` 的元素）。
 *
 * 口径（照抄契约 §1.2 / §5）：后端「移动管理器」按前端上送的路径逐格查本战役已物化的格实例，
 * 同一次移动按增减益去重（多格 → 取最大剩余回合、按首次出现排序），再把实例挂到角色身上；
 * **格实例不消耗**（可反复触发）。这里是「这次移动触发了哪些」的回执，供提示文案使用。
 */
export interface TriggeredBuffView {
  buffId: string
  /** 定义名（定义缺失的脏数据由后端跳过，正常不会为 `null`）。 */
  buffName: string | null
  /** 字典 `BUFF_CATEGORY`（`BUFF` / `DEBUFF`）。 */
  buffCategory: string | null
  /** 挂到角色后的剩余回合（取自该格实例的 `remainingRounds`）。 */
  remainingRounds: number | null
}

/** 一次行动的结果（§16.2）：不适用本行动的字段都是 `null`——界面上显示为「—」，不要当 0。 */
export interface BattleActionView {
  actionId: string
  battleId: string
  roundNo: number | null
  /**
   * 字典 `BATTLE_ACTION_TYPE`：`MOVE` / `SKILL_DAMAGE` / `ITEM_USE`（新增）/
   * `SKILL_CAST`（新增）/ `WEAPON_DAMAGE`（新增，契约 §44）/
   * `SAY`（新增，契约 §54.6：对话，内容在 `sayText`）。
   */
  actionType: string
  actorParticipantId: string | null
  targetParticipantId: string | null
  fromRowNo: number | null
  fromColNo: number | null
  toRowNo: number | null
  toColNo: number | null
  staminaCost: number | null
  skillId: string | null
  /**
   * `ITEM_USE` 使用的物品定义 ID（契约 **§39.3**）；
   * `WEAPON_DAMAGE` 使用的武器定义 ID（契约 **§44.3**；空手为 `null`）；**其它行动一律 `null`**。
   * 对应的物品名由界面用物品定义列表映射（本视图不带名称）。
   */
  itemId: string | null
  hitValue: number | null
  hitRoll: number | null
  isHit: number | null
  damageValue: number | null
  healthBefore: number | null
  healthAfter: number | null
  /**
   * **对话内容**（契约 **§54.6**）：只有 `SAY` 行动有值（trim 后 1~500 字）；
   * 其它行动一律 `null`（不要当空串显示）。
   */
  sayText: string | null
  createdAt: string | null
  /**
   * **本次移动途经格触发的增减益**（契约 **§2 / 批次 77**）：只有 `MOVE` 有值——
   * 没触发任何格增减益时是**空数组**，其它行动为 `null`（「不适用字段一律 null」同一纪律）。
   * 老后端没有该字段 → `undefined`，消费方一律 `?? []`。
   */
  triggeredBuffs?: TriggeredBuffView[] | null
}

/**
 * **战役层行动记录**（契约 **§57.4**）：`T_CAMPAIGN_ACTION` 是唯一写入口，
 * 无论有没有进行中的战斗都记录到战役层。字段形状与 `BattleActionView` 同构，
 * 差别在 `battleId` 可空（无战斗动作不填）与 `roundNo` 是战役层回合号。
 */
export interface CampaignActionView {
  actionId: string
  campaignId: string
  /** 战役层回合号。 */
  roundNo: number | null
  /** 战斗内动作才填（命中 / 伤害计算需要它）；无战斗动作为 `null`。 */
  battleId: string | null
  actionType: string
  /** 行动者（战役角色卡）。 */
  actorCampaignCharacterId: string
  /** 目标（可空）。 */
  targetCampaignCharacterId: string | null
  fromRowNo: number | null
  fromColNo: number | null
  toRowNo: number | null
  toColNo: number | null
  staminaCost: number | null
  skillId: string | null
  itemId: string | null
  /** 技能名（批次 120：`GET /campaigns/{id}/actions` 批量补；写动作的即时回执为 `null`）。 */
  skillName?: string | null
  /** 物品名（批次 120：物品使用 / 武器伤害用；读口批量补，即时回执为 `null`）。 */
  itemName?: string | null
  hitValue: number | null
  hitRoll: number | null
  isHit: number | null
  damageValue: number | null
  healthBefore: number | null
  healthAfter: number | null
  sayText: string | null
  createdAt: string | null
  /**
   * **本次移动途经格触发的增减益**（契约 **§2 / 批次 77**）：只有 `MOVE` 有值
   * （无触发 = 空数组），其它行动为 `null`。
   *
   * 为什么也在这份类型上：`POST /campaigns/{id}/actions` 的响应实体与
   * {@link BattleActionView} 是同一形状（`endpoints.campaignApi.act` 按战役层视图标注），
   * 所以 `triggeredBuffs` 在运行期就出现在这个字段上——桌面移动提示读的就是它。
   */
  triggeredBuffs?: TriggeredBuffView[] | null
}

/**
 * **一条对话记录**（契约 **§138.3** / 业务规则 §79，`GET /api/campaigns/{id}/dialogues`）。
 *
 * 一行 = 一次「对话」行动（`SAY`）落下的那句台词。`listenerCampaignCharacterId` 为 `null`
 * 表示**自言自语**（用户 2026-12-02 拍板：对话对象最多一个，不指定 = 自言自语）。
 *
 * `heardCampaignCharacterIds` 是**听到这句话的人**（8 邻格 + 建筑听觉判定，口径见契约 §138.2）：
 * 界面据此渲染「听到：A、B」或「无人听到」；`heardCount` 与它同源，方便只显示数字时不必先取数组。
 */
export interface CampaignDialogueView {
  dialogueId: string
  campaignId: string
  /** 战役层回合号。 */
  roundNo: number | null
  /** 对应的那条行动流水（`T_CAMPAIGN_ACTION`）。 */
  actionId: string
  speakerCampaignCharacterId: string
  /** 说话者名字（服务端已拼好，省掉前端按 id 反查）。 */
  speakerName: string | null
  /** 对话对象；`null` = 自言自语。 */
  listenerCampaignCharacterId: string | null
  listenerName: string | null
  /** 台词原文。 */
  sayText: string
  /** 听清这句话的人数（= `heardCampaignCharacterIds.length`）。 */
  heardCount: number
  /** 听者的战役角色卡 ID（已按听觉口径判定，可直接映射成名字）。 */
  heardCampaignCharacterIds: string[]
  createdAt: string | null
}

/**
 * **一条角色事件**（契约 **§138.3** / 业务规则 §79，`GET /api/campaigns/{id}/events`）。
 *
 * 用户 2026-12-02 拍板第 ④ 条：角色事件记录**全部行动 + 波及与影响**。所以同一次行动会落下
 * 多行：一行 `characterRole = ACTOR`（发起者），每个被波及者再各一行 `AFFECTED`，
 * 各自带自己的生命值前后与影响说明——「谁被谁影响、影响成什么样」都在事件里，不用回翻行动流水。
 */
export interface CampaignCharacterEventView {
  campaignEventId: string
  campaignId: string
  roundNo: number | null
  /** 触发它的那条行动流水。 */
  actionId: string
  /** 行动类型（`MOVE` / `SAY` / `SKILL_CAST` …，与行动流水同一套码值）。 */
  actionType: string
  /** `ACTOR` = 发起这次行动的角色；`AFFECTED` = 被这次行动波及的角色（字典 `CAMPAIGN_EVENT_ROLE`）。 */
  characterRole: string
  campaignCharacterId: string
  characterName: string | null
  /** 这次行动的对端角色（发起行的「目标」/ 波及行的「行动者」）；`null` = 没有对端。 */
  counterpartCampaignCharacterId: string | null
  counterpartName: string | null
  healthBefore: number | null
  healthAfter: number | null
  /** 影响说明（服务端拼好的中文描述；空 = 这次行动对这个角色没有额外影响）。 */
  effectText: string | null
  createdAt: string | null
}

// ---------- 战役级「结算行动顺序」（契约 §2.1 / `docs/接口契约.md` §65）----------

/**
 * **一条行动顺序**（`InitiativeEntry`，契约 §1.3）。
 *
 * `turnOrder` = `1` 最小、先行动（服务端写回 `T_CAMPAIGN_CHARACTER.turn_order`）。
 * 排序由服务端按「必然先手 → 敏捷 → 力量 → 体质 → 魅力 → 精神 → created_at / id」排好，
 * 前端**直接用、不重排**（排序口径只应有一处，与战斗 `resolveInitiative` 同序）。
 */
export interface InitiativeEntry {
  campaignCharacterId: string
  characterName: string | null
  /** 服务端写入的顺序值（1 起）；不适用时按后端纪律为 `null`。 */
  turnOrder: number | null
}

/**
 * **主持人结算战役级行动顺序**的响应（契约 §1.3 / §2.1，端点
 * `POST /api/campaigns/{campaignId}/initiative`）。
 *
 * 可重复调用：每次**重算并覆盖**全场 `turn_order`（与战斗「结算先手」同一契约推定）。
 * `currentActorCampaignCharacterId` 是**结算后重算**的战役层行动者（本回合已 `END_TURN` 的会被跳过），
 * `null` = 本回合所有人都已行动。
 */
export interface CampaignInitiativeView {
  campaignId: string
  roundNo: number | null
  currentActorCampaignCharacterId: string | null
  order: InitiativeEntry[]
}

/**
 * **战斗外使用消耗品**的响应（契约 **§39.3** `ItemUseView`；
 * §41.3 起**战役内端点可对任意本战役在用卡使用**）。
 *
 * - character-scoped 端点（`POST /api/characters/{id}/items/{ciId}/use`）：目标恒为**使用者本人**；
 * - campaign-scoped 端点（`POST /api/campaigns/{cid}/characters/{casterCcId}/items/{ciId}/use`）：
 *   消耗仍从**施放者卡**扣，治疗作用于 body 里的 `targetCampaignCharacterId`。
 *
 * `quantityLeft` 是消耗 1 件后的剩余数量（不可堆叠物品会改为 `REMOVED`，此时也是 0）。
 */
export interface ItemUseView {
  characterItemId: string
  /** 治疗目标角色卡（character-scoped 端点 = 使用者本人；campaign-scoped = 目标卡）。 */
  characterId: string
  itemId: string
  itemName: string | null
  healAmount: number
  healthBefore: number
  healthAfter: number
  /** 治疗后可战斗派生后的战斗状态（字典 `CAMPAIGN_COMBAT_STATUS`）；没有战役行时按原状态返回。 */
  combatStatus: string | null
  quantityLeft: number
  /** 消耗后的持有状态（字典 `HOLD_STATUS`：`HELD` / `REMOVED`）。 */
  characterItemStatus: string
}

/**
 * 一条**角色状态**（契约 **§41.3** `CharacterStateView`）。
 *
 * 口径正本：契约 §41.4 / 业务规则 §17——战斗外主动技能施放成功后，对**目标角色卡**按技能每条
 * 效果行生成一条 `T_CHARACTER_STATE`；状态挂在**角色卡**上（跨战役生效），
 * `remaining_rounds` 只随**战役回合**推进递减（有没有战斗一个样，契约 §57 起；
 * 没有战役回合推进时不掉层），到 0 → `EXPIRED`（行保留）。
 *
 * 生效条件：`status = ACTIVE` 且 `remainingRounds > 0`（并入有效属性与战斗计算）；
 * `EXPIRED` / 0 回合不计，也不出现在 `effective-attrs` 的 `modifiers` 里（§41.4 第 7 条）。
 */
export interface CharacterStateView {
  stateId: string
  /** 状态挂在**哪个角色卡**上（可以是施放者，也可以是本战役的其它卡）。 */
  characterId: string
  /** 字典 `CHAR_ATTR`（力量 / 体质 / 精神 / 敏捷 / 魅力）。 */
  attrCode: string
  /** 修正值（整数、可负）。 */
  modifierValue: number
  /** 字典 `BATTLE_BUFF_SOURCE` 的码值（本批只有 `SKILL` 会生成状态；物品治疗不产生状态）。 */
  sourceType: string
  /** 来源定义 ID（技能 ID）。 */
  sourceId: string
  /** 来源展示名（技能名）；定义物理缺失时可能为 `null`。 */
  sourceName: string | null
  /** 剩余回合（≥ 0；0 = 已到期）。 */
  remainingRounds: number
  /** 字典 `CHARACTER_STATE_STATUS`：`ACTIVE` 生效中 / `EXPIRED` 已失效。 */
  status: string
  createdAt: string | null
}

/**
 * **一条消耗的结算结果**（契约 **§39.6** / `SkillCastView.costs`）：实际扣了多少、扣前 / 扣后各是多少。
 *
 * - 资源消耗（生命值 / 精神值 / 职业点 / 心灵点）：`before` / `after` 是该资源池的当前值；
 * - 物品消耗：`before` / `after` 是**持有件数**，并带物品定义与持有行 id。
 */
export interface SkillCastCostResult {
  costType: string
  /** 数量口径（契约 **§107**）：`FIXED` 固定数量 / `PERCENT` 按上限比例。 */
  amountMode: string
  /** **定义里填的数量**：`FIXED` 是件数 / 点数、`PERCENT` 是百分比（1~100）。 */
  costAmount: number
  /** **本次实际扣减量**（`PERCENT` 已按上限折算、且至少 1）——与 `costAmount` 不是一回事。 */
  amount: number
  before: number | null
  after: number | null
  itemId: string | null
  itemName: string | null
  characterItemId: string | null
}

/**
 * **战斗外施放技能**的响应（契约 **§39.3** `SkillCastView`；
 * §41.3 **行为变更**：不再「只扣消耗、无效果」）。
 *
 * - character-scoped 端点（`POST /api/characters/{id}/skills/{csId}/cast`）：扣消耗后为**该角色**生成角色状态；
 * - campaign-scoped 端点（`POST /api/campaigns/{cid}/characters/{casterCcId}/skills/{csId}/cast`）：
 *   按施放者卡扣消耗，按技能效果给 **body 里的目标卡**生成角色状态。
 *
 * `costs` = 本次**实际扣减**的消耗明细（§39.6；没有消耗 = 空数组，不是 `null`）。
 * `states` = 本次生成的角色状态（数据来源，不是给前端重算用的）。
 */
export interface SkillCastView {
  characterId: string
  characterSkillId: string
  skillId: string
  skillName: string | null
  /** 本次实际扣减的消耗明细（§39.6）：没消耗 = 空数组。 */
  costs: SkillCastCostResult[]
  /** 本次生成的角色状态（契约 §41.3；没有则空数组）。 */
  states: CharacterStateView[]
}

// ---------- 角色卡有效属性（契约 §40.3；§41.3 加 STATE）----------

/**
 * 一条**有效属性来源**（契约 **§40.3** `EffectiveAttrModifierView`；§41.3 扩 `STATE`）。
 *
 * 口径正本：契约 §40.4 / §41.4、业务规则 §16 / §17——角色卡有效属性 = 基础五项
 * ＋ 天赋（`EFFECTIVE` 行）＋ 已装配的**被动**技能 ＋ 已装备物品 ＋ **生效中的角色状态**
 * （`status = ACTIVE` 且 `remainingRounds > 0`）；各来源**累加、不受属性上限约束**。
 *
 * - `sourceType`：`TALENT` / `SKILL` / `ITEM` / **`STATE`**（；后端的 `T_ATTR_VALUE.owner_type`
 *   与角色状态来源；注意字典里**没有**这个联合枚举类型，界面中文标注见
 *   `components/character/CharacterEffectiveAttrs.vue` 的本地映射）；
 * - `sourceId` / `sourceName` = 天赋 / 技能 / 物品 / 状态来源（技能）的定义 ID 与名称；
 * - `attrCode` 取字典 **`CHAR_ATTR`**；`value` 整数、**可负**；**为 0 的行后端不返回**；
 * - `remainingRounds`：**仅 `sourceType = STATE` 时非空**（其剩余回合；到期后整行不再返回），
 *   其它来源为 `null`；
 * - 后端排序 = `sourceType`（TALENT → SKILL → ITEM → STATE）再按 `sourceId` 升序。
 */
export interface EffectiveAttrModifierView {
  /** `TALENT` / `SKILL` / `ITEM` / `STATE`（契约 §40.3 / §41.3 冻结值；不是字典项）。 */
  sourceType: string
  sourceId: string
  /** 天赋名 / 技能名 / 物品名；定义物理缺失时后端可能给 `null`（界面回退显示 ID）。 */
  sourceName: string | null
  /** 字典 `CHAR_ATTR`。 */
  attrCode: string
  /** 整型，可为负；后端已剔除 `value = 0` 的行。 */
  value: number
  /** **仅状态来源非空**：剩余回合（§41.3）；其它来源 `null`。 */
  remainingRounds: number | null
}

/**
 * 角色卡**有效属性**（契约 **§40.3** `EffectiveAttrsView`）。
 *
 * - `base` 取自 `T_CHARACTER` 五项（历史空值按 0 读）；
 * - `effective` = `base` + 全部 `modifiers` 求和；**不做上限裁剪、不含本场战斗增益**
 *   （增益是战斗临时来源，只体现在战斗公式里，§40.3 / §40.4 第 6 条）；
 * - 只读端点 `GET /api/characters/{characterId}/effective-attrs`：卡主，或该角色**未结束战役**
 *   （`PREPARING` / `ONGOING`）的店家；其它人 `40302`、卡不可见 `40406`。
 *
 * 天赋 / 技能行状态变化或物品卸下后**下一次查询立即变化**（后端无缓存，§40.4 第 8 条）。
 */
export interface EffectiveAttrsView {
  characterId: string
  base: {
    strength: number
    constitution: number
    spirit: number
    agility: number
    charm: number
  }
  modifiers: EffectiveAttrModifierView[]
  effective: {
    strength: number
    constitution: number
    spirit: number
    agility: number
    charm: number
  }
}

// ---------- AI 托管与人工审核（契约 §46）----------
//
// 形状逐字对齐后端 `com.flyfish.prd.ai.AiDtos` 的 record；口径正本见
// [`docs/AI中心协议.md`](../../../docs/AI中心协议.md) 与 [`docs/业务规则契约.md`](../../../docs/业务规则契约.md) §18。
// 状态 / 动作 / 范围 / 叙事可见性全部走字典（`AI_DECISION_STATUS` / `AI_ACTION_TYPE` /
// `AI_REVIEW_SCOPE` / `AI_NARRATIVE_STATUS`），**不要在前端硬编码中文**。

/** 一条审核策略（`RuleView`）：`scopeType` ∈ `ACTION_TYPE`（内容类别）/ `CHARACTER`（指定 NPC）。 */
export interface AiRuleView {
  scopeType: string
  /** `ACTION_TYPE` 时是字典 `AI_ACTION_TYPE` 的码值；`CHARACTER` 时是 NPC 的 `characterId`。 */
  scopeValue: string
  /** `true` = 命中该范围时**关闭人审**（直接执行）；`false` = 仍需人审。 */
  autoApprove: boolean | null
  note: string | null
}

/**
 * 最近一次**由系统写入**的「托管自动暂停」记录（`GET /ai/config` 的 `lastAutoPause`，契约 §51.5）。
 *
 * 不是新表：取该战役最近一条系统操作者写入的暂停 `T_OPERATION_LOG`；无则整字段为 `null`。
 * 前端只用它展示「托管已被系统自动暂停」横幅（错误码 / 时间 / 简述），判定仍在后端。
 */
export interface AiAutoPauseView {
  /** 失败错误码：`50200` 连接失败 / `50201` 超时 / `50202` 回执非法（契约 §51.3）。 */
  errorCode: number
  /** 暂停发生时间（服务端本地时间字符串）。 */
  at: string | null
  /** 系统写入的**简述文本**（失败原因，如「AI 中心不可用」）；错误码单独在 `errorCode`（§51.5）。 */
  detail: string | null
}

/**
 * 战役托管配置（`ConfigView`）。
 *
 * `aiEnabled` 是**战役开关**；`aiCenterEnabled` 是**后端配置项**（`app.ai-center`）是否就绪——
 * 后者为 `false` 时发起决策一律 `40941`，与战役开关无关。
 * （契约 §51.5）加 `autoRotationEnabled` / `autoRotationIntervalSeconds` 两字段（表只加 2 列），
 * `GET` 额外返回 `lastAutoPause`（系统自动暂停的原因，前端展示用）。
 */
export interface AiConfigView {
  aiEnabled: boolean | null
  /** 自动轮转开关（缺省 `false` = 关，§51.4）。 */
  autoRotationEnabled: boolean
  /** 自动轮转间隔秒数 **1..60**（缺省 3，§51.4）。 */
  autoRotationIntervalSeconds: number
  note: string | null
  rules: AiRuleView[]
  aiCenterEnabled: boolean
  /** 最近一次系统自动暂停；无记录时 `null`（恢复托管后仍可能返回上一条历史暂停，前端只在 `aiEnabled = false` 时展示横幅）。 */
  lastAutoPause: AiAutoPauseView | null
}

/**
 * 保存托管配置的请求体（**整体替换**）：规则唯一键 `(scopeType, scopeValue)`。
 *
 * 此后起带上自动轮转两字段（契约 §51.5）；缺省 = `false` / `3`，所以**老调用方**
 * 不传也合法，但会把轮转**关掉**（整体替换的语义）。
 */
export interface AiConfigSaveRequest {
  aiEnabled: boolean
  autoRotationEnabled?: boolean
  autoRotationIntervalSeconds?: number
  note?: string | null
  rules: { scopeType: string; scopeValue: string; autoApprove?: boolean | null; note?: string | null }[]
}

/**
 * 一条 AI 决策（`DecisionView`，契约 §46.4 第 4 行摘要视图）。
 *
 * 三段式原文在 {@link AiDecisionDetailView} 里；`status` 取字典 `AI_DECISION_STATUS`。
 * 打回后**每次尝试一行**（`attemptNo` 1..3，`requestId` 不变），所以列表里同一 `requestId`
 * 可能有多行——历史行不改写（契约 §46.3 存证）。
 */
export interface AiDecisionView {
  decisionId: string
  requestId: string
  attemptNo: number | null
  campaignId: string
  battleId: string | null
  characterId: string
  characterName: string | null
  personaId: string | null
  roundNo: number | null
  status: string
  actionType: string | null
  dialogueText: string | null
  reason: string | null
  feedback: string | null
  autoApproved: boolean
  /** 人审截止时间（进入待审时 = now + 60 秒；惰性判定，没有后台任务）。 */
  reviewDeadlineAt: string | null
  reviewedAt: string | null
  executedAt: string | null
  executionRef: string | null
  /** 提异议的玩家 userId；没有异议为 `null`（同一决策只允许一条异议）。 */
  objectionBy: string | null
  objectionReason: string | null
  objectedAt: string | null
  rolledBackAt: string | null
  rollbackReason: string | null
  createdAt: string | null
}

/** 决策三段式详情（`DecisionDetailView`）：摘要 + 请求原文 + 回执原文 + 本回合合法动作类型。 */
export interface AiDecisionDetailView {
  decision: AiDecisionView
  /** 发给 AI 中心的请求 JSON **原文**（含感知快照，可空）。 */
  requestPayload: string | null
  /** AI 中心回执 JSON **原文**（失败时可能为 `null`）。 */
  responsePayload: string | null
  /** 请求体 `legalActions` 里的动作类型清单（只读展示用）。 */
  legalActions: string[]
}

/**
 * 一条叙事消息（`NarrativeView`，契约 §46.4 第 12 行）。
 *
 * 玩家侧**只读 `VISIBLE`**；店家 / 管理员可带 `includeRolledBack` 看已撤回（`ROLLED_BACK`）。
 * 回滚只改状态与可见性，不反算数值（业务规则 §18.2 第 5 条）。
 */
export interface AiNarrativeView {
  messageId: string
  campaignId: string
  decisionId: string
  characterId: string
  characterName: string | null
  /** 字典 `AI_ACTION_TYPE`（本批只有 `SAY` / `NARRATE` 写叙事）。 */
  messageType: string
  content: string | null
  /** 字典 `AI_NARRATIVE_STATUS`：`VISIBLE` / `ROLLED_BACK`。 */
  status: string
  createdAt: string | null
}

/** NPC 人格绑定（`PersonaView`）：`personaId` 为空串 = 未绑定。 */
export interface AiPersonaView {
  characterId: string
  personaId: string | null
}

/** 主持人代打（`override`）的请求体：动作 / 参数 / 台词 / 理由全部由主持人给。 */
export interface AiOverrideRequest {
  actionType: string
  params?: Record<string, unknown> | null
  dialogueText?: string | null
  reason: string
}

// ---------- 职业经验曲线（契约 §50）----------
//
// `T_PROFESSION_LEVEL_EXP` 早已接进职业轨升级（`CharacterProgressService#curveOf`
// **只读启用行**），但一直没有维护入口；补上管理员端点与「基础数据维护」页第 4 个页签。
// **表结构零改动**，曲线的唯一消费者仍是升级逻辑（§50.1 口径 4）。

/**
 * 一条职业经验曲线行（契约 **§50.2** 的视图字段）。
 *
 * 语义：**升到该职业等级所需的经验**。读取方只累加 `status = ENABLED` 的行、按
 * `professionLevel` 升序；**停用一行 = 该级门槛消失**，升级判定按剩余启用行继续（§50.1 口径 4）。
 * 曲线行允许等级不连续（§50.10 效力边界）。
 */
export interface ProfessionCurveView {
  /** 曲线行ID（服务端生成）。 */
  levelExpId: string
  professionId: string
  /** 职业等级 **1..999**（同一职业同一等级唯一）。 */
  professionLevel: number
  /** 该级所需经验 **1..999999**（0 / 负数会让该级永远升不上去，后端按 `40000` 拒）。 */
  requiredExp: number
  /** 字典 `ENABLE_STATUS`：`ENABLED` / `DISABLED`。默认列表只返回启用行（§50.2）。 */
  status: string
  createdAt: string | null
  updatedAt: string | null
}

/**
 * 新增曲线行请求体（`POST /api/professions/{professionId}/level-exp`，契约 **§50.3**）。
 *
 * 等级 / 所需经验都必填；同职业同等级已存在 → `40947`。新行**一律启用**起步。
 */
export interface CreateProfessionCurveRequest {
  professionLevel: number
  requiredExp: number
}

/**
 * 修改曲线行请求体（`PUT /api/professions/{professionId}/level-exp/{levelExpId}`，契约 **§50.3**）。
 *
 * **只收 `requiredExp`**（不收 `professionLevel` / `status`，整体替换）；越界 → `40000`。
 * 启停走独立端点（`POST .../enable` / `POST .../disable`，见 `api/endpoints.ts` 的 `professionCurveApi`）。
 */
export interface UpdateProfessionCurveRequest {
  requiredExp: number
}

// ---------- 技能 / 天赋定价（契约 §68.6）----------
//
// 价格表两张同构（`T_SKILL_PRICE` / `T_TALENT_PRICE`）：`shop_id` + 定义 id + 货币物品 + 单价 + 状态，
// 唯一键 `(shop_id, 定义 id, currency_item_id)`。**价格行不物理删除**：下架 = `status = DISABLED`。

/**
 * 一条技能 / 天赋价格行（契约 **§68.6** `AbilityPriceView`，6 项）。
 *
 * `skillId` 与 `talentId` 是**二选一**的字段名（按表分别命名，不是两个都填）：技能价格行给 `skillId`、
 * 天赋价格行给 `talentId`；另一项为 `null`。所以页面判断「这是哪个定义的价格行」时看自己调的是哪个端点，
 * 不靠这两个字段反推。
 */
export interface AbilityPriceView {
  skillId?: string | null
  talentId?: string | null
  /** 计价货币物品（`is_currency = 1` 的启用物品）。 */
  currencyItemId: string
  /** 货币物品名（后端摊平，可能为 `null` = 物品被物理删除）。 */
  currencyName: string | null
  /** 单价 1..999999（后端按 `40000` 校验）。 */
  price: number
  /** 字典 `ENABLE_STATUS`：`ENABLED` 上架 / `DISABLED` 下架（行保留）。 */
  status: string
  updatedAt: string
}

/**
 * 玩家商城里的一个可买技能 / 天赋（契约 **§68.7** `AbilityShopItemView`）。
 *
 * 只含**启用**定义（且在调用者可见范围内，§68.4 同一口径）+ **启用**价格行 + 本组**状态正常**店家 +
 * 组启用；同一 `(定义, 货币)` 取**最低单价**；**无价不出现**——所以「未定价」的表现是**它不在列表里**。
 * 排序由后端定死（`abilityType` → `abilityId`），前端不再排。
 */
export interface AbilityShopItemView {
  /** 字典 `ABILITY_TYPE`：`SKILL` / `TALENT`。 */
  abilityType: 'SKILL' | 'TALENT'
  abilityId: string
  /** 定义被物理删除时为 `null`（后端不 500）。 */
  abilityName: string | null
  /** 生效图标地址（默认素材通用规则 §25 R4：没自定义就是默认图），可能为 `null`。 */
  iconUrl: string | null
  iconIsDefault: boolean
  /** 技能类型码值（`SKILL_TYPE`：主动 / 被动；天赋自批次 116 起没有类型，恒为 `null`）。 */
  typeCode: string | null
  /** 本组各货币**最低价**；空数组不会出现（无价不出现），但类型上仍按数组处理。 */
  prices: { currencyItemId: string; currencyName: string | null; unitPrice: number }[]
}

/**
 * 一条「我已拥有」记录（契约 **§68.7** `AbilityGrantView`；批次 106 / §98.2 起由「我的待授予」改名）。
 *
 * 购买产生 `PENDING` 行；玩家点「授予到卡」后置 `GRANTED` 并落 `grantedCharacterId` / `grantedAt`。
 * 定义被物理删除时名字 / 图标 / 类型出 `null`（**不是错误**，只是回显不了）。
 * 批次 116 / 契约 §108 起删 `abilityLevel`（所有能力都没有等级）。
 */
export interface AbilityGrantView {
  grantId: string
  abilityType: 'SKILL' | 'TALENT'
  abilityId: string
  abilityName: string | null
  iconUrl: string | null
  typeCode: string | null
  /**
   * 字典 `ABILITY_GRANT_STATUS`（**批次 106 / 契约 §98.2 起语义变了**，码值不变）：
   * - `PENDING` = **还没授予过任何卡**；
   * - `GRANTED` = **已至少授予过一张卡**，但**仍可继续授予别的卡**（不再是一次性凭据）。
   */
  status: 'PENDING' | 'GRANTED'
  /** **最近一次**授予的卡（`NULL` = 还没授予过）。 */
  grantedCharacterId: string | null
  /** **最近一次**授予的时间。 */
  grantedAt: string | null
  tradeId: string | null
  createdAt: string
  /**
   * 这份凭据**已经授予到**的卡（契约 **§98.2** / 批次 106 追加的第 13 项）。
   *
   * 口径：只列**本人名下**、且该卡**现在仍有**这条能力行（技能看 `EQUIPPED`、天赋看 `EFFECTIVE`）；
   * 按 `characterId` 升序。解除授予后那张卡就不在这里了——可以重新授予（§94.2 第 2 条）。
   * 新后端**恒非 `null`、空为 `[]`**；这里写成可选只为兼容「字段未落地的老后端」，
   * 界面统一按空数组处理（`g.grantedCards ?? []`）。
   */
  grantedCards?: { characterId: string; characterName: string | null }[]
}

// ---------- 批次 108：店家 / 管理员把技能、天赋发放给玩家（契约 §100.2）----------
//
// 发放 = 给玩家**发一张 PENDING 凭据**（落「我已拥有」），**不直接装到角色卡**（§100.1 q1 = A）；
// 玩家随后自己「我已拥有 → 授予到卡」（§98.2）。重复发放已有凭据的玩家 → **跳过**并在回执列出（q4 = A）。

/**
 * 发放请求体（契约 **§100.2** GrantToPlayersRequest）。
 *
 * playerIds = 目标玩家的 user_id 列表：后端**去重后 1~200 个**（空数组 / 非数组 / 超过 200 → 40000）；
 * granted / skipped 都按**请求里 playerIds 的顺序**输出（去重后保留首次出现的位置）。
 */
export interface GrantToPlayersRequest {
  playerIds: string[]
}

/**
 * 发放回执（契约 **§100.2** GrantToPlayersView）。
 *
 * - grantedCount / skippedCount 是给人看的总数（与两个列表长度一致，回执文案直接用它）；
 * - granted = 本次真的发了凭据的玩家（grantId 可用 GET /api/ability-grants 回读核对）；
 * - skipped = 没发的玩家，reason 本批只有 ALREADY_OWNED（该玩家已有这个能力的凭据，任意状态）；
 * - playerName 取昵称、空则登录名（后端摊平，前端不自己拼）。
 */
export interface GrantToPlayersView {
  abilityType: 'SKILL' | 'TALENT'
  abilityId: string
  grantedCount: number
  skippedCount: number
  granted: { grantId: string; playerId: string; playerName: string }[]
  skipped: { playerId: string; playerName: string; reason: string }[]
}

/**
 * 购买技能 / 天赋的响应（契约 **§68.7** `BuyAbilityResponse`）。
 *
 * `amount` = `unitPrice × quantity`，本批**数量恒 1**（不做批量购买，§68.11）——
 * 所以 `paidAmount` 与 `amount` 现在恒等，页面只显示 `paidAmount`（实际扣了多少）。
 */
export interface BuyAbilityResponse {
  tradeId: string
  grantId: string
  abilityType: 'SKILL' | 'TALENT'
  abilityId: string
  currencyItemId: string
  paidAmount: number
  amount: number
}

// ---------- 增减益（契约 §70）----------
//
// 三层结构（`docs/业务规则契约.md` **§28 R1**），字段名**逐字照抄**接口契约 §70.3 / §70.6 / §70.7：
// 1. **定义层** `T_BUFF` + `T_BUFF_EFFECT` → {@link BuffView} / {@link SaveBuffRequest}；
// 2. **模板层** `T_MAP_CELL_BUFF`（地图编辑里的格挂靠）→ {@link MapCellBuffView}；
// 3. **实例层** `T_CAMPAIGN_BUFF`（战役内的角色 / 格实例）→ {@link CampaignBuffView}。
//
// 两层语义混不得（§28 R2）：**即时结算**目标（生命 / 精神 / 体力 / 心灵 / 职业点）在**施加那一刻**
// 直接改角色卡当前值、到期**不回滚**；**属性**目标（`ATTR` + `attrCode`）只在实例存活期间并入有效属性。
// 类别（`buffCategory`）**只是展示分类、不参与计算**（§28 R3）——方向由 `effectValue` 的正负表达。

/**
 * 增减益的**一条效果行**（契约 §70.3 `BuffEffectView`，3 项；表 `T_BUFF_EFFECT`）。
 *
 * - `effectTarget` 取字典 **`BUFF_EFFECT_TARGET`** 的启用码值：
 *   `HEALTH_POINT` / `SPIRIT_POINT` / `STAMINA_POINT` / `MIND_POINT` / `PROFESSION_POINT` / `ATTR`；
 * - `attrCode` 取字典 **`CHAR_ATTR`**：**只有** `effectTarget = ATTR` 时有值，其它目标必须为空
 *   （后端把 `null` / 空白串都归一为 `null`，不算错误，§70.4 第 4 条）；
 * - `effectValue` 整数、**非 0 且绝对值 ≤ 999**（可负——负号就是「减少」）。
 */
export interface BuffEffectView {
  /** 字典 `BUFF_EFFECT_TARGET`。 */
  effectTarget: string
  /** 字典 `CHAR_ATTR`；`effectTarget = ATTR` 时必填，否则为 `null`。 */
  attrCode: string | null
  /** 整数、非 0、绝对值 ≤ 999。 */
  effectValue: number
}

/**
 * 增减益**定义**（契约 §70.3 `BuffView`，12 项；表 `T_BUFF` + `effects` 来自 `T_BUFF_EFFECT`）。
 *
 * 与技能 / 天赋定义同形（§70.3 照 §68.3）：`creatorId = null` = 历史定义（只有管理员能维护）；
 * 行内「编辑 / 启停」按 `isAdmin || creatorId === 我的 userId` 显示（显示层收窄，防线在后端）。
 */
export interface BuffView {
  buffId: string
  /** `T_BUFF.creator_id`；`null` = 管理员创建 / 历史定义。 */
  creatorId: string | null
  buffName: string
  buffDesc: string | null
  /** 字典 `BUFF_CATEGORY`：`BUFF` 增益 / `DEBUFF` 减益。**只是展示分类**（§28 R3）。 */
  buffCategory: string
  /** `buffCategory` 的**字典中文**（服务端拼好）；字典没加载时退回码值原文。 */
  buffCategoryLabel: string | null
  /** 默认持续回合 1..99；施加 / 挂靠时可覆盖（§70.1 第 4 条）。 */
  durationRounds: number
  effectDesc: string | null
  /**
   * 能否对**固定物建筑**生效（D162 / 契约 §132）：`0` 不能 / `1` 能。
   *
   * 服务端把 `NULL` 按 `0` 读——**缺省就是「不能对建筑生效」**。要让它生效必须显式开 1。
   */
  affectBuilding: number
  /** 字典 `ENABLE_STATUS`。 */
  status: string
  effects: BuffEffectView[]
  createdAt: string | null
  updatedAt: string | null
}

/**
 * 新建 / 修改增减益的请求体（契约 §70.3 `SaveBuffRequest`：`POST` 与 `PUT` 同一套字段）。
 *
 * **`PUT` 是整体替换**（§70.4 第 5 条）：`effects` 先删后插，不传 = 清空（但校验要求至少 1 条）；
 * **不收 `status`**（启停走 `enable` / `disable`，幂等）；**没有删除**。
 * `creator_id` 由服务端按令牌填，**请求体里没有这一项**。
 */
export interface SaveBuffRequest {
  buffName: string
  buffDesc?: string | null
  buffCategory: string
  /** 可选、缺省 1；给值必须 1..99（§70.4 第 3 条）。 */
  durationRounds?: number
  effectDesc?: string | null
  /** 能否对固定物建筑生效（D162 / 契约 §132）：可选、缺省 0；只收 0 / 1。 */
  affectBuilding?: number
  /** 至少 1 条；同一增减益内 `(effectTarget, attrCode)` 不得重复（§70.4 第 4 条）。 */
  effects: BuffEffectView[]
}

/**
 * 地图格挂靠行（契约 §70.6 `MapCellBuffView`，12 项；表 `T_MAP_CELL_BUFF`）。
 *
 * 这只是**模板层**：它只在**地图编辑**里存在，战役里的实例由 `MapCellBuffManager#materializeChapter`
 * 在章节开放时物化（§70.8）。**模板改动只向前生效**（§28 R8）——改这里不影响已建战役的副本。
 *
 * ⚠️ 注意与战役层的字段名差异：这里读作 `durationRounds`（模板的持续回合），实例层是
 * `remainingRounds`（剩余回合）。**不是同一个字段的两种叫法**，不要互换。
 */
export interface MapCellBuffView {
  mapCellBuffId: string
  mapId: string
  mapCellId: string
  rowNo: number
  colNo: number
  buffId: string
  buffName: string | null
  /** 字典 `BUFF_CATEGORY`（`BUFF` / `DEBUFF`）。 */
  buffCategory: string | null
  /** 挂在格上的持续回合 1..99（**覆盖定义默认值**）。 */
  durationRounds: number
  /** 增减益定义当前状态（字典 `ENABLE_STATUS`）；停用的定义**不能新挂靠**（§70.4 第 6 条）。 */
  buffStatus: string | null
  createdAt: string | null
  updatedAt: string | null
}

/**
 * 战役增减益实例行（契约 §70.7 `CampaignBuffView`，12 项；表 `T_CAMPAIGN_BUFF`）。
 *
 * **按战役隔离**（`campaignId`）。`remainingRounds` 每战役回合 −1，**归零即物理删除本行**
 * （§28 R6：全库唯一「到期删除」的表，刻意不留墓碑行）。
 * `effects` 是**读取时按定义展开**的（§70.7 施加行为第 3 条），所以改了定义的效果，
 * 未到期的实例立刻跟着变——这也是「只向前生效」的一面。
 */
export interface CampaignBuffView {
  campaignBuffId: string
  campaignId: string
  /** 字典 `CAMPAIGN_BUFF_TARGET`：`MAP_CELL` 地图格 / `CHARACTER` 角色。 */
  targetType: string
  /** 按类型指向 `T_MAP_CELL.map_cell_id` 或 `T_CAMPAIGN_CHARACTER.campaign_character_id`。 */
  targetId: string
  /**
   * 人类可读的目标标签（服务端拼好，§70.7）：
   * `MAP_CELL` → `"第 {row+1} 行第 {col+1} 列"`（**1 起**，与桌面坐标口径一致）；
   * `CHARACTER` → 角色名（取不到时回落 `campaignCharacterId`）。
   */
  targetLabel: string | null
  buffId: string
  buffName: string | null
  /** 字典 `BUFF_CATEGORY`（`BUFF` / `DEBUFF`）。 */
  buffCategory: string | null
  /** 剩余回合；为 0 的行已被物理删除，所以正常读到的都 ≥ 1。 */
  remainingRounds: number
  effects: BuffEffectView[]
  createdAt: string | null
  updatedAt: string | null
}

/**
 * 给战役角色**施加**一条增减益的请求体（契约 §70.7 `POST /api/campaigns/{campaignId}/buffs`）。
 *
 * 端点**只支持施加到角色**（`target_type = CHARACTER`）：地图格的实例行由物化产生，
 * 不从这里写（§70.1 第 10 条：本批不做「地图格增减益如何挂到角色身上」）。
 */
export interface SaveCampaignBuffRequest {
  /** `T_CAMPAIGN_CHARACTER.campaign_character_id`，必须是本战役 `ACTIVE` 的卡（否则 `40414`）。 */
  campaignCharacterId: string
  buffId: string
  /** 可选、缺省取定义值；给值必须 1..99（§70.7 施加判序第 5 条）。 */
  durationRounds?: number
}

// ---------- OAuth 授权与解除授权（契约 §87，批次 90 后端 / 本批补界面）----------
//
// 形状**逐字对齐**后端 `backend/src/main/java/com/flyfish/prd/oauth/OAuthDtos.java` 的 record：
// 那个文件就是出参的唯一真源，改后端出参就要改这里（否则页面读不到字段、静默显示空白）。
//
// 两个与别处不同的读法，都写在这里免得各页自己解释：
// 1. **时间字段是 `LocalDateTime` 直出**（Jackson 序列化成 `2026-11-09T23:47:31`，**没有时区后缀**）；
// 2. **7 个端点都没有请求体**（解除 / 启停都是路径参数驱动的动作），所以本段只有出参、没有 `*Request`。

/**
 * 「我的授权」一行（`OAuthDtos.MyAuthorizationView`，9 个字段）。
 *
 * 列表**同时含生效中与已解除的行**（已解除的行按钮置灰）——所以 `status` 必须能区分两种，
 * 而 `revokedAt` 让用户看得出「那一行是什么时候解除的」（后端 DTO 注释明文要求能显示）。
 */
export interface MyAuthorizationView {
  /** 本系统的授权主键（`T_OAUTH_AUTHORIZATION.authorization_pk`）——**解除单条时路径里就是这个 id**，不是 `clientId`。 */
  authorizationId: string
  /** 第三方可见的 OAuth 客户端标识（客户端行缺失时为 `null`）。 */
  clientId: string | null
  /** 客户端显示名（`client_name` 为空时后端已退回 `client_id`）。 */
  clientName: string | null
  /** 用户**实际同意**的权限范围（库内空格分隔值已拆成数组；无 scope 是空数组，不是 `null`）。 */
  scopes: string[]
  /** 字典 `OAUTH_AUTHORIZATION_STATUS`：`ACTIVE` 生效中 / `REVOKED` 已解除。 */
  status: string
  grantedAt: string | null
  /** 最近一次用该授权下的令牌调用工具的时间；**从未用过是 `null`**（不是空串）。 */
  lastUsedAt: string | null
  /** 解除时间；未解除是 `null`。 */
  revokedAt: string | null
  /**
   * 此刻**仍然可用**的 access 令牌数——判据与 `/mcp` 侧鉴权完全相同（令牌 ACTIVE 且未过期、
   * 所属授权 ACTIVE、所属客户端 ENABLED），所以它回答的是「解除这一条会打掉几枚还能用的令牌」。
   */
  activeTokenCount: number
}

/** 解除单条的结果（`OAuthDtos.RevokeResult`）。已解除再解除是**幂等**的：`status` 仍 `REVOKED`、`revokedTokenCount` 为 0。 */
export interface RevokeResult {
  authorizationId: string
  /** 处理后的状态（恒为 `REVOKED`）。 */
  status: string
  /**
   * 本次**连带吊销**的**令牌数**（不是授权数）。幂等路径为 0。
   *
   * ⚠️ 与下面 {@link RevokeAllResult.revokedAuthorizationCount} 不是一个口径，别混用（一个是令牌、一个是授权条数）。
   */
  revokedTokenCount: number
}

/** 「全部解除」的结果（`OAuthDtos.RevokeAllResult`）：只解除**生效中**的授权，已解除的行不受影响。 */
export interface RevokeAllResult {
  /** 本次解除的授权**条数**。 */
  revokedAuthorizationCount: number
  /** 这些授权下连带吊销的令牌**总数**。 */
  revokedTokenCount: number
}

/**
 * 管理端「全部客户端」一行（`OAuthDtos.AdminClientView`，9 个字段）。
 *
 * ⚠️ `activeTokenCount` **只按令牌行状态统计**（不像「我的授权」页那样按 `expires_at` 实时过滤）：
 * 自然到期的令牌没有后台任务改状态，所以这个数用于观察「禁用有没有打掉令牌」，不是精确的「此刻可用」。
 */
export interface AdminClientView {
  /** 客户端标识（第三方可见的那一串，不是内部主键）——启停端点路径里用的就是它。 */
  clientId: string
  /** 显示名（`client_name` 为空时后端已退回 `client_id`）。 */
  clientName: string | null
  /** 字典 `OAUTH_CLIENT_SOURCE`：`DYNAMIC` 动态注册 / `MANUAL` 管理员手工登记。 */
  registeredBy: string | null
  /** 字典 `OAUTH_CLIENT_STATUS`：`ENABLED` 启用 / `DISABLED` 禁用。 */
  status: string
  /** 该客户端**全部**授权行数（含已解除，即「一共被授权过几次」）。 */
  authorizationCount: number
  /** 其中仍 `ACTIVE` 的条数。 */
  activeAuthorizationCount: number
  /** 名下 `status = ACTIVE` 的令牌数（口径见本接口头注释）。 */
  activeTokenCount: number
  /** 客户端登记时间。 */
  createdAt: string | null
  /** 最后一次修改时间（启停会改它）。 */
  updatedAt: string | null
}

/**
 * 管理端「同意 / 解除留痕」一行（`OAuthDtos.ConsentLogView`，10 个字段）。
 *
 * `clientName` 与 `operatorRole` 是**动作发生时的快照**（后端原样出库内值，不随后来的改名 / 改角色变化）——
 * 审计要回答的是「当时看到的是谁」，所以页面也不拿当前客户端名去覆盖它。
 */
export interface ConsentLogView {
  /** 字典 `OAUTH_CONSENT_ACTION`：`GRANT` / `USER_REVOKE` / `ADMIN_REVOKE` / `CLIENT_DISABLED`。 */
  actionType: string
  /** 关联授权；**客户端级兜底留痕（`CLIENT_DISABLED`）为 `null`**。 */
  authorizationId: string | null
  /** 客户端标识（由 `client_pk` 反查）；客户端行不会删除，正常有值。 */
  clientId: string | null
  /** 动作发生时的客户端名快照。 */
  clientName: string | null
  /** 操作人 `T_USER.user_id`（用户自己解除 = 本人；管理员 = 管理员）。 */
  operatorId: string | null
  /** 操作人当时的角色快照（字典 `USER_TYPE` 的码值：`PLAYER` / `SHOP` / `ADMIN`）。 */
  operatorRole: string | null
  /** 本次连带吊销的令牌数（`GRANT` 为 0）。 */
  revokedTokenCount: number
  /** 来源 IP（反代取 `X-Forwarded-For` 首个地址）；取不到请求上下文时后端留空 → `null`。 */
  clientIp: string | null
  /** 来源 User-Agent（超 500 已截断）；同上可能为 `null`。 */
  userAgent: string | null
  createdAt: string | null
}
