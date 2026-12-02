<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import type { FormInstance, FormRules } from 'element-plus'
import { characterApi, professionApi, raceApi, raceAttrApi, assetDefaults } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { dict } from '../../stores/dict'
import CopyableIdText from '../../components/common/CopyableIdText.vue'
import ImageUploadField from '../../components/common/ImageUploadField.vue'
import type {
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

/**
 * 我的角色卡（契约 §14.2，/api/characters）。**玩家侧主页面**。
 *
 * 批次 104（用户 2026-11-17 口径）：「玩家角色卡这部分的列表和详情，都应该采用 NPC 角色卡这部分的样式」。
 * 本页据此改成 **NPC 角色卡列表的同款版式**（{@link NpcListView}）：
 * 1. **角色名 = 进入详情的链接**（新增独立详情页 {@link MyCharacterDetailView}，路由 /my-characters/:id）；
 * 2. **操作列只留「编辑 / 启停」**：与 NPC 列表同一个入口，点进详情页做编辑 / 启停 / 转让；
 *    物品、天赋 / 技能、转让、详情抽屉这些行内弹窗**全部收进详情页**；
 * 3. 列与 NPC 列表对齐（立绘 / 角色名 / 等级 / 性别 / 种族 / 职业 / 状态 / 类别 / 创建时间 / 更新时间 / 操作），
 *    只保留一列为**玩家卡特有且此前用户明确要求**的「经验」（批次 31 · §38.8：战斗结算经验玩家要能在这页看到）；
 * 4. **建卡弹窗保留**（与 NPC 列表同款：新建入口在列表页，编辑入口在详情页）。
 *
 * 建卡口径不变（§28.2 / D35 / 批次 83 / §80 / 批次 97 / §90.3）：
 * - 五项属性**只在建卡时**提交，规则与店家建 NPC 卡完全一致（复用 ./attrRules，不复制第二套）；
 *   额度 = 10 + 5 × max(0, 等级 − 1)，玩家卡等级固定 1 → 恒 10；**前端严格、后端宽松**；
 * - 切种族**整块重置**五项为本次的种族值（见 applyRaceValuesToAttrs）；
 * - **职业固定「无职业」、等级固定 1**：只读展示，不进请求体（服务端也强制忽略）；
 * - 生命 / 精神 / 体力上限由服务端推导（§25.3），表单里没有这些字段；
 * - 种族 / 性别**必填**（§4.1，与 NPC 建卡同一规则）；职业定义只用于把 ID 显示成名称。
 *
 * 列表仍按 §28.4 / D36 在角色名下方显示 32 位 user_id（灰色小字、点击复制）。
 */
const router = useRouter()

const list = ref<PlayerCharacterView[]>([])
const loading = ref(false)
const errorText = ref('')

// ---- 新建（编辑在详情页，本页不再有编辑弹窗）----
const dialogVisible = ref(false)
const saving = ref(false)
const form = reactive<{
  characterName: string
  gender: string
  raceId: string
  portraitUrl: string
  /** （D165 / 契约 §135）残血 / 死亡立绘；空 = 用该状态的默认图。 */
  portraitLowUrl: string
  portraitDeadUrl: string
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
  portraitLowUrl: '',
  portraitDeadUrl: '',
  background: '',
  attrs: emptyAttrs()
})

function emptyAttrs(): Record<NpcAttrKey, number | null | undefined> {
  return { strength: undefined, constitution: undefined, spirit: undefined, agility: undefined, charm: undefined }
}

/**
 * 战役锁（批次 99 第二部分 / D122 / 契约 §91.9）：这张卡在**未结束战役**里 ACTIVE 时，
 * 战役外的管理界面不得改物品 / 装备 / 技能 / 天赋 / 立绘。列表只负责显示「战役中」标签；
 * 三个写入口的禁用与提示在详情页里（唯一的编辑落点）。
 */
function campaignLocked(row: PlayerCharacterView): boolean {
  return row.campaignLocked === true
}

