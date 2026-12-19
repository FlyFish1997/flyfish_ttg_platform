import { http } from './client'
import type {
  AbilityGrantView,
  AbilityPriceView,
  AbilityShopItemView,
  AdminClientView,
  AdminUserView,
  AiCenterConfigView,
  AiConfigSaveRequest,
  AiConfigView,
  AiDecisionDetailView,
  AiDecisionView,
  AiNarrativeView,
  AiOverrideRequest,
  AiPersonaView,
  AttributeDeltas,
  BookshelfDetailView,
  BookshelfView,
  BuildingDetailView,
  BuildingShareView,
  BuffView,
  BuildingView,
  BuyAbilityResponse,
  CampaignActionView,
  CampaignBoardView,
  CampaignBuffView,
  CampaignCharacterEventView,
  CampaignCharacterView,
  CampaignDialogueView,
  FixedBuildingHealthView,
  CampaignHistoryView,
  CampaignInitiativeView,
  PlaceCampaignCharacterView,
  PlayerCardCandidateView,
  CampaignMemberView,
  CampaignSessionView,
  CampaignSkillCooldownsView,
  CampaignView,
  CampaignVisionExploreView,
  CampaignWorldviewView,
  CellSpec,
  CellTypeStaminaView,
  CellUpsert,
  ChapterSummary,
  ChapterView,
  CharacterAbilitiesView,
  CharacterGrowthView,
  CharacterItemsView,
  CharacterProgressView,
  CharacterShareView,
  CopyableBuildingView,
  ConsentLogView,
  CopyableNpcView,
  CreatePersonaRequest,
  CreateProfessionCurveRequest,
  DictGroupView,
  DictItemCreateRequest,
  DictItemUpdateRequest,
  DictItemView,
  EffectiveAttrsView,
  ExpAdjustView,
  ForbiddenEntryView,
  ForbiddenType,
  ForbiddenView,
  GrantToPlayersRequest,
  GrantToPlayersView,
  ItemUpsertRequest,
  ItemUseView,
  ItemView,
  JoinedCampaignView,
  MapBuildingDetailView,
  MapBuildingView,
  MapCellBuffView,
  MapCellTypeImageMap,
  MapCellView,
  MapCharacterView,
  MapView,
  MyAttendanceView,
  MyAuthorizationView,
  NpcCharacterCreateRequest,
  NpcCharacterView,
  PlayerBriefView,
  PlayerCharacterCreateRequest,
  PlayerCharacterView,
  PersonaView,
  PositionMapDetailView,
  PositionMapOptionView,
  PositionView,
  ProfessionAbilitiesView,
  ProfessionCurveView,
  ProfessionUpsertRequest,
  ProfessionView,
  RaceAbilitiesView,
  RaceAttrView,
  ReplaceRaceAttrsRequest,
  RaceUpsertRequest,
  RaceView,
  RevokeAllResult,
  RevokeResult,
  RuleBookChapter,
  RuleBookSearchResult,
  RuleBookToc,
  SaveBuffRequest,
  SaveCampaignBuffRequest,
  SaveForbiddenRequest,
  SaveSkillRequest,
  SaveTalentRequest,
  ScenarioView,
  ScenarioWorldviewView,
  SessionAttendanceView,
  ShareView,
  SharedToMeView,
  ShelvableScenarioView,
  ShopGroupBriefView,
  ShopGroupView,
  ShopItemView,
  ShopPriceRowView,
  SkillCastView,
  SkillView,
  TalentView,
  TokenResponse,
  TradeItemSpec,
  TradeRequestView,
  TradeView,
  UpdateNpcCharacterRequest,
  UpdateAiCenterConfigRequest,
  UpdatePersonaRequest,
  UpdateProfessionCurveRequest,
  UpdateProfileRequest,
  UpsertCellsResponse,
  UserProfile,
  WarehouseSummaryView,
  WarehouseView,
  WorldviewShareView,
  WorldviewView
} from './types'

/**
 * **默认图片地址**（默认素材通用规则 §25 R2 / R3；接口落点 接口契约 §63.5 / §66.4）。
 *
 * 为什么放在这个文件而不是各页面各写一份字面量：路径写在一个地方是本文件的既有纪律
 * （文件头：「路径写在一个地方，页面里不要再手拼 URL」）。默认图有六个消费方
 * （剧本封面控件 / 世界观封面控件 / 角色立绘控件 / 技能图标控件 / 天赋图标控件 / 物品图标控件），
 * 每个都拼一遍就等于六份会各自走偏的字面量。
 *
 * ⚠️ 这些只是**控件里给用户看的兜底图**。真正的「生效值」由服务端 `DefaultAssets` 解析后
 * 放在 `ScenarioView.coverUrl` / `WorldviewView.coverUrl` / `NpcCharacterView.portraitUrl` /
 * `SkillView.iconUrl` / `TalentView.iconUrl` / `ItemView.iconUrl` 里，
 * 前端**绝不**自己按「种族 × 性别」去拼立绘图名（§25「唯一解析实现」：
 * 那份映射表只认三条，管理员自建的其它种族走兜底图——前端抄一份就会与后端分叉）。
 * 物品图标同理：**前端只有一张「码值 → 文件名」的展示映射**（见 {@link itemIconOfType}），
 * 生效值仍以 `ItemView.iconUrl` 为准。
 */
export const assetDefaults = {
  /** 默认剧本封面（768×512）。 */
  scenarioCover: '/api/assets/defaults/scenario-cover.png',
  /** 默认世界观封面（768×512）。 */
  worldviewCover: '/api/assets/defaults/worldview-cover.png',
  /**
   * 立绘兜底图（512×512 透明底）。
   *
   * 建卡表单只能用这一张：种族 / 性别是用户在表单里现选的，而服务端按「种族 × 性别」选图
   * 是**读侧**行为（§25 R3），表单里没有对应接口。选完保存后，列表 / 详情显示的是服务端给的
   * 真正的默认立绘（`portraitUrl` + `portraitIsDefault = true`）。
   */
  portraitGeneric: '/api/assets/defaults/portrait-generic.png',
  /** （D165 / 契约 §135）默认残血立绘：生命值低于上限 20% 且未上传时展示。 */
  portraitLow: '/api/assets/defaults/portrait-low.png',
  /** （D165 / 契约 §135）默认死亡立绘：沿用鬼魂图（0 血 = 鬼魂态）。 */
  portraitDead: '/api/assets/defaults/portrait-ghost.png',
  /**
   * 默认技能图标（512×512 透明底；接口契约 §66.4）。
   *
   * 与上面三张同一口径（§25 R2 / R3）：只有**用户没传**图标时才显示它，地址不写进 `SkillForm.iconUrl`
   * （技能图标的 1:1 控件走 `ImageUploadField` 的 `aspect="portrait"`，复用同一套「空串 = 用默认图」语义）。
   */
  skillIcon: '/api/assets/defaults/skill-icon.png',
  /**
   * 默认天赋图标（512×512 透明底；默认素材通用规则 §25 R2 / R3）。
   *
   * 天赋图标**只有一张**、不按天赋类型分：控件里没自定义图时显示它，地址不写进
   * `TalentForm.iconUrl`（空串 = 用默认图）。
   */
  talentIcon: '/api/assets/defaults/talent-icon.png',
  /**
   * 默认物品图标（512×512 透明底；默认素材通用规则 §25 R2 / R3）：**按物品类型分图**。
   *
   * ⚠️ 这七个键与后端 `DefaultAssets.itemIconFile` 是**同一张映射表**（码值 → 文件名）：
   * 改一处必须同改另一处。前端这份只用于「表单里没自定义图时的兜底预览」，
   * 真正的生效值仍由服务端解析后放在 `ItemView.iconUrl` 里（§25 唯一解析实现）。
   */
  itemIcons: {
    /** `OTHER` / 空 / 未知码值的通用兜底图。 */
    generic: '/api/assets/defaults/item-icon.png',
    weapon: '/api/assets/defaults/item-weapon-icon.png',
    armor: '/api/assets/defaults/item-armor-icon.png',
    backpack: '/api/assets/defaults/item-backpack-icon.png',
    currency: '/api/assets/defaults/item-currency-icon.png',
    consumable: '/api/assets/defaults/item-consumable-icon.png',
    material: '/api/assets/defaults/item-material-icon.png'
  }
} as const

/**
 * 按物品类型码值取**默认物品图标地址**（默认素材通用规则 §25 R3 / R4）。
 *
 * 码值取字典 `ITEM_TYPE`：`WEAPON` / `ARMOR` / `BACKPACK` / `CONSUMABLE` / `MATERIAL` /
 * `CURRENCY`；`OTHER`、空串与**未知码值**一律落到通用兜底图 `item-icon.png`。
 *
 * ⚠️ **与后端 `DefaultAssets.itemIconFile` 是同一张映射表**：改一处必须同改另一处。
 * 前端这份只用于「表单里没自定义图时的预览」（`ImageUploadField` 的 `defaultUrl`），
 * 表单不存默认图地址；真正的生效值由服务端按同一规则解析后放在 `ItemView.iconUrl` 里。
 */
export function itemIconOfType(itemType: string): string {
  switch ((itemType ?? '').trim()) {
    case 'WEAPON':
      return assetDefaults.itemIcons.weapon
    case 'ARMOR':
      return assetDefaults.itemIcons.armor
    case 'BACKPACK':
      return assetDefaults.itemIcons.backpack
    case 'CONSUMABLE':
      return assetDefaults.itemIcons.consumable
    case 'MATERIAL':
      return assetDefaults.itemIcons.material
    case 'CURRENCY':
      return assetDefaults.itemIcons.currency
    default:
      // `OTHER` / 空串 / 未知码值：通用兜底图（与后端 `itemIconFile` 的 `getOrDefault` 同源）
      return assetDefaults.itemIcons.generic
  }
}

/**
 * 按模块分组的接口。**路径写在一个地方**，页面里不要再手拼 URL——
 * 后端改路径时只改这个文件（接口契约里每条都有对应章节）。
 */

export const authApi = {
  /**
   * ⚠️ **公开端点，不带 `Authorization`**（契约 §20.2 / D17）——第三个实参 `true` 就是 `noAuth`。
   * 带上陈旧令牌会让后端安全过滤器先回 `401/40100`，密码正确也登不进去。
   */
  login: (loginName: string, password: string) =>
    http.post<TokenResponse>('/api/auth/login', { loginName, password }, true),

  /**
   * 注册**只产生玩家账号**（Q-48）；店家账号只能由管理员建。同样**不带 `Authorization`**（§20.2）。
   *
   * （契约 §29.3 / D40）：请求体加**必填 `groupId`**——注册时必须选中一个**启用**的分组；
   * 缺失/空 → `40000`，组不存在 → `40419`，组停用 → `40902`。
   */
  register: (loginName: string, password: string, groupId: string, nickname?: string) =>
    http.post<UserProfile>('/api/auth/register', { loginName, password, groupId, nickname }, true),

  me: () => http.get<UserProfile>('/api/users/me'),

  /**
   * 改自己的资料（契约 **§48.2**）：端点 `PUT /api/users/me`，请求体三字段**全部可选**
   * （{@link UpdateProfileRequest}）——缺省或 `null` = 不改该项、空串 `avatarUrl` / `intro` = 清空。
   *
   * **路径里没有用户 ID**：改谁只由令牌 `sub` 决定，所以「改别人的资料」在形式上不存在。
   * 与 {@link changePassword} **相反**：改资料**不失效令牌**（后端 `token_version` 不动），
   * 调完不用重新登录，只要把返回的 `UserProfile` 刷进 auth store 即可。
   *
   * 错误：`40000` 字段不合法（清空昵称 / 超长）且 `message` 带字段名；`401/40100` 未登录。
   */
  updateMe: (body: UpdateProfileRequest) => http.put<UserProfile>('/api/users/me', body),

  /**
   * 改自己的密码（契约 §22.1 / D8）。**带令牌**（服务端从令牌取 `sub`，路径里没有用户 ID，
   * 所以「改别人的密码」在形式上不存在）。
   *
   * 成功 `data` 为 `null`。错误按 `code` 分支：
   * `40103` 原密码不正确 / `40922` 新旧相同 / `40000` 新密码不满足强度（`message` 带字段名）。
   *
   * ⚠️ **成功 = 当前令牌也失效**（后端 `token_version + 1`，契约 §22.1）：调用方必须把本地清态并回登录页。
   */
  changePassword: (oldPassword: string, newPassword: string) =>
    http.post<null>('/api/users/me/password', { oldPassword, newPassword }),

  /**
   * 登出（契约 §22.1 / D8）：让**手里这一个令牌**失效（后端 `token_version + 1`）。**带令牌**；无请求体。
   *
   * **幂等**：令牌已失效时后端仍回 `401/40100`——前端据此也当登出成功处理
   * （见 `stores/auth.ts` 的 `logout()`：无论成功还是 401 都继续清本地）。
   */
  logout: () => http.post<null>('/api/auth/logout')
}

export const adminApi = {
  /**
   * 建店家账号（Q-48）。（契约 §29.3 / D40）：请求体加**必填 `groupId`**——
   * 组必须存在且为**启用**状态（缺失/空 `40000`、不存在 `40419`、停用 `40902`）。
   *
   * （契约 §30.3 / D45）：响应由 `UserProfile` 改为 {@link AdminUserView}
   * （多 `groupId` / `groupName`，与 `GET /api/admin/users` 同视图）；`/api/users/me` 不变。
   */
  createShop: (body: {
    loginName: string
    password: string
    groupId: string
    nickname?: string
    phone?: string
  }) => http.post<AdminUserView>('/api/admin/shops', body),

  /**
   * 账号管理（契约 §12.1）：列出**店家与玩家**，**不含管理员**（管理员之间互不管，避免自锁）。
   * `keyword` 同时匹配登录名与昵称；`userType` 缺省 = 两类都返回。
   * 此后起每行多 `groupId` / `groupName`，并新增可选精确过滤参数 `groupId`（§29.3）。
   *
   * `http.get` 不收 params，所以这里手工拼 query（不引第三方库）。
   */
  listUsers: (query: { userType?: 'SHOP' | 'PLAYER'; keyword?: string; groupId?: string } = {}) => {
    const qs = new URLSearchParams()
    if (query.userType) {
      qs.set('userType', query.userType)
    }
    if (query.keyword) {
      qs.set('keyword', query.keyword)
    }
    if (query.groupId) {
      qs.set('groupId', query.groupId)
    }
    const suffix = qs.toString()
    return http.get<UserProfile[]>(`/api/admin/users${suffix ? `?${suffix}` : ''}`)
  },

  /** 查看一个账号（只读）。目标不存在、或本身就是管理员 → `40400`（不可见即不存在）。 */
  getUser: (userId: string) => http.get<UserProfile>(`/api/admin/users/${userId}`),

  /**
   * 启用 / 禁用账号。**只对店家**：对象是玩家 → `40305`（管理员对玩家只读）。
   * 禁用还会把令牌版本 +1 → **该账号手里已签发的令牌立刻失效**（界面上要写清这个后果）。
   */
  enableUser: (userId: string) => http.post<UserProfile>(`/api/admin/users/${userId}/enable`),
  disableUser: (userId: string) => http.post<UserProfile>(`/api/admin/users/${userId}/disable`),

  // ---------- 店家分组（契约 §29.3）----------

  /** 全部分组（**含停用**）；`keyword` 模糊匹配组名。管理员专属（非管理员 → `40300`）。 */
  listGroups: (query: { keyword?: string } = {}) => {
    const qs = new URLSearchParams()
    if (query.keyword) {
      qs.set('keyword', query.keyword)
    }
    const suffix = qs.toString()
    return http.get<ShopGroupView[]>(`/api/admin/shop-groups${suffix ? `?${suffix}` : ''}`)
  },

  /** 新建分组：名称空/超长 → `40000`；同名 → `40924`（**停用组也占名**）。 */
  createGroup: (groupName: string) =>
    http.post<ShopGroupView>('/api/admin/shop-groups', { groupName }),

  /** 改名：不存在 → `40419`；同名 → `40924`。 */
  renameGroup: (groupId: string, groupName: string) =>
    http.put<ShopGroupView>(`/api/admin/shop-groups/${groupId}`, { groupName }),

  /** 启用（幂等：已启用再调仍 200）。 */
  enableGroup: (groupId: string) =>
    http.post<ShopGroupView>(`/api/admin/shop-groups/${groupId}/enable`),

  /** 停用（幂等：已停用再调仍 200）。停用组仍占名、但不能再被选作归属组。 */
  disableGroup: (groupId: string) =>
    http.post<ShopGroupView>(`/api/admin/shop-groups/${groupId}/disable`),

  /**
   * 把 **SHOP / PLAYER** 改组（§29.3）：目标是 ADMIN / 不存在 → `40000`；组不存在 → `40419`；
   * 组停用 → `40902`。管理员自己的组恒为 `null`，不在本接口范围内。
   */
  setUserGroup: (userId: string, groupId: string) =>
    http.post<UserProfile>(`/api/admin/users/${userId}/group`, { groupId })
}

/**
 * 店家分组的**匿名**只读口（契约 §29.3）：注册页的组下拉用它。
 *
 * - 只返回**启用**组，形状 `{groupId, groupName}`；`keyword` 模糊匹配组名（≤ 20 字，不分页，最多 50 条）；
 * - **不带 `Authorization`**（`noAuth`）：注册页可能带着陈旧令牌打开，带上会让安全过滤器先回
 *   `401/40100`（§20.2 / D17 同一个坑），下拉就永远空着。
 */
export const shopGroupApi = {
  list: (keyword?: string) => {
    const qs = new URLSearchParams()
    if (keyword) {
      qs.set('keyword', keyword)
    }
    const suffix = qs.toString()
    return http.get<ShopGroupBriefView[]>(`/api/shop-groups${suffix ? `?${suffix}` : ''}`, true)
  }
}

