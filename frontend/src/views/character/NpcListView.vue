<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import type { FormInstance, FormRules } from 'element-plus'
import { npcApi, professionApi, raceApi, raceAttrApi, assetDefaults } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { dict } from '../../stores/dict'
import CopyableIdText from '../../components/common/CopyableIdText.vue'
import ImageUploadField from '../../components/common/ImageUploadField.vue'
import type {
  CopyableNpcView,
  NpcCharacterCreateRequest,
  NpcCharacterView,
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
  checkNpcLevel,
  checkNpcProfessionLevel,
  filledAttrKeys,
  isAttrComplete,
  quotaOf,
  raceNumbersOf,
  remainingPoints
} from './attrRules'
import type { AttrIssue, NpcAttrKey } from './attrRules'

/**
 * NPC 角色卡列表 + 新建（契约 §5 + **§25.2 / §25.8** + 批次 97 / **§90.3**）。
 *
 * 本页在建卡时能填**等级 + 职业等级 + 五项属性**（才打开写入）；上限与资源点当前值
 * **由服务端按公式推导**（§25.3），所以表单里**没有**这些输入框——加了就是错的。
 *
 * 口径直接体现在实现里：
 * 1. **旧行为一字不变**：数值一个都不填 = 请求里一个字不传 → 17 个数值字段全 `null`（§25.2 第 6 条）；
 * 2. **五项属性同给同省**：填一项就得五项都填，每项 ≥ 该种族族值，
 *    `Σ(属性 − 种族值)` **恰好等于该等级的额度**（批次 97 / 契约 §90.3 第 2/4 条 / 业务规则 §42 R1–R2：
 *    额度 = `10 + 5 × max(0, 等级 − 1)`，等级空按 0 → 10；**前端严格、后端宽松**），
 *    否则点「创建」先被拦（同 §25.2 第 2/3/4/5 条，报文带 `40000` / `40010`，服务端仍兜底）；
 * 3. **等级不得为负**（`:min="0"`，§90.3 第 1 条 / §42 R4），等级一改「剩余」与五项 `max` 同步变；
 * 4. **切种族整块重置**（§90.3 第 3 条 / §42 R3）：见 {@link applyRaceValuesToAttrs}
 *    —— **无条件**写成本次的种族值（没配值的种族值按 0 读，就填 0，用户要求「看得见填入生效」）；
 * 5. **职业等级**（§90.3 第 5 条 / §42 R4）：无职业时 disabled 且显示 0，无职业绝不进请求体；
 * 6. **种族值只是显示用的**：`raceId` 仍是请求字段（此后起由**启用项下拉**选出的 ID，
 *    加载失败时降级为手填），`GET /api/race-attrs` 按 `raceId` **精确匹配**，
 *    匹配不到（或该种族没有种族值行、列为 NULL）一律按 **0** 算（§25.1 的读法）。
 * 7. **种族 / 职业显示名称**（§27.6）：下拉选项显示名称、值用 ID；列表列显示名称，
 *    拿不到名称（定义列表没读到 / 该定义已停用）就回退显示 ID。
 * 8. **「无职业」= 显式下拉项**（批次 83 · §80.1 / §36 R4）：职业下拉多一个值为空串的
 *    「无职业」选项（**NPC 不受限制**：职业仍可选可改、等级建卡可填）；
 *    `professionId` 为空时列表显示「无职业」，不再是空白 / 「—」。
 *
 * （契约 §43 / D61）：新增「可复制的 NPC」入口——`GET /api/copyable-npc-characters` 只回
 * **别人授权给我且授权 `ACTIVE`** 的 NPC；行内「复制」= 调 `POST /api/npc-characters/{id}/copy`，
 * 复制成功后该授权变 `USED`，这一行随即从列表消失（一次性授权；卡主可再次授权）。
 */
const router = useRouter()

const list = ref<NpcCharacterView[]>([])
const loading = ref(false)
const errorText = ref('')

const dialogVisible = ref(false)
const saving = ref(false)

// ---- 可复制的 NPC（§43 / D61）：别人授权给我、且授权 ACTIVE 的 NPC ----
const copyableVisible = ref(false)
const copyableRows = ref<CopyableNpcView[]>([])
const copyableLoading = ref(false)
/** 复制弹窗里的就地错误位（40307 = 授权已被用掉 / 已撤回）。 */
const copyableError = ref('')
/** 正在复制的那一行（行内按钮 loading 用）。 */
const copyingId = ref('')