/** 锁定提示（行内标签 title 与详情页提示共用一条文案，避免两种说法）。 */
const CAMPAIGN_LOCK_HINT =
  '这张卡在战役中：物品 / 装备 / 技能 / 天赋 / 立绘只能在战役桌面里调整（战役页面里对应页签）'

const genderItems = computed(() => dict.items('GENDER'))

/**
 * 建卡表单的校验规则（· 契约 §4.1）：**种族**与**性别**必填，与店家建 NPC 卡同一规则。
 */
const createRules: FormRules = {
  characterName: [{ required: true, message: '请填写角色名', trigger: 'blur' }],
  raceId: [{ required: true, message: '请选择种族', trigger: 'change' }],
  gender: [{ required: true, message: '请选择性别', trigger: 'change' }]
}

const formRef = ref<FormInstance | null>(null)

/**
 * 立绘控件的兜底图（契约 §1.3 的 portrait-generic.png）。
 *
 * 建卡时种族 / 性别还没定，前端**不复刻**服务端的「种族 × 性别 → 默认立绘」映射
 * （§1.3「唯一实现」）；保存后列表 / 详情显示的是后端给的那张。
 */
const DEFAULT_PORTRAIT_URL = assetDefaults.portraitGeneric
const DEFAULT_LOW_PORTRAIT_URL = assetDefaults.portraitLow
const DEFAULT_DEAD_PORTRAIT_URL = assetDefaults.portraitDead

/**
 * 种族 / 职业**定义**（· 契约 §27）：建卡下拉的数据源，列表也用它把 ID 显示成名称。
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
 * 种族值表（§25.5 的 GET /api/race-attrs）：建卡时算「种族值 / 已分配 / 剩余」用。
 *
 * **进页面拉一次**；失败也不挡建卡，只是五项种族值按 0 算（§25.1 的读法：无行 / NULL 按 0）。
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

/** 按 raceId **精确匹配**（与 NPC 建卡同一读法，§25.1）。 */
const matchedRace = computed<RaceAttrView | null>(() => {
  const id = form.raceId.trim()
  return id ? (raceAttrById.value.get(id) ?? null) : null
})

/** 五项种族值：匹配不到 → 全 0（契约就是这么读的，不是「未知」）。 */
const raceNumbers = computed(() => {
  const matched = matchedRace.value
  return matched ? raceNumbersOf(matched) : RACE_ATTR_ZERO
})

const assigned = computed(() => assignedPoints(form.attrs, raceNumbers.value))

/**
 * 玩家卡的**等级恒为 1**（批次 83 / §80.1：建卡不能填、服务端固定），
 * 所以本页的属性点额度**恒等于** {@link quotaOf}(1) = {@link QUOTA_BASE}（10）。
 */
const PLAYER_CARD_LEVEL = 1

const quota = computed(() => quotaOf(PLAYER_CARD_LEVEL))
const remaining = computed(() => remainingPoints(form.attrs, raceNumbers.value, PLAYER_CARD_LEVEL))
const filledCount = computed(() => filledAttrKeys(form.attrs).length)
const attrsComplete = computed(() => isAttrComplete(form.attrs))

/**
 * **切种族整块重置**（批次 97 / 契约 §90.3 第 3 条 / 业务规则 §42 R3）：
 * 种族一变，五项属性**无条件整块写成本次的 raceNumbers**（已分配归 0、剩余 = 额度）。
 *
 * **唯一的提前返回**：raceId 还没选 / 种族值表没读到时（matchedRace 为 null）**不写**——
 * 否则会把「一个数值都不填」悄悄变成「提交五个 0」，手填的种族若带种族值会被后端按
 * 「低于种族值」拒（40010）。与 NpcListView 同名函数同值同行为（两页口径必须一致）。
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
  return delta === null ? '未填' : '分配 ' + (delta > 0 ? '+' : '') + delta
}

/**
 * 提交前要拦的问题（§25.2 第 2/3/4/5 条的客户端镜像，批次 97 / §90 起
 * 第 5 条改成「**未分配**（Σ = 0）与**正好用完额度**都合法，只有 0 < Σ ≠ 额度 拦」——
 * **前端严格口径**，业务规则 §42 R2 / 契约 §90.3 第 4 条）。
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
    // 批次 83（§80.1 / §36 R1）：无职业 = profession_id 为空 → 展示层写「无职业」
    return '无职业'
  }
  const def = professionDefById.value.get(professionId)
  return def ? professionLabel(def) : professionId
}

/** 定义列表读不到时的提示（§27.6）：种族会降级为手填 ID；职业只影响名称显示。 */
const defsErrorText = computed(() => {
  const parts = [raceDefsError.value, professionDefsError.value].filter(Boolean)
  if (parts.length === 0) {
    return ''
  }
  return parts.join('；') + '（种族已降级为手填 ID、不影响建卡；职业只影响名称显示，名称拿不到时回退显示职业 ID）'
})