export const scenarioApi = {
  /**
   * 建剧本（接口契约 §63.4）：可选 `coverUrl`（≤ 500，`null` = 用默认封面，§25 R3）。
   *
   * 为什么把可选参数**挂在末尾**而不是换成对象入参：既有调用点一处都没改（旧行为不变），
   * 而「多一个可选参」比「改造所有调用点」风险小得多。
   */
  create: (
    scenarioName: string,
    scenarioSummary?: string,
    worldviewId?: string | null,
    coverUrl?: string | null
  ) =>
    http.post<ScenarioView>('/api/scenarios', { scenarioName, scenarioSummary, worldviewId, coverUrl }),

  listMine: () => http.get<ScenarioView[]>('/api/scenarios/mine'),

  get: (scenarioId: string) => http.get<ScenarioView>(`/api/scenarios/${scenarioId}`),

  /**
   * 改剧本（接口契约 §63.4）：`coverUrl` **可选**——`null` / 不传 = **不改**该项
   * （后端 `UpdateScenarioRequest` 的 `null` 语义），传空串才是「清空自定义封面、回到默认图」（§25 R1）。
   *
   * ⚠️ 这个区别在页面上必须体现：`ImageUploadField` 的「使用默认图」发的是**空串**
   * （`emit('update:customValue', '')`），而不是不发这个字段——发 `null` 会被后端当成「不改」。
   */
  update: (
    scenarioId: string,
    body: { scenarioName?: string; scenarioSummary?: string; coverUrl?: string | null }
  ) =>
    http.put<ScenarioView>(`/api/scenarios/${scenarioId}`, body),

  publish: (scenarioId: string) => http.post<ScenarioView>(`/api/scenarios/${scenarioId}/publish`),
  unpublish: (scenarioId: string) => http.post<ScenarioView>(`/api/scenarios/${scenarioId}/unpublish`),
  archive: (scenarioId: string) => http.post<ScenarioView>(`/api/scenarios/${scenarioId}/archive`),
  unarchive: (scenarioId: string) => http.post<ScenarioView>(`/api/scenarios/${scenarioId}/unarchive`),

  transfer: (scenarioId: string, toUserId: string) =>
    http.post<ScenarioView>(`/api/scenarios/${scenarioId}/transfer`, { toUserId }),

  createChapter: (scenarioId: string, body: { chapterNo: number; chapterName: string; chapterContent?: string }) =>
    http.post<ChapterView>(`/api/scenarios/${scenarioId}/chapters`, body),

  listChapters: (scenarioId: string) => http.get<ChapterSummary[]>(`/api/scenarios/${scenarioId}/chapters`),

  /** 挂载 / 换挂 / 解挂世界观（`null` = 解挂）。已冻结（发布过）→ `40940`。契约 §42.4.2。 */
  setWorldview: (scenarioId: string, worldviewId: string | null) =>
    http.put<ScenarioView>(`/api/scenarios/${scenarioId}/worldview`, { worldviewId }),

  /** 草稿 → `LIVE`（实时）；已发布 / 已归档 → `SNAPSHOT`；未挂 → `NONE`。契约 §42.4.4。 */
  getWorldview: (scenarioId: string) =>
    http.get<ScenarioWorldviewView>(`/api/scenarios/${scenarioId}/worldview`),

  /**
   * 剧本的三份禁用清单（接口契约 **§69.3.1**）。
   *
   * 每条**带定义视图**（`targetName` / `creatorId` / `definitionStatus`）：列表页要显示名字，
   * 否则前端还得为每一行再打一次技能 / 天赋 / 物品详情接口（N+1，且名字缺失时没有兜底）。
   * 只读也要 `SHOP_OR_ADMIN`（剧本模块既有口径，玩家 `40300`）；不是剧本创建者 → `40302`。
   */
  forbidden: (scenarioId: string) =>
    http.get<ForbiddenView>(`/api/scenarios/${scenarioId}/forbidden`),

  /**
   * 「能加进清单」的**候选定义**（接口契约 **§69.3.2**）：后端已按候选范围过滤
   * （`creator_id` 为空 ∪ 创建者是管理员 ∪ 创建者与剧本创建者同组），且**只出启用中的定义**。
   *
   * 前端不重复实现这条过滤（第 82 条的唯一实现应在后端）：拿回来直接用，
   * 这样以后放宽 / 收紧口径只改一处。
   */
  forbiddenCandidates: (scenarioId: string, forbiddenType: ForbiddenType) =>
    http.get<ForbiddenEntryView[]>(
      `/api/scenarios/${scenarioId}/forbidden/candidates?forbiddenType=${forbiddenType}`
    ),

  /**
   * 保存三份禁用清单（接口契约 **§69.3.3**）：**整体替换**，`null` / 空数组都按「清空」。
   *
   * 前端一律发**完整的三份 id 清单**（不是增量）：与种族 / 职业自带清单的整体替换同一取法，
   * 也避免「先读后写」的差异计算在并发编辑时删掉对方刚加的项。
   *
   * 判序会按 `40400`（剧本不存在）→ `40302`（不是创建者）→ `40000`（id 空 / 重复）→
   * `40423` / `40422` / `40415`（逐 id 不存在）→ `40310`（候选范围不满足）依次取码；
   * 其中 `40310` / `40000` / `40302` 落到禁用清单区自己的错误位（不刷整页横幅）。
   *
   * ⚠️ 响应形状契约**未冻结**（§69.3.3 只钉了请求体与判序）→ 返回 `unknown`，
   * 页面保存后**重读** {@link forbidden} 拿回显（与 `raceApi.saveAbilities` 同一条做法：
   * 不猜回包）。
   */
  saveForbidden: (scenarioId: string, body: SaveForbiddenRequest) =>
    http.put<unknown>(`/api/scenarios/${scenarioId}/forbidden`, body)
}

/** 世界观：店家自建、逐个授权同组店家、剧本发布后按剧本冻结。 */
export const worldviewApi = {
  /** 建世界观（接口契约 §63.4）：可选 `coverUrl`（≤ 500），缺省 = 用默认封面（§25 R3）。 */
  create: (worldviewTitle: string, worldviewContent?: string, coverUrl?: string | null) =>
    http.post<WorldviewView>('/api/worldviews', { worldviewTitle, worldviewContent, coverUrl }),

  /** 我创建的世界观（含停用）。 */
  listMine: () => http.get<WorldviewView[]>('/api/worldviews'),

  /** 别人授权给我的世界观（有效授权）。 */
  listShared: () => http.get<WorldviewView[]>('/api/worldviews/shared'),

  /** 可挂载候选：我创建的 ∪ 被有效授权的，仅启用项（剧本表单下拉用）。 */
  attachable: () => http.get<WorldviewView[]>('/api/worldviews/attachable'),

  get: (worldviewId: string) => http.get<WorldviewView>(`/api/worldviews/${worldviewId}`),

  /**
   * 改世界观（接口契约 §63.4）：`coverUrl` 可选，`null` / 不传 = 不改；
   * 空串 = 清空自定义封面、回到默认图（与 {@link scenarioApi.update} 同一口径，§25 R1）。
   */
  update: (
    worldviewId: string,
    body: { worldviewTitle?: string; worldviewContent?: string; coverUrl?: string | null }
  ) => http.put<WorldviewView>(`/api/worldviews/${worldviewId}`, body),

  enable: (worldviewId: string) =>
    http.post<WorldviewView>(`/api/worldviews/${worldviewId}/enable`),

  disable: (worldviewId: string) =>
    http.post<WorldviewView>(`/api/worldviews/${worldviewId}/disable`),

  listShares: (worldviewId: string) =>
    http.get<WorldviewShareView[]>(`/api/worldviews/${worldviewId}/shares`),

  share: (worldviewId: string, toUserId: string) =>
    http.post<WorldviewShareView>(`/api/worldviews/${worldviewId}/shares`, { toUserId }),

  revoke: (worldviewId: string, shareId: string) =>
    http.post<WorldviewShareView>(`/api/worldviews/${worldviewId}/shares/${shareId}/revoke`),

  transfer: (worldviewId: string, toUserId: string) =>
    http.post<WorldviewView>(`/api/worldviews/${worldviewId}/transfer`, { toUserId }),

  /**
   * 管理员把世界观同步到自己的 AI 中心配置（仅 ADMIN；未配置 40000、AI 中心失败 50200/50201/50202）。
   * 返回更新后的世界观视图（含 aiCenterWorldviewId）。
   */
  syncAiCenter: (worldviewId: string) =>
    http.post<WorldviewView>(`/api/worldviews/${worldviewId}/sync-ai-center`)
}

/**
 * 内容创作 · 人格（仅店家 / 管理员；列表只看自己的，归属只看创建者本人）。
 */
export const personaApi = {
  list: (query: { keyword?: string; status?: string } = {}) => {
    const qs = new URLSearchParams()
    if (query.keyword && query.keyword.trim()) {
      qs.set('keyword', query.keyword.trim())
    }
    if (query.status) {
      qs.set('status', query.status)
    }
    const suffix = qs.toString()
    return http.get<PersonaView[]>(`/api/personas${suffix ? `?${suffix}` : ''}`)
  },
  get: (personaId: string) => http.get<PersonaView>(`/api/personas/${personaId}`),
  create: (body: CreatePersonaRequest) => http.post<PersonaView>('/api/personas', body),
  update: (personaId: string, body: UpdatePersonaRequest) =>
    http.put<PersonaView>(`/api/personas/${personaId}`, body),
  remove: (personaId: string) => http.delete<PersonaView>(`/api/personas/${personaId}`),
  enable: (personaId: string) => http.post<PersonaView>(`/api/personas/${personaId}/enable`),
  disable: (personaId: string) => http.post<PersonaView>(`/api/personas/${personaId}/disable`),
  /**
   * 创建者本人（店家 / 管理员）或 ADMIN 把人格同步到平台级 AI 中心连接（使用平台配置 Token）。
   * 所属世界观尚未同步时返回 40000 且不出站；成功返回更新后的 PersonaView（含 aiCenterPersonaId）。
   */
  syncAiCenter: (personaId: string) => http.post<PersonaView>(`/api/personas/${personaId}/sync-ai-center`)
}

/**
 * 平台级 AI 中心配置（全平台固定单行共用；GET 对 SHOP_OR_ADMIN 只返回四项视图，PUT 仅 ADMIN；响应永不包含 Token）。
 */
export const aiCenterConfigApi = {
  get: () => http.get<AiCenterConfigView>('/api/admin/ai-center-config'),
  update: (body: UpdateAiCenterConfigRequest) =>
    http.put<AiCenterConfigView>('/api/admin/ai-center-config', body)
}

export const chapterApi = {
  /** 建**独立章节**（Q-55）：先于剧本存在，之后用 `attach` 挂上去。 */
  createStandalone: (body: { chapterName: string; chapterContent?: string }) =>
    http.post<ChapterView>('/api/chapters', body),

  listMineStandalone: () => http.get<ChapterSummary[]>('/api/chapters/mine'),

  get: (chapterId: string) => http.get<ChapterView>(`/api/chapters/${chapterId}`),

  update: (chapterId: string, body: { chapterName?: string; chapterContent?: string }) =>
    http.put<ChapterView>(`/api/chapters/${chapterId}`, body),

  attach: (chapterId: string, scenarioId: string, chapterNo: number) =>
    http.post<ChapterView>(`/api/chapters/${chapterId}/attach`, { scenarioId, chapterNo }),

  detach: (chapterId: string) => http.post<ChapterView>(`/api/chapters/${chapterId}/detach`),

  publish: (chapterId: string) => http.post<ChapterView>(`/api/chapters/${chapterId}/publish`),
  unpublish: (chapterId: string) => http.post<ChapterView>(`/api/chapters/${chapterId}/unpublish`),

  transfer: (chapterId: string, toUserId: string) =>
    http.post<ChapterView>(`/api/chapters/${chapterId}/transfer`, { toUserId })
}

export const shelfApi = {
  create: (bookshelfName: string) => http.post<BookshelfView>('/api/bookshelves', { bookshelfName }),
  listMine: () => http.get<BookshelfView[]>('/api/bookshelves/mine'),
  get: (bookshelfId: string) => http.get<BookshelfDetailView>(`/api/bookshelves/${bookshelfId}`),
  update: (bookshelfId: string, bookshelfName: string) =>
    http.put<BookshelfView>(`/api/bookshelves/${bookshelfId}`, { bookshelfName }),
  enable: (bookshelfId: string) => http.post<BookshelfView>(`/api/bookshelves/${bookshelfId}/enable`),
  disable: (bookshelfId: string) => http.post<BookshelfView>(`/api/bookshelves/${bookshelfId}/disable`),

  shelve: (bookshelfId: string, scenarioId: string) =>
    http.post<unknown>(`/api/bookshelves/${bookshelfId}/scenarios`, { scenarioId }),

  delist: (bookshelfId: string, scenarioId: string) =>
    http.post<unknown>(`/api/bookshelves/${bookshelfId}/scenarios/${scenarioId}/delist`),

  /** 能上架的 = 自己创作的 ∪ 别人分享给我的（校验第 3 条）。 */
  shelvable: () => http.get<ShelvableScenarioView[]>('/api/shelvable-scenarios')
}

export const shareApi = {
  create: (scenarioId: string, toUserId: string) =>
    http.post<ShareView>(`/api/scenarios/${scenarioId}/shares`, { toUserId }),

  list: (scenarioId: string) => http.get<ShareView[]>(`/api/scenarios/${scenarioId}/shares`),

  revoke: (scenarioId: string, shareId: string) =>
    http.post<ShareView>(`/api/scenarios/${scenarioId}/shares/${shareId}/revoke`),

  /** 别人分享给我的。 */
  mine: () => http.get<SharedToMeView[]>('/api/shares/mine')
}

export const npcApi = {
  /**
   * 建卡（契约 §5 + **§25.2**）。请求体里有**可选的数值字段**（等级 + 五项属性）——
   * **不填就一个字都不传**，旧请求行为不变（`40010` 只在填了数值时才可能出现）。
   *
   * 五项属性由服务端校验「同给同省 + 每项 ≥ 种族值 + `Σ(属性−种族值) = 10`」；
   * 上限与资源点当前值**由服务端推导**，请求体里根本没有这些字段。
   */
  create: (body: NpcCharacterCreateRequest) => http.post<NpcCharacterView>('/api/npc-characters', body),

  listMine: () => http.get<NpcCharacterView[]>('/api/npc-characters'),

  /**
   * **固定物建筑卡池**（D164 / 契约 §134）：我名下**已启用**的固定物建筑卡。
   *
   * 战役里「任意引入」这类卡，下拉的来源就是它——草稿态不出现在这里（拉卡要求「已启用」）。
   */
  listFixedBuildingPool: () => http.get<NpcCharacterView[]>('/api/npc-characters/fixed-buildings'),

  get: (characterId: string) => http.get<NpcCharacterView>(`/api/npc-characters/${characterId}`),

  /**
   * 改卡（契约 §5.1 + **§88.1** 批次 95）：身份类字段与 **7 个可选数值字段**都走这一个端点。
   *
   * **只改非空项**：没传的字段保持原样。数值编辑（等级 / 职业等级 / 五项属性）的校验与
   * 派生重算（三项上限重算并回满）全在服务端；页面只做同口径预检。
   */
  update: (characterId: string, body: UpdateNpcCharacterRequest) =>
    http.put<NpcCharacterView>(`/api/npc-characters/${characterId}`, body),

  enable: (characterId: string) => http.post<NpcCharacterView>(`/api/npc-characters/${characterId}/enable`),
  disable: (characterId: string) => http.post<NpcCharacterView>(`/api/npc-characters/${characterId}/disable`),

  transfer: (characterId: string, toUserId: string) =>
    http.post<NpcCharacterView>(`/api/npc-characters/${characterId}/transfer`, { toUserId }),

  /** 契约 §43：被授权给我复制的 NPC（授权 ACTIVE）。 */
  listCopyable: () => http.get<CopyableNpcView[]>('/api/copyable-npc-characters'),

  /** 卡主授权给同组店家（一次性；重复授权复用同一行并置回 `ACTIVE`）。 */
  share: (characterId: string, toUserId: string) =>
    http.post<CharacterShareView>(`/api/npc-characters/${characterId}/shares`, { toUserId }),

  listShares: (characterId: string) =>
    http.get<CharacterShareView[]>(`/api/npc-characters/${characterId}/shares`),

  revokeShare: (characterId: string, shareId: string) =>
    http.post<CharacterShareView>(`/api/npc-characters/${characterId}/shares/${shareId}/revoke`),

  abandonShare: (characterId: string, shareId: string) =>
    http.post<CharacterShareView>(`/api/npc-characters/${characterId}/shares/${shareId}/abandon`),

  /** 卡主自复制不占授权；被授权者复制成功后该授权置 `USED`。 */
  copy: (characterId: string) =>
    http.post<NpcCharacterView>(`/api/npc-characters/${characterId}/copy`)
}

/**
 * 种族数值（契约 **§25.5**，接口数 84 → 86）。
 *
 * **干什么用**：店家建 NPC 时要显示「种族值 / 已分配 X 点 / 剩余 Y 点」，缺了它算不出来；
 * **批次 87 / D109 起管理员还能在「基础数据维护 → 种族」页签直接改五项**
 * （此前契约 §25.9 写「种族数值界面不做」，本批已翻状态，界面消费方在本文件落地）。
 *
 * ⚠️ 写那侧的**整体替换**语义见后端 `RaceAttrDtos.ReplaceRaceAttrRequest`：
 * 五项原样上送、缺省 / `null` 写 `NULL` = 未配置（读口按 0 读），负数 → `40000`。
 */
export const raceAttrApi = {
  /** **登录即可**（店家建卡要用）。无行或 NULL 的项返回 `null`，调用方按 0 读。 */
  list: () => http.get<RaceAttrView[]>('/api/race-attrs'),

  /**
   * **整体替换**该种族的五项（**仅管理员**；非管理员 `40300`、负数 `40000`、种族不存在 `40400`）。
   *
   * 清空某项 = 显式上送 `null`（不要靠「字段缺省」表达清空，避免前后端对缺省读法出现两个真源）。
   */
  replace: (raceId: string, body: ReplaceRaceAttrsRequest) =>
    http.put<RaceAttrView>(`/api/race-attrs/${raceId}`, body)
}

/**
 * 种族 / 职业**定义**（契约 **§27.2**；§35.4 / D30 补管理员写入口；
 * §36.3 / D44-a 补**自带能力清单**读写）。别和上面的
 * `raceAttrApi` 混：`raceAttrApi` 是种族**值**（五项属性修正），这里是种族 / 职业的**名称 / 说明 / 启停状态**
 * 以及**自带天赋 / 技能清单**。
 *
 * 读：登录即可，列表**默认只返回启用项**（§27.1）——正好是建卡下拉要的；{@link listDisabled} 给管理员
 * 维护页看停用项（`?status=DISABLED`，非管理员传 → `40300`）。
 * 写：**仅管理员**（非管理员 → `40300`）；启停走独立端点（幂等），`PUT` **不收 `status`**。
 */
export const raceApi = {
  list: () => http.get<RaceView[]>('/api/races'),

  /** 管理员维护页用：**停用**的种族列表（`?status=DISABLED`，只有管理员能传）。 */
  listDisabled: () => http.get<RaceView[]>('/api/races?status=DISABLED'),

  /** 详情：**任意状态**都可读；不存在 → `40417`。 */
  get: (raceId: string) => http.get<RaceView>(`/api/races/${raceId}`),

  /** 管理员新建（`raceId` 服务端生成，默认启用）。名称空 / 超长 → `40000`。 */
  create: (body: RaceUpsertRequest) => http.post<RaceView>('/api/races', body),

  /** 管理员改名称 / 说明（**整体替换**，**不含状态**）；不存在 → `40417`。 */
  update: (raceId: string, body: RaceUpsertRequest) => http.put<RaceView>(`/api/races/${raceId}`, body),

  /** 启用（**幂等**：已启用再调仍 200）。 */
  enable: (raceId: string) => http.post<RaceView>(`/api/races/${raceId}/enable`),

  /** 停用（**幂等**）。停用后立刻从建卡下拉消失；再启用立刻恢复。 */
  disable: (raceId: string) => http.post<RaceView>(`/api/races/${raceId}/disable`),

  /**
   * 该种族**自带能力清单**（契约 §36.3：登录可读）。只含清单行 `status = ENABLED` 的项；
   * **定义本身可能已停用**，按定义原状态返回。种族不存在 → `40417`。
   */
  abilities: (raceId: string) => http.get<RaceAbilitiesView>(`/api/races/${raceId}/abilities`),

  /**
   * **整体替换**自带能力清单（管理员）：`{talentIds, skillIds}`，两列都可空、`[]` = 清空；
   * 不在新列表里的已有行置 `DISABLED`（不删行，§36.3 写入语义）。种族不存在 → `40417`。
   *
   * 响应形状契约未冻结 → 返回 `unknown`；页面**保存后重读** {@link abilities} 拿回显（不猜回包）。
   */
  updateAbilities: (raceId: string, body: { talentIds: string[]; skillIds: string[] }) =>
    http.put<unknown>(`/api/races/${raceId}/abilities`, body)
}

