<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import type { FormInstance, FormRules } from 'element-plus'
import { characterApi, playerApi, professionApi, raceApi, raceAttrApi, assetDefaults } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { dict } from '../../stores/dict'
import CharacterItemsPanel from './CharacterItemsPanel.vue'
import CharacterAbilitiesPanel from '../../components/character/CharacterAbilitiesPanel.vue'
import CharacterEffectiveAttrs from '../../components/character/CharacterEffectiveAttrs.vue'
import { effectiveAttrText } from '../../components/character/effectiveAttrText'
import CopyableIdText from '../../components/common/CopyableIdText.vue'
import ImageUploadField from '../../components/common/ImageUploadField.vue'
import type {
  EffectiveAttrsView,
  PlayerBriefView,
  PlayerCharacterCreateRequest,
  PlayerCharacterView,
  ProfessionView,
  RaceAttrView,
  RaceView
} from '../../api/types'
import {
  QUOTA_BASE,
  QUOTA_PER_LEVEL,
  NPC_ATTR_KEYS,
  NPC_ATTR_LABELS,
  RACE_ATTR_ZERO,
  assignedPoints,
  attrDeltaOf,
  attrMaxOf,
  checkNpcAttrs,
  filledAttrKeys,
  isAttrComplete,
  quotaOf,
  raceNumbersOf,
  remainingPoints
} from './attrRules'
import type { NpcAttrKey } from './attrRules'
import { hasProfession, numText } from './progressDisplay'

/**
 * 我的角色卡（`docs/接口契约.md` §14.2，`/api/characters`）。**玩家侧主页面**。
 *
 * 四条口径直接体现在实现里：
 * 1. **建卡可写五项属性（§28.2 / D35）**：只有五项属性在**建卡**时提交，
 *    规则与店家建 NPC 卡**完全一致**（复用 `./attrRules`，不复制第二套）：五项同给同省、
 *    每项 ≥ 该种族族值、`Σ(属性 − 种族值)` **恰好等于额度**（批次 97 / §90.3 第 2/4 条 /
 *    业务规则 §42 R1–R2：额度 = `10 + 5 × max(0, 等级 − 1)`；本页等级固定 1 → 恒 10；
 *    **前端严格、后端宽松**）；剩余为 0 时输入框上限卡住，加不上去。
 *    **切种族整块重置**（§90.3 第 3 条 / §42 R3）：见 {@link applyRaceValuesToAttrs}
 *    —— **无条件**写成本次的种族值（没配值的种族值按 0 读，就填 0）。
 *    解析与推导（生命 / 精神 / 体力上限）仍由服务端做（§25.3），表单里没有这些字段。
 *    **改卡接口仍不收数值**（§28.2 末段），所以编辑态不显示数值输入、也不提交它们；
 *    （§80 批次 83）：**建卡不再提交等级**——玩家卡等级由服务端固定为 1（表单只读展示，见第 8 条）；
 * 2. **只改非空项**（与 NPC 共用同一套 `CharacterService`）：编辑**只提交真正改动过的字段**，
 *    "清空一个原有值"在后端没有口径（传空串会被当成值写进去），所以给明确提示而不是静默失败；
 * 3. **转让 = 这张卡不再属于我**：接收方必须是**玩家**账号（转给店家/管理员、转给自己都是 `40000`），
 *    选人走 §14.5 的 `GET /api/players?keyword=`（**keyword ≥ 2 字、最多 20 条**——这是契约里有意的隐私限制，
 *    所以下拉是"远程搜索"而不是一次性列全部玩家）；
 * 4. **物品面板复用 `CharacterItemsPanel`**（§26.5，补上；§31.5 改造）：
 *    玩家卡与 NPC 卡共用同一条 `/api/characters/{id}/items`（§26.3），权限按卡主由后端判；
 *    **玩家卡不能再「直接加物品」**（后端 40000），面板改为「从仓库取出」，卸下 / 移除回仓库。
 *    本页只在行上加「物品」入口，弹窗里挂同一个组件、**关闭即卸载**——再次打开重新拉取，避免展示陈旧行。
 * 5. **种族 / 职业是启用项下拉**（§27.6）：建卡表单不再手填 ID，选项显示名称、值用 ID；
 *    列表 / 详情显示名称，**拿不到名称回退 ID**。两个定义列表默认只返回启用项（§27.1）；
 *    加载失败时种族降级为手填 ID、**不挡建卡**；**职业自批次 83 起在本页只读**（见第 8 条），
 *    职业定义列表只用于把 ID 显示成名称。
 * 6. **32 位 `user_id` 展示（§28.4 / D36）**：列表里角色名下方、转让选人下拉与已选摘要里
 *    显示响应里的 `userId`（灰色小字、点击复制）；**不拿登录名 / 昵称替代**。
 * 7. **成长展示（§45.3 / §45.4 / D65 / D66）**：详情抽屉里经验显示「当前 / 到下一级还需 X」、
 *    五项属性显示「当前值 / 上限 `attrCap`」；有职业才显示职业行（职业经验同样带「到下一级还需」）。
 *    派生字段只读展示——本批没有属性上限的写入拦截点（§45.5 边界 ①），页面不拿它做校验。
 *    现有的 `my-card-detail-*` 测试位仍只包**纯数值**（上限 / 下一级所需放在同一行的 span 外面），
 *    既有冒烟的「文本等于数字」断言因此一字不改地继续成立。
 * 8. **玩家卡职业与等级固定（§80 / 业务规则 §36，批次 83，用户 2026-11-07 拍板）**：
 *    - **建卡**：职业固定「无职业」、等级固定 1，**都不渲染可编辑控件**（只读展示）；
 *      提交的 `CreatePlayerCharacterRequest` **不再带 `professionId` / `level`**
 *      （服务端也会强制忽略它们；前端不带是因为「表单里没有的东西不要假装能填」）。
 *    - **编辑**：职业同样**锁定**——显示该卡当前职业名（无职业则「无职业」）+ 一行「不可修改」提示，
 *      patch 里**不再包含 `professionId`**；历史卡（本批之前带职业）显示其职业但同样锁住（§80.1「不回溯」）。
 *      等级本来就没有编辑入口（改卡接口不收数值字段，§25.2 第 6 条；等级只由成长改，§36 R3）。
 *    - **展示**：`profession_id` 为空时列表 / 详情显示「无职业」（不再显示「—」）。
 *    - **NPC 卡不受限制**：职业可选可改、等级建卡可填（见 `NpcListView` / `NpcDetailView`）。
 *
 * ⚠️ 交接点：本页 import 的 `characterApi` / `playerApi` / `PlayerCharacterView` / `PlayerBriefView`
 * 由 Lead 串行加进 `src/api/endpoints.ts` + `types.ts`（该目录是冻结契约，我不动）。
 */
const list = ref<PlayerCharacterView[]>([])
const loading = ref(false)
const errorText = ref('')

// ---- 新建 / 编辑 ----
const dialogVisible = ref(false)
const saving = ref(false)
/** 非空 = 编辑态；空 = 新建态。 */
const editingId = ref('')
const editingOriginal = ref<PlayerCharacterView | null>(null)
const form = reactive<{
  characterName: string
  gender: string
  raceId: string
  portraitUrl: string
  background: string
  /**
   * 五项属性是建卡唯一可提交的数值（§28.2 / D35）。
   * **职业与等级不在表单里**（批次 83 / §80）：职业固定「无职业」且不可选、等级固定 1 且不可填，
   * 所以既不渲染控件、也不进请求体。
   */
  attrs: Record<NpcAttrKey, number | null | undefined>
}>({
  characterName: '',
  gender: '',
  raceId: '',
  portraitUrl: '',
  background: '',
  attrs: emptyAttrs()
})

function emptyAttrs(): Record<NpcAttrKey, number | null | undefined> {
  return { strength: undefined, constitution: undefined, spirit: undefined, agility: undefined, charm: undefined }
}