/**
 * 数值字段的空值一律显示 **0**（批次 95 / 契约 §88.2 / 业务规则 §40 R4）。
 * 非数值字段（时间 / 职业名）仍显示「—」。
 */
function num(value: number | null | undefined): string {
  return value === null || value === undefined ? '0' : String(value)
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
    errorText.value = e instanceof ApiError ? e.message : '加载角色卡列表失败，请稍后再试'
  } finally {
    loading.value = false
  }
}

/** 拉种族 / 职业定义（§27.2）；加载失败不挡建卡，加载失败时对应项降级为手填 ID。 */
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

/** 拉种族值表（§25.5）。失败只记提示，**不挡建卡**：五项种族值按 0 算。 */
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
  form.portraitLowUrl = ''
  form.portraitDeadUrl = ''
  form.background = ''
  form.attrs = emptyAttrs()
}

function openCreate(): void {
  resetForm()
  dialogVisible.value = true
  // 弹窗复用：清掉上一次留下的红字（clearValidate 只清提示、不动值）
  void formRef.value?.clearValidate()
}

/** 立绘控件的当前值（v-model:custom-value 绑到表单字段）。 */
const customPortrait = computed({
  get: () => form.portraitUrl,
  set: (value: string) => {
    form.portraitUrl = value
  }
})

const customLowPortrait = computed({
  get: () => form.portraitLowUrl,
  set: (value: string) => {
    form.portraitLowUrl = value
  }
})

const customDeadPortrait = computed({
  get: () => form.portraitDeadUrl,
  set: (value: string) => {
    form.portraitDeadUrl = value
  }
})

function errText(e: unknown): string {
  if (e instanceof ApiError) {
    return e.message + '（错误码 ' + e.code + '）'
  }
  return e instanceof Error ? e.message : '操作失败，请稍后再试'
}