/**
 * 职业定义（契约 §27.2），与 {@link raceApi} 一一对应；不存在 → `40418`。
 * 此后起 `ProfessionView` 多 `skillSlotLimit`（0~99，0 = 不能装配技能，空按 3 读），见 {@link ProfessionView}。
 */
export const professionApi = {
  list: () => http.get<ProfessionView[]>('/api/professions'),

  /** 管理员维护页用：**停用**的职业列表（`?status=DISABLED`，只有管理员能传）。 */
  listDisabled: () => http.get<ProfessionView[]>('/api/professions?status=DISABLED'),

  get: (professionId: string) => http.get<ProfessionView>(`/api/professions/${professionId}`),

  create: (body: ProfessionUpsertRequest) => http.post<ProfessionView>('/api/professions', body),

  update: (professionId: string, body: ProfessionUpsertRequest) =>
    http.put<ProfessionView>(`/api/professions/${professionId}`, body),

  enable: (professionId: string) => http.post<ProfessionView>(`/api/professions/${professionId}/enable`),

  disable: (professionId: string) => http.post<ProfessionView>(`/api/professions/${professionId}/disable`),

  /** 该职业**自带能力清单**（契约 §36.3），语义与 {@link raceApi.abilities} 一致；职业不存在 → `40418`。 */
  abilities: (professionId: string) =>
    http.get<ProfessionAbilitiesView>(`/api/professions/${professionId}/abilities`),

  /** **整体替换**职业自带能力清单（管理员）；语义与 {@link raceApi.updateAbilities} 一致。 */
  updateAbilities: (professionId: string, body: { talentIds: string[]; skillIds: string[] }) =>
    http.put<unknown>(`/api/professions/${professionId}/abilities`, body)
}

/**
 * 天赋定义（契约 **§36.3**，-a；写权限 **§68.3** 放开给店家）。
 *
 * 权限（§68.3 起，与物品定义 §53.3 同形）：
 * - 读：`isAuthenticated()`，但**列表 / 详情按组过滤**（§68.4：管理员全部；店家 = 自己 ∪ 历史 ∪ 同组店家；
 *   玩家 = 历史 ∪ 本组店家）——范围外按「不可见即 404」回 `40422`；
 * - 写：`SHOP_OR_ADMIN`。新建时 `creator_id` 由服务端按令牌填（**请求体里没有这一项**）；
 *   改 / 启停要求 `creator_id = 调用者`（管理员放行），否则 `40302`；
 * - `?status=DISABLED` 由「仅管理员」放宽到 `SHOP_OR_ADMIN`（**玩家仍 `40300`**）。
 *
 * 口径（照抄 §36.3 / §36.4，别在页面里另解释）：
 * - 列表默认只出**启用**项；{@link listDisabled} 给维护页看停用项；
 * - 新建恒 `status = ENABLED`；`PUT` **整体替换**（缺少的可空字段 = 清空、`effects` 不传 = 清空）；
 * - **不收 `status`**（启停走 {@link enable} / {@link disable}，幂等）；**没有删除**（§36.1）；
 * - 效果写 `T_ATTR_VALUE`（`owner_type = TALENT`，属性取字典 `CHAR_ATTR`），本批只存不算；
 * - 契约 **§52.5**：`SaveTalentRequest` / `TalentView` 多可选 `firstStrike`（0/1，缺省 0，非 0/1 → `40000`）；
 * - 契约 **§68.2**：`TalentView` 多 `creatorId`（按列顺序在 `talentId` 之后）；请求体**不变**。
 *
 * 错误码：`40422` 天赋不存在 / 不可见 / `40302` 改了别人建的 / `40000` 字段不合法。
 */
export const talentApi = {
  list: () => http.get<TalentView[]>('/api/talents'),

  /** 维护页用：**停用**的天赋列表（`?status=DISABLED`；店家 / 管理员可传 → 否则 `40300`）。 */
  listDisabled: () => http.get<TalentView[]>('/api/talents?status=DISABLED'),

  /** 详情：任意状态可读（但按 §68.4 的可见范围，范围外 `40422`）；响应带 `effects`。 */
  get: (talentId: string) => http.get<TalentView>(`/api/talents/${talentId}`),

  /** 建天赋（店家 / 管理员）：`creator_id` 由服务端按令牌填，**请求体里传了也不生效**（§68.3）。 */
  create: (body: SaveTalentRequest) => http.post<TalentView>('/api/talents', body),

  /** 改天赋：店家只能改自己建的（否则 `40302`）；管理员不受限；`creatorId = null` 的历史项店家改 → `40302`。 */
  update: (talentId: string, body: SaveTalentRequest) =>
    http.put<TalentView>(`/api/talents/${talentId}`, body),

  /** 启用（**幂等**）；归属判定同 {@link update}。 */
  enable: (talentId: string) => http.post<TalentView>(`/api/talents/${talentId}/enable`),

  /** 停用（**幂等**；归属判定同 {@link update}）。停用只挡「新授予 / 新写入」，历史行不重写（§36.6）。 */
  disable: (talentId: string) => http.post<TalentView>(`/api/talents/${talentId}/disable`),

  /**
   * **把天赋发放给玩家**（契约 **§100.2**，批次 108）：SHOP_OR_ADMIN（玩家 → 40300）。
   *
   * 落点 = 玩家的「我已拥有」清单（每人一张 status = PENDING、trade_id 空的**凭据**），
   * **不直接装到角色卡**（§100.1 q1 = A）；玩家随后用 {@link abilityGrantApi.grant} 自己授予到卡（§98.2）。
   * playerIds 去重后 1~200（否则 40000）；**店家只能发给同组玩家**（40308），管理员不限；
   * 目标玩家已有该能力的凭据（PENDING / GRANTED 任意状态）→ **跳过**（reason = ALREADY_OWNED），
   * 其余照发，回执见 {@link GrantToPlayersView}。发放**不扣货币、不写交易、不写操作日志**（§100.8）。
   */
  grant: (talentId: string, playerIds: string[]) =>
    http.post<GrantToPlayersView>(`/api/talents/${talentId}/grant`, { playerIds } satisfies GrantToPlayersRequest)
}

/**
 * 技能定义（契约 **§36.3**，-a），与 {@link talentApi} 一一对应；权限与错误码同形
 * （`40423` 技能不存在 / 不可见 / `40302` / `40000`）。
 *
 * 消耗改为**多条明细** `costs`（契约 §39.6：类型取字典 `SKILL_COST_TYPE`、数量 1~999、`ITEM` 行
 * 再指定具体物品 / 物品类型二选一）；无消耗 = 空数组。另有 `costDesc`（≤ 500）。
 * 契约 **§52.5**：`SaveSkillRequest` / `SkillView` 多可选 `firstStrike`（0/1，缺省 0）。
 * 契约 **§68.2**：`SkillView` 多 `creatorId`（列序在 `skillId` 之后）；请求体**不变**。
 */
export const skillApi = {
  list: () => http.get<SkillView[]>('/api/skills'),

  /** 维护页用：**停用**的技能列表（`?status=DISABLED`；店家 / 管理员可传 → 否则 `40300`）。 */
  listDisabled: () => http.get<SkillView[]>('/api/skills?status=DISABLED'),

  /** 详情：任意状态可读（但按 §68.4 的可见范围，范围外 `40423`）；响应带 `effects`。 */
  get: (skillId: string) => http.get<SkillView>(`/api/skills/${skillId}`),

  /** 建技能（店家 / 管理员）：`creator_id` 由服务端按令牌填（§68.3）。 */
  create: (body: SaveSkillRequest) => http.post<SkillView>('/api/skills', body),

  update: (skillId: string, body: SaveSkillRequest) => http.put<SkillView>(`/api/skills/${skillId}`, body),

  enable: (skillId: string) => http.post<SkillView>(`/api/skills/${skillId}/enable`),

  disable: (skillId: string) => http.post<SkillView>(`/api/skills/${skillId}/disable`),

  /**
   * **把技能发放给玩家**（契约 **§100.2**，批次 108）：与 {@link talentApi.grant} 逐项同形，
   * 只换路径前缀（/api/skills/{skillId}/grant）。
   *
   * SHOP_OR_ADMIN（玩家 → 40300）；落点 = 玩家的「我已拥有」清单（一张 PENDING 凭据），
   * **不直接装到角色卡**（§100.1 q1 = A）；店家只能发给同组玩家（40308），管理员不限；
   * 已有该能力凭据的玩家跳过（ALREADY_OWNED），其余照发；不扣货币 / 不写交易 / 不写操作日志（§100.8）。
   */
  grant: (skillId: string, playerIds: string[]) =>
    http.post<GrantToPlayersView>(`/api/skills/${skillId}/grant`, { playerIds } satisfies GrantToPlayersRequest)
}

// ---------- 技能 / 天赋定价（契约 §68.6）----------
//
// 两张价格表**完全同构**（唯一键 `(shop_id, 定义 id, currency_item_id)`），所以两个 api 常量也同形，
// 只换路径前缀。**定价权 = 定义写权**：店家只能给自己创建的技能 / 天赋定价（否则 `40302`），管理员不限。
//
// 口径（照抄 §68.6，别在页面里另解释）：
// - `list` 返回**全部**价格行（含 `DISABLED`），`updated_at` 倒序——维护页要能看到下架行；
// - `upsert` 是 **PUT**（改价即覆盖，无历史版本），并顺带置 `ENABLED`（重新上架复用同一行）；
// - `enable` / `disable` **幂等**；价格行不存在（或不属于这个定义）→ `40431`；
// - `price` 1..999999（`40000`）；货币物品必须存在、启用、`is_currency = 1`（`40415` / `40000`）。

/** 技能定价（契约 **§68.6**）。路径前缀 `/api/skills/{skillId}/prices`。 */
export const skillPriceApi = {
  /** 该技能的**全部**价格行（含下架），`updatedAt` 倒序；技能不存在 → `40423`。 */
  list: (skillId: string) => http.get<AbilityPriceView[]>(`/api/skills/${skillId}/prices`),

  /** upsert `{ price }` 并置 `ENABLED`（唯一键保证「再上架复用同一行」）。 */
  upsert: (skillId: string, currencyItemId: string, price: number) =>
    http.put<AbilityPriceView>(`/api/skills/${skillId}/prices/${currencyItemId}`, { price }),

  /** 上架（幂等）：行不存在 → `40431`。 */
  enable: (skillId: string, currencyItemId: string) =>
    http.post<AbilityPriceView>(`/api/skills/${skillId}/prices/${currencyItemId}/enable`),

  /** 下架（幂等）：行不存在 → `40431`。**不物理删除**，`status = DISABLED`（§68.6）。 */
  disable: (skillId: string, currencyItemId: string) =>
    http.post<AbilityPriceView>(`/api/skills/${skillId}/prices/${currencyItemId}/disable`)
}

/** 天赋定价（契约 **§68.6**）：与 {@link skillPriceApi} 逐项同形，路径前缀换 `/api/talents`。 */
export const talentPriceApi = {
  list: (talentId: string) => http.get<AbilityPriceView[]>(`/api/talents/${talentId}/prices`),

  upsert: (talentId: string, currencyItemId: string, price: number) =>
    http.put<AbilityPriceView>(`/api/talents/${talentId}/prices/${currencyItemId}`, { price }),

  enable: (talentId: string, currencyItemId: string) =>
    http.post<AbilityPriceView>(`/api/talents/${talentId}/prices/${currencyItemId}/enable`),

  disable: (talentId: string, currencyItemId: string) =>
    http.post<AbilityPriceView>(`/api/talents/${talentId}/prices/${currencyItemId}/disable`)
}

/**
 * 技能天赋商城（玩家侧，契约 **§68.7**）：两个端点都是 `hasRole('PLAYER')`。
 *
 * **购买不判组闸**（§68.5）：买来的只是「待授予」凭据，越权在**授予**时按卡主组拒绝。
 * 购买判序（顺序本身是判据，前端只做同一套的「点不出必然失败」那一层）：
 * 定义可见且启用 → 本组最低价存在（否则 `40000`「未定价」）→ 货币物品合法（`40415` / `40000`）
 * → 仓库货币够（`40927`）→ 同事务扣货币 + 写交易 + 建 `PENDING` 待授予行。
 */
export const abilityShopApi = {
  /** 本组可买的技能与天赋 + 各货币最低价（只含启用定义 / 启用价格行；无价不出现）。 */
  prices: () => http.get<AbilityShopItemView[]>('/api/ability-shop/prices'),

  /** 购买（本批数量恒 1）：返回 `{ tradeId, grantId, ... }`，凭据落「我已拥有」。 */
  buy: (body: { abilityType: string; abilityId: string; currencyItemId: string }) =>
    http.post<BuyAbilityResponse>('/api/ability-shop/buy', body)
}

/**
 * 「我已拥有」清单（玩家侧，契约 **§68.7**；批次 106 / **§98.2** 起由「我的待授予」改名）：`hasRole('PLAYER')`。
 *
 * - `list` 缺省返回全部，`?status=PENDING|GRANTED` 可筛（旧调用不破，语义按新口径）；`created_at` 倒序；
 * - **新语义**：`PENDING` = 还没授予过任何卡；`GRANTED` = **已至少授予过一张卡**，但**仍可继续授予别的卡**；
 * - `grant` 把一条凭据授予到自己名下的一张卡（**可反复调**，每次换一张卡）：
 *   行不属于本人 → `40430`；目标卡不是自己名下的 → `40406` / `40302`；定义已停用 → `40000`；
 *   **组闸**（用卡主的组）→ `40308`；**这张卡已拥有该能力** → `40934`。
 *   `40954` 自批次 106 起**不再抛出**（枚举保留、仅为历史兼容）。
 */
export const abilityGrantApi = {
  list: (status?: string) =>
    http.get<AbilityGrantView[]>(`/api/ability-grants${status ? `?status=${status}` : ''}`),

  /**
   * 授予到卡（`characterId` 必须是自己的卡）：成功后本行置 `GRANTED` 并记**最近一次**的
   * `grantedCharacterId` / `grantedAt`；**同一行可以继续授予其它卡**（§98.2）。
   */
  grant: (grantId: string, characterId: string) =>
    http.post<AbilityGrantView>(`/api/ability-grants/${grantId}/grant`, { characterId })
}

/**
 * 玩家角色卡（契约 §14.2）。
 *
 * **与 `npcApi` 分开**：`/api/npc-characters` 是**店家专属**（读也已收紧为 `SHOP_OR_ADMIN`），
 * 而 `/api/characters` 登录即可、只能操作**自己的**卡；`characterKind` 由后端强制 `PLAYER`，
 * 请求体里没有 `characterKind` / `userId` 这两项。
 */
export const characterApi = {
  /**
   * 建玩家卡（契约 §14.2 + **§28.2 / D35**）。请求体身份字段之外多了**可选数值字段**
   * （等级 + 五项属性），校验与 NPC 建卡同一条（§25.2）：五项同给同省、每项 ≥ 种族值、`Σ−种族值 = 10`；
   * 不填就一个字都不传（数值字段仍 `null`，旧请求行为不变）。
   */
  create: (body: PlayerCharacterCreateRequest) => http.post<PlayerCharacterView>('/api/characters', body),

  listMine: () => http.get<PlayerCharacterView[]>('/api/characters/mine'),
  get: (characterId: string) => http.get<PlayerCharacterView>(`/api/characters/${characterId}`),

  /**
   * **角色卡有效属性**（契约 **§40.3** `EffectiveAttrsView`）：
   * 基础五项 ＋ 天赋（`EFFECTIVE` 行）＋ 已装配**被动**技能 ＋ 已装备物品，**不受属性上限约束**；
   * 主动技能装配**不并入**（其效果走战斗内施放增益），**不含本场战斗增益**（§40.4 第 6/7 条）。
   *
   * 只读、无副作用；卡主，或该角色**未结束战役**（`PREPARING` / `ONGOING`）的店家可读；
   * 其它人（含非归属管理员）→ `40302`，角色不可见 → `40406`（复用 `CharacterUseAccess`，§40.3）。
   *
   * 路径是 `/api/characters/...`：**NPC 卡与玩家卡同一套**（与 `characterAbilityApi` 同口径，
   * NPC 卡主 = 店家），所以放在这里而不是 `npcApi` 里。
   *
   * （批次 138 / D161 续，契约 §130.5 展示口径）可选第二参 `campaignCharacterId` = **本战役角色行 ID**：
   * 传了就按该战役的**镜像副本**取数（NPC 卡在战役内会变的那份），不传 = 旧行为（实际卡）；
   * 参数由 {@link withCampaignCharacterId} 拼查询串，返回形状不变。
   * **只有战役内的 NPC 卡才该传**（玩家卡 / 战役外一律不传，读实际卡）。
   */
  effectiveAttrs: (characterId: string, campaignCharacterId?: string | null) =>
    http.get<EffectiveAttrsView>(
      withCampaignCharacterId(`/api/characters/${characterId}/effective-attrs`, campaignCharacterId)
    ),

  update: (
    characterId: string,
    body: {
      characterName?: string
      gender?: string
      raceId?: string
      professionId?: string
      portraitUrl?: string
      background?: string
    }
  ) => http.put<PlayerCharacterView>(`/api/characters/${characterId}`, body),

  enable: (characterId: string) => http.post<PlayerCharacterView>(`/api/characters/${characterId}/enable`),
  disable: (characterId: string) => http.post<PlayerCharacterView>(`/api/characters/${characterId}/disable`),

  /** **只能转给另一个玩家账号**：转给店家 / 管理员 / 自己都会被后端拒 `40000`。 */
  transfer: (characterId: string, toUserId: string) =>
    http.post<PlayerCharacterView>(`/api/characters/${characterId}/transfer`, { toUserId }),

  // ---------- （契约 §98.1 / 批次 106）：**战役外**手动升级 + 属性点加点 ----------
  //
  // 与战役桌面的两个端点（{@link campaignCharacterApi.levelUp} / .allocateAttrs，§81）
  // **规则完全同一份实现**（后端都调 `CharacterProgressService`），差别只有三处：
  // 路径不带 `campaignId`、作用在**实际角色卡**上、操作日志 `target_type = CHARACTER`。
  //
  // 判序（顺序本身是判据，前端只做「点不出必然失败的操作」这一层）：
  // 卡不存在 / 不是 PLAYER → `40406` → 不是卡主 → `40302` →
  // 卡在未结束战役里 ACTIVE → `40960`（此时前端已按 `campaignLocked` 禁用按钮）→ 执行。

  /**
   * **战役外手动升级**（契约 **§98.1**；与 §81.1 同一套规则）：
   * 点一次 = 每条轨（角色 / 职业）各自 +1 级（各自满足门槛才升，两轨独立、互不否决）；
   * 经验**不扣减**；角色轨升级 → 未分配属性点 +5。
   *
   * 两轨都不可升 → `40958`；卡在战役中 → `40960`。
   * 返回 {@link CharacterProgressView}（两轨前后等级 + 属性点 + 三项上限）。
   */
  levelUp: (characterId: string) =>
    http.post<CharacterProgressView>(`/api/characters/${characterId}/level-up`),

  /**
   * **战役外属性点加点**（契约 **§98.1**；body 与 §81.2 **逐字同形**）：
   * 五项增量，每项 **≥ 1 的整数**、至少给一项（全空 / 0 / 负数 / 非整数 → `40000`，
   * 五项未初始化 → `40000`）；加后任一项超上限（等级 × 10）→ `40000`（文案点名上限）；
   * 合计超过未分配属性点 → `40959`。**只增不减**。
   *
   * 返回 {@link CharacterProgressView}（五项前后值 + 属性点前后值 + 三项上限）。
   */
  allocateAttrs: (characterId: string, deltas: AttributeDeltas) =>
    http.post<CharacterProgressView>(`/api/characters/${characterId}/attributes`, deltas)
}