// ---- 详情（只读抽屉）----
const detailVisible = ref(false)
const detail = ref<PlayerCharacterView | null>(null)
const detailLoading = ref(false)

/**
 * 详情抽屉里的「有效属性」区（§40.3 / §40.6）：挂的是共用组件
 * `CharacterEffectiveAttrs`（与 NPC 详情页同一个），它自己按 `characterId` 拉新端点。
 *
 * 抽屉打开 = 重新拉一次（`detail` 换人时组件 `watch` 也会重拉）；物品 / 技能弹窗在列表行上，
 * 操作成功后同样发 `changed` → 若详情抽屉正开着，就顺带重拉有效属性（§40.6「刷新即更新」）。
 */
const effectiveAttrsRef = ref<InstanceType<typeof CharacterEffectiveAttrs> | null>(null)

/**
 * 有效属性数据（批次 98，2026-11-13 用户口径）：详情抽屉的五维直接显示「有效（基础+加成）」= `4（3+1）`，
 * 数据由下方 `CharacterEffectiveAttrs` 拉取后经 `@loaded` 回传——本页不另发请求、也不自己求和。
 */
const effectiveView = ref<EffectiveAttrsView | null>(null)

/** 五维格文案：`4（3+1）`（没拉到有效属性时退化成「基础（基础+0）」）。 */
function attrText(key: 'strength' | 'constitution' | 'spirit' | 'agility' | 'charm'): string {
  return effectiveAttrText(effectiveView.value, key, detail.value?.[key])
}

function reloadEffectiveAttrs(): void {
  void effectiveAttrsRef.value?.reload()
}

// ---- 物品（：复用 NPC 详情页那块面板，§26.5）----
const itemsVisible = ref(false)
const itemsRow = ref<PlayerCharacterView | null>(null)

/**
 * **战役锁**（批次 99 第二部分 / D122 / 契约 §91.9）：这张卡在**未结束战役**里 `ACTIVE` 时，
 * 战役外的管理界面不得改物品 / 装备 / 技能 / 天赋 / 立绘。读数来自视图字段 `campaignLocked`
 * （服务端判、前端不自己推），按钮禁用只是「点不出必然失败的操作」，最终拒绝在服务端（`40960`）。
 */
function campaignLocked(row: PlayerCharacterView): boolean {
  return row.campaignLocked === true
}

/** 锁定提示（按钮 title 与行内标签共用一条文案，避免两种说法）。 */
const CAMPAIGN_LOCK_HINT =
  '这张卡在战役中：物品 / 装备 / 技能 / 天赋 / 立绘只能在战役桌面里调整（战役页面里对应页签）'

// ---- 天赋 / 技能（§37.6 / D44-b：与 NPC 详情页共用 CharacterAbilitiesPanel）----
const abilitiesVisible = ref(false)
const abilitiesRow = ref<PlayerCharacterView | null>(null)

/**
 * 打开某张卡的天赋 / 技能面板（§37.3）。
 *
 * 与物品面板同一套做法：面板内部自己按 `characterId` 拉 `/api/characters/{id}/abilities`；
 * 本页不预取、不缓存——关闭时 `v-if` 把面板卸载，下次点开是**新挂载**，天然重新加载。
 */
function openAbilities(row: PlayerCharacterView): void {
  if (campaignLocked(row)) {
    return // 按钮已禁用；这里兜底防止将来有人把 disabled 去掉
  }
  abilitiesRow.value = row
  abilitiesVisible.value = true
}

// ---- 转让 ----
const transferVisible = ref(false)
const transferId = ref('')
const transferName = ref('')
const transferToUserId = ref('')
const acting = ref(false)
/** 选人下拉的候选（§14.5：只返回玩家，最多 20 条）。 */
const playerOptions = ref<PlayerBriefView[]>([])
const playerSearching = ref(false)
const playerSearchHint = ref('')

const genderItems = computed(() => dict.items('GENDER'))

/**
 * 建卡表单的校验规则（· 契约 §4.1）：**种族**与**性别**改必填，与店家建 NPC 卡同一规则。
 *
 * ⚠️ 规则**只在建卡时生效**：编辑态（`editingId` 非空）走的是「只提交改动过的字段」，
 * 后端改卡接口（PUT）也不收必填约束（§4.1 末句：「PUT（改卡）不变」）。
 * 所以模板里 `el-form-item` 的 `prop` 与 `required` 都用 `!editingId` 收窄——
 * 否则编辑一张历史卡（种族 / 性别为空）会被自己的校验挡住、永远保存不了。
 */
const createRules: FormRules = {
  characterName: [{ required: true, message: '请填写角色名', trigger: 'blur' }],
  raceId: [{ required: true, message: '请选择种族', trigger: 'change' }],
  gender: [{ required: true, message: '请选择性别', trigger: 'change' }]
}

const formRef = ref<FormInstance | null>(null)

/**
 * 立绘控件的兜底图（契约 §1.3 的 `portrait-generic.png`）。
 *
 * 建卡时种族 / 性别还没定，前端**不复刻**服务端的「种族 × 性别 → 默认立绘」映射
 * （§1.3「唯一实现」）；保存后列表 / 详情显示的是后端给的那张。
 */
const DEFAULT_PORTRAIT_URL = assetDefaults.portraitGeneric

/**
 * 种族 / 职业**定义**（· 契约 §27）：建卡下拉的数据源，列表 / 详情也用它把 ID 显示成名称。
 *
 * 两个列表默认只返回**启用项**（§27.1）。加载失败**不挡建卡**：那一项降级成手填 ID
 * （§27.6「加载失败时降级为可手填输入」），显示处按「拿不到名称回退 ID」。
 */
const raceDefs = ref<RaceView[]>([])
const professionDefs = ref<ProfessionView[]>([])
const defsLoading = ref(false)
const raceDefsError = ref('')
const professionDefsError = ref('')

const raceDefById = computed(() => {
  const m = new Map<string, RaceView>()
  for (const r of raceDefs.value) {
    m.set(r.raceId, r)
  }
  return m
})
const professionDefById = computed(() => {
  const m = new Map<string, ProfessionView>()
  for (const p of professionDefs.value) {
    m.set(p.professionId, p)
  }
  return m
})

/**
 * 种族值表（§25.5 的 `GET /api/race-attrs`）：建卡时算「种族值 / 已分配 / 剩余」用。
 *
 * **进页面拉一次**；失败也不挡建卡，只是五项种族值按 0 算（§25.1 的读法：无行 / NULL 按 0）。
 * 与 NPC 建卡共用同一套 `./attrRules`，这里不复制规则。
 */
const raceAttrs = ref<RaceAttrView[]>([])
const raceAttrLoading = ref(false)
const raceAttrError = ref('')

const raceAttrById = computed(() => {
  const m = new Map<string, RaceAttrView>()
  for (const r of raceAttrs.value) {
    m.set(r.raceId, r)
  }
  return m
})

/** 按 `raceId` **精确匹配**（与 NPC 建卡同一读法，§25.1）。 */
const matchedRace = computed<RaceAttrView | null>(() => {
  const id = form.raceId.trim()
  return id ? (raceAttrById.value.get(id) ?? null) : null
})

/** 五项种族值：匹配不到 → 全 0（契约就是这么读的，不是"未知"）。 */
const raceNumbers = computed(() => {
  const matched = matchedRace.value
  return matched ? raceNumbersOf(matched) : RACE_ATTR_ZERO
})

const assigned = computed(() => assignedPoints(form.attrs, raceNumbers.value))

/**
 * 玩家卡的**等级恒为 1**（批次 83 / §80.1：建卡不能填、服务端固定），
 * 所以本页的属性点额度**恒等于** {@link quotaOf}(1) = {@link QUOTA_BASE}（10）。
 *
 * 仍走 `attrRules#quotaOf` 而不是写死 10：额度公式只有一份实现（§42 R1），
 * 将来玩家卡放开等级时这里不用改公式、只用把 `PLAYER_CARD_LEVEL` 换成表单值。
 */
