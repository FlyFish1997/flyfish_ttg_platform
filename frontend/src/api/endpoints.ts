import { http } from './client'
import type {
  BookshelfDetailView,
  BookshelfView,
  BuildingDetailView,
  BuildingShareView,
  BuildingView,
  CellSpec,
  CellUpsert,
  ChapterSummary,
  ChapterView,
  CopyableBuildingView,
  DictGroupView,
  DictItemView,
  MapBuildingDetailView,
  MapBuildingView,
  MapCellView,
  MapView,
  NpcCharacterView,
  ScenarioView,
  ShareView,
  SharedToMeView,
  ShelvableScenarioView,
  TokenResponse,
  UpsertCellsResponse,
  UserProfile
} from './types'

/**
 * 按模块分组的接口。**路径写在一个地方**，页面里不要再手拼 URL——
 * 后端改路径时只改这个文件（接口契约里每条都有对应章节）。
 */

export const authApi = {
  login: (loginName: string, password: string) =>
    http.post<TokenResponse>('/api/auth/login', { loginName, password }),

  /** 注册**只产生玩家账号**（Q-48）；店家账号只能由管理员建。 */
  register: (loginName: string, password: string, nickname?: string) =>
    http.post<UserProfile>('/api/auth/register', { loginName, password, nickname }),

  me: () => http.get<UserProfile>('/api/users/me')
}

export const adminApi = {
  createShop: (body: { loginName: string; password: string; nickname?: string; phone?: string }) =>
    http.post<UserProfile>('/api/admin/shops', body),

  /**
   * 账号管理（契约 §12.1）：列出**店家与玩家**，**不含管理员**（管理员之间互不管，避免自锁）。
   * `keyword` 同时匹配登录名与昵称；`userType` 缺省 = 两类都返回。
   *
   * `http.get` 不收 params，所以这里手工拼 query（不引第三方库）。
   */
  listUsers: (query: { userType?: 'SHOP' | 'PLAYER'; keyword?: string } = {}) => {
    const qs = new URLSearchParams()
    if (query.userType) {
      qs.set('userType', query.userType)
    }
    if (query.keyword) {
      qs.set('keyword', query.keyword)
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
  disableUser: (userId: string) => http.post<UserProfile>(`/api/admin/users/${userId}/disable`)
}

export const scenarioApi = {
  create: (scenarioName: string, scenarioSummary?: string) =>
    http.post<ScenarioView>('/api/scenarios', { scenarioName, scenarioSummary }),

  listMine: () => http.get<ScenarioView[]>('/api/scenarios/mine'),

  get: (scenarioId: string) => http.get<ScenarioView>(`/api/scenarios/${scenarioId}`),

  update: (scenarioId: string, body: { scenarioName?: string; scenarioSummary?: string }) =>
    http.put<ScenarioView>(`/api/scenarios/${scenarioId}`, body),

  publish: (scenarioId: string) => http.post<ScenarioView>(`/api/scenarios/${scenarioId}/publish`),
  unpublish: (scenarioId: string) => http.post<ScenarioView>(`/api/scenarios/${scenarioId}/unpublish`),
  archive: (scenarioId: string) => http.post<ScenarioView>(`/api/scenarios/${scenarioId}/archive`),
  unarchive: (scenarioId: string) => http.post<ScenarioView>(`/api/scenarios/${scenarioId}/unarchive`),

  transfer: (scenarioId: string, toUserId: string) =>
    http.post<ScenarioView>(`/api/scenarios/${scenarioId}/transfer`, { toUserId }),

  createChapter: (scenarioId: string, body: { chapterNo: number; chapterName: string; chapterContent?: string }) =>
    http.post<ChapterView>(`/api/scenarios/${scenarioId}/chapters`, body),

  listChapters: (scenarioId: string) => http.get<ChapterSummary[]>(`/api/scenarios/${scenarioId}/chapters`)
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
  create: (body: {
    characterName: string
    gender?: string
    raceId?: string
    professionId?: string
    portraitUrl?: string
    background?: string
  }) => http.post<NpcCharacterView>('/api/npc-characters', body),

  listMine: () => http.get<NpcCharacterView[]>('/api/npc-characters'),
  get: (characterId: string) => http.get<NpcCharacterView>(`/api/npc-characters/${characterId}`),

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
  ) => http.put<NpcCharacterView>(`/api/npc-characters/${characterId}`, body),

  enable: (characterId: string) => http.post<NpcCharacterView>(`/api/npc-characters/${characterId}/enable`),
  disable: (characterId: string) => http.post<NpcCharacterView>(`/api/npc-characters/${characterId}/disable`),

  transfer: (characterId: string, toUserId: string) =>
    http.post<NpcCharacterView>(`/api/npc-characters/${characterId}/transfer`, { toUserId })
}

export const mapApi = {
  /** 建图：服务端**一次性生成 n×m 个格子**（默认值在 MapDefaults）。 */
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

  /** 全部格子（按行列升序）。**这是地图底色**，落位建筑是另一层。 */
  cells: (mapId: string) => http.get<MapCellView[]>(`/api/maps/${mapId}/cells`),

  update: (mapId: string, body: { mapName?: string; mapType?: string; effectDesc?: string }) =>
    http.put<MapView>(`/api/maps/${mapId}`, body),

  /** 批量 upsert：`null`/不传的字段 = 不改。响应 `{ updated: N }`。 */
  upsertCells: (mapId: string, cells: CellUpsert[]) =>
    http.put<UpsertCellsResponse>(`/api/maps/${mapId}/cells`, { cells })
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
    )
}

export const dictApi = {
  /** 全部字典（一次拿齐，82 条量级；下拉框用）。 */
  all: () => http.get<DictGroupView[]>('/api/dicts'),

  byType: (dictType: string) => http.get<DictItemView[]>(`/api/dicts/${dictType}`)
}