/** 后端 message 已经是人话，这里只补「这一码该怎么办」（契约 §43.5）。 */
function hintOf(code: number): string {
  switch (code) {
    case 40000:
      return '目标不合法：授权 / 转让对象必须是**同组店家**（不能是自己 / 管理员 / 玩家 / 别组店家）；玩家角色卡不可复制'
    case 40300:
      return '需要店家（或管理员）账号才能管理 NPC 角色卡'
    case 40302:
      return '只有这张 NPC 的卡主能授权 / 撤回 / 查看授权列表'
    case 40307:
      return '没有这个 NPC 的复制授权：可能还没授权、授权已使用、或已撤回'
    case 40406:
      return '角色卡不存在，或对你不可见（别人的卡）'
    case 40427:
      return '授权记录不存在，或不属于这张 NPC（可能已被撤回）'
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

/** 打开「可复制的 NPC」弹窗并拉列表（每次打开都重拉，避免展示已用掉的授权）。 */
async function openCopyable(): Promise<void> {
  copyableVisible.value = true
  copyableError.value = ''
  await loadCopyable()
}

async function loadCopyable(): Promise<void> {
  copyableLoading.value = true
  copyableError.value = ''
  try {
    copyableRows.value = (await npcApi.listCopyable()) ?? []
  } catch (e) {
    copyableRows.value = []
    copyableError.value = errText(e)
  } finally {
    copyableLoading.value = false
  }
}

/**
 * 行内「复制」：被授权者复制一次 → 该授权立刻变 `USED`，这一行从「可复制的 NPC」消失
 * （§43.4.5 一次一复制）。成功后同时刷新「我的 NPC」列表（副本是调用者的新卡）。
 */
async function copyFromRow(row: CopyableNpcView): Promise<void> {
  copyingId.value = row.characterId
  copyableError.value = ''
  try {
    const copied = await npcApi.copy(row.characterId)
    ElMessage.success(`已复制为「${copied.characterName}」：这次授权已使用，卡主可再次授权`)
    await load()
    await loadCopyable()
  } catch (e) {
    // 40307：授权已被用掉 / 已撤回（例如另一个标签页已经复制过）
    copyableError.value = errText(e)
    ElMessage.error(copyableError.value)
  } finally {
    copyingId.value = ''
  }
}

/** 种族值表：**进页面拉一次**（§25.8 说来源就是这一个接口）。失败也不挡建卡，只是算不出种族值。 */
const raceAttrs = ref<RaceAttrView[]>([])
const raceLoading = ref(false)
const raceErrorText = ref('')

/**
 * 种族 / 职业**定义**（· 契约 §27）：建卡表单的下拉数据源，列表也用它把 ID 显示成名称。
 *
 * 两个列表**默认只返回启用项**（§27.1），正是建卡要的；加载失败**不挡建卡**：
 * 对应下拉降级成手填 ID（§27.6 的「加载失败时降级为可手填输入」）。
 */
const raceDefs = ref<RaceView[]>([])
const professionDefs = ref<ProfessionView[]>([])
const defsLoading = ref(false)
const raceDefsError = ref('')
const professionDefsError = ref('')

interface NpcCreateForm {
  /**
   * 角色种类（D164 / 契约 §134）：`NPC`（缺省）或 `FIXED_BUILDING`（固定物建筑）。
   *
   * 固定物建筑是 NPC 线的另一种卡：它没有性别 / 种族（后端缺省 `U` / 空），
   * 所以选它时这两个必填项与人物类数值区块整块收起，只留名字 / 立绘 / 介绍。
   */
  characterKind: 'NPC' | 'FIXED_BUILDING'
  characterName: string
  gender: string
  raceId: string
  professionId: string
  portraitUrl: string
  /** （D165 / 契约 §135）残血立绘（生命值低于上限 20%）；空 = 默认残血图。 */
  portraitLowUrl: string
  /** （D165 / 契约 §135）死亡立绘（生命值归零）；空 = 默认死亡图（鬼魂图）。 */
  portraitDeadUrl: string
  background: string
  /** 不填 = `null` / `undefined`（清空 `el-input-number` 给的是 `null`，初始值是 `undefined`）。 */
  level: number | null | undefined
  /**
   * 职业等级（批次 97 / 契约 §90.3 第 5 条）：**有职业才能填**（≥ 0 整数）；
   * `form.professionId` 为空时输入框 disabled 且显示 0，提交时也不带这个字段。
   */
  professionLevel: number | null | undefined
  attrs: Record<NpcAttrKey, number | null | undefined>
}

function emptyAttrs(): Record<NpcAttrKey, number | null | undefined> {
  return { strength: undefined, constitution: undefined, spirit: undefined, agility: undefined, charm: undefined }
}

const form = reactive<NpcCreateForm>({
  characterKind: 'NPC',
  characterName: '',
  gender: '',
  raceId: '',
  professionId: '',
  portraitUrl: '',
  portraitLowUrl: '',
  portraitDeadUrl: '',
  background: '',
  level: undefined,
  professionLevel: 0,
  attrs: emptyAttrs()
})

const genderItems = computed(() => dict.items('GENDER'))

/**
 * 建卡表单的校验规则（· 契约 §4.1）：**种族**与**性别**改必填。
 *
 * 为什么用 `rules` 而不是只靠 `submit()` 里那两句拦：契约要求「`rules` 加 `required`」，
 * 而且 `el-form` 的 `required` 会在标签上画出红点、失焦时即时报错——用户不用点「创建」
 * 才知道漏了一项。`submit()` 里那两句是**兜底**（`el-form` 的 `validate()` 可能被绕过），
 * 两处同源同文案，不冲突。
 *
 * 只给**建卡**加规则：改卡（`NpcDetailView`）按契约 §4.1 末句仍是「只改非空项」，不加必填。
 */
/**
 * （D164 / 契约 §134）**固定物建筑不要求种族 / 性别**，所以两条规则随种类**动态**给：
 * 选「固定物建筑」时整块不校验，选 NPC 时与原口径一字不差。
 */
const isFixedBuildingForm = computed(() => form.characterKind === 'FIXED_BUILDING')

const createRules = computed<FormRules>(() => ({
  characterName: [{ required: true, message: '请填写角色名', trigger: 'blur' }],
  raceId: isFixedBuildingForm.value
    ? []
    : [{ required: true, message: '请选择种族', trigger: 'change' }],
  gender: isFixedBuildingForm.value
    ? []
    : [{ required: true, message: '请选择性别', trigger: 'change' }]
}))

/** 种类下拉：值是字典 `CHARACTER_KIND` 的两个码值，文案走字典（不在这里写第二份中文）。 */
const kindOptions = computed(() =>
  ['NPC', 'FIXED_BUILDING'].map((code) => ({
    code,
    label: dict.label('CHARACTER_KIND', code) || code
  }))
)

const createFormRef = ref<FormInstance | null>(null)

/**
 * 立绘控件的兜底图（契约 §1.3 的 `portrait-generic.png`）。
 *
 * 只做「还没选种族 / 性别时控件里显示什么」用；服务端读侧的「种族 × 性别 → 默认立绘」
 * 映射前端**不复刻**（§1.3「唯一实现」）。
 */
const DEFAULT_PORTRAIT_URL = assetDefaults.portraitGeneric
/** （D165 / 契约 §135）两张状态立绘的默认图（表单预览用；生效值由服务端解析）。 */
const DEFAULT_LOW_PORTRAIT_URL = assetDefaults.portraitLow
const DEFAULT_DEAD_PORTRAIT_URL = assetDefaults.portraitDead
const raceById = computed(() => {
  const m = new Map<string, RaceAttrView>()
  for (const r of raceAttrs.value) {
    m.set(r.raceId, r)
  }
  return m
})

/** 定义（名称 / 状态）按 ID 索引：列表列显示名称用；列表默认只含启用项。 */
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
 * 下拉选项文案：**显示名称，值用 ID**（§27.6）。名称取不到时退成 ID——
 * 契约把名称写成必填，但显示处不假设它一定有值（拿到 `null` / 空串就回退）。
 */
function raceLabel(r: RaceView): string {
  return r.raceName?.trim() || r.raceId
}

function professionLabel(p: ProfessionView): string {
  return p.professionName?.trim() || p.professionId
}

/**
 * 列表 / 详情显示用：先查名称，**拿不到名称就回退 ID**（§27.6）。
 * 拿不到有两种：定义列表没读到（降级），或这一行引用的定义已停用（列表默认只回启用项）。
 */
function raceNameOf(raceId: string | null | undefined): string {
  if (!raceId) {
    return '—'
  }
  const def = raceDefById.value.get(raceId)
  return def ? raceLabel(def) : raceId
}

function professionNameOf(professionId: string | null | undefined): string {
  if (!professionId) {
    // 批次 83（§80.1 / §36 R1）：无职业 = `profession_id` 为空 → 列表显示「无职业」
    return '无职业'
  }
  const def = professionDefById.value.get(professionId)
  return def ? professionLabel(def) : professionId
}

/** 定义列表读不到时，在弹窗里说清「已降级为手填、不影响建卡」（§27.6）。 */
const defsErrorText = computed(() => {
  const parts = [raceDefsError.value, professionDefsError.value].filter(Boolean)
  return parts.length > 0 ? `${parts.join('；')}（已降级为手填 ID，不影响建卡）` : ''
})

/** 按 `raceId` **精确匹配**（不去空格以外做任何模糊匹配，也不拿 raceName 猜）。 */
const matchedRace = computed<RaceAttrView | null>(() => {
  const id = form.raceId.trim()
  return id ? (raceById.value.get(id) ?? null) : null
})

/** 五项种族值：匹配不到 → 全 0（不是"未知"，契约就是这么读的）。 */
const raceNumbers = computed(() => {
  const matched = matchedRace.value
  return matched ? raceNumbersOf(matched) : RACE_ATTR_ZERO
})

/** 种族值的显示说明——把「为什么是 0」讲明白，避免用户以为读到了真值。 */
const raceNote = computed(() => {
  if (raceErrorText.value) {
    return '种族值没读到（见上方提示），下面五项一律按 0 算——提交仍以服务端为准。'
  }
  const id = form.raceId.trim()
  if (!id) {
    return '还没选种族：五项种族值按 0 算。'
  }
  const matched = matchedRace.value
  if (!matched) {
    return `所选种族「${id}」不在种族表里 → 五项种族值按 0 算。`
  }
  // 后端说「无行或列为 NULL → null」（§25.5）：T_RACE_ATTR 本批种子为空，所以多数种族会落在这里。
  // 计算仍按 0（§25.1 的读法），但要把"还没配"说出来，别让人以为真值就是 0。
  const configured = NPC_ATTR_KEYS.some((key) => typeof matched[key] === 'number')
  const tail = configured ? '' : '；该种族还没配种族值，五项按 0 算'
  return `已匹配种族「${matched.raceName ?? matched.raceId}」（按 raceId 精确匹配）${tail}。`
})

/**
 * 属性点**总额度**（批次 97 / 契约 §90.3 第 2 条 / 业务规则 §42 R1）：
 * `10 + 5 × max(0, 等级 − 1)`；等级没填按 0 → 额度 10。
 *
 * 等级一改，这里的 `quota` → `remaining` → 五项输入框的 `:max` 会在同一步刷新（无延迟、无手动刷新）。
 * **公式唯一实现在 `attrRules#quotaOf`**（与后端 `CharacterService#quotaOf` 同式），本页不再算第二遍。
 */
const quota = computed(() => quotaOf(form.level))

const assigned = computed(() => assignedPoints(form.attrs, raceNumbers.value))
const remaining = computed(() => remainingPoints(form.attrs, raceNumbers.value, form.level))
const filledCount = computed(() => filledAttrKeys(form.attrs).length)
const attrsComplete = computed(() => isAttrComplete(form.attrs))

/** 是否选了职业（批次 97 / §90.3 第 5 条：无职业时职业等级输入禁用并显示 0）。 */
const hasProfessionSelected = computed(() => form.professionId.trim().length > 0)

/** 职业等级输入框的显示值：无职业恒显示 0（禁用态也不能显示上一次残留的数字）。 */
const professionLevelDisplay = computed(() => (hasProfessionSelected.value ? (form.professionLevel ?? 0) : 0))

/** 职业等级输入框的双向绑定：写回 `form.professionLevel`（清空输入框 → 0，不让它变 `null`）。 */
const professionLevelModel = computed<number>({
  get: () => professionLevelDisplay.value,
  set: (value) => {
    form.professionLevel = typeof value === 'number' && Number.isFinite(value) ? value : 0
  }
})

/**
 * 提交前要拦的问题：等级（§25.2 第 1 条）+ 职业等级（§90.1 第 2/3 条）+ 属性（第 2/3/4/5 条），
 * 顺序与服务端一致。属性那一条用的是**前端严格口径**（§42 R2 / §90.3 第 4 条：
 * 「**未分配**（`Σ = 0`）」与「**正好用完额度**」都合法，只有 `0 < Σ ≠ 额度` 拦）。
 *
 * 职业等级：**无职业时根本不调这条镜像校验**（界面上那个 0 只是显示值、字段也不进请求体）——
 * 契约 §90.3 第 5 条，理由见 `attrRules.checkNpcProfessionLevel` 的注释。
 */
const precheckIssues = computed(() => {
  const issues: AttrIssue[] = []
  const levelIssue = checkNpcLevel(form.level)
  if (levelIssue) {
    issues.push(levelIssue)
  }
  const professionLevelIssue = hasProfessionSelected.value
    ? checkNpcProfessionLevel(form.professionId, form.professionLevel)
    : null
  if (professionLevelIssue) {
    issues.push(professionLevelIssue)
  }
  issues.push(...checkNpcAttrs(form.attrs, raceNumbers.value, form.level))
  return issues
})

/**
 * **切种族整块重置**（批次 97 / 契约 §90.3 第 3 条 / 业务规则 §42 R3）。
 *
 * 口径：种族一变，五项属性**无条件整块写成本次的 `raceNumbers`**——不再只是「把旧值抬到种族值」。
 * 所以从种族 A 切到种族 B 时，B 较小或较大的项**都会被改写**（已分配归 0、剩余 = 额度），
 * 而不是「只抬不降」。
 *
 * **没配种族值的种族 → 五项填 0，这是用户明确要的行为（用户 2026-11-12 补拍板「一律填入」），不是 bug**：
 * 用户在「人类」这类 `T_RACE_ATTR` 没配值的种族上切换时，必须**看得见填入生效**，
 * 否则会再次反馈「切换种族后还是没填」。按 §25.1 的读法，没配 / 全 NULL 的种族值本来就是 **0**，
 * 所以写 0 与「填入该种族的种族值」是同一件事，不做「没配值就保持空白」的特判。
 *
 * 为什么「填 0」不会把「只填身份 + 等级就建卡」这条路堵死——靠的是两个配套口径：
 * 1. `attrRules.checkNpcAttrs` 第 5 条里**「一点没分配」（`Σ = 0`）是合法状态**（§90.3 第 4 条的例外），
 *    所以五项被填成 0 / 填成种族值之后，直接点「创建」仍然能过；
 * 2. `PUT /api/race-attrs/{raceId}` 是**整体替换**，所以确实可能存在「有行但五项全 0」的种族
 *    （冒烟夹具里就有）；这类行按本口径同样照写 0，同样由 `Σ = 0` 例外兜住——
 *    **不需要**在这里加任何「有没有配值」的判据（那会变成第二套口径）。
 *
 * **首次选种族也会触发**（`raceNumbers` 从全 0 变成真值）：这是有意的——用户选了种族，
 * 五项就该当场填好该种族的起点（哪怕起点是 0），而不是留空让人自己一项项敲。
 *
 * **唯一的提前返回**：`raceId` 还没选 / 种族值表没读到时（`matchedRace` 为 `null`）**不写**。
 * 这不是「配没配种族值」的判据（那个已经去掉了，用户要「一律填入」），而是「**一个种族都还没匹配到**」：
 * 此时无从谈起"该种族的种族值"，而且种族值表加载失败时会降级成手填 ID——若这时把五项写成 0，
 * 「一个数值都不填」就会被悄悄变成「提交五个 0」，用户手填的种族若带种族值就会被后端按
 * 「低于种族值」拒（40010），而旧行为是不带数值、直接建卡成功。所以这一档保持「未填」。
 *
 * 这也是**用户诉求的字面边界**：用户原话是「**切换**种族时，种族值应该直接填入五维属性」——
 * 连一个种族都还没选的时候谈不上「切换」，不在那条诉求的范围内。
 *
 * ⚠️ 只在**建卡表单**里做。`NpcDetailView`（编辑已落库的卡）**不做重置**——那里的属性是真实值。
 * ⚠️ `MyCharacterListView.vue` 里有同名函数、同值同行为：**两页口径必须一致**（共用 `./attrRules` 的判据）。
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

/**
 * 职业被清空（选「无职业」）时把职业等级归 0（§90.3 第 5 条）：
 * 输入框已经 disabled 且显示 0，但 `form.professionLevel` 里可能还留着上一个职业的数字；
 * 不清掉的话「先把职业等级填 2、再清空职业」会让红线误报「无职业不能提交职业等级」。
 */
watch(
  () => hasProfessionSelected.value,
  (has) => {
    if (!has) {
      form.professionLevel = 0
    }
  }
)

function openCreate(): void {
  form.characterKind = 'NPC'
  form.characterName = ''
  form.gender = ''
  form.raceId = ''
  form.professionId = ''
  form.portraitUrl = ''
  form.portraitLowUrl = ''
  form.portraitDeadUrl = ''
  form.background = ''
  form.level = undefined
  form.professionLevel = 0
  form.attrs = emptyAttrs()
  dialogVisible.value = true
  // 清掉上一次留下的红字（弹窗是复用的，`clearValidate` 只清提示、不动值）
  void createFormRef.value?.clearValidate()
}

async function load(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    list.value = await npcApi.listMine()
  } catch (e) {
    errorText.value = e instanceof ApiError ? e.message : '加载 NPC 列表失败，请稍后再试'
  } finally {
    loading.value = false
  }
}

/** 拉种族值表（§25.5 的 `GET /api/race-attrs`，登录即可）。失败只报警，**不挡建卡**。 */
async function loadRaceAttrs(): Promise<void> {
  raceLoading.value = true
  raceErrorText.value = ''
  try {
    raceAttrs.value = await raceAttrApi.list()
  } catch (e) {
    raceAttrs.value = []
    raceErrorText.value = e instanceof ApiError ? e.message : '读取种族值失败'
  } finally {
    raceLoading.value = false
  }
}

/**
 * 拉种族 / 职业**定义**（· 契约 §27.2 的 `GET /api/races` 与 `/api/professions`）：建卡下拉的数据源。
 *
 * 两个列表默认只返回**启用项**（§27.1）。任一失败都**不挡建卡**：那一项的下拉降级成手填 ID
 * （§27.6「加载失败时降级为可手填输入」），列表列则按「拿不到名称回退 ID」显示。
 * 两个请求**互不牵连**：一个挂了不能让另一个也降级。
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

/**
 * 组装请求体：**没填的一律不传**。
 * 数值的三种形态对应 §25.2 的第 6/7 条：都不填 → 不传；只填等级 → 只传等级；
 * 五项都填 → 一起传（服务端才算上限）。
 */
function buildPayload(): NpcCharacterCreateRequest {
  const payload: NpcCharacterCreateRequest = {
    // （D164 / 契约 §134）：种类随请求走；缺省 NPC（选 NPC 时也显式带上，语义更直白）
    characterKind: form.characterKind,
    // 空串一律不传：后端把「不传」当"不引用"，把空串当字段值，两者不是一回事
    characterName: form.characterName.trim(),
    // （契约 §4.1）：`gender` 与 `raceId` 变成**必填**，所以这里不再有 `|| undefined`
    // 兜底——提交前 `submit()` 已经拦过空白，走到这里的都是真值（默认立绘按两者选图，缺一不可）。
    // 固定物建筑没有人物身份：这两个字段不传（后端按种类判必填，NPC 仍必填）
    gender: isFixedBuildingForm.value ? undefined : form.gender.trim(),
    raceId: isFixedBuildingForm.value ? undefined : form.raceId.trim(),
    professionId: form.professionId.trim() || undefined,
    portraitUrl: form.portraitUrl.trim() || undefined,
    // （D165 / 契约 §135）两张状态立绘：空 = 不传（后端用该状态的默认图）。
    portraitLowUrl: form.portraitLowUrl.trim() || undefined,
    portraitDeadUrl: form.portraitDeadUrl.trim() || undefined,
    background: form.background.trim() || undefined
  }
  // 只有真拿到数字才传：`null` / `undefined` 都当"没填"（§25.2 第 6 条：一个字都不传）
  if (typeof form.level === 'number') {
    payload.level = form.level
  }
  /**
   * 职业等级（批次 97 / 契约 §90.1 / §90.3 第 5 条）：**有职业才传**。
   *
   * 无职业时后端直接拒（`400/40000`「无职业不能有职业等级」），所以前端根本不发这一项；
   * 有职业时按输入框的值传（≥ 0 整数，无职业时输入框 disabled 且显示 0）。
   */
  if (hasProfessionSelected.value && typeof form.professionLevel === 'number') {
    payload.professionLevel = form.professionLevel
  }
  if (attrsComplete.value) {
    for (const key of NPC_ATTR_KEYS) {
      const value = form.attrs[key]
      if (typeof value === 'number') {
        payload[key] = value
      }
    }
  }
  return payload
}

async function submit(): Promise<void> {
  if (!form.characterName.trim()) {
    ElMessage.warning('角色名必填')
    return
  }
  /**
   * （契约 §4.1）：种族 / 性别改成**必填**，所以先本地拦一次。
   *
   * 为什么文案是「请选择种族」而不是「种族不能为空」：这两个字段在下拉里选，
   * 「请选择」才是用户能照做的动作；`rules` 上的 `required` 也用的同一句（见模板）。
   */
  // （D164 / 契约 §134）：固定物建筑没有性别 / 种族，这两条只对 NPC 判。
  if (!isFixedBuildingForm.value && !form.raceId.trim()) {
    ElMessage.warning('请选择种族')
    return
  }
  if (!isFixedBuildingForm.value && !form.gender.trim()) {
    ElMessage.warning('请选择性别')
    return
  }
  // 先本地拦一次（§25.8 第 2 条）：报文与后端同码，服务端仍兜底
  const issue = precheckIssues.value[0]
  if (issue) {
    ElMessage.warning(issue.text)
    return
  }

  saving.value = true
  try {
    await npcApi.create(buildPayload())
    ElMessage.success(
      isFixedBuildingForm.value
        ? '固定物建筑已创建（已直接启用，可在战役「角色卡」页从卡池引入）'
        : 'NPC 已创建（初始状态为「草稿」，可在详情页启用）'
    )
    dialogVisible.value = false
    await load()
  } catch (e) {
    // 40000 / 40010 由服务端兜底；照原样显示后端文案（与本地提示同一套说法）
    ElMessage.error(e instanceof ApiError ? e.message : '创建失败，请稍后再试')
  } finally {
    saving.value = false
  }
}

/** 单个属性的净增量文案（种族值给的是下限，看这一行就知道每项分配了多少点）。 */
function deltaLabel(key: NpcAttrKey): string {
  const delta = attrDeltaOf(key, form.attrs, raceNumbers.value)
  return delta === null ? '未填' : `分配 ${delta > 0 ? '+' : ''}${delta}`
}

function fmt(t: string | null): string {
  return t ? t.replace('T', ' ').slice(0, 19) : '—'
}

/**
 * 数值字段的空值一律显示 **`0`**（批次 95 / 契约 §88.2 / 业务规则 §40 R4：后端读口已把角色数值列的
 * NULL 按 0 返回）。非数值字段（时间 / 性别码值）仍显示「—」。
 */
function num(value: number | null | undefined): string {
  return value === null || value === undefined ? '0' : String(value)
}

/** 字典色值 → 标签内联样式；字典没给颜色就返回空对象，用 Element Plus 默认样式。 */
function dictTagStyle(dictType: string, code: string | null | undefined): Record<string, string> {
  const color = dict.color(dictType, code)
  return color ? { backgroundColor: color, borderColor: color, color: '#fff' } : {}
}

onMounted(() => {
  void load()
  void loadRaceAttrs()
  void loadDefinitions()
})
</script>

<template>
  <div class="page">
    <el-card>
      <template #header>
        <div class="head">
          <span>NPC 角色卡</span>
          <div class="head-actions">
            <!-- 批次 36（§43.6）：别人授权给我复制的 NPC（一次性授权，复制后该行消失） -->
            <el-button data-testid="npc-copyable-btn" @click="openCopyable">可复制的 NPC</el-button>
            <el-button type="primary" @click="openCreate">新建 NPC</el-button>
          </div>
        </div>
      </template>

      <el-text size="small" type="info" class="hint">
        建卡时可填<b>等级 + 职业等级 + 五项属性</b>（属性 = 该种族值 + 自由分配的点数，
        额度 = {{ QUOTA_BASE }} + {{ QUOTA_PER_LEVEL }} × max(0, 等级 − 1)，随等级变化；
        切换种族会把五项<b>整块重置</b>为新种族的种族值）；
        上限与资源点当前值由<b>服务端按公式推导</b>，表单里没有这几项。一个数值都不填也可以建卡
        （旧行为不变，数值字段全为空）；改卡表单<b>不收</b>数值字段。
      </el-text>

      <el-alert v-if="errorText" :title="errorText" type="error" :closable="false" class="alert" />

      <el-table v-loading="loading" :data="list" border>
        <!--
          批次 63（契约 §6.2）：立绘缩略图。`portraitUrl` 是**生效值**（后端补好默认立绘），
          所以这里直接画、不自己判断"没填就画兜底图"。
          `portraitIsDefault = true` 时挂一个「默认」小角标（契约里是可选项，这里做上：
          店家一眼能看出"这卡还没专属立绘"，不用点进去才发现）。
          `el-image` 带 `preview-src-list` = 点开看大图（立绘 512×512，列表里 44px 太小）。
        -->
        <el-table-column label="立绘" width="76">
          <template #default="{ row }">
            <div class="portrait-cell">
              <el-image
                :src="row.portraitUrl"
                :preview-src-list="[row.portraitUrl]"
                :preview-teleported="true"
                fit="cover"
                class="portrait-thumb"
                data-testid="npc-row-portrait"
              />
              <el-tag v-if="row.portraitIsDefault" size="small" type="info" effect="plain" class="portrait-badge">
                默认
              </el-tag>
            </div>
          </template>
        </el-table-column>
        <el-table-column prop="characterName" label="角色名" min-width="160">
          <template #default="{ row }">
            <el-button link type="primary" @click="router.push(`/npc-characters/${row.characterId}`)">
              {{ row.characterName }}
            </el-button>
          </template>
        </el-table-column>
        <el-table-column label="等级" width="80">
          <template #default="{ row }">{{ num(row.level) }}</template>
        </el-table-column>
        <el-table-column label="性别" width="90">
          <template #default="{ row }">{{ dict.label('GENDER', row.gender) || '—' }}</template>
        </el-table-column>
        <el-table-column label="种族" min-width="120">
          <template #default="{ row }">{{ raceNameOf(row.raceId) }}</template>
        </el-table-column>
        <el-table-column label="职业" min-width="120">
          <template #default="{ row }">{{ professionNameOf(row.professionId) }}</template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag size="small" :style="dictTagStyle('CHARACTER_STATUS', row.status)">
              {{ dict.label('CHARACTER_STATUS', row.status) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="类别" width="90">
          <template #default="{ row }">{{ dict.label('CHARACTER_KIND', row.characterKind) }}</template>
        </el-table-column>
        <el-table-column label="创建时间" width="170">
          <template #default="{ row }">{{ fmt(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="更新时间" width="170">
          <template #default="{ row }">{{ fmt(row.updatedAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="190" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="router.push(`/npc-characters/${row.characterId}`)">
              编辑 / 启停
            </el-button>
          </template>
        </el-table-column>

        <template #empty>
          <el-empty description="还没有 NPC 角色卡，点右上角「新建 NPC」" />
        </template>
      </el-table>
    </el-card>

    <el-dialog v-model="dialogVisible" title="新建 NPC 角色卡" width="680px">
      <el-form ref="createFormRef" :model="form" :rules="createRules" label-width="96px">
        <!-- （D164 / 契约 §134）：种类 = NPC（缺省）或固定物建筑；后者是场景物件，不参与回合。 -->
        <el-form-item label="种类">
          <el-radio-group v-model="form.characterKind" data-testid="npc-kind-radio">
            <el-radio-button v-for="opt in kindOptions" :key="opt.code" :value="opt.code">
              {{ opt.label }}
            </el-radio-button>
          </el-radio-group>
          <el-text size="small" type="info">
            {{ isFixedBuildingForm
              ? '固定物建筑：不参与行动顺序、不写回合记录、不可被对话 / 复活；所在格不受通行属性影响，死亡后其它角色可通行。建完直接「启用」，战役里从卡池引入后在地图上放置。'
              : 'NPC：人物类角色卡，建完是「草稿」，需在详情页启用后才能拉进战役。' }}
          </el-text>
        </el-form-item>
        <el-form-item label="角色名" prop="characterName" required>
          <el-input v-model="form.characterName" maxlength="200" show-word-limit placeholder="角色名（必填）" />
        </el-form-item>
        <!-- 批次 63（契约 §4.1）：性别 **必填**（默认立绘按种族 × 性别选图，缺了只能走兜底图）
             （D164 / 契约 §134）：固定物建筑没有人物身份，这一项整块收起。 -->
        <el-form-item v-if="!isFixedBuildingForm" label="性别" prop="gender" required>
          <el-select
            v-model="form.gender"
            placeholder="必须选择（取字典 GENDER）"
            class="w240"
            data-testid="npc-gender-select"
          >
            <el-option
              v-for="item in genderItems"
              :key="item.itemCode"
              :label="item.itemLabel"
              :value="item.itemCode"
            />
          </el-select>
        </el-form-item>
        <!--
          种族 / 职业：**启用项下拉**（批次 20 · 契约 §27.6）。选项显示名称、值用 ID。
          两个列表默认只返回启用项（§27.1）；**加载失败时降级为手填 ID**——建卡不能被列表接口挡住。
          批次 63（契约 §4.1）：种族改为**必填**（默认立绘按种族选图）；职业仍可选、可清空。
        -->
        <el-form-item v-if="!isFixedBuildingForm" label="种族" prop="raceId" required>
          <el-select
            v-if="!raceDefsError"
            v-model="form.raceId"
            filterable
            :loading="defsLoading"
            placeholder="必须选择一个启用中的种族"
            class="w240"
            data-testid="npc-race-select"
          >
            <el-option v-for="r in raceDefs" :key="r.raceId" :label="raceLabel(r)" :value="r.raceId" />
          </el-select>
          <el-input
            v-else
            v-model="form.raceId"
            maxlength="32"
            placeholder="种族列表没读到：可手填种族ID（须真实存在，否则 40400）"
            data-testid="npc-race-id"
          />
        </el-form-item>
        <el-form-item label="职业">
          <el-select
            v-if="!professionDefsError"
            v-model="form.professionId"
            clearable
            filterable
            :loading="defsLoading"
            placeholder="选启用中的职业（可清空）"
            class="w240"
            data-testid="npc-profession-select"
          >
            <el-option
              v-for="p in professionDefs"
              :key="p.professionId"
              :label="professionLabel(p)"
              :value="p.professionId"
            />
            <!-- 批次 83（§80.1 / §36 R4）：显式「无职业」选项，值 = 空串 → 请求里不传 professionId（落库 null）。
                 NPC 不受玩家卡那套锁，职业仍可选可改；这里只是让「没有职业」能被明确选中。 -->
            <el-option label="无职业" value="" data-testid="npc-profession-option-none" />
          </el-select>
          <el-input
            v-else
            v-model="form.professionId"
            maxlength="32"
            placeholder="职业列表没读到：可手填职业ID（须真实存在，否则 40400）"
            data-testid="npc-profession-id"
          />
        </el-form-item>

        <!-- （D164 / 契约 §134）：固定物建筑不做数值分配这一套（它是场景物件），整块收起。 -->
        <el-divider v-if="!isFixedBuildingForm" content-position="left">数值（可选；不填就是空、不发出属性点）</el-divider>

        <el-form-item v-if="!isFixedBuildingForm" label="等级">
          <div class="inline">
            <el-input-number
              v-model="form.level"
              :precision="0"
              :min="0"
              placeholder="不填"
              data-testid="npc-level-input"
            />
            <el-text size="small" type="info">
              不填 = 服务端存空（空值按 0 读）；<b>不得为负</b>（下限 0）；
              属性点额度随等级变化 = {{ QUOTA_BASE }} + {{ QUOTA_PER_LEVEL }} × max(0, 等级 − 1)；
              生命 / 精神上限由服务端按公式重算（含种族族值），体力上限 = 等级×2 + 敏捷
            </el-text>
          </div>
        </el-form-item>

        <!--
          批次 97（契约 §90.3 第 5 条 / 业务规则 §42 R4）：**职业等级**。
          无职业时输入框 disabled 且显示 0；有职业时可填 ≥ 0 整数，提交时写进 `professionLevel`。
          无职业时提交这个字段会被后端拒（400/40000），所以前端也不发它。
        -->
        <el-form-item v-if="!isFixedBuildingForm" label="职业等级">
          <div class="inline">
            <el-input-number
              v-model="professionLevelModel"
              :precision="0"
              :min="0"
              :disabled="!hasProfessionSelected || saving"
              placeholder="0"
              data-testid="npc-profession-level-input"
            />
            <el-text size="small" type="info" data-testid="npc-profession-level-note">
              <template v-if="hasProfessionSelected">
                有职业才可填（≥ 0 整数）；职业等级只影响职业经验与生命 / 精神 / 行动点上限，不发放属性点
              </template>
              <template v-else>
                先选职业才能填职业等级（无职业时固定 0，不得提交）
              </template>
            </el-text>
          </div>
        </el-form-item>

        <el-form-item v-if="!isFixedBuildingForm" label="五项属性">
          <div class="attrs" v-loading="raceLoading">
            <div v-for="key in NPC_ATTR_KEYS" :key="key" class="attr">
              <span class="attr-label">{{ NPC_ATTR_LABELS[key] }}</span>
              <el-input-number
                v-model="form.attrs[key]"
                :precision="0"
                :min="raceNumbers[key]"
                :max="attrMaxOf(key, form.attrs, raceNumbers, form.level)"
                placeholder="不填"
                class="attr-input"
                :data-testid="`npc-attr-${key}`"
              />
              <el-text size="small" type="info" class="attr-meta">
                种族 {{ raceNumbers[key] }} · {{ deltaLabel(key) }}
              </el-text>
            </div>
            <el-text size="small" type="info" class="race-note" data-testid="npc-race-note">
              {{ raceNote }}
            </el-text>
            <!--
              批次 97（契约 §90.3 第 2 条 / 业务规则 §42 R1）：「总额度 / 已分配 / 剩余」三项
              **必须同时显示**，且等级一改三项的数值同一步刷新。文案固定成这三个词，
              冒烟按「总额度\\s*N」「已分配\\s*N\\s*点」「剩余\\s*N\\s*点」即可稳定匹配。
            -->
            <el-text size="small" type="info" data-testid="npc-points-summary">
              总额度 <b>{{ quota }}</b> · 已分配 <b>{{ assigned }}</b> 点 · 剩余 <b>{{ remaining }}</b> 点
              （额度 = {{ QUOTA_BASE }} + {{ QUOTA_PER_LEVEL }} × max(0, 等级 − 1)，当前等级 {{ form.level ?? 0 }}）
              <template v-if="filledCount > 0 && !attrsComplete">· 已填 {{ filledCount }}/5 项</template>
            </el-text>
            <el-text size="small" type="info">
              五项要么都不填（数值全空，只填等级 / 职业等级也能建卡），要么全填；全填时每项 ≥ 种族值，
              且<b>要么一点没分配</b>（五项恰好等于种族值），<b>要么 Σ(属性 − 种族值) 正好用完额度</b>
              （{{ QUOTA_BASE }} + {{ QUOTA_PER_LEVEL }} × max(0, 等级 − 1)）——填了却没用满额度会被拦。
              切换种族会把五项<b>整块重置</b>为新种族的种族值（已分配归 0）；剩余为 0 时输入框上限会卡住，加不上去。
              <b>没分配完的额度建卡后会结转成「未分配属性点」</b>（= 额度 − 已分配），可在详情页继续加点；
              五项都不填则不发出属性点、也不能加点。
            </el-text>
          </div>
        </el-form-item>

        <!--
          批次 63（契约 §6.1 / §6.2）：立绘控件替换掉原来那个「图片 URL」输入框。
          左边缩略图显示 `customValue || defaultUrl`；默认图地址来自契约 §1.3 的 `portrait-generic.png`
          （这里给的是**兜底图**：种族 / 性别选好之后服务端按「种族 × 性别」选图，
          表单里没有那个映射表的第二份拷贝——建卡前还不知道最终会选中哪张）。
          不填 = 用默认立绘，所以 `customValue` 保持空串即可，不需要额外的开关。
        -->
        <el-form-item label="正常立绘">
          <ImageUploadField
            v-model:custom-value="form.portraitUrl"
            :default-url="DEFAULT_PORTRAIT_URL"
            label="角色立绘（正常状态）"
            aspect="portrait"
            :disabled="saving"
            scope="npc-portrait"
          />
        </el-form-item>
        <!--
          （D165 / 契约 §135）三态立绘：残血 / 死亡两张可选；不传 = 用该状态的默认图。
          战役内按**生效生命值**切换（唯一判定在 CharacterPortraits）。
        -->
        <el-form-item label="残血立绘">
          <ImageUploadField
            v-model:custom-value="form.portraitLowUrl"
            :default-url="DEFAULT_LOW_PORTRAIT_URL"
            label="角色立绘（残血状态）"
            aspect="portrait"
            :disabled="saving"
            scope="npc-portrait-low"
          />
          <el-text size="small" type="info">生命值低于上限 20% 时展示；不传用默认残血立绘。</el-text>
        </el-form-item>
        <el-form-item label="死亡立绘">
          <ImageUploadField
            v-model:custom-value="form.portraitDeadUrl"
            :default-url="DEFAULT_DEAD_PORTRAIT_URL"
            label="角色立绘（死亡状态）"
            aspect="portrait"
            :disabled="saving"
            scope="npc-portrait-dead"
          />
          <el-text size="small" type="info">生命值归零时展示；不传用默认死亡立绘。</el-text>
        </el-form-item>
        <el-form-item label="角色介绍">
          <el-input
            v-model="form.background"
            type="textarea"
            :rows="4"
            maxlength="2000"
            show-word-limit
            placeholder="背景 / 简介，可留空"
          />
        </el-form-item>
      </el-form>

      <el-alert
        v-if="defsErrorText"
        :title="defsErrorText"
        type="warning"
        :closable="false"
        class="alert"
        data-testid="npc-defs-error"
      />
      <el-alert
        v-if="raceErrorText"
        :title="`${raceErrorText}（种族值算不出来，五项按 0 显示；提交仍以服务端为准）`"
        type="warning"
        :closable="false"
        class="alert"
      />
      <el-alert
        v-if="precheckIssues.length > 0"
        :title="precheckIssues[0].text"
        type="error"
        :closable="false"
        class="alert"
        data-testid="npc-precheck-error"
      />

      <el-alert
        type="info"
        :closable="false"
        :title="isFixedBuildingForm
          ? '卡主由服务端按当前登录账号填写，请求体里没有这一项；固定物建筑建完直接是「启用」，可在战役角色卡页从卡池引入。'
          : '卡主由服务端按当前登录账号填写，请求体里没有这一项；新卡初始状态是「草稿」。'"
      />

      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" data-testid="npc-create-submit" @click="submit">创建</el-button>
      </template>
    </el-dialog>

    <!-- 可复制的 NPC（批次 36 · §43 / D61）：别人授权给我的；复制一次即用掉该授权 -->
    <el-dialog v-model="copyableVisible" title="可复制的 NPC" width="760px">
      <el-alert
        type="info"
        :closable="false"
        class="alert"
        title="这里只显示别人**授权给我且仍然有效**的 NPC（同组店家逐个授权）。复制 = 全卡复制（数值 / 持有物品 / 天赋 / 技能），副本名加「（副本）」；**复制成功后这次授权即用掉**，该行会消失（卡主可再次授权）。"
      />
      <el-alert
        v-if="copyableError"
        data-testid="npc-copyable-error"
        :title="copyableError"
        type="warning"
        :closable="false"
        class="alert"
      />
      <div class="copyable-head">
        <span>共 {{ copyableRows.length }} 张</span>
        <el-button size="small" :loading="copyableLoading" data-testid="npc-copyable-refresh" @click="loadCopyable">
          刷新
        </el-button>
      </div>
      <el-table v-loading="copyableLoading" :data="copyableRows" border data-testid="npc-copyable-table">
        <el-table-column label="角色名" min-width="200" prop="characterName" />
        <el-table-column label="卡主(userId)" min-width="290">
          <template #default="{ row }">
            <CopyableIdText :value="row.ownerId" testid="npc-copyable-owner" name="卡主ID" />
          </template>
        </el-table-column>
        <el-table-column label="授权ID" min-width="290">
          <template #default="{ row }">
            <CopyableIdText :value="row.shareId" name="授权ID" />
          </template>
        </el-table-column>
        <el-table-column label="操作" width="110" fixed="right">
          <template #default="{ row }">
            <el-button
              link
              type="primary"
              :loading="copyingId === row.characterId"
              data-testid="npc-copyable-copy"
              @click="copyFromRow(row)"
            >
              复制
            </el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="还没有人授权 NPC 给你复制（同组店家在「NPC 角色卡详情」的复制授权区里填你的用户ID）" />
        </template>
      </el-table>
      <template #footer>
        <el-button @click="copyableVisible = false">关闭</el-button>
      </template>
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
  gap: 12px;
  flex-wrap: wrap;
}
.head-actions {
  display: inline-flex;
  gap: 8px;
}
.copyable-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin: 8px 0;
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
.race-note {
  display: block;
}
/* 立绘缩略图：正方形 44px + 「默认」角标 */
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
</style>