const PLAYER_CARD_LEVEL = 1

/** 总额度 = 10 + 5 × max(0, 等级 − 1)；本页等级固定 1 → 恒 10（§90.3 第 2 条）。 */
const quota = computed(() => quotaOf(PLAYER_CARD_LEVEL))

const remaining = computed(() => remainingPoints(form.attrs, raceNumbers.value, PLAYER_CARD_LEVEL))
const filledCount = computed(() => filledAttrKeys(form.attrs).length)
const attrsComplete = computed(() => isAttrComplete(form.attrs))

/**
 * **切种族整块重置**（批次 97 / 契约 §90.3 第 3 条 / 业务规则 §42 R3）：
 * 种族一变，五项属性**无条件整块写成本次的 `raceNumbers`**（已分配归 0、剩余 = 额度），
 * 不再只是「把已填旧值抬到新种族值」——从 A 切到 B 时 B 的每一项都会被改写。
 *
 * **没配种族值的种族 → 五项填 0，这是用户明确要的行为（「一律填入」），不是 bug**：
 * 没配 / 全 NULL 的种族值按 §25.1 本来就读作 0，写 0 与「填入该种族的种族值」是同一件事；
 * 用户必须**看得见填入生效**，否则会再次反馈「切了种族还是没填」。
 * 填 0 之后仍能直接建卡，靠的是 `attrRules.checkNpcAttrs` 第 5 条里「一点没分配（`Σ = 0`）合法」
 * 那个例外（§90.3 第 4 条）。`PUT /api/race-attrs/{raceId}` 是整体替换，所以「有行但五项全 0」
 * 的种族确实存在（冒烟夹具里就有）——同样照写 0、同样由 `Σ = 0` 例外兜住，
 * **不需要**在这里加任何「有没有配值」的判据（那会变成第二套口径）。
 *
 * 与 `NpcListView.vue` 的同名函数**同值同行为：两页口径必须一致**（共用 `./attrRules` 的判据，
 * UI 状态各做一份）。**首次选种族也会触发**（`raceNumbers` 从全 0 变成真值）——选了种族就该
 * 当场看到该种族的起点（哪怕起点是 0）。
 *
 * **唯一的提前返回**：`raceId` 还没选 / 种族值表没读到时（`matchedRace` 为 `null`）**不写**。
 * 这不是「配没配种族值」的判据（那个已去掉），而是「**一个种族都还没匹配到**」：此时无从谈起该种族的
 * 种族值，且种族值表加载失败会降级成手填 ID——若这时写 0，就会把「一个数值都不填」悄悄变成
 * 「提交五个 0」，手填的种族若带种族值会被后端按「低于种族值」拒（40010）。
 *
 * 这也是**用户诉求的字面边界**：用户原话是「**切换**种族时，种族值应该直接填入五维属性」——
 * 连一个种族都还没选的时候谈不上「切换」，不在那条诉求的范围内。
 *
 * ⚠️ 只在**建卡表单**里做；编辑态不显示属性输入（改卡接口不收数值，§28.2 末段），不受影响。
 */
function applyRaceValuesToAttrs(now: Record<NpcAttrKey, number>): void {
  if (!matchedRace.value) {
    return
  }
  for (const key of NPC_ATTR_KEYS) {
    form.attrs[key] = now[key]
  }
}

watch(raceNumbers, (now) => {
  applyRaceValuesToAttrs(now)
})

/** 单个属性的净增量文案（与 NPC 建卡同一写法）。 */
function deltaLabel(key: NpcAttrKey): string {
  const delta = attrDeltaOf(key, form.attrs, raceNumbers.value)
  return delta === null ? '未填' : `分配 ${delta > 0 ? '+' : ''}${delta}`
}

/**
 * 提交前要拦的问题：五项属性（§25.2 第 2/3/4/5 条的客户端镜像，批次 97 / §90 起
 * 第 5 条改成「**未分配**（`Σ = 0`）与**正好用完额度**都合法，只有 `0 < Σ ≠ 额度` 拦」——
 * **前端严格口径**，业务规则 §42 R2 / 契约 §90.3 第 4 条）。
 *
 * 等级自批次 83 起**不在本页提交**（固定 1、由服务端强制），所以这里不再跑等级校验
 * （`checkNpcLevel` 仍留给 NPC 页——NPC 建卡等级可填）；额度按 `PLAYER_CARD_LEVEL`（= 1）算，
 * 即恒为 10，与批次 97 之前的行为数字一致。
 */
const precheckIssues = computed(() => checkNpcAttrs(form.attrs, raceNumbers.value, PLAYER_CARD_LEVEL))

/** 下拉选项文案：**显示名称，值用 ID**（§27.6）；名称取不到退成 ID。 */
function raceLabel(r: RaceView): string {
  return r.raceName?.trim() || r.raceId
}

function professionLabel(p: ProfessionView): string {
  return p.professionName?.trim() || p.professionId
}

/** 列表 / 详情显示用：先查名称，**拿不到名称回退 ID**（§27.6）。 */
function raceNameOf(raceId: string | null | undefined): string {
  if (!raceId) {
    return '—'
  }
  const def = raceDefById.value.get(raceId)
  return def ? raceLabel(def) : raceId
}

function professionNameOf(professionId: string | null | undefined): string {
  if (!professionId) {
    // 批次 83（§80.1 / §36 R1）：无职业 = `profession_id` 为空 → 展示层写「无职业」，不再显示「—」
    return '无职业'
  }
  const def = professionDefById.value.get(professionId)
  return def ? professionLabel(def) : professionId
}

/**
 * 定义列表读不到时的提示（§27.6）：种族会降级为手填 ID；职业自批次 83 起在本页只读，
 * 读不到只影响「名称显示」（拿不到名称回退 ID）。
 */
const defsErrorText = computed(() => {
  const parts = [raceDefsError.value, professionDefsError.value].filter(Boolean)
  if (parts.length === 0) {
    return ''
  }
  return `${parts.join('；')}（种族已降级为手填 ID、不影响建卡；职业只影响名称显示，名称拿不到时回退显示职业 ID）`
})

/**
 * 数值字段的空值一律显示 **`0`**（批次 95 / 契约 §88.2 / 业务规则 §40 R4：后端读口已把角色数值列的
 * NULL 按 0 返回，前端格式化函数再兜一层 0）。非数值字段（时间 / 职业名）仍显示「—」。
 */
function num(value: number | null | undefined): string {
  return value === null || value === undefined ? '0' : String(value)
}

interface DetailRow {
  label: string
  value: string
  testid?: string
  /** （§45.4）：同行的**补充展示**（「到下一级还需 X」/「/ 上限 X」）。 */
  suffix?: string
}