/**
 * 选人（契约 §14.5）：玩家转让自己的卡、店家拉人，共用这一个下拉。
 * **登录即可**；`keyword` 必须 ≥ 2 字（否则 `40000`），最多返回 20 条。
 */
export const playerApi = {
  search: (keyword: string) => http.get<PlayerBriefView[]>(`/api/players?keyword=${encodeURIComponent(keyword)}`)
}

/**
 * 开团（契约 §14.3）。同一个对象里既有店家侧（`SHOP_OR_ADMIN`）也有玩家侧（登录即可、限自己参加的）——
 * 权限由后端按端点判定，前端按角色决定要不要渲染入口。
 */
export const campaignApi = {
  // ---------- 店家侧：战役管理 ----------
  create: (body: {
    campaignName: string
    scenarioId: string
    summary?: string
    playerLimit?: number
    startDate?: string
    endDate?: string
  }) => http.post<CampaignView>('/api/campaigns', body),

  /** **只返回未结束的**（筹备中 / 进行中）；已完结 / 已取消走 `history`。 */
  listMine: () => http.get<CampaignView[]>('/api/campaigns/mine'),

  /** **历史战役**（含出勤概况）。 */
  history: () => http.get<CampaignHistoryView[]>('/api/campaigns/history'),

  get: (campaignId: string) => http.get<CampaignView>(`/api/campaigns/${campaignId}`),

  /**
   * **战役世界观 · 只读 · 剧本发布快照**（批次 159 / 契约 §149.5）：
   * `GET /api/campaigns/{campaignId}/worldview` → `ApiResponse<CampaignWorldviewView>`。
   *
   * 数据源只有 `T_SCENARIO_WORLDVIEW_SNAPSHOT`（不回查实际世界观）；剧本发布时没有冻结世界观 → **`data = null`**（不是 404）。
   * 权限 = 战役可见者（店家 / 管理员 / 本战役成员；他人 `40411`）。前端只读展示，没有任何编辑入口。
   */
  worldview: (campaignId: string) =>
    http.get<CampaignWorldviewView | null>(`/api/campaigns/${campaignId}/worldview`),

  /**
   * **战役桌面聚合**（契约 **§54.5**）：
   * 地图 + 格子 + 落位 + 全部角色位置与状态 + 进行中战斗（含当前行动者）。
   *
   * 权限（§54.4）：**战役店家 / 在团玩家**可见；其它人按既有可见性 `40411` / `40302`。
   * 一条纪律：**派生字段由服务端拼好**，前端不要再调 `maps/{id}/cells`、`characters` 这些
   * 去自己 join（那会把一个请求变成 N 个，且两处口径容易分叉）。
   *
   * （契约 §82 / 批次 85 D107）：`chapterNo` **可选**——
   * **不传 = 跟随当前回合行动者所在地图**（行动者为空 / 没位置 / 图不可用 → 回退当前进度章节）；
   * 传了就只看那一章（合法范围 `1..currentChapterNo`，越界 / 未来章节由后端回 `40952`），
   * 这是**手动查看**（`mapSource = CHAPTER`），不改变战役层动作的判定地图。
   * 响应末尾带 `chapterNo`（**本次展示的地图所在章节**，可能早于进度章节）、`chapters[]`（可切换清单）
   * 与 `mapSource`（`ACTOR` / `ACTOR_FALLBACK` / `CHAPTER`）。
   */
  board: (campaignId: string, chapterNo?: number | null, fogPreview?: boolean) => {
    const params = new URLSearchParams()
    if (chapterNo !== undefined && chapterNo !== null) {
      params.set('chapterNo', String(chapterNo))
    }
    // （批次 161 / 契约 §151）店家的「雾预览」：只看渲染视角，不改任何判定。
    if (fogPreview) {
      params.set('fogPreview', 'true')
    }
    const query = params.toString()
    return http.get<CampaignBoardView>(
      `/api/campaigns/${campaignId}/board${query ? `?${query}` : ''}`
    )
  },

  /**
   * **写入探索记忆**（批次 148 / 契约 §140.4）：`POST /api/campaigns/{campaignId}/vision/explore`。
   *
   * 幂等：只插入「本次可见但记忆里没有」的格。玩家每次 `loadBoard()` 成功后调一次；
   * 主持人调用返回 `newlyExplored = 0` 且不写库。失败不阻断桌面。
   */
  exploreVision: (campaignId: string, mapId: string) =>
    http.post<CampaignVisionExploreView>(`/api/campaigns/${campaignId}/vision/explore`, { mapId }),

  /**
   * **主持人结算战役级行动顺序**（契约 §2.1）：`POST /api/campaigns/{id}/initiative`。
   *
   * 为什么需要这个入口：现行唯一写 `turn_order` 的路径是「建战斗 → 结算先手」，
   * 没打过仗的战役就永远停在「行动顺序未排 / 谁都能动」的兜底状态（待办 D85）。
   * 这个端点让主持人**不建战斗**也能把全场顺序排出来；本批不改那条兜底。
   *
   * 可重复调用：每次重算并覆盖 `turn_order`（与战斗 `resolveInitiative` 同一契约推定）。
   * 权限只有本战役店家 / 管理员（`40302` / `40300`），战役必须 `ONGOING`、且本战役有在用的角色卡（`40902`）。
   */
  settleInitiative: (campaignId: string) =>
    http.post<CampaignInitiativeView>(`/api/campaigns/${campaignId}/initiative`),

  /**
   * **主持人推进章节**（契约 §64.3）：`PUT /api/campaigns/{id}/current-chapter`。
   *
   * 不结束场次也能把进度往前推；**只能往前**（反了 `40951`，相等幂等成功）。
   * 权限只有本战役店家 / 管理员（`40302` / `40300`），战役必须 `ONGOING`。
   */
  putCurrentChapter: (campaignId: string, chapterNo: number) =>
    http.put<{ campaignId: string; currentChapterNo: number }>(
      `/api/campaigns/${campaignId}/current-chapter`,
      { chapterNo }
    ),

  /**
   * **主持人换章落位**（契约 §64.4）：`POST /api/campaigns/{id}/actions/transfer-chapter`。
   *
   * 把一个角色从别的地图搬到目标章节地图的指定格，并**写一条 `END_TURN`**（该角色本回合结束）。
   * 前置：是它的回合、本回合没执行过别的行动、目标章已推进到、目标格可通行且没人。
   */
  transferChapter: (
    campaignId: string,
    body: { actorCampaignCharacterId: string; chapterNo: number; rowNo: number; colNo: number }
  ) =>
    http.post<{
      campaignCharacterId: string
      chapterNo: number
      rowNo: number
      colNo: number
      roundNo: number | null
      nextActorCampaignCharacterId: string | null
    }>(`/api/campaigns/${campaignId}/actions/transfer-chapter`, body),

  /**
   * **主持人「新角色落位」**（批次 153 / 契约 §144.2）：
   * `POST /api/campaigns/{id}/actions/place-character`。
   *
   * 只收**还没有地图位置**的角色（已经落位过 → `40971`）；不消耗回合、不扣体力；
   * 参与行动排序从**下一个回合**开始（响应里的 `participatesFromRoundNo`）。
   */
  placeCharacter: (
    campaignId: string,
    body: { campaignCharacterId: string; chapterNo: number; rowNo: number; colNo: number }
  ) =>
    http.post<PlaceCampaignCharacterView>(
      `/api/campaigns/${campaignId}/actions/place-character`,
      body
    ),

  /**
   * **主持人「发放物品」**（D183 / 契约 §158）：`POST /api/campaigns/{campaignId}/actions/grant-item`。
   *
   * 与玩家「赠予物品」（`GIVE_ITEM` 行动）是两条独立路径：这里是店家把**物品定义**直接发到
   * 本战役某张在用角色卡的背包（可走镜像副本），不经行动者、不消耗回合。
   * 权限 `SHOP_OR_ADMIN`；战役终态 `40902`、角色不属于本战役 `40414`、
   * 物品不存在 / 停用 `40415`、容量不足 `40014`、堆叠数量越界 `40013`。
   * 返回发放后的 {@link CharacterItemsView}（双轨读，含镜像副本）。
   */
  grantItem: (
    campaignId: string,
    body: { campaignCharacterId: string; itemId: string; quantity?: number }
  ) => http.post<CharacterItemsView>(`/api/campaigns/${campaignId}/actions/grant-item`, body),

  /** **不允许换剧本**（会让已有场次的进度章节悬空）。 */
  update: (
    campaignId: string,
    body: { campaignName?: string; summary?: string; playerLimit?: number; startDate?: string; endDate?: string }
  ) => http.put<CampaignView>(`/api/campaigns/${campaignId}`, body),

  finish: (campaignId: string) => http.post<CampaignView>(`/api/campaigns/${campaignId}/finish`),
  cancel: (campaignId: string) => http.post<CampaignView>(`/api/campaigns/${campaignId}/cancel`),
  /** 暂停战役（进行中 → 暂停中）：暂停后所有角色都不能再行动（用户 2026-12-13）。 */
  pause: (campaignId: string) => http.post<CampaignView>(`/api/campaigns/${campaignId}/pause`),
  /** 恢复战役（暂停中 → 进行中）：恢复后角色可以继续行动。 */
  resume: (campaignId: string) => http.post<CampaignView>(`/api/campaigns/${campaignId}/resume`),

  /**
   * **战役层行动**（契约 **§57.4**）：`POST /api/campaigns/{campaignId}/actions`。
   *
   * 六类行动一律发到这里（回合唯一的真源在战役层）。
   */
  act: (
    campaignId: string,
    body: {
      actionType:
        | 'MOVE'
        | 'SKILL_DAMAGE'
        | 'ITEM_USE'
        | 'SKILL_CAST'
        | 'WEAPON_DAMAGE'
        | 'SAY'
        | 'END_TURN'
        | 'GIVE_ITEM'
        | 'EXPLORE'
      actorCampaignCharacterId: string
      toRowNo?: number
      toColNo?: number
      targetCampaignCharacterId?: string
      skillId?: string
      characterItemId?: string
      /** D183 / GIVE_ITEM：赠予数量（可堆叠 1..源行数量；不可堆叠固定 1）。 */
      quantity?: number
      /**
       * **物品消耗选哪件**（契约 **§39.6**）：只对 `actionType = SKILL_CAST` 生效；一条技能消耗行
       * （`SkillCostView.skillCostId`）→ 行动者持有行 id。候选只有一件时服务端自动扣，
       * 多件且没给该行的选择 → `40961`。其它动作给了 → `40000`。
       */
      costItems?: { skillCostId: string; characterItemId: string }[]
      sayText?: string
      /**
       * **释放点**（契约 **§76.2 / §76.3**）：成对、可空；只对 `ITEM_USE` / `SKILL_CAST` /
       * `SKILL_DAMAGE` 生效（其它动作给了 → `40000`；只给一个 → `40000`）。
       *
       * 不传 = 回退「目标角色所在格」（目标也没位置时再回退行动者所在格）；
       * 释放点与行动者的切比雪夫距离必须 ≤ 选中定义的 `useRange`，否则 `40949`
       * ——`useRange = 0`（契约 **§77.2**，批次 80）时只有**行动者自己所在格**合法。
       * `0 = 只作用释放点那一格` 的语义见 `SkillView.effectRange`。
       */
      releaseRowNo?: number
      releaseColNo?: number
      hosting?: boolean
    }
  ) => http.post<CampaignActionView>(`/api/campaigns/${campaignId}/actions`, body),

  /**
   * **战役层行动流水**（契约 **§57.4**）：`GET /api/campaigns/{campaignId}/actions`。
   * 按 `created_at` 升序。
   *
   * 批次 146（契约 **§138.3**）：新增可选 `?keyword=`——服务端模糊匹配**对话内容 / 行动类型 /
   * 行动者与目标角色名**，与 `roundNo` 叠加。两个过滤条件都**不传 = 全量**（既有行为不变）；
   * 所以这里按「有值才拼」纪律逐个 `set`，空串也当没给（清空筛选后不该发出 `?keyword=`）。
   */
  actions: (campaignId: string, query: { roundNo?: number; keyword?: string } = {}) => {
    const qs = new URLSearchParams()
    if (query.roundNo !== undefined && query.roundNo !== null) {
      qs.set('roundNo', String(query.roundNo))
    }
    if (query.keyword) {
      qs.set('keyword', query.keyword)
    }
    const suffix = qs.toString()
    return http.get<CampaignActionView[]>(
      `/api/campaigns/${campaignId}/actions${suffix ? `?${suffix}` : ''}`
    )
  },

  /**
   * **对话记录**（契约 **§138.3**）：`GET /api/campaigns/{campaignId}/dialogues`。
   *
   * 三个过滤参数都可选、可叠加：`roundNo`（回合）、`characterId`（**说话者或听者任一匹配**）、
   * `keyword`（内容 / 角色名模糊）。按 `created_at` 升序（服务端已排好，前端不再重排）。
   */
  dialogues: (
    campaignId: string,
    params: { roundNo?: number; characterId?: string; keyword?: string } = {}
  ) => {
    const qs = new URLSearchParams()
    if (params.roundNo !== undefined && params.roundNo !== null) {
      qs.set('roundNo', String(params.roundNo))
    }
    if (params.characterId) {
      qs.set('characterId', params.characterId)
    }
    if (params.keyword) {
      qs.set('keyword', params.keyword)
    }
    const suffix = qs.toString()
    return http.get<CampaignDialogueView[]>(
      `/api/campaigns/${campaignId}/dialogues${suffix ? `?${suffix}` : ''}`
    )
  },

  /**
   * **角色事件**（契约 **§138.3**）：`GET /api/campaigns/{campaignId}/events`。
   *
   * 与 {@link campaignApi.dialogues} 同形状的过滤参数；一行 = 一个角色 × 一次行动的
   * 一个身份（发起 / 被波及），所以同一次行动可能返回多行。
   */
  events: (
    campaignId: string,
    params: { roundNo?: number; characterId?: string; keyword?: string } = {}
  ) => {
    const qs = new URLSearchParams()
    if (params.roundNo !== undefined && params.roundNo !== null) {
      qs.set('roundNo', String(params.roundNo))
    }
    if (params.characterId) {
      qs.set('characterId', params.characterId)
    }
    if (params.keyword) {
      qs.set('keyword', params.keyword)
    }
    const suffix = qs.toString()
    return http.get<CampaignCharacterEventView[]>(
      `/api/campaigns/${campaignId}/events${suffix ? `?${suffix}` : ''}`
    )
  },

  // ---------- 店家侧：成员（拉人只能店家拉）----------
  members: (campaignId: string) => http.get<CampaignMemberView[]>(`/api/campaigns/${campaignId}/members`),

  addMember: (campaignId: string, userId: string) =>
    http.post<CampaignMemberView>(`/api/campaigns/${campaignId}/members`, { userId }),

  /** 移出成员 = **改状态（已退团），不删记录**（约定 2）。 */
  removeMember: (campaignId: string, memberId: string) =>
    http.post<CampaignMemberView>(`/api/campaigns/${campaignId}/members/${memberId}/remove`),

  // ---------- 店家侧：场次 ----------
  sessions: (campaignId: string) => http.get<CampaignSessionView[]>(`/api/campaigns/${campaignId}/sessions`),

  createSession: (campaignId: string, body: { plannedStartAt?: string; plannedEndAt?: string }) =>
    http.post<CampaignSessionView>(`/api/campaigns/${campaignId}/sessions`, body),

  updateSession: (
    sessionId: string,
    body: { plannedStartAt?: string; plannedEndAt?: string; summary?: string }
  ) => http.put<CampaignSessionView>(`/api/sessions/${sessionId}`, body),

  /** 开始：只写 `actualStartAt`，**状态仍是「计划中」**（字典 `SESSION_STATUS` 没有「进行中」）。 */
  startSession: (sessionId: string) => http.post<CampaignSessionView>(`/api/sessions/${sessionId}/start`),

  /** 结束：两个字段**都可选**（不传 = 本场没推进）。 */
  finishSession: (sessionId: string, body: { progressChapterId?: string; summary?: string }) =>
    http.post<CampaignSessionView>(`/api/sessions/${sessionId}/finish`, body),

  cancelSession: (sessionId: string) => http.post<CampaignSessionView>(`/api/sessions/${sessionId}/cancel`),

  // ---------- 店家侧：出勤 ----------
  /** 列出该战役**在团成员**；**这场还没记的人 `status` 为 `null`**。 */
  attendance: (sessionId: string) => http.get<SessionAttendanceView[]>(`/api/sessions/${sessionId}/attendance`),

  /** 批量 upsert，返回保存后的全量。 */
  saveAttendance: (
    sessionId: string,
    records: { userId: string; status: string }[]
  ) => http.put<SessionAttendanceView[]>(`/api/sessions/${sessionId}/attendance`, { records }),

  // ---------- 玩家侧（登录即可，只看自己参加的）----------
  joinedMine: () => http.get<JoinedCampaignView[]>('/api/campaigns/joined'),

  /** 我的**历史对局**：`myAttendance` 在这里才有值。 */
  joinedHistory: () => http.get<JoinedCampaignView[]>('/api/campaigns/joined/history'),

  myAttendance: (sessionId: string) => http.get<MyAttendanceView>(`/api/sessions/${sessionId}/attendance/me`)
}