async function submit(): Promise<void> {
  const name = form.characterName.trim()
  if (!name) {
    ElMessage.warning('角色名必填')
    return
  }
  // （契约 §4.1）：建卡时种族 / 性别**必填**，先本地拦一次
  if (!form.raceId.trim()) {
    ElMessage.warning('请选择种族')
    return
  }
  if (!form.gender.trim()) {
    ElMessage.warning('请选择性别')
    return
  }
  // 建卡先本地拦一次（§28.2 镜像 §25.2 的 1–5 条）：报文与后端同码，服务端仍兜底
  const issue = precheckIssues.value[0]
  if (issue) {
    ElMessage.warning(issue.text)
    return
  }

  saving.value = true
  try {
    // 新建：空串一律不传（后端把「不传」当"不引用"，空串是字段值，两者不是一回事）。
    // 批次 83（§80.1 / §36 R2）：**professionId / level 一律不传**——玩家卡建卡职业固定「无职业」、
    // 等级固定 1，服务端也会忽略这两个字段。
    const payload: PlayerCharacterCreateRequest = {
      characterName: name,
      gender: form.gender.trim(),
      raceId: form.raceId.trim(),
      portraitUrl: form.portraitUrl.trim() || undefined,
      // （D165 / 契约 §135）两张状态立绘：空 = 不传（后端用该状态的默认图）。
      portraitLowUrl: form.portraitLowUrl.trim() || undefined,
      portraitDeadUrl: form.portraitDeadUrl.trim() || undefined,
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
    ElMessage.success('角色卡已创建（初始状态为「草稿」，可在详情页启用）')
    dialogVisible.value = false
    resetForm()
    await load()
  } catch (e) {
    ElMessage.error(errText(e))
  } finally {
    saving.value = false
  }
}

/** 进入详情页（与 NPC 列表同一个交互：角色名 / 操作列都是链接）。 */
function openDetail(row: PlayerCharacterView): void {
  void router.push('/my-characters/' + row.characterId)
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
          <div class="head-actions">
            <el-button type="primary" @click="openCreate">新建角色卡</el-button>
          </div>
        </div>
      </template>

      <el-text size="small" type="info" class="hint">
        玩家角色卡<b>职业固定「无职业」、等级固定 1</b>，两者都<b>不可修改</b>（等级只由游戏内经验成长改变）；
        建卡时可填<b>五项属性</b>（属性 = 该种族值 + 自由分配的点数，额度 = {{ QUOTA_BASE }} + {{ QUOTA_PER_LEVEL }} ×
        max(0, 等级 − 1)；玩家卡等级固定 1 → 额度恒 {{ quota }} 点，规则与店家建 NPC 卡完全一致，
        切换种族会把五项整块重置为新种族的种族值）；生命 / 精神 / 体力上限由<b>服务端按公式推导</b>，表单里没有这几项。
        点角色名进入<b>详情页</b>：与 NPC 角色卡详情同一套版式，可看有效属性 / 已装备 / 六项上限，改<b>立绘 / 角色介绍</b>、启停与转让；<b>角色名 / 性别 / 种族创建后不可修改</b>。
      </el-text>

      <el-alert v-if="errorText" :title="errorText" type="error" :closable="false" class="alert" />

      <el-table v-loading="loading" :data="list" border>
        <!-- 批次 63（契约 §6.2）：立绘缩略图；portraitIsDefault 时挂「默认」角标 -->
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
              <!-- 批次 104：与 NPC 列表同款——角色名就是详情页入口 -->
              <el-button
                link
                type="primary"
                data-testid="my-card-name-link"
                @click="openDetail(row)"
              >
                {{ row.characterName }}
              </el-button>
              <!-- D36（§28.4）：昵称 / 名称下方灰色小字 user_id，点击复制 -->
              <CopyableIdText :value="row.userId" testid="my-card-user-id" name="用户ID" />
            </div>
          </template>
        </el-table-column>
        <el-table-column label="等级" width="80">
          <template #default="{ row }">{{ num(row.level) }}</template>
        </el-table-column>
        <!-- 玩家卡特有且此前用户明确要求保留的一列（批次 31 · §38.8：战斗结束经验要能在这页看到） -->
        <el-table-column label="经验" width="90">
          <template #default="{ row }">
            <span data-testid="my-card-exp">{{ num(row.exp) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="性别" width="90">
          <template #default="{ row }">{{ dict.label('GENDER', row.gender) || '—' }}</template>
        </el-table-column>
        <el-table-column label="种族" min-width="120">
          <template #default="{ row }">{{ raceNameOf(row.raceId) }}</template>
        </el-table-column>
        <el-table-column label="职业" min-width="120">
          <!-- 批次 83（§80.1）：professionId 为空显示「无职业」 -->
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
            <!-- 与 NPC 列表同一个操作入口：编辑 / 启停都在详情页 -->
            <el-button
              link
              type="primary"
              data-testid="my-card-edit-link"
              @click="openDetail(row)"
            >
              编辑 / 启停
            </el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="还没有角色卡。点右上角「新建角色卡」建一张。" />
        </template>
      </el-table>
    </el-card>

    <!-- 新建（编辑在详情页；与 NPC 列表同款：建卡弹窗留在列表页） -->
    <el-dialog v-model="dialogVisible" title="新建角色卡" width="620px">
      <el-form ref="formRef" :model="form" :rules="createRules" label-width="96px">
        <el-form-item label="角色名" prop="characterName" required>
          <el-input v-model="form.characterName" maxlength="200" show-word-limit placeholder="必填" />
        </el-form-item>
        <!-- 批次 63（契约 §4.1）：建卡时**性别必填** -->
        <el-form-item label="性别" prop="gender" required>
          <el-select
            v-model="form.gender"
            placeholder="建卡必须选择（取字典 GENDER）"
            class="w240"
            data-testid="my-card-gender-select"
          >
            <el-option v-for="item in genderItems" :key="item.itemCode" :label="item.itemLabel" :value="item.itemCode" />
          </el-select>
        </el-form-item>
        <!-- 种族：启用项下拉（§27.6）；加载失败降级为手填 ID；建卡必填（§4.1） -->
        <el-form-item label="种族" prop="raceId" required>
          <el-select
            v-if="!raceDefsError"
            v-model="form.raceId"
            filterable
            :loading="defsLoading"
            placeholder="建卡必须选择一个启用中的种族"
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
        <!-- 批次 83（§80.1 / §36 R1–R3）：玩家角色卡的职业固定「无职业」，不渲染可编辑控件 -->
        <el-form-item label="职业">
          <div class="inline">
            <el-text data-testid="my-card-profession-select">无职业</el-text>
            <el-text size="small" type="info" data-testid="my-card-profession-locked">
              玩家角色卡的职业固定为「无职业」，不可修改
            </el-text>
          </div>
        </el-form-item>
        <!-- 数值（批次 21 · D35 / §28.2 / 批次 83 / §80.1）：建卡只能填五项属性；等级固定 1 只读 -->
        <el-divider content-position="left">数值（可选；不填就是空、不发出属性点）</el-divider>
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
                :data-testid="'my-card-attr-' + key"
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
              （{{ QUOTA_BASE }} + {{ QUOTA_PER_LEVEL }} × max(0, 等级 − 1)；玩家卡等级固定 1 → 恒 {{ quota }} 点）。
              切换种族会把五项<b>整块重置</b>为新种族的种族值（已分配归 0）。剩余为 0 时输入框上限会卡住，加不上去。
              <b>没分配完的额度建卡后会结转成「未分配属性点」</b>（= 额度 − 已分配），可在详情页继续加点；
              五项都不填则不发出属性点、也不能加点。
            </el-text>
          </div>
        </el-form-item>
        <!-- 批次 63（契约 §6.1 / §6.2）：立绘控件；（D165 / §135）三态立绘 -->
        <el-form-item label="正常立绘">
          <ImageUploadField
            v-model:custom-value="customPortrait"
            :default-url="DEFAULT_PORTRAIT_URL"
            label="角色立绘（正常状态）"
            aspect="portrait"
            :disabled="saving"
            scope="my-card-portrait"
          />
        </el-form-item>
        <el-form-item label="残血立绘">
          <ImageUploadField
            v-model:custom-value="customLowPortrait"
            :default-url="DEFAULT_LOW_PORTRAIT_URL"
            label="角色立绘（残血状态）"
            aspect="portrait"
            :disabled="saving"
            scope="my-card-portrait-low"
          />
          <el-text size="small" type="info">生命值低于上限 20% 时展示；不传用默认残血立绘。</el-text>
        </el-form-item>
        <el-form-item label="死亡立绘">
          <ImageUploadField
            v-model:custom-value="customDeadPortrait"
            :default-url="DEFAULT_DEAD_PORTRAIT_URL"
            label="角色立绘（死亡状态）"
            aspect="portrait"
            :disabled="saving"
            scope="my-card-portrait-dead"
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
        :title="raceAttrError + '（种族值算不出来，五项按 0 显示；提交仍以服务端为准）'"
        type="warning"
        :closable="false"
        class="alert"
        data-testid="my-card-race-attr-error"
      />
      <el-alert
        v-if="precheckIssues.length > 0"
        :title="precheckIssues[0].text"
        type="error"
        :closable="false"
        class="alert"
        data-testid="my-card-precheck-error"
      />
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="saving"
          data-testid="my-card-create-submit"
          @click="submit"
        >
          创建
        </el-button>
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
.name-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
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
/* 立绘：列表缩略图 44px + 「默认」角标（与 NPC 列表同款） */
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
/* 战役中（D122 / §91.9）：与状态标签并排，不换行 */
.lock-tag {
  margin-left: 4px;
}
</style>