const detailRows = computed<DetailRow[]>(() => {
  const c = detail.value
  if (!c) {
    return []
  }
  const professionRows: DetailRow[] = hasProfession(c)
    ? [
        // （§45.4）：无职业时**不显示职业行**；有职业时职业轨同样给进度
        { label: '职业等级', value: numText(c.professionLevel), testid: 'my-card-detail-profession-level' },
        {
          label: '职业经验',
          value: numText(c.professionExp),
          testid: 'my-card-detail-profession-exp',
          suffix: ` / 到下一级还需 ${numText(c.professionExpToNextLevel)}`
        }
      ]
    : []
  return [
    { label: '角色卡ID', value: c.characterId },
    { label: '归属方(userId)', value: c.userId },
    { label: '类别', value: dict.label('CHARACTER_KIND', c.characterKind) },
    { label: '状态', value: dict.label('CHARACTER_STATUS', c.status) },
    { label: '角色名', value: c.characterName },
    { label: '性别', value: dict.label('GENDER', c.gender) || '—' },
    { label: '种族', value: raceNameOf(c.raceId) },
    // 批次 83（§80.1）：`professionId` 为空显示「无职业」（`professionNameOf` 统一处理）
    { label: '职业', value: professionNameOf(c.professionId), testid: 'my-card-detail-profession' },
    // ---- 数值：空值一律显示 0（批次 95 / §88.2；建卡没填数值的卡也显示 0，不再是「—」）----
    // ：这些 `testid` 仍只包**纯数值**，补充信息放 `suffix`（既有冒烟断言不变）
    { label: '等级', value: numText(c.level), testid: 'my-card-detail-level' },
    { label: '经验', value: numText(c.exp), testid: 'my-card-detail-exp', suffix: ` / 到下一级还需 ${numText(c.expToNextLevel)}` },
    ...professionRows,
    // 批次 98（2026-11-13 用户口径）：五维显示**有效值**「4（3+1）」= 有效（基础+加成）；
    // 上限不再跟在后面重复，统一由下一格「属性上限」给出（数据来自 effective-attrs，本页不求和）。
    { label: '力量（有效）', value: attrText('strength'), testid: 'my-card-detail-strength' },
    { label: '体质（有效）', value: attrText('constitution'), testid: 'my-card-detail-constitution' },
    { label: '精神（有效）', value: attrText('spirit'), testid: 'my-card-detail-spirit' },
    { label: '敏捷（有效）', value: attrText('agility'), testid: 'my-card-detail-agility' },
    { label: '魅力（有效）', value: attrText('charm'), testid: 'my-card-detail-charm' },
    { label: '属性上限', value: numText(c.attrCap), testid: 'my-card-detail-attr-cap' },
    { label: '生命上限', value: numText(c.maxHealthPoint), testid: 'my-card-detail-max-health' },
    { label: '精神上限', value: numText(c.maxSpiritPoint), testid: 'my-card-detail-max-spirit' },
    { label: '体力上限', value: numText(c.maxStaminaPoint), testid: 'my-card-detail-max-stamina' },
    // 批次 96（契约 §89.3 / 业务规则 §41 R3）：心灵点上限 = `max(0, 等级) % 10`（推导值、恒非空 0..9）。
    // 批次 98（2026-11-13 用户口径）：**只显示上限**（当前值不在详情里出现），上限取接口 `maxMindPoint`。
    {
      label: '心灵点上限',
      value: numText(c.maxMindPoint),
      testid: 'my-card-detail-mind-point'
    },
    // 批次 86（D108）：行动点**只展示**，本批不消耗、不拦截动作；批次 98 起只显示上限。
    {
      label: '行动点上限',
      value: numText(c.actionPointCap),
      testid: 'my-card-detail-action-point'
    },
    { label: '立绘', value: c.portraitIsDefault ? '默认立绘' : (c.portraitUrl ?? '—') },
    { label: '角色介绍', value: c.background ?? '—' },
    { label: '创建时间', value: fmt(c.createdAt) },
    { label: '更新时间', value: fmt(c.updatedAt) }
  ]
})

/** 后端 message 已是人话，这里只补「这一码该怎么办」。 */
function hintOf(code: number): string {
  switch (code) {
    case 40000:
      return '参数不合法：转让对象必须是玩家账号、不能是你自己；搜索关键字至少 2 个字'
    case 40300:
      return '这个接口对账号类型有要求'
    case 40302:
      return '可见但没有写权限'
    case 40400:
      return '接收方账号不存在'
    case 40406:
      return '角色卡不存在，或它不是你的（别人的卡一律按不存在处理）'
    default:
      return ''
  }
}

function errText(e: unknown): string {
  if (e instanceof ApiError) {
    const hint = hintOf(e.code)
    return `${e.message}（错误码 ${e.code}）${hint ? '，' + hint : ''}`
  }
  return e instanceof Error ? e.message : '操作失败，请稍后再试'
}

function fmt(t: string | null): string {
  return t ? t.replace('T', ' ').slice(0, 19) : '—'
}

/** 字典色值 → 标签内联样式；字典没给颜色就用 Element Plus 默认样式。 */
function dictTagStyle(dictType: string, code: string | null | undefined): Record<string, string> {
  const color = dict.color(dictType, code)
  return color ? { backgroundColor: color, borderColor: color, color: '#fff' } : {}
}

async function load(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    list.value = (await characterApi.listMine()) ?? []
  } catch (e) {
    list.value = []
    errorText.value = errText(e)
  } finally {
    loading.value = false
  }
}

/**
 * 拉种族 / 职业**定义**（· 契约 §27.2 的 `GET /api/races` 与 `/api/professions`）：
 * 建卡下拉 + 列表 / 详情显示名称都靠它。
 *
 * 加载失败**不挡建卡**：那一项降级成手填 ID（§27.6）。两个请求互不牵连。
 */
async function loadDefinitions(): Promise<void> {
  defsLoading.value = true
  raceDefsError.value = ''
  professionDefsError.value = ''
  try {
    try {
      raceDefs.value = (await raceApi.list()) ?? []
    } catch (e) {
      raceDefs.value = []
      raceDefsError.value = e instanceof ApiError ? e.message : '读取种族列表失败'
    }
    try {
      professionDefs.value = (await professionApi.list()) ?? []
    } catch (e) {
      professionDefs.value = []
      professionDefsError.value = e instanceof ApiError ? e.message : '读取职业列表失败'
    }
  } finally {
    defsLoading.value = false
  }
}

/** 拉种族值表（§25.5，登录即可）。失败只记提示，**不挡建卡**：五项种族值按 0 算。 */
async function loadRaceAttrs(): Promise<void> {
  raceAttrLoading.value = true
  raceAttrError.value = ''
  try {
    raceAttrs.value = (await raceAttrApi.list()) ?? []
  } catch (e) {
    raceAttrs.value = []
    raceAttrError.value = e instanceof ApiError ? e.message : '读取种族值失败'
  } finally {
    raceAttrLoading.value = false
  }
}

function resetForm(): void {
  form.characterName = ''
  form.gender = ''
  form.raceId = ''
  form.portraitUrl = ''
  form.background = ''
  form.attrs = emptyAttrs()
}

function openCreate(): void {
  editingId.value = ''
  editingOriginal.value = null
  resetForm()
  dialogVisible.value = true
  // 弹窗复用：清掉上一次留下的红字（`clearValidate` 只清提示、不动值）
  void formRef.value?.clearValidate()
}

/**
 * 从视图取**自定义**立绘（§4.3）：`portraitIsDefault = true` → 空串。
 *
 * 与 NPC 详情页同一个读法：生效值不能塞回表单，否则保存一次就把默认图固化成自定义值。
 */
function customPortraitOf(c: PlayerCharacterView): string {
  return c.portraitIsDefault ? '' : (c.portraitUrl ?? '')
}

/** 立绘控件的当前值（`v-model:custom-value` 绑到表单字段）。 */
const customPortrait = computed({
  get: () => form.portraitUrl,
  set: (value: string) => {
    form.portraitUrl = value
  }
})

function openEdit(row: PlayerCharacterView): void {
  if (campaignLocked(row)) {
    return // 按钮已禁用；兜底：立绘在战役中不得从战役外修改（服务端 40960）
  }
  editingId.value = row.characterId
  editingOriginal.value = row
  form.characterName = row.characterName
  form.gender = row.gender ?? ''
  form.raceId = row.raceId ?? ''
  // 批次 83（§80.1 / §36 R3）：**职业不进表单、也不进 patch**——编辑弹窗只读展示该卡当前职业，
  // 历史卡（本批之前带职业）同样只读（「不回溯」），换职业 / 清空由服务端 400/40000 兜底。
  // （§4.3）：回填**自定义**立绘（默认立绘 → 空串），见 customPortraitOf
  form.portraitUrl = customPortraitOf(row)
  form.background = row.background ?? ''
  dialogVisible.value = true
  // 编辑态不吃建卡的必填规则（后端 PUT 不收），进来先把上次的校验提示清掉
  void formRef.value?.clearValidate()
}