export const mapApi = {  /** 建图：服务端**一次性生成 n×m 个格子**（默认值在 MapDefaults）。 */
  create: (body: {
    chapterId: string
    mapName: string
    rowCount: number
    colCount: number
    mapType: string
    effectDesc?: string
  }) => http.post<MapView>('/api/maps', body),

  listMine: () => http.get<MapView[]>('/api/maps/mine'),
  get: (mapId: string) => http.get<MapView>(`/api/maps/${mapId}`),

  /**
   * （批次 158）删除地图：**物理删除 + 自动清理级联**（用户 2026-12-08 拍板）。
   *
   * 一次调用内同时删掉：格子、落位建筑与物化格、格增减益挂靠、战役探索记忆；
   * 图上的角色位置行改为「离场」（`OFF_MAP`，行保留）。删完该章节可以重新建图。
   * 不是本人名下的图 → `40407`；玩家 → `40300`。响应是空 `data`。
   */
  delete: (mapId: string) => http.post<void>(`/api/maps/${mapId}/delete`),

  /** 全部格子（按行列升序）。**这是地图底色**，落位建筑是另一层。 */
  cells: (mapId: string) => http.get<MapCellView[]>(`/api/maps/${mapId}/cells`),

  update: (mapId: string, body: { mapName?: string; mapType?: string; effectDesc?: string }) =>
    http.put<MapView>(`/api/maps/${mapId}`, body),

  /** 批量 upsert：`null`/不传的字段 = 不改。响应 `{ updated: N }`。 */
  upsertCells: (mapId: string, cells: CellUpsert[]) =>
    http.put<UpsertCellsResponse>(`/api/maps/${mapId}/cells`, { cells }),

  /**
   * （批次 74 / D94）图上角色标记：`status = ON_MAP` 的位置行 + 角色名。
   * 地图编辑页画 ◆ 用；「放 / 移 / 离场」仍走 {@link positionApi}（判定只有后端一份实现）。
   */
  characters: (mapId: string) => http.get<MapCharacterView[]>(`/api/maps/${mapId}/characters`),

  /**
   * （D164 追加 / 契约 §137）在地图编辑里**放置固定物建筑**：每次调用从模板新建一个实例。
   *
   * 所以同一张模板可以点多次、落到多个格子（用户口径「地图编辑时也是同样道理，可以多次放置」）。
   */
  placeFixedBuilding: (mapId: string, body: { characterId: string; rowNo: number; colNo: number }) =>
    http.post<PositionView>(`/api/maps/${mapId}/fixed-building-place`, body)
}

export const buildingApi = {
  create: (body: {
    buildingName: string
    buildingDesc?: string
    destructible?: number
    cells: CellSpec[]
  }) => http.post<BuildingDetailView>('/api/buildings', body),

  listMine: () => http.get<BuildingView[]>('/api/buildings/mine'),

  /** 被授权给我复制的建筑（含 `shareId`）。 */
  copyable: () => http.get<CopyableBuildingView[]>('/api/buildings/copyable'),

  get: (buildingId: string) => http.get<BuildingDetailView>(`/api/buildings/${buildingId}`),

  /** **形状不可改**：这个入参里根本没有 `cells`。 */
  update: (buildingId: string, body: { buildingName?: string; buildingDesc?: string; destructible?: number }) =>
    http.put<BuildingView>(`/api/buildings/${buildingId}`, body),

  enable: (buildingId: string) => http.post<BuildingView>(`/api/buildings/${buildingId}/enable`),
  disable: (buildingId: string) => http.post<BuildingView>(`/api/buildings/${buildingId}/disable`),

  transfer: (buildingId: string, toUserId: string) =>
    http.post<BuildingView>(`/api/buildings/${buildingId}/transfer`, { toUserId }),

  /** 授权某店家复制（持久授权）。 */
  share: (buildingId: string, toUserId: string) =>
    http.post<BuildingShareView>(`/api/buildings/${buildingId}/shares`, { toUserId }),

  shares: (buildingId: string) => http.get<BuildingShareView[]>(`/api/buildings/${buildingId}/shares`),

  revoke: (buildingId: string, shareId: string) =>
    http.post<BuildingShareView>(`/api/buildings/${buildingId}/shares/${shareId}/revoke`),

  /** 复制成**我自己的新建筑**（须有有效授权）。 */
  copy: (buildingId: string) => http.post<BuildingDetailView>(`/api/buildings/${buildingId}/copy`),

  /**
   * 删除建筑（契约 §12.2）：**是改状态（`DELETED`）不是删行**——项目口径里没有物理删除。
   * 有「生效落位」（完好 / 已摧毁）时会被拒 **`40907`**（「已撤下」不算，它已让位）。
   * 删除后：`/mine` 不再返回、`GET /{id}` → `40408`、不可摆放（`40902`）、不可授权 / 复制。
   */
  delete: (buildingId: string) => http.post<BuildingView>(`/api/buildings/${buildingId}/delete`),

  /**
   * **被授权者**放弃这条复制授权（作者那一侧是 {@link revoke}）。
   * 放弃后 `/copyable` 不再返回它；**已经复制出来的副本不受影响**。
   */
  abandon: (buildingId: string, shareId: string) =>
    http.post<BuildingShareView>(`/api/buildings/${buildingId}/shares/${shareId}/abandon`)
}

export const placementApi = {
  /** 落位：只传建筑 + 左上角坐标，**格子由服务端物化**。 */
  place: (mapId: string, body: { buildingId: string; originRow: number; originCol: number }) =>
    http.post<MapBuildingDetailView>(`/api/maps/${mapId}/buildings`, body),

  /** 落位列表：**每项都带物化格子 `cells`**（摧毁后的 RUINS 也从这里看）。 */
  list: (mapId: string) => http.get<MapBuildingDetailView[]>(`/api/maps/${mapId}/buildings`),

  destroy: (mapId: string, mapBuildingId: string) =>
    http.post<MapBuildingView>(`/api/maps/${mapId}/buildings/${mapBuildingId}/destroy`),

  remove: (mapId: string, mapBuildingId: string) =>
    http.post<MapBuildingView>(`/api/maps/${mapId}/buildings/${mapBuildingId}/remove`),

  /**
   * 逐格变废墟（契约 §12.3）：**只改这一格的 `cellType`**，其余属性不动，**不改落位状态**。
   * 返回落位详情（含 `cells`），所以「状态变没变 + 哪一格变了」一个响应就能看清。
   */
  ruinCell: (mapId: string, mapBuildingId: string, rowNo: number, colNo: number) =>
    http.post<MapBuildingDetailView>(
      `/api/maps/${mapId}/buildings/${mapBuildingId}/cells/${rowNo}/${colNo}/ruin`
    ),

  /**
   * 逐格恢复原状：从**建筑模板**（`T_BUILDING_CELL` 同局部坐标）抄回
   * `cellType / passable / moveCost / effectDesc / isEntrance`。
   * 一个「已摧毁」落位的**所有**格子都被恢复成非 RUINS 后，落位状态回到「完好」。
   */
  restoreCell: (mapId: string, mapBuildingId: string, rowNo: number, colNo: number) =>
    http.post<MapBuildingDetailView>(
      `/api/maps/${mapId}/buildings/${mapBuildingId}/cells/${rowNo}/${colNo}/restore`
    ),

  /**
   * **整栋复原**（契约 §30.3 / D33）：一次事务把该落位的**全部**物化格
   * 按建筑模板同局部坐标抄回五项，状态回 `INTACT`，并写 1 行操作日志（`MAP_BUILDING_RESTORE`）。
   *
   * 只允许 `status = DESTROYED` 的落位；`INTACT` / `REMOVED` → `40902`。
   * 响应 = {@link MapBuildingDetailView}（与逐格 `restoreCell` 同形状）。
   */
  restoreAll: (mapId: string, mapBuildingId: string) =>
    http.post<MapBuildingDetailView>(`/api/maps/${mapId}/buildings/${mapBuildingId}/restore`)
}

/**
 * 角色位置（契约 **§12.4 / §15**；§33.2 给「站位界面」补的 2 个**只读**端点）。
 *
 * 三条纪律：
 * 1. **写接口一行未改**（/ 8 冻结）：放位 / 移动都走 {@link place}（`PUT .../position`），
 *    离场走 {@link leave}（`POST .../leave`）；请求体里**没有** `status` / `mapBuildingId`
 *    ——「在不在建筑里」由服务端判定；
 * 2. 两个只读端点是**面板专用数据**：{@link maps} 给下拉（按调用者类型分派：
 *    玩家 = 在团未结束战役的图；店家 / 管理员 = 自己名下的图），{@link mapDetail} 给画布
 *    （地形 + 生效落位两份并列数据，前端按「生效落位覆盖地形」画）；
 * 3. 权限统一是**卡主可见**（`40406`；地图不可用 `40407`），只读端点不要求写权限。
 */
export const positionApi = {
  /** 可选地图列表（给「站位」面板的下拉；无战役上下文的字段为 `null`）。 */
  maps: (characterId: string) =>
    http.get<PositionMapOptionView[]>(`/api/characters/${characterId}/position/maps`),

  /** 定位面板数据：地图元信息 + 地形格 + 生效落位 + 当前位置行（没放位时为 `null`）。 */
  mapDetail: (characterId: string, mapId: string) =>
    http.get<PositionMapDetailView>(`/api/characters/${characterId}/position/maps/${mapId}`),

  /** 查某张图上的位置（无记录 → `40410`；本批面板用不到，留作调试 / 记录）。 */
  get: (characterId: string, mapId: string) =>
    http.get<PositionView>(
      `/api/characters/${characterId}/position?mapId=${encodeURIComponent(mapId)}`
    ),

  /**
   * **放置 / 移动**：只给"我想去哪一格"，服务端按 8 条规则判定
   * （目标不可通行 `40009`、同格占用 `40913`、体力不足 `40915`、建筑内外 `40909` / `40910` / `40911`）。
   */
  place: (characterId: string, body: { mapId: string; rowNo: number; colNo: number }) =>
    http.put<PositionView>(`/api/characters/${characterId}/position`, body),

  /**
   * **离场**：`status → OFF_MAP`（行保留）。`mapId` 可选——不传 = 该角色在所有地图上离场；
   * 面板传当前地图，只离这一张。响应 = 被置为离场的位置行（可能为空数组）。
   */
  leave: (characterId: string, mapId?: string) =>
    http.post<PositionView[]>(
      `/api/characters/${characterId}/position/leave${mapId ? `?mapId=${encodeURIComponent(mapId)}` : ''}`
    )
}

export const dictApi = {
  /** 全部字典（一次拿齐，82 条量级；下拉框用）。**只含启用项**（停用的码值不出现在这里）。 */
  all: () => http.get<DictGroupView[]>('/api/dicts'),

  byType: (dictType: string) => http.get<DictItemView[]>(`/api/dicts/${dictType}`)
}

/**
 * 管理员 · 字典码值维护（契约 **§35.2**；接口数 134 → 139 的那 5 个）。
 *
 * 与公开的 {@link dictApi} 的差别只有一条，但很关键：{@link all} 是**全量（含停用）**，
 * 所以「停用」在维护页表现为**状态列变化**、而不是行消失（§35.2：公开读一行未改，停用后立刻消失）。
 *
 * 口径（照抄 §35.2，别在页面里另解释）：
 * - **新建恒启用**；`dictType` 必须已存在（否则 `40000`）——**不能借新增码值造新类型**；
 * - **改**只收名称 / 排序 / 颜色，**整体替换**（`sortNo` 缺省 0、`colorValue` 缺省 `null` = 清空）；
 *   不收 `itemCode`（代码列只读）、不收 `status`（启停走下面两个端点）；
 * - **启停是独立端点、幂等**；**没有删除**（`DELETE` 无映射，契约 §35.2「无删除路由」）。
 *
 * 错误码：`40932` 同类型下 code 重复（停用项也占名）/ `40421` 字典项不存在（或不属于该类型）/
 * `40000` code 格式、名称、排序、颜色不合法 / `40300` 非管理员。
 */
export const adminDictApi = {
  /** **全量（含停用）**，`[{dictType, items:[DictItemView]}]`；排序同公开读（组内 `sortNo` 升序再 `itemCode`）。 */
  all: () => http.get<DictGroupView[]>('/api/admin/dicts'),

  create: (dictType: string, body: DictItemCreateRequest) =>
    http.post<DictItemView>(`/api/dicts/${encodeURIComponent(dictType)}`, body),

  update: (dictType: string, dictId: string, body: DictItemUpdateRequest) =>
    http.put<DictItemView>(`/api/dicts/${encodeURIComponent(dictType)}/items/${dictId}`, body),

  enable: (dictType: string, dictId: string) =>
    http.post<DictItemView>(`/api/dicts/${encodeURIComponent(dictType)}/items/${dictId}/enable`),

  disable: (dictType: string, dictId: string) =>
    http.post<DictItemView>(`/api/dicts/${encodeURIComponent(dictType)}/items/${dictId}/disable`)
}

/**
 * **格类型体力**基础数据（契约 **§59.1 第 5 条 / §59.2**；/ **§62.1** 改为**按字典动态列出**）。
 *
 * 语义（照抄契约，别在页面里另解释）：
 * - `GET /api/admin/cell-type-stamina`：**店家 / 管理员可读**（放宽——地图编辑器要自动带入消耗）；
 *   返回字典 `MAP_CELL_TYPE` 的**全部码值**（含停用）`{cellType, cellTypeLabel, status, staminaCost}`，
 *   按字典 `sortNo` 排序；库中无行的类型由后端补**默认值**（1；WATER = 2 是种子行值），
 *   **新增类型自动出现**（批次 134 / D158：字典改为 GRASS / SOIL / STONE / WOOD / SWAMP /
 *   WATER / RUINS / OBSTACLE 8 类，FLOOR 与 WALL 已废止）；
 * - `PUT /api/admin/cell-type-stamina/{cellType}` body `{staminaCost}`（0~99）：**仍仅 ADMIN**；
 *   upsert 一行并回 `{cellType, cellTypeLabel, status, staminaCost}`；码值不在字典（含停用）→ `40000`；
 *   非管理员 → `40300`。
 *
 * 类型码值的**增 / 改 / 停用仍走「基础数据维护 → 字典」页签（`MAP_CELL_TYPE`）**，本批不新增类型维护接口。
 * 生效范围：**建图 / 地图编辑器落笔**时每格的 `move_cost` 取该 `cellType` 的表值；逐格 upsert 仍以请求体为准，
 * **既有地图不回填**（§59.1 第 5 条 / §62.1 第 4、5 条）。
 */
export const cellTypeStaminaApi = {
  /** 字典 `MAP_CELL_TYPE` 全部码值（含停用；未落库的类型由后端补默认值）。 */
  list: () => http.get<CellTypeStaminaView[]>('/api/admin/cell-type-stamina'),

  /** upsert 一行：`staminaCost` 0~99；码值不在字典 `40000`、非管理员 `40300`。 */
  update: (cellType: string, staminaCost: number) =>
    http.put<CellTypeStaminaView>(
      `/api/admin/cell-type-stamina/${encodeURIComponent(cellType)}`,
      { staminaCost }
    )
}

/**
 * **地图格类型的默认图片**（批次 **134 / D158**）。
 *
 * 契约：`GET /api/assets/defaults/cell-types` → `{ "GRASS": "/api/assets/defaults/cell-grass.png", ... }`。
 *
 * 三个要点：
 * 1. **匿名端点**（同 `GET /api/assets/defaults/{fileName}` 一族，§1.2）——所以走 `noAuth`，
 *    陈旧令牌不会把公共素材请求打成 401（§20.2 / D17 那个坑）；
 * 2. 返回的是**码值 → 地址**的全表，不是「一张图」：图片挂**格类型**（字典级、全图共用）；
 * 3. **失败不是错误**：调用方（`stores/cellImages.ts`）吞掉异常并回退字典色——
 *    默认素材缺失不该让地图画不出来。
 *
 * 只应当由 `stores/cellImages.ts` 调用（它负责去重 / 缓存 / 预解码）；页面里不要直接调。
 */
export const mapCellTypeAssetApi = {
  /** 字典 `MAP_CELL_TYPE` 各码值的默认图地址；拿不到就抛（由 store 静默降级）。 */
  cellTypes: () => http.get<MapCellTypeImageMap>('/api/assets/defaults/cell-types', true)
}

/**
 * 战役角色卡（契约 **§18**，后端落地、前端首次消费）。
 *
 * 三条必须由界面体现的口径：
 * 1. **谁能放卡**（用户 2026-12-19）：**只有店家 / 管理员能拉卡**——店家放自己名下的 NPC 卡，
 *    拉玩家卡时目标玩家必须已在本战役在团；玩家自助放卡会回 40300；
 * 2. **加卡不报错、只降级**（R6）：同战役已有在用卡、或这张卡在别的未结束战役里已用时，
 *    新加入的行落 `INACTIVE`——界面**照响应里的 `status` 显示**，不要自己猜；
 * 3. **启停只有卡主能做**（R9）：不是卡主 → `40302`，所以**店家页不给玩家卡**启停按钮。
 */