/** 编辑弹窗里只读展示的职业名（§80.1）：`professionId` 为空 → 「无职业」。 */
const editingProfessionName = computed(() => professionNameOf(editingOriginal.value?.professionId))

interface CharacterPatch {
  characterName?: string
  gender?: string
  raceId?: string
  portraitUrl?: string
  background?: string
}

async function submit(): Promise<void> {
  const name = form.characterName.trim()
  if (!name) {
    ElMessage.warning('角色名必填')
    return
  }

  const original = editingOriginal.value
  /**
   * （契约 §4.1）：建卡时种族 / 性别**必填**，先本地拦一次。
   *
   * 只在建卡（`!original`）拦：改卡接口（PUT）按 §4.1 末句仍是「只改非空项」，
   * 编辑一张历史卡（种族 / 性别为空）必须仍能保存，不能被这条规则挡住。
   */
  if (!original) {
    if (!form.raceId.trim()) {
      ElMessage.warning('请选择种族')
      return
    }
    if (!form.gender.trim()) {
      ElMessage.warning('请选择性别')
      return
    }
  }
  // 建卡先本地拦一次（§28.2 镜像 §25.2 的 1–5 条）：报文与后端同码，服务端仍兜底。
  // 编辑态不提交数值（改卡接口不收），所以不跑这套校验。
  if (!original) {
    const issue = precheckIssues.value[0]
    if (issue) {
      ElMessage.warning(issue.text)
      return
    }
  }
  const patch: CharacterPatch = {}
  const cleared: string[] = []

  if (original) {
    // 编辑：**只提交改动过的字段**（后端「只改非空项」，清空没有口径）
    if (name !== original.characterName) {
      patch.characterName = name
    }
    const gender = form.gender.trim()
    if (gender !== (original.gender ?? '')) {
      if (gender === '') {
        cleared.push('性别')
      } else {
        patch.gender = gender
      }
    }
    const raceId = form.raceId.trim()
    if (raceId !== (original.raceId ?? '')) {
      if (raceId === '') {
        cleared.push('种族ID')
      } else {
        patch.raceId = raceId
      }
    }
    // 批次 83（§80.1 / §36 R3）：**职业不可修改**——patch 里不放 `professionId`，
    // 弹窗里也不渲染可编辑控件；服务端对「换职业 / 传空串清空」一律 400/40000 兜底。
    /**
     * 立绘（§4.1 / §4.2）：**不同于**其它字段——清空要发空串。
     *
     * 后端把 `portraitUrl = ""` 定义为「清空自定义、回到默认立绘」（§1.3 的推论），
     * 所以「使用默认图」按钮在这里必须真的生效，不能像种族 / 职业那样只提示不保存。
     * 比较基准是 `customPortraitOf`（自定义值），不是 `portraitUrl`（生效值）。
     */
    const portraitUrl = form.portraitUrl.trim()
    if (portraitUrl !== customPortraitOf(original)) {
      patch.portraitUrl = portraitUrl
    }
    const background = form.background.trim()
    if (background !== (original.background ?? '')) {
      if (background === '') {
        cleared.push('角色介绍')
      } else {
        patch.background = background
      }
    }

    if (cleared.length > 0) {
      ElMessage.warning(`后端「只改非空项」：${cleared.join('、')} 的清空不会保存`)
    }
    if (Object.keys(patch).length === 0) {
      if (cleared.length === 0) {
        ElMessage.info('没有需要保存的改动')
      }
      return
    }
  }

  saving.value = true
  try {
    if (original) {
      await characterApi.update(original.characterId, patch)
      ElMessage.success('已保存')
    } else {
      // 新建：空串一律不传（后端把「不传」当"不引用"，空串是字段值，两者不是一回事）。
      // 批次 83（§80.1 / §36 R2）：**`professionId` / `level` 一律不传**——玩家卡建卡职业固定「无职业」、
      // 等级固定 1，服务端也会忽略这两个字段；不带它们是让「表单里没有的东西不出现在请求里」。
      // 五项属性仍照旧：全填才传（服务端才算上限，§25.2 第 2/6 条）。
      const payload: PlayerCharacterCreateRequest = {
        characterName: name,
        // （契约 §4.1）：种族 / 性别**必填**，不再有 `|| undefined` 兜底
        // （提交前的本地拦截已保证非空；默认立绘按两者选图）
        gender: form.gender.trim(),
        raceId: form.raceId.trim(),
        portraitUrl: form.portraitUrl.trim() || undefined,
        background: form.background.trim() || undefined
      }
      if (attrsComplete.value) {
        for (const key of NPC_ATTR_KEYS) {
          const value = form.attrs[key]
          if (typeof value === 'number') {
            payload[key] = value
          }
        }
      }
      await characterApi.create(payload)
      ElMessage.success('角色卡已创建（初始状态为「草稿」，可在列表里启用）')
    }
    dialogVisible.value = false
    resetForm()
    await load()
  } catch (e) {
    ElMessage.error(errText(e))
  } finally {
    saving.value = false
  }
}

async function openDetail(row: PlayerCharacterView): Promise<void> {
  detailVisible.value = true
  detail.value = null
  detailLoading.value = true
  try {
    // 详情按 id 现查，不直接拿列表行当详情
    detail.value = await characterApi.get(row.characterId)
  } catch (e) {
    ElMessage.error(errText(e))
  } finally {
    detailLoading.value = false
  }
}

/**
 * 打开某张卡的物品面板（§26.5 ）。
 *
 * 面板内部自己按 `characterId` 拉 `/api/characters/{id}/items`；本页不预取、不缓存——
 * 关闭时 `v-if` 把面板卸载，下次点开是**新挂载**，天然重新加载（不会展示上一次的陈旧行）。
 */
function openItems(row: PlayerCharacterView): void {
  if (campaignLocked(row)) {
    return // 按钮已禁用；兜底：战役中的卡只在战役桌面改物品（服务端也会 40960）
  }
  itemsRow.value = row
  itemsVisible.value = true
}

async function setStatus(row: PlayerCharacterView, next: 'enable' | 'disable'): Promise<void> {
  acting.value = true
  try {
    if (next === 'enable') {
      await characterApi.enable(row.characterId)
    } else {
      await characterApi.disable(row.characterId)
    }
    ElMessage.success(next === 'enable' ? '已启用' : '已停用')
    await load()
  } catch (e) {
    ElMessage.error(errText(e))
  } finally {
    acting.value = false
  }
}

function playerLabel(p: PlayerBriefView): string {
  return `${p.nickname ?? p.loginName}（${p.loginName}）`
}

/**
 * §14.5：`keyword` **必须 ≥ 2 字**（否则后端 `40000`），所以不足 2 字时**根本不发请求**，只给提示。
 * 最多 20 条是后端的隐私限制，前端不做"列全部玩家"的兜底。
 */
async function searchPlayers(keyword: string): Promise<void> {
  const kw = keyword.trim()
  if (kw.length < 2) {
    playerOptions.value = []
    playerSearchHint.value = '输入至少 2 个字（登录名或昵称）才能搜索玩家'
    return
  }
  playerSearching.value = true
  playerSearchHint.value = ''
  try {
    playerOptions.value = (await playerApi.search(kw)) ?? []
    if (playerOptions.value.length === 0) {
      playerSearchHint.value = '没有匹配的玩家账号'
    }
  } catch (e) {
    playerOptions.value = []
    playerSearchHint.value = errText(e)
  } finally {
    playerSearching.value = false
  }
}

function openTransfer(row: PlayerCharacterView): void {
  transferId.value = row.characterId
  transferName.value = row.characterName
  transferToUserId.value = ''
  playerOptions.value = []
  playerSearchHint.value = '输入至少 2 个字（登录名或昵称）才能搜索玩家'
  transferVisible.value = true
}