export const campaignCharacterApi = {
  add: (campaignId: string, characterId: string) =>
    http.post<CampaignCharacterView>(`/api/campaigns/${campaignId}/characters`, { characterId }),

  /**
   * **拉人时可选的玩家角色卡**（批次 157 / 契约 §147）：
   * `GET /api/campaigns/{campaignId}/characters/player-cards?userId=`。
   *
   * 只返回该玩家**已启用、还没有**在本战役里、且**拉进来会在用**的玩家卡（校验 14 / 19 命中的不列）。
   */
  playerCards: (campaignId: string, userId: string) =>
    http.get<PlayerCardCandidateView[]>(
      `/api/campaigns/${campaignId}/characters/player-cards?userId=${encodeURIComponent(userId)}`
    ),

  /** 该战役**全部**角色卡（含已停用）。店家或在团成员可见。 */
  list: (campaignId: string) =>
    http.get<CampaignCharacterView[]>(`/api/campaigns/${campaignId}/characters`),

  /** **我自己**名下的、已在本战役里的卡（店家 = 自己的 NPC 卡；玩家 = 店家拉入的自己的玩家卡）。 */
  mine: (campaignId: string) =>
    http.get<CampaignCharacterView[]>(`/api/campaigns/${campaignId}/characters/mine`),

  /** 在用 → 已停用（**幂等**）。 */
  deactivate: (campaignId: string, campaignCharacterId: string) =>
    http.post<CampaignCharacterView>(
      `/api/campaigns/${campaignId}/characters/${campaignCharacterId}/deactivate`
    ),

  /** 已停用 → 在用（**幂等**）；违反校验 19 / 14 → `40921` / `40919`。 */
  activate: (campaignId: string, campaignCharacterId: string) =>
    http.post<CampaignCharacterView>(
      `/api/campaigns/${campaignId}/characters/${campaignCharacterId}/activate`
    ),

  /**
   * **放置固定物建筑**（D164 / 契约 §134；本战役店家 / 管理员）。
   *
   * 把**已经引入本战役**的那张固定物建筑放到某张图的某一格。目标图必须属于本战役所挂剧本
   * （否则 `40407`）；通行属性 / 体力 / 占格由位置模块判（固定物建筑跳过前两条）。
   */
  placeFixedBuildingOnMap: (
    campaignId: string,
    campaignCharacterId: string,
    body: { mapId: string; rowNo: number; colNo: number }
  ) =>
    http.post<PositionView>(
      `/api/campaigns/${campaignId}/characters/${campaignCharacterId}/fixed-building-place`,
      body
    ),

  /**
   * **调整固定物建筑的生命值**（D164 追加 / 契约 §136；本战役店家 / 管理员）。
   *
   * 只改生效生命值（副本）；归 0 → 本战役行置「不可战斗」，> 0 → 「可战斗」。
   */
  adjustFixedBuildingHealth: (
    campaignId: string,
    campaignCharacterId: string,
    healthPoint: number
  ) =>
    http.post<FixedBuildingHealthView>(
      `/api/campaigns/${campaignId}/characters/${campaignCharacterId}/fixed-building-health`,
      { healthPoint }
    ),

  /**
   * **店家开 / 关某个 NPC 的视野共享**（批次 148 / 契约 §140.4）：
   * `POST /api/campaigns/{campaignId}/characters/{campaignCharacterId}/vision-share`。
   *
   * 店家 / 管理员专属；目标必须是 NPC / 固定物建筑（玩家卡 → `40000`）。
   */
  shareVision: (campaignId: string, campaignCharacterId: string, shared: boolean) =>
    http.post<CampaignCharacterView>(
      `/api/campaigns/${campaignId}/characters/${campaignCharacterId}/vision-share`,
      { shared }
    ),

  /**
   * 主持人指定 / 取消指定 NPC 参与行动排序（用户 2026-12-19）：
   * `POST /api/campaigns/{campaignId}/characters/{campaignCharacterId}/turn-designation`。
   * 店家 / 管理员专属；只能指定本战役普通 NPC；回执 `CampaignCharacterView.turnDesignated`。
   */
  setTurnDesignation: (campaignId: string, campaignCharacterId: string, designated: boolean) =>
    http.post<CampaignCharacterView>(
      `/api/campaigns/${campaignId}/characters/${campaignCharacterId}/turn-designation`,
      { designated }
    ),

  /** **移除固定物建筑**（D164 / 契约 §134）：置停用，行保留（不物理删除）。非固定物建筑 → 40000。 */
  removeFixedBuilding: (campaignId: string, campaignCharacterId: string) =>
    http.post<CampaignCharacterView>(
      `/api/campaigns/${campaignId}/characters/${campaignCharacterId}/fixed-building-remove`
    ),

  /**
   * **恢复可战斗**（契约 **§38.3** 第 4 个新端点；该战役店家 / 管理员）。
   *
   * 置 `combat_status = FIGHTABLE`，且**当前生命值 ≤ 0 时置 1**（否则派生规则会立刻再判不可战斗）；
   * 已经是可战斗 → **幂等 200**；写操作日志（`BATTLE_COMBAT_RESTORE`）。
   * 目标必须是本战役角色卡（否则 `40414`）。返回既有形状的 {@link CampaignCharacterView}。
   *
   * 为什么由店家手动做：技能 / 物品的恢复端点本批不存在（§38.1「不做」→ 待办 D53）。
   */
  restoreCombat: (campaignId: string, campaignCharacterId: string) =>
    http.post<CampaignCharacterView>(
      `/api/campaigns/${campaignId}/characters/${campaignCharacterId}/restore-combat`
    ),

  /**
   * **经验补发**（契约 **§38.3** 第 5 个新端点；该战役店家 / 管理员）。
   *
   * §45.6 起 `amount` **必须是 > 0 的整数**（`≤ 0` → `40000`，**不再支持负数**）；
   * `expNow = expBefore + amount`。
   * **批次 84（契约 §81.1）起只累加经验、不再自动升级**：经验达门槛后由玩家 / 店家
   * 到战役桌面「状态」页手动点「升级」（本对象的 `levelUp`）；回执里的
   * `levelsGained` / `professionLevelsGained` 恒 `0`。
   * 写操作日志（`CHAR_EXP_ADJUST`，`detail` 含 amount / reason / expBefore / expAfter 与升级字段）。
   * 目标必须是本战役角色卡（否则 `40414`）。返回 {@link ExpAdjustView}。
   */
  adjustExp: (
    campaignId: string,
    campaignCharacterId: string,
    body: { amount: number; reason?: string }
  ) =>
    http.post<ExpAdjustView>(
      `/api/campaigns/${campaignId}/characters/${campaignCharacterId}/exp`,
      body
    ),

  // ---------- （契约 §81 / 批次 84）：手动升级 + 属性点加点 ----------
  //
  // 权限（服务层判定，控制器不挂 SHOP_OR_ADMIN）：本战役店家 / 管理员可操作本战役**全部**角色卡；
  // 玩家可操作**自己的卡**（该角色卡 user_id = 自己）；其余 40302 / 40411。
  // 写入真源与其它写操作同一处：玩家卡写实际卡、NPC 写本战役镜像副本（实际 NPC 卡一字不动）。

  /**
   * **手动升级**（契约 **§81.1** / 批次 84）：点一次 = **每条轨（角色 / 职业）各自 +1 级**
   * （各自满足门槛才升，两轨独立、互不否决）；**经验不扣减**；角色轨升级 → 未分配属性点 +5。
   *
   * - 门槛：角色轨 `exp ≥ 50 × L × (L + 1)`（L = 生效等级，`NULL` 按 1）；
   *   职业轨 `profession_exp ≥ 累计曲线门槛`（无职业 / 曲线空 → 该轨永远不可升）；
   * - 两轨都不可升 → `40958`（经验不足，没有可升级的等级）；
   * - 每级发 **5** 点，加点受「等级 × 10」上限约束（见 {@link allocateAttrs}）。
   *
   * 返回 {@link CharacterGrowthView}（两轨前后等级 + 属性点 + 三项上限）。
   */
  levelUp: (campaignId: string, campaignCharacterId: string) =>
    http.post<CharacterGrowthView>(
      `/api/campaigns/${campaignId}/characters/${campaignCharacterId}/level-up`
    ),

  /**
   * **属性点加点**（契约 **§81.2** / 批次 84）：五项增量（每项 **≥ 1**、至少一项；
   * 全空 / 0 / 负数 / 非整数 → `40000`，五项未初始化 → `40000`）。
   *
   * 校验顺序：增量合法（含五项**必须都已初始化**）→ 加后任一项 `> attrCap`（等级 × 10）
   * → **`40000`**（message 点名「属性超过上限（等级 × 10）」，没有独立上限错误码）
   * → 增量合计 `> attrPoint` → `40959`。通过后按 §4.2 重算三项上限（**当前值不变**）。
   * **只增不减**：不提供减点 / 洗点 / 重置。
   *
   * 返回 {@link CharacterGrowthView}（五项前后值 + 属性点前后值 + 三项上限）。
   */
  allocateAttrs: (campaignId: string, campaignCharacterId: string, deltas: AttributeDeltas) =>
    http.post<CharacterGrowthView>(
      `/api/campaigns/${campaignId}/characters/${campaignCharacterId}/attributes`,
      deltas
    ),

  // ---------- （§41.3）：战役内「给本战役任意在用卡施放 / 使用」 ----------
  //
  // 两个端点的权限口径相同：调用者须能操作**施放者卡**（卡主 / 该战役店家 / 管理员，否则 40302）；
  // 施放者与目标都必须是该战役**在用（ACTIVE）**角色卡（否则 40414）；消耗仍从**施放者卡**扣。
  // 目标卡的卡主是谁**不设限**（可给本战役任意角色卡使用）；跨战役目标 → 40414。

  /**
   * **战役内施放技能**（契约 **§41.3**）：按技能效果给**目标卡**生成角色状态。
   *
   * - body `targetCampaignCharacterId`（**必填**）；施放者与目标都必须是本战役在用角色卡（否则 `40414`）；
   * - 技能须由**施放者**已装配（`40000`）、消耗从施放者卡扣（`40937` 资源 / 物品不足、`40961` 多件物品未指定）；
   *   被动技能 / 无增益回合 / 无效果行 → `40938`；技能定义不存在 / 停用 → `40423`；
   * - 返回 {@link SkillCastView}（含本次生成的角色状态 `states`）。
   *
   * 报错码：`40302` 非卡主且非该战役店家 / `40411` 战役不可见 / `40414` 目标不在本战役在用 /
   * `40406` 施放者卡不可见。
   */
  castSkill: (
    campaignId: string,
    casterCampaignCharacterId: string,
    characterSkillId: string,
    body: {
      targetCampaignCharacterId: string
      /** 物品消耗选哪件（契约 §39.6）：只在技能有 ITEM 消耗且候选多于一件时给。 */
      costItems?: { skillCostId: string; characterItemId: string }[]
    }
  ) =>
    http.post<SkillCastView>(
      `/api/campaigns/${campaignId}/characters/${casterCampaignCharacterId}/skills/${characterSkillId}/cast`,
      body
    ),

  /**
   * **读本战役角色卡的技能冷却**：`GET /api/campaigns/{campaignId}/characters/{campaignCharacterId}/skill-cooldowns`。
   *
   * 响应 {@link CampaignSkillCooldownsView} 只含**仍在冷却中**的行（`remainingRounds >= 1`），
   * 并带当前战役回合号 `roundNo`。面板据它把技能选项标「冷却中（还需 N 回合）」并禁用、
   * 确认按钮禁用并给原因；**不做本地推算**——真被冷却拦住时后端回 `409 / 40965`（`SKILL_ON_COOLDOWN`）。
   */
  skillCooldowns: (campaignId: string, campaignCharacterId: string) =>
    http.get<CampaignSkillCooldownsView>(
      `/api/campaigns/${campaignId}/characters/${campaignCharacterId}/skill-cooldowns`
    ),

  /**
   * **战役内使用消耗品**（契约 **§41.3**）：消耗**施放者卡**持有的物品 1 件，
   * 对**目标卡**治疗（规则同 §39.4：封顶最大生命 + `health > 0` 恢复该战役「可战斗」）。
   *
   * - body `targetCampaignCharacterId`（**必填**）；施放者与目标都必须是本战役在用角色卡（否则 `40414`）；
   * - 物品校验同 §39.4（启用 + `CONSUMABLE` + `healAmount ≥ 1`，否则 `40018`；
   *   持有行不属于施放者 / 不可用 → `40416`）；
   * - 返回 {@link ItemUseView}（`characterId` = 治疗目标卡）。
   */
  useItem: (
    campaignId: string,
    casterCampaignCharacterId: string,
    characterItemId: string,
    body: { targetCampaignCharacterId: string }
  ) =>
    http.post<ItemUseView>(
      `/api/campaigns/${campaignId}/characters/${casterCampaignCharacterId}/items/${characterItemId}/use`,
      body
    )
}

/**
 * 物品定义（契约 **§26.2**；写权限 **§53.3** 放宽）。
 *
 * 权限（此后起）：**4 个写端点 `SHOP_OR_ADMIN`**，但店家只能改 / 启停**自己创建的**物品
 * （`item.creatorId = 调用者 user_id`），否则 `40302`；管理员可维护全部；`creatorId = null` 的
 * 历史物品只有管理员能维护。**读登录即可**，且列表默认**只返回启用项**（发放 / 定价的既有口径不变）。
 *
 * `status`（`ENABLED` / `DISABLED`）：此后起店家也能传 `DISABLED` 看停用项；**玩家传仍 `40300`**
 * （后端不静默忽略，免得把权限问题伪装成数据问题）。
 * 契约 **§52.5**：`ItemUpsertRequest` / `ItemView` 多可选 `firstStrike`（0/1，缺省 0）。
 * 契约 **§53.2**：`ItemView` 多 `creatorId`（按列顺序在 `itemId` 之后）；请求体 `SaveItemRequest` **不变**。
 */
export const itemApi = {
  /** `itemType` 可选过滤（字典 `ITEM_TYPE`）；`status`（`ENABLED` / `DISABLED`）店家 / 管理员有效。 */
  list: (query: { itemType?: string; status?: string } = {}) => {
    const qs = new URLSearchParams()
    if (query.itemType) {
      qs.set('itemType', query.itemType)
    }
    if (query.status) {
      qs.set('status', query.status)
    }
    const suffix = qs.toString()
    return http.get<ItemView[]>(`/api/items${suffix ? `?${suffix}` : ''}`)
  },

  /** 详情：**任意状态都可读**（停用的也能读）；不存在 → `40415`；响应带 `effects`。 */
  get: (itemId: string) => http.get<ItemView>(`/api/items/${itemId}`),

  /** 建物品定义（店家 / 管理员）：`creator_id` 由服务端按令牌填，**请求体里传了也不生效**（§53.3）。 */
  create: (body: ItemUpsertRequest) => http.post<ItemView>('/api/items', body),

  /**
   * 改可变字段（**不含 `status`**：启停走 {@link enable} / {@link disable}）。
   * 店家只能改自己创建的（否则 `40302`）；管理员不受限；`creatorId = null` 的历史物品店家改 → `40302`。
   */
  update: (itemId: string, body: ItemUpsertRequest) => http.put<ItemView>(`/api/items/${itemId}`, body),

  /** 启用（幂等）。归属判定同 {@link update}：店家只能启停自己创建的物品。 */
  enable: (itemId: string) => http.post<ItemView>(`/api/items/${itemId}/enable`),

  /**
   * 停用（幂等；归属判定同 {@link update}）。停用后**加物品会被拒**（`40000`：物品必须启用），
   * 默认列表也看不到它——店家 / 管理员可用 `status=DISABLED` 查停用项。
   */
  disable: (itemId: string) => http.post<ItemView>(`/api/items/${itemId}/disable`)
}

/**
 * 角色持有物品（契约 **§26.3**；路径用 `/api/characters/{id}/items`——**NPC 卡与玩家卡同一条**，
 * 权限按「卡主」判：NPC 卡主是店家、玩家卡主是玩家；不可见 `40406` / 非卡主 `40302`）。
 *
 * 读的响应形状与后端 `ItemDtos.CharacterItemsView` 逐字对齐
 * （`{ backpackCapacity, looseVolume, items }`；行内**摊平**物品定义的展示字段，不是嵌套 `item` 对象）。
 *
 * 写接口（加 / 装备 / 卸下 / 移除）的响应体是更新后的那一行，但页面一律**重读列表**而不是猜回包
 * （汇总两个数要跟着变），所以这里返回 `unknown`。
 */
/**
 * 卡级写接口的**战役上下文**（批次 99 第二部分 / D122 / 契约 §91.9）。
 *
 * 玩家卡在未结束战役里 `ACTIVE` 时，战役外的管理界面不得改物品 / 装备 / 技能 / 天赋；
 * 战役桌面里的同一个面板要带上 `?campaignId=`，服务端才放行（不带 → `40960`）。
 * 参数是**查询参数**，不改变请求体形状（后端拦截器只读它）。
 */
function withCampaign(path: string, campaignId?: string): string {
  if (!campaignId) {
    return path
  }
  const sep = path.includes('?') ? '&' : '?'
  return `${path}${sep}campaignId=${encodeURIComponent(campaignId)}`
}

/**
 * **战役镜像读**的上下文（批次 138 / D161 续，契约 §130.5 展示口径）。
 *
 * `campaignCharacterId` = **本战役角色行 ID**：只读端点（物品列表 / 天赋技能 / 有效属性）
 * 带上它就按该战役的**镜像副本**取数（NPC 卡在战役内会变的那份），不带 = 旧行为（实际卡）。
 * 只用于**战役内的 NPC 卡**；玩家卡与战役外一律不带。
 * （写接口的战役上下文是 {@link withCampaign}，两者不是一回事，别混用。）
 * 参数是**查询参数**，不改变返回形状。
 */
function withCampaignCharacterId(path: string, campaignCharacterId?: string | null): string {
  if (!campaignCharacterId) {
    return path
  }
  const sep = path.includes('?') ? '&' : '?'
  return `${path}${sep}campaignCharacterId=${encodeURIComponent(campaignCharacterId)}`
}

export const characterItemApi = {
  /**
   * 持有列表 + 汇总（汇总由后端算：`backpackCapacity` / `looseVolume`）。
   *
   * （批次 138 / D161 续，契约 §130.5）可选第二参 `campaignCharacterId` = 本战役角色行 ID：
   * 传了就读该战役的**物品镜像副本**（战役内 NPC 卡的持有行），不传 = 旧行为（实际卡）。
   * 只有战役内的 NPC 卡才该传；写接口（加 / 装备 / 卸下 / 移除 / 使用）本批不变。
   */
  list: (characterId: string, campaignCharacterId?: string | null) =>
    http.get<CharacterItemsView>(
      withCampaignCharacterId(`/api/characters/${characterId}/items`, campaignCharacterId)
    ),

  /**
   * 加物品：新加的行**一律散放**（`equipSlot = null`）。校验顺序见契约 §26.3（`40013` / `40014` 等）。
   *
   * ⚠️ **（§31.5）起玩家卡走这条会被拒 `40000`**（「玩家卡物品只能从仓库取出」）；
   * NPC 卡行为不变。玩家卡面板因此**没有**这个入口，改走
   * {@link warehouseApi.toCharacter}（`/api/warehouse/items/{id}/to-character`）。
   */
  add: (characterId: string, body: { itemId: string; quantity: number }, campaignId?: string) =>
    http.post<unknown>(withCampaign(`/api/characters/${characterId}/items`, campaignId), body),

  /**
   * 装备到六槽之一：槽位与物品类型 / 部位必须匹配（`40011` / `40923` / `40015`）。
   *
   * **背包槽例外**（契约 §95.2）：已装备背包时可以直接装另一件背包 = **换装**，
   * 要求新背包容量 ≥ 当前（否则 `40019`）；旧背包回到散放。
   */
  equip: (characterId: string, characterItemId: string, equipSlot: string, campaignId?: string) =>
    http.post<unknown>(
      withCampaign(`/api/characters/${characterId}/items/${characterItemId}/equip`, campaignId),
      { equipSlot }
    ),

  /**
   * 卸下 → 回到散放。
   *
   * **卸下已装备背包且卡上有散放物品时会被拒 `40012`**（契约 §95.3）：那些物品失去容量真源，
   * 动作会把它们一并搬走（玩家卡回仓库 / NPC 卡移除），必须**人工确认**后再带上
   * `confirm = true` 重发。没有散放物品时不需要确认。
   */
  unequip: (characterId: string, characterItemId: string, campaignId?: string, confirm?: boolean) =>
    http.post<unknown>(
      withCampaign(`/api/characters/${characterId}/items/${characterItemId}/unequip`, campaignId),
      { confirm: confirm === true }
    ),

  /**
   * 移除（丢弃 / 回仓库）→ `status = REMOVED` **且同时清空槽位**。
   *
   * 确认口径与 {@link unequip} 相同：移除已装备背包且卡上有散放物品 → 缺 `confirm` 得 `40012`。
   */
  remove: (characterId: string, characterItemId: string, campaignId?: string, confirm?: boolean) =>
    http.post<unknown>(
      withCampaign(`/api/characters/${characterId}/items/${characterItemId}/remove`, campaignId),
      { confirm: confirm === true }
    ),

  /**
   * **战斗外使用消耗品**（契约 **§39.3-B / §39.4**）：目标 = **该角色本人**。
   *
   * 权限 = 卡主（NPC 卡主 = 店家）或该角色**进行中战役**（`PREPARING` / `ONGOING`）的店家 / 管理员，
   * 其它人 → `40302`；物品必须是启用定义、`CONSUMABLE` 且 `healAmount ≥ 1`（否则 `40018`）；
   * 角色物品行必须存在且属于该角色、`HELD`、数量 ≥ 1（否则 `40416`）。
   *
   * 消耗 1 件 + 治疗（封顶最大生命）；治疗后生命 > 0 时把所有**进行中战役**的 `UNFIGHTABLE` 行置
   * `FIGHTABLE`，并写 1 条操作日志（`ITEM_USE`）。返回 {@link ItemUseView}。
   */
  use: (characterId: string, characterItemId: string) =>
    http.post<ItemUseView>(`/api/characters/${characterId}/items/${characterItemId}/use`)
}

/**
 * 角色卡**天赋 / 技能**（契约 **§37.3**，-b；**契约 §94** 起「授予即装配」）。6 个写读端点：
 * 查看 / 授予天赋 / 解除授予天赋 / 授予技能 / 解除授予技能 / 刷新同步。
 *
 * 三条口径（照抄 §94，别在面板里另算）：
 * 1. **权限全部「卡主」**（NPC 卡主 = 店家、玩家卡主 = 玩家；同一套 `/api/characters/{id}/...`）：
 *    非卡主 → `40302`；卡不存在 / 类别不符 → `40406`；
 * 2. **授予即装配**（§94.2）：天赋授予即 `EFFECTIVE`、技能授予即 `EQUIPPED` 并**当场判职业槽位上限**
 *    （超了 `40933`）；「解除授予」= 行置 `INVALID` / `UNEQUIPPED` 并腾出槽位，**之后可重新授予**
 *    （旧行被重新激活，不再 `40934`）。`40934` 只在**当前已授予**时触发；
 * 3. **刷新同步只自动加 RACE / PROFESSION 来源**（§37.4 / §94.3）：卡上没有行就补并**直接授予**
 *    （技能占槽，剩余槽位不足的跳过并在 `skippedSkills` 点名），来源不在目标集合就解除授予（不删行）；
 *    `MANUAL` 行永不被自动改动。
 *
 * 写接口响应形状契约未冻结 → 返回 `unknown`；面板一律**重读** {@link get}（{@link refresh} 除外：
 * 它返回与 GET 同一形状，另带 `skippedSkills`）。
 */
export const characterAbilityApi = {
  /**
   * 面板读：`{characterId, skillSlotLimit, equippedSkillCount, talents, skills, skippedSkills}`（行按 `createdAt` 升序；
   * `skippedSkills` 只有 refresh 会填，这里恒空数组）。
   *
   * （批次 138 / D161 续，契约 §130.5）可选第二参 `campaignCharacterId` = 本战役角色行 ID：
   * 传了就读该战役的**天赋 / 技能镜像副本**，不传 = 旧行为（实际卡）；只有战役内的 NPC 卡才该传。
   */
  get: (characterId: string, campaignCharacterId?: string | null) =>
    http.get<CharacterAbilitiesView>(
      withCampaignCharacterId(`/api/characters/${characterId}/abilities`, campaignCharacterId)
    ),

  /**
   * 授予天赋：定义必须启用（否则 `40000`）；**当前已授予** → `40934`；
   * 已解除的旧行会被**重新激活**（不报错）。
   */
  grantTalent: (characterId: string, talentId: string, campaignId?: string) =>
    http.post<unknown>(withCampaign(`/api/characters/${characterId}/talents`, campaignId), { talentId }),

  /** **解除授予**天赋（`EFFECTIVE → INVALID`，**幂等**）；行不存在 / 不属于该卡 → `40424`。 */
  revokeTalent: (characterId: string, characterTalentId: string, campaignId?: string) =>
    http.post<unknown>(
      withCampaign(`/api/characters/${characterId}/talents/${characterTalentId}/revoke`, campaignId)
    ),

  /**
   * 授予技能：**授予即装配**（§94.2）。定义必须启用；当前已授予 → `40934`；
   * **槽位上限 = 卡职业 `skill_slot_limit`（空 / 无职业 → 3），超上限 → `40933`**。
   */
  grantSkill: (characterId: string, skillId: string, campaignId?: string) =>
    http.post<unknown>(withCampaign(`/api/characters/${characterId}/skills`, campaignId), { skillId }),

  /** **解除授予**技能（`EQUIPPED → UNEQUIPPED`，**幂等**，腾出槽位）；行不存在 → `40424`。 */
  revokeSkill: (characterId: string, characterSkillId: string, campaignId?: string) =>
    http.post<unknown>(
      withCampaign(`/api/characters/${characterId}/skills/${characterSkillId}/revoke`, campaignId)
    ),

  /**
   * **刷新同步**（§37.4 规则 1–4 + §94.3）：按卡当前种族 / 职业的**启用**自带清单补行并**直接授予**
   * （技能占槽，剩余槽位不足的不授予、记进 `skippedSkills`）；来源不在目标集合的行解除授予；
   * `MANUAL` 行不动。返回与 {@link get} 同一形状。
   */
  refresh: (characterId: string, campaignId?: string, campaignCharacterId?: string) =>
    http.post<CharacterAbilitiesView>(
      withCampaign(`/api/characters/${characterId}/abilities/refresh`, campaignId) +
        (campaignCharacterId
          ? `${campaignId ? '&' : '?'}campaignCharacterId=${encodeURIComponent(campaignCharacterId)}`
          : '')
    ),

  /**
   * **战斗外施放技能**（契约 **§39.3-B / §39.5**；
   * §41.3 **行为变更**：扣消耗后为目标角色生成**跨战斗的角色状态**）。
   *
   * character-scoped 版本：目标恒为**该角色本人**，扣该角色的点数，生成的角色状态挂在它身上。
   * 要求技能定义 `buffDurationRounds ≥ 1` 且有可施放效果行，否则 `40938`（被动技能也 `40938`）。
   *
   * 权限同 {@link characterItemApi.use}（卡主 / 进行中战役的店家 / 管理员，否则 `40302`）；
   * 技能定义必须存在且启用（`40423`）、角色已拥有且 `EQUIPPED`（否则 `40000`）；
   * 资源不足 / 物品不够 → `40937`（message 写明哪种）；物品多件候选未指定 → `40961`。
   * 返回 {@link SkillCastView}（含本次**实际扣减**的 `costs` 与生成的 `states`）。
   *
   * 要给**本战役的其它卡**施放：用 {@link campaignCharacterApi.castSkill}（新增）。
   */
  skillCast: (
    characterId: string,
    characterSkillId: string,
    /** 物品消耗选哪件（契约 §39.6）：只在技能有 ITEM 消耗且候选多于一件时给；body 可空。 */
    costItems: { skillCostId: string; characterItemId: string }[] = []
  ) =>
    http.post<SkillCastView>(`/api/characters/${characterId}/skills/${characterSkillId}/cast`, {
      costItems: costItems.length > 0 ? costItems : null
    })
}

/**
 * 玩家仓库（契约 **§31**）。
 *
 * 两条权力线**分开**（§31.3），别在这个对象里混：
 * - 玩家本人：{@link mine}、{@link toCharacter}（非 `PLAYER` 调用 → `40300`）；
 * - 店家（限本组）/ 管理员：{@link summary} / {@link adjustCapacity} / {@link grant}
 *   （目标不存在 `40400`、目标不是玩家 `40000`、跨组 `40925`、组停用 `40902`）。
 *
 * 口径（§31.5，形状不变但语义变了）：
 * - 玩家卡的「加物品」直接拒绝（`40000`）——物品只能从本人仓库取出；
 * - 卸下 / 移除玩家卡物品 → 回仓库（仓库放不下 `40017`，整笔回滚）；
 * - NPC 卡保持原语义（加物品、卸下回背包、移除 = 丢弃）。
 */
export const warehouseApi = {
  /** 本人仓库：容量 / 已占 / 明细（只含持有中的行）。首次访问由后端**懒建**（容量 100）。 */
  mine: () => http.get<WarehouseView>('/api/warehouse'),

  /** 目标玩家仓库**摘要**（容量 / 已占，不含明细）：店家限本组，管理员不受限。 */
  summary: (userId: string) => http.get<WarehouseSummaryView>(`/api/warehouse/${userId}`),

  /**
   * 调整目标玩家仓库容量：整数 `0 ≤ capacity ≤ 999`（否则 `40000`）；
   * 低于当前已占体积 → `40926`；成功写 1 行操作日志 `WAREHOUSE_CAPACITY_ADJUST`。
   * 响应 = 摘要（新容量与已占）。
   */
  adjustCapacity: (userId: string, capacity: number) =>
    http.put<WarehouseSummaryView>(`/api/warehouse/${userId}/capacity`, { capacity }),

  /**
   * 向目标玩家仓库**发放**物品（`{itemId, quantity}`）：不可堆叠物品 `quantity` 必须为 1；
   * 发放后可堆叠物品合并单行；发放后体积超容量 → `40017`。响应 = 摘要。
   */
  grant: (userId: string, body: { itemId: string; quantity: number }) =>
    http.post<WarehouseSummaryView>(`/api/warehouse/${userId}/items`, body),

  /**
   * **取货到卡**：从本人仓库行扣数量、角色卡加行（事务，合并规则沿用加物品）。
   * 仓库行不属于本人 / 不是持有中 → `40420`；角色卡校验 `40406` / `40302`；数量越界 `40000`；
   * 散放体积 / 背包前置 `40013` / `40014`（§31.4）。响应 = 更新后的 `CharacterItemsView`。
   */
  toCharacter: (warehouseItemId: string, body: { characterId: string; quantity: number }, campaignId?: string) =>
    http.post<CharacterItemsView>(
      withCampaign(`/api/warehouse/items/${warehouseItemId}/to-character`, campaignId),
      body
    )
}

/**
 * 店家侧「玩家仓库」名单（契约 **§53.4**）。
 *
 * 一个只读端点 `GET /api/shop/players`（`SHOP_OR_ADMIN`）→ `PlayerBriefView[]`（**3 字段**：
 * `userId` / `loginName` / `nickname`，与 {@link playerApi.search} 同形状，不新增 DTO）：
 * - 管理员 → 全部 `PLAYER` 账号；
 * - 店家（`group_id` 非空）→ **同组** `PLAYER`；
 * - 店家（`group_id` 为空）→ 仅 `group_id` 为空的 `PLAYER`（**不返回全部**）。
 *
 * 排序 `created_at` 倒序 + `user_id` 升序（确定性）；**不分页、不收关键字**——本页是「本组玩家」的
 * 完整名单，搜索在前端本地过滤（`views/warehouse/ShopPlayerWarehouseView.vue`）。
 * 玩家调用 → `40300`；匿名 → `40100`。不返回手机号 / 状态 / 组名（与 `/api/players` 同一条隐私口径）。
 *
 * 本端点只读：调容量 / 发放仍走 {@link warehouseApi.adjustCapacity} / {@link warehouseApi.grant}（组闸不变）。
 */
export const shopPlayerApi = {
  list: () => http.get<PlayerBriefView[]>('/api/shop/players')
}

/**
 * 店铺价格（契约 **§32**）。
 *
 * 两条权力线：
 * - **玩家**：只看 {@link prices}（本组可买物品与各货币最低价，只含启用物品 / 货币，**无价不出现**）；
 * - **店家（自己）/ 管理员**：{@link pricesOf} 看该店家全部价格行、{@link setPrice} upsert 一条价。
 *   店家只能改自己（否则 `40302`）；管理员可代任意 **SHOP** 账号（目标非 SHOP → `40000`）。
 *
 * 价格行**只增改不删**（没有删除端点，改价即覆盖，§32.9 效力边界）。
 */
export const shopApi = {
  /**
   * 玩家商店：本组可买物品与各货币最低价。
   *
   * 响应行 `{itemId, itemName, itemType, volume, stackable, prices:[{currencyItemId, currencyName, unitPrice}]}`；
   * 「最低价」= 本组内状态正常的店家、组启用的店家对同一 `(item, currency)` 的最小单价。
   * **无价不出现**——「未定价」在界面上的表现是这件物品不在列表里。
   */
  prices: () => http.get<ShopItemView[]>('/api/shop/prices'),

  /** 该店家全部价格行（店家只能看自己，管理员任意 SHOP）。目标非 SHOP → `40000`。 */
  pricesOf: (shopId: string) => http.get<ShopPriceRowView[]>(`/api/shop/${shopId}/prices`),

  /**
   * **upsert** 一条价（`{price}`，整数 1..999999）：同一 `(shopId, itemId, currencyItemId)`
   * 存在则改价、不存在则新建。物品必须启用（`40415` / `40000`）；货币必须
   * `is_currency = 1`（否则 `40000`）；店家改别人的店 → `40302`。响应 = 该价格行。
   */
  setPrice: (shopId: string, itemId: string, currencyItemId: string, price: number) =>
    http.put<ShopPriceRowView>(`/api/shop/${shopId}/prices/${itemId}/${currencyItemId}`, { price })
}

/**
 * 交易（契约 **§32**）。
 *
 * 三条纪律（§32.3 / §32.5，页面照此做，不另算）：
 * 1. **只动仓库**：购买 / 出售 / P2P 一律只读写 `T_WAREHOUSE_ITEM`，角色卡物品不参与；
 * 2. **购买按本组最低价、出售回收价 = floor(最低价 × 50%)**（为 0 → `40000`）；
 * 3. **P2P 限同组、不能与自己交易**（`40925` / `40929`），发起时软校验、确认时硬校验。
 *
 * 写接口响应形状统一 = {@link TradeView}（含明细）。
 */
export const tradeApi = {
  /**
   * 购买：body `{itemId, quantity, currencyItemId}`。按本组最低价付款，**只动仓库**。
   * 判序（§32.5）：未定价 `40000` → 物品 / 货币校验 → 数量 → 货币不足 `40927` → 入库体积超容量 `40017`。
   */
  buy: (body: { itemId: string; quantity: number; currencyItemId: string }) =>
    http.post<TradeView>('/api/trade/buy', body),

  /**
   * 出售：body `{itemId, quantity, currencyItemId}`。回收单价 = `floor(最低价 / 2)`，
   * 为 0 → `40000`；仓库持有不足 → `40928`；货币体积 0、不占容量。
   */
  sell: (body: { itemId: string; quantity: number; currencyItemId: string }) =>
    http.post<TradeView>('/api/trade/sell', body),

  /**
   * 发起 P2P：body `{counterpartyUserId, give:[{itemId,quantity}], receive:[{itemId,quantity}]}`。
   * `give` / `receive` **可一侧为空（允许纯赠予）**，两侧都空 → `40000`；
   * 对方不存在 / 非玩家 `40400` / `40000`；自己 `40929`；跨组 `40925`；
   * 发起人仓库不足 `40928`；对方接收后容量不足 `40017`。**发起时不预扣任何物品**。
   */
  createRequest: (body: { counterpartyUserId: string; give: TradeItemSpec[]; receive: TradeItemSpec[] }) =>
    http.post<TradeView>('/api/trade/requests', body),

  /**
   * 待确认的 P2P 请求（默认 `incoming` = 别人发给我、等我处理）。
   *
   * 契约原文：「含对方昵称 / userId 与明细」；只返回 `PENDING`。
   */
  requests: (direction: 'incoming' | 'outgoing' = 'incoming') =>
    http.get<TradeRequestView[]>(`/api/trade/requests?direction=${direction}`),

  /** 确认（只有对方能确认，否则 `40302`）：状态必须 `PENDING`（否则 `40902`），硬校验后 `COMPLETED`。 */
  confirm: (tradeId: string) => http.post<TradeView>(`/api/trade/requests/${tradeId}/confirm`),

  /** 拒绝：`PENDING → REJECTED`；已 `REJECTED` 幂等 200；已 `COMPLETED` → `40902`。 */
  reject: (tradeId: string) => http.post<TradeView>(`/api/trade/requests/${tradeId}/reject`),

  /** 本人参与的记录（含明细），按 `created_at` 倒序、最多 200 条。 */
  records: () => http.get<TradeView[]>('/api/trades')
}

/**
 * AI 托管与人工审核（契约 **§46.4**；对外协议 [AI中心协议.md](../../../docs/AI中心协议.md)）。
 *
 * 14 个端点分三组，权限口径不同，**页面按角色决定渲染入口，真正的判定在后端**：
 * - 托管配置 / 决策队列 / 处置 / 叙事（店家视图）：该战役归属**店家或管理员**，否则 `40302`，战役不可见 `40411`；
 * - 异议（`objection`）：**本战役在团玩家**；重复提异议 → `40946`；
 * - 人格绑定（`persona`）：NPC 卡主 / 同组店家 / 管理员（玩家卡 → `40000`）。
 *
 * 待审是**唯一的活动窗口**（业务规则 §18.1）：只要该战役还有 `PENDING_REVIEW` 决策，
 * 战斗行动一律 `40942`——所以页面处置完一条要及时刷新队列（`reviewDeadlineAt` 到点后
 * 读队列会惰性置 `SUSPENDED`，不是后台任务）。
 */
export const aiApi = {
  // ---------- 托管配置（整体替换）----------

  /**
   * 读托管配置 + 审核策略 + 自动轮转两字段 + `lastAutoPause`（系统自动暂停记录，无则 `null`）。
   *
   * （契约 §51.5）：**不新增端点**，只在既有响应上扩字段；`lastAutoPause` 取最近一条
   * 系统操作者写入的暂停日志。
   */
  config: (campaignId: string) => http.get<AiConfigView>(`/api/campaigns/${campaignId}/ai/config`),

  /**
   * 保存（**整体替换**）：`rules` 里没有的旧规则会被删除；规则唯一键 `(scopeType, scopeValue)`。
   * 此后起同时整体替换 `autoRotationEnabled` / `autoRotationIntervalSeconds`（缺省 `false` / `3`），
   * 所以只想改轮转时也要把 `aiEnabled` / `note` / `rules` 按当前值回传。
   */
  saveConfig: (campaignId: string, body: AiConfigSaveRequest) =>
    http.put<AiConfigView>(`/api/campaigns/${campaignId}/ai/config`, body),

  // ---------- 决策：发起 / 查询 ----------

  /**
   * 发起一次决策（主持人显式触发，**没有自动轮转**）：项目组装感知快照 + 合法动作清单，
   * 同步调 AI 中心 → 落待审（命中自动通过规则则直接执行）。
   *
   * `characterId` 必须是**该战役店家名下的 NPC 卡**且**已绑定人格**（否则 `40000`）；
   * 该战役未开启托管 / 后端配置项未就绪 → `40941`；已有待审决策 → `40942`。
   */
  trigger: (campaignId: string, body: { characterId: string; roundNo?: number }) =>
    http.post<AiDecisionDetailView>(`/api/campaigns/${campaignId}/ai/decisions`, body),

  /** 决策列表（摘要）：`status` 缺省时后端返回**全部**（页面默认筛 `PENDING_REVIEW`）。 */
  decisions: (
    campaignId: string,
    query: { status?: string; characterId?: string } = {}
  ) => {
    const qs = new URLSearchParams()
    if (query.status) {
      qs.set('status', query.status)
    }
    if (query.characterId) {
      qs.set('characterId', query.characterId)
    }
    const suffix = qs.toString()
    return http.get<AiDecisionView[]>(`/api/campaigns/${campaignId}/ai/decisions${suffix ? `?${suffix}` : ''}`)
  },

  /** 三段式详情：请求原文 / 回执原文 / 合法动作清单 + 处置与异议 / 回滚字段。 */
  decision: (campaignId: string, decisionId: string) =>
    http.get<AiDecisionDetailView>(`/api/campaigns/${campaignId}/ai/decisions/${decisionId}`),

  // ---------- 决策：处置 ----------

  /**
   * 通过 → 校验并执行（`MOVE` / `ATTACK` / `USE_ITEM` 复用既有战斗服务；
   * `SAY` / `NARRATE` 写叙事消息；`END_TURN` 结束行动窗口）。
   * 校验 / 执行失败不报错，而是把决策置 `REJECTED` 并带反馈（契约 §46.4 第 6 行）。
   */
  approve: (campaignId: string, decisionId: string) =>
    http.post<AiDecisionView>(`/api/campaigns/${campaignId}/ai/decisions/${decisionId}/approve`),

  /** 打回（带反馈）：成功 → 该行 `REJECTED` 且**同一事务内**用 `attemptNo + 1` 重新请求 AI 中心。 */
  reject: (campaignId: string, decisionId: string, feedback?: string) =>
    http.post<AiDecisionView>(
      `/api/campaigns/${campaignId}/ai/decisions/${decisionId}/reject`,
      feedback ? { feedback } : {}
    ),

  /** 代打：主持人直接给 6 类动作之一；`PENDING_REVIEW` / `REJECTED` / `SUSPENDED` 可用。 */
  override: (campaignId: string, decisionId: string, body: AiOverrideRequest) =>
    http.post<AiDecisionView>(`/api/campaigns/${campaignId}/ai/decisions/${decisionId}/override`, body),

  /** 超时暂停（`SUSPENDED`）后恢复为待审，并**重置 60 秒**。 */
  resume: (campaignId: string, decisionId: string) =>
    http.post<AiDecisionView>(`/api/campaigns/${campaignId}/ai/decisions/${decisionId}/resume`),

  /** 玩家提异议（**本战役在团玩家**；只有已执行 `EXECUTED` 的决策可提；重复 → `40946`）。 */
  objection: (campaignId: string, decisionId: string, reason?: string) =>
    http.post<AiDecisionView>(
      `/api/campaigns/${campaignId}/ai/decisions/${decisionId}/objection`,
      reason ? { reason } : {}
    ),

  /** 店家逻辑回滚（`EXECUTED` → `ROLLED_BACK`）：只改状态、撤回叙事可见性与审计，**不反算**。 */
  rollback: (campaignId: string, decisionId: string, reason?: string) =>
    http.post<AiDecisionView>(
      `/api/campaigns/${campaignId}/ai/decisions/${decisionId}/rollback`,
      reason ? { reason } : {}
    ),

  // ---------- 叙事消息 ----------

  /**
   * 叙事消息列表（按创建时间升序）：玩家只读 `VISIBLE`；
   * 店家 / 管理员带 `includeRolledBack = true` 可看已撤回（服务端只对宿主生效）。
   */
  narrative: (campaignId: string, includeRolledBack = false) =>
    http.get<AiNarrativeView[]>(
      `/api/campaigns/${campaignId}/ai/narrative?includeRolledBack=${includeRolledBack ? 'true' : 'false'}`
    ),

  // ---------- NPC 人格绑定 ----------

  /** 读 NPC 卡的人格绑定（`personaId` 为空 = 未绑定）。 */
  persona: (characterId: string) => http.get<AiPersonaView>(`/api/characters/${characterId}/persona`),

  /** 绑定 / 解绑（传空串 = 解绑）：只有 NPC 可以绑定（玩家卡 → `40000`）。 */
  bindPersona: (characterId: string, personaId: string) =>
    http.put<AiPersonaView>(`/api/characters/${characterId}/persona`, { personaId })
}