async function doTransfer(): Promise<void> {
  const target = transferToUserId.value
  if (!target) {
    ElMessage.warning('请先搜索并选中接收方玩家')
    return
  }
  const picked = playerOptions.value.find((p) => p.userId === target)
  const who = picked ? playerLabel(picked) : target
  try {
    await ElMessageBox.confirm(
      `确认把「${transferName.value}」转让给 ${who}？转让后这张卡不再属于你，你也看不到它了。` +
        '（接收方必须是玩家账号，且不能是你自己）',
      '转让角色卡',
      { type: 'warning', confirmButtonText: '确认转让', cancelButtonText: '取消' }
    )
  } catch {
    return // 用户取消：ElMessageBox 用 reject 表示取消，不是错误
  }

  acting.value = true
  try {
    await characterApi.transfer(transferId.value, target)
    ElMessage.success('已转让，这张卡不再属于你')
    transferVisible.value = false
    await load()
  } catch (e) {
    ElMessage.error(errText(e))
  } finally {
    acting.value = false
  }
}

onMounted(() => {
  void dict.load()
  void load()
  void loadDefinitions()
  void loadRaceAttrs()
})
</script>

<template>
  <div class="page">
    <el-card>
      <template #header>
        <div class="head">
          <span>我的角色卡</span>
          <el-button type="primary" @click="openCreate">新建角色卡</el-button>
        </div>
      </template>

      <el-text size="small" type="info" class="hint">
        玩家角色卡<b>职业固定「无职业」、等级固定 1</b>，两者都<b>不可修改</b>（等级只由游戏内经验成长改变）；
        建卡时可填<b>五项属性</b>（属性 = 该种族值 + 自由分配的点数，额度 = {{ QUOTA_BASE }} + {{ QUOTA_PER_LEVEL }} × max(0, 等级 − 1)；
        玩家卡等级固定 1 → 额度恒 {{ quota }} 点，规则与店家建 NPC 卡完全一致，切换种族会把五项整块重置为新种族的种族值）；
        生命 / 精神 / 体力上限由<b>服务端按公式推导</b>，表单里没有这几项。五项属性都不填也能建卡；
        <b>编辑角色卡不提交数值</b>（改卡接口不收），<b>职业同样锁定</b>。
      </el-text>

      <el-alert v-if="errorText" :title="errorText" type="error" :closable="false" class="alert" />

      <el-table v-loading="loading" :data="list" border>
        <!-- 批次 63（契约 §6.2）：立绘缩略图；`portraitIsDefault` 时挂「默认」角标 -->
        <el-table-column label="立绘" width="76">
          <template #default="{ row }">
            <div class="portrait-cell">
              <el-image
                :src="row.portraitUrl"
                :preview-src-list="[row.portraitUrl]"
                :preview-teleported="true"
                fit="cover"
                class="portrait-thumb"
                data-testid="my-card-row-portrait"
              />
              <el-tag v-if="row.portraitIsDefault" size="small" type="info" effect="plain" class="portrait-badge">
                默认
              </el-tag>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="角色名" min-width="200">
          <template #default="{ row }">
            <div class="name-cell">
              <span>{{ row.characterName }}</span>
              <!-- D36（§28.4）：昵称 / 名称下方灰色小字 user_id，点击复制；取的是响应里的 userId。 -->
              <CopyableIdText :value="row.userId" testid="my-card-user-id" name="用户ID" />
            </div>
          </template>
        </el-table-column>
        <el-table-column label="等级" width="80">
          <template #default="{ row }">{{ num(row.level) }}</template>
        </el-table-column>
        <el-table-column label="经验" width="90">
          <template #default="{ row }">
            <!-- 批次 31 · §38.8：战斗结束自动结算的经验写 T_CHARACTER.exp，玩家要能在这页看到（空值按 0 显示，§88.2） -->
            <span data-testid="my-card-exp">{{ num(row.exp) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="性别" width="100">
          <template #default="{ row }">{{ dict.label('GENDER', row.gender) || '—' }}</template>
        </el-table-column>
        <el-table-column label="种族" min-width="110">
          <template #default="{ row }">{{ raceNameOf(row.raceId) }}</template>
        </el-table-column>
        <el-table-column label="职业" min-width="110">
          <!-- 批次 83（§80.1）：`professionId` 为空显示「无职业」（`professionNameOf` 统一处理） -->
          <template #default="{ row }">
            <span data-testid="my-card-row-profession">{{ professionNameOf(row.professionId) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <el-tag size="small" :style="dictTagStyle('CHARACTER_STATUS', row.status)">
              {{ dict.label('CHARACTER_STATUS', row.status) }}
            </el-tag>
            <!-- 批次 99 第二部分（D122 / §91.9）：战役中的卡在战役外只能看，不能调整 -->
            <el-tag
              v-if="campaignLocked(row)"
              size="small"
              type="warning"
              effect="plain"
              class="lock-tag"
              data-testid="my-card-campaign-locked"
              :title="CAMPAIGN_LOCK_HINT"
            >
              战役中
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="创建时间" width="180">
          <template #default="{ row }">{{ fmt(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="更新时间" width="180">
          <template #default="{ row }">{{ fmt(row.updatedAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="500" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openDetail(row)">详情</el-button>
            <!--
              批次 99 第二部分（D122 / 契约 §91.9）：战役中的卡在战役外**禁用**这三处写入口
              （编辑 = 立绘；物品 = 物品 / 装备；天赋·技能 = 技能 / 天赋），
              服务端另有 40960 兜底。禁用的按钮挂 title 说明去哪改。
            -->
            <el-button
              link
              type="primary"
              :disabled="campaignLocked(row)"
              :title="campaignLocked(row) ? CAMPAIGN_LOCK_HINT : ''"
              data-testid="my-card-edit-button"
              @click="openEdit(row)"
            >
              编辑
            </el-button>
            <el-button
              link
              type="primary"
              :disabled="campaignLocked(row)"
              :title="campaignLocked(row) ? CAMPAIGN_LOCK_HINT : ''"
              data-testid="my-card-items-button"
              @click="openItems(row)"
            >
              物品
            </el-button>
            <!-- 批次 30（§37.6 / D44-b）：角色卡天赋 / 技能（授予 / 装配 / 启停 / 刷新同步） -->
            <el-button
              link
              type="primary"
              :disabled="campaignLocked(row)"
              :title="campaignLocked(row) ? CAMPAIGN_LOCK_HINT : ''"
              data-testid="my-card-abilities"
              @click="openAbilities(row)"
            >
              天赋 / 技能
            </el-button>
            <el-button v-if="row.status === 'ACTIVE'" link :loading="acting" @click="setStatus(row, 'disable')">
              停用
            </el-button>
            <el-button v-else link type="success" :loading="acting" @click="setStatus(row, 'enable')">
              启用
            </el-button>
            <el-button link type="warning" @click="openTransfer(row)">转让</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="还没有角色卡。点右上角「新建角色卡」建一张。" />
        </template>
      </el-table>
    </el-card>

    <!-- 新建 / 编辑 -->
    <el-dialog v-model="dialogVisible" :title="editingId ? '编辑角色卡' : '新建角色卡'" width="620px">
      <el-form ref="formRef" :model="form" :rules="createRules" label-width="96px">
        <el-form-item label="角色名" prop="characterName" required>
          <el-input v-model="form.characterName" maxlength="200" show-word-limit placeholder="必填" />
        </el-form-item>
        <!--
          批次 63（契约 §4.1）：建卡时**性别必填**。编辑态不加 `prop` / `required`：
          改卡接口（PUT）仍是「只改非空项」，历史卡允许没有性别，不能被这条校验挡住保存。
        -->
        <el-form-item label="性别" :prop="editingId ? undefined : 'gender'" :required="!editingId">
          <el-select
            v-model="form.gender"
            :clearable="!!editingId"
            placeholder="建卡必须选择（取字典 GENDER）"
            class="w240"
            data-testid="my-card-gender-select"
          >
            <el-option v-for="item in genderItems" :key="item.itemCode" :label="item.itemLabel" :value="item.itemCode" />
          </el-select>
        </el-form-item>
        <!--
          种族：**启用项下拉**（批次 20 · 契约 §27.6）。选项显示名称、值用 ID。
          列表默认只返回启用项（§27.1）；**加载失败时降级为手填 ID**——建卡不能被列表接口挡住。
          批次 63（契约 §4.1）：建卡时**种族必填**；编辑态不加必填（历史卡可能没有种族）。
          建卡态同时**去掉 `clearable`**：必填字段给了清空入口就是自相矛盾（清空后提交必被拦）。
          （职业自批次 83 起在本页只读，见下面单独的表单项。）
        -->
        <el-form-item label="种族" :prop="editingId ? undefined : 'raceId'" :required="!editingId">
          <el-select
            v-if="!raceDefsError"
            v-model="form.raceId"
            :clearable="!!editingId"
            filterable
            :loading="defsLoading"
            :placeholder="editingId ? '选启用中的种族（选填，可清空）' : '建卡必须选择一个启用中的种族'"
            class="w240"
            data-testid="my-card-race-select"
          >
            <el-option v-for="r in raceDefs" :key="r.raceId" :label="raceLabel(r)" :value="r.raceId" />
          </el-select>
          <el-input
            v-else
            v-model="form.raceId"
            maxlength="32"
            placeholder="种族列表没读到：可手填种族ID（建卡必填；须真实存在，否则 40400）"
            data-testid="my-card-race-id"
          />
        </el-form-item>
        <!--
          批次 83（§80.1 / §36 R1–R3）：**玩家角色卡的职业不可修改**。
          建卡：固定「无职业」，不渲染可选下拉、也不留「定义加载失败 → 手填 ID」分支；
          编辑：只读展示该卡当前职业名（无职业 → 「无职业」），历史卡带职业也锁住（「不回溯」）。
          这里刻意不用 `:disabled`（仓库纪律：条件字段用 `v-if`），也不给任何可编辑控件——
          提交 payload / patch 里都不再包含 `professionId`，真正兜底的是服务端 400/40000。
        -->
        <el-form-item v-if="!editingId" label="职业">
          <div class="inline">
            <el-text data-testid="my-card-profession-select">无职业</el-text>
            <el-text size="small" type="info" data-testid="my-card-profession-locked">
              玩家角色卡的职业固定为「无职业」，不可修改
            </el-text>
          </div>
        </el-form-item>
        <el-form-item v-else label="职业">
          <div class="inline">
            <el-text data-testid="my-card-profession-select">{{ editingProfessionName }}</el-text>
            <el-text size="small" type="info" data-testid="my-card-profession-locked">
              不可修改（建卡即锁定；历史卡保留原职业，同样锁住）
            </el-text>
          </div>
        </el-form-item>
        <!--
          数值（批次 21 · D35 / §28.2）：**只在建卡时**可填，与店家建 NPC 卡同一套规则（复用 ./attrRules）。
          批次 83（§80.1 / §36 R2）起，这个区块里**只剩五项属性**：等级由服务端固定 1、表单只读展示。
          改卡接口不收数值，所以编辑态整块隐藏——不是漏了，是加了就是错的。
          上限与资源点当前值由服务端推导（§25.3），表单里没有这些字段。
        -->
        <template v-if="!editingId">
          <el-divider content-position="left">数值（可选；不填就是空）</el-divider>
          <!-- 批次 83（§80.1 / §36 R2）：玩家卡等级固定 1、不可修改——只读展示，不给 `el-input-number`。 -->
          <el-form-item label="等级">
            <div class="inline">
              <el-text data-testid="my-card-level-input">1</el-text>
              <el-text size="small" type="info" data-testid="my-card-level-locked">
                固定为 1，不可修改（等级只由游戏内经验成长改变）
              </el-text>
            </div>
          </el-form-item>
          <el-form-item label="五项属性">
            <div class="attrs" v-loading="raceAttrLoading">
              <div v-for="key in NPC_ATTR_KEYS" :key="key" class="attr">
                <span class="attr-label">{{ NPC_ATTR_LABELS[key] }}</span>
                <el-input-number
                  v-model="form.attrs[key]"
                  :precision="0"
                  :min="raceNumbers[key]"
                  :max="attrMaxOf(key, form.attrs, raceNumbers, PLAYER_CARD_LEVEL)"
                  placeholder="不填"
                  class="attr-input"
                  :data-testid="`my-card-attr-${key}`"
                />
                <el-text size="small" type="info" class="attr-meta">
                  种族 {{ raceNumbers[key] }} · {{ deltaLabel(key) }}
                </el-text>
              </div>
              <el-text size="small" type="info" data-testid="my-card-points-summary">
                种族值 <b>{{ raceNumbers.strength + raceNumbers.constitution + raceNumbers.spirit + raceNumbers.agility + raceNumbers.charm }}</b>
                · 总额度 <b>{{ quota }}</b> · 已分配 <b>{{ assigned }}</b> 点 · 剩余 <b>{{ remaining }}</b> 点
                <template v-if="filledCount > 0 && !attrsComplete">· 已填 {{ filledCount }}/5 项</template>
              </el-text>
              <el-text size="small" type="info">
                五项要么都不填（数值全空），要么全填；全填时每项 ≥ 种族值，且<b>要么一点没分配</b>
                （五项恰好等于种族值），<b>要么 Σ(属性 − 种族值) 正好用完额度</b>
                （{{ QUOTA_BASE }} + {{ QUOTA_PER_LEVEL }} × max(0, 等级 − 1)；玩家卡等级固定 1 → 恒 {{ quota }} 点）——
                填了却没用满额度会被拦。
                切换种族会把五项<b>整块重置</b>为新种族的种族值（已分配归 0）。剩余为 0 时输入框上限会卡住，加不上去。
              </el-text>
            </div>
          </el-form-item>
        </template>
        <!--
          批次 63（契约 §6.1 / §6.2）：立绘控件替换掉原来那个「图片 URL」输入框。
          默认图给的是兜底图（建卡时种族 / 性别现选，前端不复刻服务端的选图映射，§1.3）；
          编辑态给的是这张卡**当前生效**的那张，所以「取消自定义」时看到的就是将会变成的样子。
        -->
        <el-form-item label="立绘">
          <ImageUploadField
            v-model:custom-value="customPortrait"
            :default-url="editingOriginal ? editingOriginal.portraitUrl : DEFAULT_PORTRAIT_URL"
            label="角色立绘"
            aspect="portrait"
            :disabled="saving"
            scope="my-card-portrait"
          />
        </el-form-item>
        <el-form-item label="角色介绍">
          <el-input
            v-model="form.background"
            type="textarea"
            :rows="4"
            maxlength="2000"
            show-word-limit
            placeholder="选填"
          />
        </el-form-item>
      </el-form>
      <el-alert
        v-if="defsErrorText"
        :title="defsErrorText"
        type="warning"
        :closable="false"
        class="alert"
        data-testid="my-card-defs-error"
      />
      <el-alert
        v-if="raceAttrError"
        :title="`${raceAttrError}（种族值算不出来，五项按 0 显示；提交仍以服务端为准）`"
        type="warning"
        :closable="false"
        class="alert"
        data-testid="my-card-race-attr-error"
      />
      <el-alert
        v-if="!editingId && precheckIssues.length > 0"
        :title="precheckIssues[0].text"
        type="error"
        :closable="false"
        class="alert"
        data-testid="my-card-precheck-error"
      />
      <el-text v-if="editingId" size="small" type="info">
        编辑只提交改动过的字段（后端「只改非空项」）；改卡接口<b>不收数值</b>，所以编辑态不显示数值输入；
        <b>职业不可修改</b>（换职业 / 清空会被服务端拒绝）。
      </el-text>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="saving"
          data-testid="my-card-create-submit"
          @click="submit"
        >
          {{ editingId ? '保存' : '创建' }}
        </el-button>
      </template>
    </el-dialog>

    <!-- 详情（只读） -->
    <el-drawer v-model="detailVisible" title="角色卡详情（只读）" size="620px">
      <el-skeleton v-if="detailLoading" :rows="6" animated />
      <template v-else-if="detailRows.length > 0">
        <!-- 立绘大图（批次 63 · 契约 §6.2）：生效值直接画；默认立绘给标签 -->
        <div class="portrait-head" data-testid="my-card-detail-portrait-wrap">
          <el-image
            :src="detail?.portraitUrl ?? ''"
            :preview-src-list="detail ? [detail.portraitUrl] : []"
            :preview-teleported="true"
            fit="cover"
            class="portrait-large"
            data-testid="my-card-detail-portrait"
          />
          <el-tag
            v-if="detail?.portraitIsDefault"
            size="small"
            type="info"
            effect="plain"
            data-testid="my-card-detail-portrait-default"
          >
            默认立绘
          </el-tag>
        </div>
        <el-descriptions :column="1" border>
          <el-descriptions-item v-for="d in detailRows" :key="d.label" :label="d.label">
            <!-- 批次 38（§45.4）：「到下一级还需 X」/「/ 上限 X」放在 testid 外层，既有「文本等于数字」断言不变 -->
            <span :data-testid="d.testid">{{ d.value }}</span>
            <span v-if="d.suffix">{{ d.suffix }}</span>
          </el-descriptions-item>
        </el-descriptions>
        <!-- 批次 86（D108）行动点口径注释：上限是等级 / 职业等级的推导值，不落库；每战役回合推进时回满 -->
        <el-text size="small" type="info" class="hint" data-testid="my-card-detail-action-point-note">
          行动点口径：上限 = 等级÷10 + 职业等级÷10 + 1（向下取整；无职业职业项为 0）；每回合回满。
        </el-text>
        <!--
          有效属性（批次 33 · §40.3 / §40.6 / D54）：基础五项 + 天赋（生效行）+ 已装配被动技能 + 已装备物品；
          下面「属性来源」逐条 来源名 · 属性 +N。`v-if="detail"` 保证换卡时按新 characterId 重拉。
        -->
        <div class="effective-block" data-testid="my-card-effective-attrs">
          <CharacterEffectiveAttrs
            v-if="detail"
            ref="effectiveAttrsRef"
            :character-id="detail.characterId"
            hide-table
            @loaded="effectiveView = $event"
          />
        </div>
      </template>
      <el-empty v-else description="没有读到角色卡" />
    </el-drawer>

    <!-- 转让 -->
    <el-dialog v-model="transferVisible" title="转让角色卡" width="580px">
      <el-alert
        type="warning"
        :closable="false"
        title="转让后这张卡不再属于你，你也看不到它了。接收方必须是玩家账号，且不能是你自己；店家与管理员账号会被拒（40000）。"
        class="alert"
      />
      <el-form label-width="120px">
        <el-form-item label="角色卡">
          <el-text>{{ transferName }}</el-text>
        </el-form-item>
        <el-form-item label="接收方玩家">
          <el-select
            v-model="transferToUserId"
            filterable
            remote
            clearable
            reserve-keyword
            class="w300"
            placeholder="输入至少 2 个字搜索玩家"
            :remote-method="searchPlayers"
            :loading="playerSearching"
          >
            <el-option v-for="p in playerOptions" :key="p.userId" :label="playerLabel(p)" :value="p.userId">
              <div class="option-cell">
                <span>{{ playerLabel(p) }}</span>
                <!-- D36（§28.4）：选人处昵称下方灰色小字 user_id（取响应里的 userId） -->
                <CopyableIdText :value="p.userId" testid="my-card-transfer-user-id" name="用户ID" />
              </div>
            </el-option>
          </el-select>
          <CopyableIdText
            v-if="transferToUserId"
            :value="transferToUserId"
            testid="my-card-transfer-selected-user-id"
            name="用户ID"
            class="selected-id"
          />
        </el-form-item>
      </el-form>
      <el-text size="small" type="info">{{ playerSearchHint }}</el-text>
      <template #footer>
        <el-button @click="transferVisible = false">取消</el-button>
        <el-button type="warning" :loading="acting" @click="doTransfer">确认转让</el-button>
      </template>
    </el-dialog>

    <!-- 物品面板（批次 19，§26.5）：复用 CharacterItemsPanel，接口不变。
         `v-if="itemsVisible"` 是**行为要求**的一部分：关闭即卸载 → 再次打开重新拉取，不展示陈旧行。 -->
    <el-dialog
      v-model="itemsVisible"
      :title="`物品：${itemsRow?.characterName ?? ''}`"
      width="1100px"
      top="6vh"
      destroy-on-close
      data-testid="player-items-dialog"
    >
      <div data-testid="player-items-panel">
        <!-- character-kind="PLAYER"（批次 24 · §31.5）：玩家卡没有「加物品」入口，改为「从仓库取出」；
             卸下放不进背包时自动回仓库、移除回仓库。 -->
        <CharacterItemsPanel
          v-if="itemsVisible"
          :character-id="itemsRow?.characterId ?? ''"
          character-kind="PLAYER"
          :character-name="itemsRow?.characterName ?? ''"
          @changed="reloadEffectiveAttrs"
        />
      </div>
    </el-dialog>

    <!-- 天赋 / 技能面板（批次 30 · §37.3 / §37.6）：与 NPC 详情页共用 CharacterAbilitiesPanel。
         `v-if="abilitiesVisible"` 同样是行为要求：关闭即卸载 → 再打开重新拉取，不展示陈旧行。 -->
    <el-dialog
      v-model="abilitiesVisible"
      :title="`天赋 / 技能：${abilitiesRow?.characterName ?? ''}`"
      width="1080px"
      top="6vh"
      destroy-on-close
      data-testid="player-abilities-dialog"
    >
      <div data-testid="player-abilities-panel">
        <CharacterAbilitiesPanel
          v-if="abilitiesVisible"
          :character-id="abilitiesRow?.characterId ?? ''"
          :character-name="abilitiesRow?.characterName ?? ''"
          character-kind="PLAYER"
          @changed="reloadEffectiveAttrs"
        />
      </div>
    </el-dialog>
  </div>
</template>

<style scoped>
.page {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.name-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.option-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
  line-height: 1.3;
}
.selected-id {
  display: block;
  margin-top: 4px;
}
.effective-block {
  margin-top: 16px;
}
.inline {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.attrs {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.attr {
  display: flex;
  align-items: center;
  gap: 8px;
}
.attr-label {
  width: 44px;
  color: var(--el-text-color-regular);
}
.attr-input {
  width: 120px;
}
.attr-meta {
  white-space: nowrap;
}
.hint {
  display: block;
  margin-bottom: 12px;
}
.alert {
  margin-bottom: 12px;
}
.w240 {
  width: 240px;
}
.w300 {
  width: 300px;
}
/* 立绘：列表缩略图 44px + 「默认」角标；详情抽屉 128px 大图 */
.portrait-cell {
  position: relative;
  width: 44px;
  height: 44px;
}
.portrait-thumb {
  width: 44px;
  height: 44px;
  border-radius: 4px;
  background: var(--el-fill-color-light);
}
.portrait-badge {
  position: absolute;
  left: 0;
  bottom: 0;
  transform: scale(0.72);
  transform-origin: left bottom;
}
.portrait-head {
  display: flex;
  align-items: flex-end;
  gap: 10px;
  margin-bottom: 16px;
}
.portrait-large {
  width: 128px;
  height: 128px;
  border: 1px solid var(--el-border-color-light);
  border-radius: 6px;
  background: var(--el-fill-color-light);
}
/* 战役中（D122 / §91.9）：与状态标签并排，不换行 */
.lock-tag {
  margin-left: 4px;
}
</style>