/**
 * 职业经验曲线维护（契约 **§50.2**）——「基础数据维护」页第 4 个页签。
 *
 * 口径（照抄 §50.1 / §50.2，别在页面里另解释）：
 * - 路径前缀 `/api/professions/{professionId}/level-exp`；职业不存在 → `40418`（复用既有码值），
 *   曲线行不存在**或不属于该职业** → `40429`（本批新增）；
 * - 读：**登录即可**。`list()` 默认只返回**启用**行（按 `professionLevel` 升序）；
 *   管理员带 `status=DISABLED` 看停用行（非管理员带 → `40300`）；
 * - 写：**仅管理员**（非管理员 → `40300`）。新增行 `levelExpId` 服务端生成、**一律启用**起步；
 *   `PUT` **只收 `requiredExp`**（不收 `professionLevel` / `status`）；启停走独立端点且**幂等**；
 * - **没有删除**（沿「已引用码值不可删」口径，删除一律用停用表达）——所以页面上只有启停。
 */
export const professionCurveApi = {
  /**
   * 该职业的曲线行（按 `professionLevel` 升序）。
   *
   * 缺省 `status` = 只返回启用行；管理员带 `'DISABLED'` 才拿到停用行。
   * 维护页要「启用 ∪ 停用」两段都看，所以调用方按 `levelExpId` 合并两次读。
   */
  list: (professionId: string, status?: 'ENABLED' | 'DISABLED') =>
    http.get<ProfessionCurveView[]>(
      `/api/professions/${professionId}/level-exp${status ? `?status=${status}` : ''}`
    ),

  /** 管理员新增一行（`professionLevel` 1..999 / `requiredExp` 1..999999；越界 `40000`，同等级 `40947`）。 */
  create: (professionId: string, body: CreateProfessionCurveRequest) =>
    http.post<ProfessionCurveView>(`/api/professions/${professionId}/level-exp`, body),

  /** 管理员**只改所需经验**（整体替换；行不存在 / 不属于该职业 → `40429`）。 */
  update: (professionId: string, levelExpId: string, body: UpdateProfessionCurveRequest) =>
    http.put<ProfessionCurveView>(`/api/professions/${professionId}/level-exp/${levelExpId}`, body),

  /** 启用（**幂等**：已启用再调仍 200）；行不存在 / 不属于该职业 → `40429`。 */
  enable: (professionId: string, levelExpId: string) =>
    http.post<ProfessionCurveView>(`/api/professions/${professionId}/level-exp/${levelExpId}/enable`),

  /**
   * 停用（**幂等**）。停用一行 = **该级门槛消失**，升级判定按剩余启用行继续；
   * 已超过该级的角色不会被降级（§50.10 效力边界）。
   */
  disable: (professionId: string, levelExpId: string) =>
    http.post<ProfessionCurveView>(`/api/professions/${professionId}/level-exp/${levelExpId}/disable`)
}

// ---------- 增减益（契约 §70）----------
//
// 三组端点**按层分开**，不要混着调（业务规则契约 §28 R1）：
// - {@link buffApi} = **定义层**（`T_BUFF` + `T_BUFF_EFFECT`），店家 / 管理员维护；
// - {@link mapCellBuffApi} = **模板层**（`T_MAP_CELL_BUFF`），只在地图编辑里用；
// - {@link campaignBuffApi} = **实例层**（`T_CAMPAIGN_BUFF`），战役桌面用。
//
// 权限与可见范围照技能 / 天赋定义（§70.3 照 §68.3 / §68.4）：
// 读 = 登录即可但**按组过滤**（范围外与不存在都是 `40432`）；写 = `SHOP_OR_ADMIN` 且
// 店家只能改自己创建的（`creatorId` 为空的历史定义只有管理员能动，否则 `40302`）。

/**
 * 增减益**定义**（契约 **§70.3**，6 个端点）。
 *
 * 口径（照抄 §70.3 / §70.4，别在页面里另解释）：
 * - 列表默认只出**启用**项；{@link listDisabled} 给维护页看停用项（`?status=DISABLED`）；
 * - 新建恒 `status = ENABLED`，`creator_id` 由服务端按令牌填（**请求体里没有这一项**）；
 * - `PUT` **整体替换**（`effects` 先删后插）；**不收 `status`**（启停走 {@link enable} / {@link disable}，幂等）；
 *   **没有删除**；
 * - `durationRounds` 可选、缺省 1，给值必须 1..99（`40000`）；
 * - `effects` 至少 1 条；`effectValue` 非 0 且 |v| ≤ 999；`effectTarget = ATTR` 时必须给 `attrCode`
 *   （字典 `CHAR_ATTR`），其它目标 `attrCode` 必须为空；同一增减益内 `(effectTarget, attrCode)` 不得重复。
 *
 * 错误码：`40432` 不存在 / 不可见 · `40302` 改别人建的定义 · `40000` 字段校验。
 */
export const buffApi = {
  list: () => http.get<BuffView[]>('/api/buffs'),

  /** 维护页用：**停用**的增减益列表（`?status=DISABLED`；店家 / 管理员可传 → 否则 `40300`）。 */
  listDisabled: () => http.get<BuffView[]>('/api/buffs?status=DISABLED'),

  /** 详情：任意状态可读（但按 §70.5 的可见范围，范围外 `40432`）；响应带 `effects`。 */
  get: (buffId: string) => http.get<BuffView>(`/api/buffs/${buffId}`),

  /** 建增减益（店家 / 管理员）：`creator_id` 由服务端按令牌填（§70.3）。 */
  create: (body: SaveBuffRequest) => http.post<BuffView>('/api/buffs', body),

  /** 改增减益（**整体替换**）：店家只能改自己建的（`40302`）；管理员不限。 */
  update: (buffId: string, body: SaveBuffRequest) => http.put<BuffView>(`/api/buffs/${buffId}`, body),

  /** 启用（**幂等**）；归属判定同 {@link update}。 */
  enable: (buffId: string) => http.post<BuffView>(`/api/buffs/${buffId}/enable`),

  /**
   * 停用（**幂等**；归属判定同 {@link update}）。停用后**不能新施加、不能新挂靠**（`40000`），
   * 但**已存在的战役实例行照原回合数走完**（§70.4 第 6 条）。
   */
  disable: (buffId: string) => http.post<BuffView>(`/api/buffs/${buffId}/disable`)
}

/**
 * **地图格挂靠**（契约 **§70.6**，3 个端点；模板层 `T_MAP_CELL_BUFF`）。
 *
 * 口径（照抄 §70.6）：
 * - 地图归属走 `MapService#requireOwnedBy`（不是我的图 → `40407`，**不是 40302**）；
 * - 判序：地图归属（`40407`）→ 格子属于该图（`40407`）→ 增减益存在（`40432`）→
 *   增减益启用（`40000`）→ **组闸（`40311`）** → `durationRounds` 1..99（`40000`）；
 * - `upsert` **幂等**：同一格同一增减益已存在 → 只改持续回合（§28 R4「重复挂靠 = 刷新持续回合」）；
 * - `durationRounds` 缺省 → 取 `T_BUFF.duration_rounds`；
 * - `remove` 对不存在的挂靠行**幂等成功**（前端「取消挂靠」重复点不该报错）；
 * - **改动只向前生效**（§28 R8）：已建战役里物化出来的实例行不受影响。
 */
export const mapCellBuffApi = {
  /** 该图**全部**格挂靠行（按 `row_no, col_no, created_at` 升序）。 */
  list: (mapId: string) => http.get<MapCellBuffView[]>(`/api/maps/${mapId}/cell-buffs`),

  /**
   * upsert 一条挂靠（body 只有可选 `durationRounds`）：存在则只改持续回合。
   *
   * 缺省回合时**显式发空对象**（后端取定义默认值）；`http.put` 的 body 缺省本身就是 `{}`，
   * 这里写清楚是为了让「不改回合数」这件事在调用处一眼可见。
   */
  upsert: (mapId: string, mapCellId: string, buffId: string, durationRounds?: number) =>
    http.put<MapCellBuffView>(
      `/api/maps/${mapId}/cells/${mapCellId}/buffs/${buffId}`,
      durationRounds === undefined ? {} : { durationRounds }
    ),

  /** 取消挂靠（**物理删除模板行**；对不存在的挂靠幂等成功）。 */
  remove: (mapId: string, mapCellId: string, buffId: string) =>
    http.post<unknown>(`/api/maps/${mapId}/cells/${mapCellId}/buffs/${buffId}/remove`)
}

/**
 * **战役增减益实例**（契约 **§70.7**，3 个端点；实例层 `T_CAMPAIGN_BUFF`）。
 *
 * 口径（照抄 §70.7）：
 * - 读 = 战役可见者（`?targetType=MAP_CELL|CHARACTER` 可过滤）；
 * - 施加只**施加到角色**（`{campaignCharacterId, buffId, durationRounds?}`）：格上的实例行由
 *   `MapCellBuffManager#materializeChapter` 物化产生，**不从这个端点写**（§70.1 第 10 条）；
 * - 施加**即时结算类效果立刻写角色卡**（封顶且不低于 0；生命降到 0 → 该战役该角色 `UNFIGHTABLE`）；
 *   属性类不落列，读取时按定义展开；
 * - 同一角色同一增减益只有一份：已存在 → **刷新剩余回合**、不新增行（即时效果每次都结算，§70.14 第 1 条）；
 * - `remove` 物理删除该行，不存在 → 幂等成功；
 * - 回合递减在 `advanceCampaignRound` 里做（先 tick 再 `round_no + 1`），**没有前端可调的 tick 端点**。
 *
 * 错误码：`40411` 战役不可见 / 不是该战役店家 · `40414` 角色不在本战役 `ACTIVE` ·
 * `40432` 增减益不存在 · `40000` 停用 / 回合越界。
 */
export const campaignBuffApi = {
  /** 本战役**全部**实例行；`targetType` 可选 `MAP_CELL` / `CHARACTER`。 */
  list: (campaignId: string, targetType?: 'MAP_CELL' | 'CHARACTER') =>
    http.get<CampaignBuffView[]>(
      `/api/campaigns/${campaignId}/buffs${targetType ? `?targetType=${targetType}` : ''}`
    ),

  /** 施加到**角色**（`SHOP_OR_ADMIN` 且是该战役店家）。 */
  apply: (campaignId: string, body: SaveCampaignBuffRequest) =>
    http.post<CampaignBuffView>(`/api/campaigns/${campaignId}/buffs`, body),

  /** 移除一条实例行（物理删除；不存在幂等成功）。 */
  remove: (campaignId: string, campaignBuffId: string) =>
    http.post<unknown>(`/api/campaigns/${campaignId}/buffs/${campaignBuffId}/remove`)
}

// ---------- OAuth 授权与解除授权（契约 §87；后端 `OAuthMyController` / `OAuthAdminController`）----------
//
// 口径（照抄契约 §87.4 / §87.5，别在页面里另解释）：
// - 用户自助 3 个端点**只操作「我自己」的授权**：身份一律取后端令牌（`CurrentUser.id()`），
//   路径 / 请求体里**没有 userId**——所以「越权解除别人的授权」在形式上不存在；
//   单条解除再叠一层归属校验（不是我的 → `40302`，**不是 404**：不提供「这个 id 存不存在」的探测通道）；
// - 管理员 4 个端点一律 `hasRole('ADMIN')`（店家 / 玩家 → `40300`）；
// - **解除 = 同事务三件事**：授权行置 `REVOKED` + 该授权下未过期令牌全部置 `REVOKED` + 写一条留痕；
// - **7 个端点都没有请求体**，所以这里全是无 body 的 `post`（`http.post` 缺省发 `{}`，后端容器忽略）。

/**
 * 用户自助的授权管理（`/api/oauth/**`，**登录即可**，不额外要角色）。
 *
 * 「我的授权」页（`views/auth/MyAuthorizationsView.vue`）是唯一消费方。
 */
export const oauthMyApi = {
  /** 我授过权的客户端列表——**含已解除的行**（页面让已解除的行置灰），按授权时间倒序，后端不分页。 */
  myAuthorizations: () => http.get<MyAuthorizationView[]>('/api/oauth/my-authorizations'),

  /**
   * 解除**单条**授权。路径里是 {@link MyAuthorizationView.authorizationId}（授权主键），
   * **不是 `clientId`**——两个字段名字都像「客户端」但含义完全不同，混用会得到 `40302`。
   *
   * 幂等：已解除的再解除仍 200（`revokedTokenCount = 0`，且**不再写第二条留痕**），
   * 所以双击 / 并发点不会在审计里留下两次解除事件。
   */
  revoke: (authorizationId: string) =>
    http.post<RevokeResult>(
      `/api/oauth/my-authorizations/${encodeURIComponent(authorizationId)}/revoke`
    ),

  /** 解除我的**全部生效中**授权；已解除的行不受影响（R5：旧的 REVOKED 行保留、不覆盖、不物理删）。 */
  revokeAll: () => http.post<RevokeAllResult>('/api/oauth/my-authorizations/revoke-all')
}

/**
 * 管理员的 OAuth 客户端管控（`/api/admin/oauth/**`，**仅 `ADMIN`**；店家 / 玩家 → `40300`）。
 *
 * 「OAuth 客户端」页（`views/admin/OAuthClientsView.vue`）是唯一消费方。
 */
export const oauthAdminApi = {
  /** 全部客户端（含禁用）+ 每个的授权数 / 活跃授权数 / 活跃令牌数；建得最晚的在前。 */
  clients: () => http.get<AdminClientView[]>('/api/admin/oauth/clients'),

  /**
   * 禁用客户端（R4 的落点）：**级联解除该客户端名下全部用户的授权 + 吊销全部令牌**。
   *
   * 幂等：已禁用时再调不会重复留痕。禁用后连「刷新令牌换新令牌」都会被拒
   * （SAS 直接查不到这个客户端），所以界面文案必须说清「该客户端的用户需要重新授权」。
   */
  disableClient: (clientId: string) =>
    http.post<AdminClientView>(`/api/admin/oauth/clients/${encodeURIComponent(clientId)}/disable`),

  /** 恢复启用。**不恢复已解除的授权**（用户在禁用期间被级联解除的必须重新走授权流程，kickoff §4.4）。 */
  enableClient: (clientId: string) =>
    http.post<AdminClientView>(`/api/admin/oauth/clients/${encodeURIComponent(clientId)}/enable`),

  /**
   * 同意 / 解除留痕查询，一律**按时间倒序**。
   *
   * 三个筛选项都可省略、可任意组合（后端按 `clientId` / `operatorId` / `actionType` 判）：
   * - `clientId`：OAuth 客户端标识（**第三方可见的那一串，不是内部主键**）——注意**没有「按客户端名」这个参数**，
   *   所以「按名字搜」只能由页面在前端做（见 `OAuthClientsView` 的注释）；
   * - `operatorId`：操作人的 `T_USER.user_id`；
   * - `actionType`：`GRANT` / `USER_REVOKE` / `ADMIN_REVOKE` / `CLIENT_DISABLED`。
   *
   * `http.get` 不收 params，所以这里手工拼 query（与 `adminApi.listUsers` 同一写法，不引第三方库）。
   */
  consentLogs: (query: { clientId?: string; operatorId?: string; actionType?: string } = {}) => {
    const qs = new URLSearchParams()
    if (query.clientId) {
      qs.set('clientId', query.clientId)
    }
    if (query.operatorId) {
      qs.set('operatorId', query.operatorId)
    }
    if (query.actionType) {
      qs.set('actionType', query.actionType)
    }
    const suffix = qs.toString()
    return http.get<ConsentLogView[]>(`/api/admin/oauth/consent-logs${suffix ? `?${suffix}` : ''}`)
  }
}

/**
 * 业务规则书（只读，店家 / 管理员）。与「内容创作」菜单同一权限口径：玩家调用回 40300。
 *
 * 页面先取目录（不含正文），点某一章再按 ID 取正文；模糊查询由后端在标题与正文上做子串匹配，
 * 空白分隔多个关键词时是 AND。前端只负责传原文 q（URL 编码），不自行决定匹配规则。
 */
export const ruleBookApi = {
  toc: () => http.get<RuleBookToc>('/api/rule-book/toc'),
  chapter: (chapterId: string) =>
    http.get<RuleBookChapter>(`/api/rule-book/chapters/${encodeURIComponent(chapterId)}`),
  search: (q: string) => http.get<RuleBookSearchResult>(`/api/rule-book/search?q=${encodeURIComponent(q)}`)
}
