<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { npcApi, professionApi, raceApi, aiApi, assetDefaults } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { dict } from '../../stores/dict'
import CharacterItemsPanel from './CharacterItemsPanel.vue'
import CharacterAbilitiesPanel from '../../components/character/CharacterAbilitiesPanel.vue'
import CharacterEffectiveAttrs from '../../components/character/CharacterEffectiveAttrs.vue'
import PositionDialog from '../../components/position/PositionDialog.vue'
import CopyableIdText from '../../components/common/CopyableIdText.vue'
import ImageUploadField from '../../components/common/ImageUploadField.vue'
import type { CharacterShareView, NpcCharacterView, ProfessionView, RaceView } from '../../api/types'
import { attrWithCap, expProgressText, hasProfession, numText, professionExpProgressText } from './progressDisplay'

/**
 * NPC 角色卡详情（契约 §5 + **§25.4** 的数值展示）：改身份类字段 / 启用停用 / 转让。
 *
 * 四条口径直接体现在实现里：
 * 1. **只改非空项**：`PUT` 里没传的字段保持原样，所以这里**只提交真正改动过的字段**；
 *    清空一个原来有值的字段在后端没有口径（传空串会被当成值写进去），所以本页给出明确提示而不是静默失败。
 * 2. **数值只读**：等级 / 五项属性 / 三类资源点及上限**都只在建卡时写**（§25.9：改卡接口不收数值字段），
 *    所以本页把它们**显示出来但不给输入框**——放了输入框就是骗人。
 * 3. **`null` 显示「—」不是 0**：建卡没填数值、或这是玩家卡时后端给 `null`（§25.4），别当 0 看。
 * 4. **转让后就不是我的卡了**：读接口对非卡主返回 40406，所以转让成功后回列表页。
 * 5. **种族 / 职业显示名称、改卡用启用项下拉**（§27.6）：上面只读区显示名称
 *    （拿不到名称回退 ID），下面的表单从手填 ID 改成下拉（选项显示名称、值用 ID）；
 *    定义列表加载失败时降级为手填，**不挡改卡**。
 * 6. **「无职业」显示与选项**（批次 83 · §80.1 / §36 R1 / R4）：只读区 `professionId` 为空时显示「无职业」；
 *    改卡职业下拉多一个值为空串的「无职业」选项（NPC **不受玩家卡锁职业的限制**，职业仍可改；
 *    本页「清空字段不保存」的既有口径不变，§80.4 末条）。
 *
 * （契约 §43 / D61）：新增**复制授权**区。
 * - 「复制我的 NPC」= 卡主自复制：**不占授权、不消耗次数**；副本 = 全卡复制（数值 / 持有物品 / 天赋 / 技能），
 *   名称固定加 `（副本）`（§43.4.4）。
 * - 授权是**一次性同组授权**：被授权者复制成功 → 该行置 `USED` 并落 `usedAt`；用掉后可**再次授权**
 *   （同一「卡 + 店家」只有一行，复用并置回 `ACTIVE`、清空 `usedAt`）。
 * - 玩家角色卡不可复制 → `40000`；无有效授权 → `40307`；授权记录不属于本卡 → `40427`。
 *
 * （契约 §45.3 / §45.4 / D65 / D66）：数值区补**成长展示**——
 * 经验改成「当前 / 到下一级还需 X」（用只读派生字段 `expToNextLevel`），五项属性显示「当前值 / 上限 `attrCap`」；
 * **无职业不渲染职业行**（`professionId` 为空时后端职业轨字段也是 `null`）。派生字段**只展示**：
 * 本批没有属性上限的写入拦截点（§45.5 边界 ①），所以页面不拿它做任何校验。
 */
const props = defineProps<{ characterId: string }>()

const router = useRouter()

const detail = ref<NpcCharacterView | null>(null)
const loading = ref(false)
const saving = ref(false)
const acting = ref(false)
const errorText = ref('')
/** （§45.4）：无职业时**不显示职业行**（职业等级 / 职业经验都隐藏）。 */
const professionVisible = computed(() => hasProfession(detail.value))
const toUserId = ref('')

// ---- 复制授权（§43 / D61）----
const shares = ref<CharacterShareView[]>([])
const sharesLoading = ref(false)
/** 授权区单独的错误位：40000 / 40302 / 40427 / 40307 都落这里（不整页报错）。 */
const sharesError = ref('')
const shareToUserId = ref('')
const shareActing = ref(false)
const copyActing = ref(false)
/** 「复制我的 NPC」单独的错误位（玩家卡不可复制 40000 等）。 */
const copyError = ref('')

// ---------- 人格绑定（· 契约 §46.4 第 13 行 / D28）----------
//
// 口径：AI 托管只对**已绑定人格**的 NPC 发起决策（`personaId` 为空 → 40000）；
// 人格 ID 由外部 AI 中心维护，项目只存一个字符串，**空串 = 解绑**。
// 权限：NPC 卡主 / 同组店家 / 管理员；玩家卡一律 40000。本页是店家页，所以总能读。
const personaLoading = ref(false)
const personaSaving = ref(false)
const personaError = ref('')
const personaHint = ref('')
const personaValue = ref('')
/** 服务端当前真正落库的人格 ID（`''` = 未绑定）；用来显示「已绑定 / 未绑定」。 */
const personaBound = ref('')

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

/** 站位面板（§33.4 / D16）：店家给自己的 NPC 卡放位 / 移动 / 离场。 */
const positionVisible = ref(false)

/**
 * 天赋 / 技能面板（§37.6 / D44-b）：卡主 = 店家（NPC 卡），弹窗里挂
 * `CharacterAbilitiesPanel`（与玩家侧「我的角色卡」共用同一个组件）。
 * 关闭即卸载（`v-if`）→ 再次打开重新拉取，不展示陈旧行。
 */
const abilitiesVisible = ref(false)

/**
 * 有效属性区（§40.3 / §40.6）：基础五项 + 天赋（生效行）+ 已装配被动技能 + 已装备物品。
 *
 * 授予 / 禁用天赋、装配 / 拆下技能、装备 / 卸下物品都会改变它，所以两个面板成功后都调
 * {@link reloadEffectiveAttrs} 重新拉取（面板只发 `changed`，不自己算有效属性——两处算就是两个真源）。
 */
const effectiveAttrsRef = ref<InstanceType<typeof CharacterEffectiveAttrs> | null>(null)

function reloadEffectiveAttrs(): void {
  void effectiveAttrsRef.value?.reload()
}

/** 页面「刷新」：角色卡本体与有效属性一起重读。 */
async function refreshAll(): Promise<void> {
  await load()
  reloadEffectiveAttrs()
}

const form = reactive({
  characterName: '',
  gender: '',
  raceId: '',
  professionId: '',
  /**
   * **自定义**立绘 URL（契约 §4.2 / §4.3），空串 = 用默认立绘。
   *
   * 注意它**不是** `detail.portraitUrl`：那个是**生效值**（后端补好默认图，永不为空）。
   * 把生效值塞进表单会让"用户从没传过立绘"变成"用户传了默认图地址"，
   * 保存一次就把它固化成自定义值——以后换默认图，这张卡不会跟着变（违反 §4.3）。
   * 所以回填用 {@link customPortraitOf}。
   */
  portraitUrl: '',
  background: ''
})

/**
 * 从视图取**自定义**立绘：`portraitIsDefault = true` → 空串（用户没填）；
 * 否则就是用户填的那个地址。这是表单回填的唯一读法。
 */
function customPortraitOf(c: NpcCharacterView): string {
  return c.portraitIsDefault ? '' : (c.portraitUrl ?? '')
}

/** 立绘控件的默认图：这张卡**当前生效**的那张（后端已按种族 × 性别选好）。 */
const defaultPortraitUrl = computed(() => detail.value?.portraitUrl ?? assetDefaults.portraitGeneric)

/** 立绘控件的当前值（`v-model:custom-value` 双向绑定到表单字段）。 */
const customPortrait = computed({
  get: () => form.portraitUrl,
  set: (value: string) => {
    form.portraitUrl = value
  }
})

const genderItems = computed(() => dict.items('GENDER'))
const isActive = computed(() => detail.value?.status === 'ACTIVE')

/**
 * 种族 / 职业**定义**（· 契约 §27）：本页用来看名称、改卡时换 ID。
 *
 * 两个列表默认只返回**启用项**（§27.1）。加载失败**不挡改卡**：对应项降级成手填 ID
 * （§27.6「加载失败时降级为可手填输入」）；名称显示按「拿不到名称回退 ID」。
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

/** 下拉选项文案：**显示名称，值用 ID**（§27.6）；名称取不到退成 ID。 */
function raceLabel(r: RaceView): string {
  return r.raceName?.trim() || r.raceId
}

function professionLabel(p: ProfessionView): string {
  return p.professionName?.trim() || p.professionId
}

/** 详情显示用：先查名称，**拿不到名称回退 ID**（§27.6）。 */
function raceNameOf(raceId: string | null | undefined): string {
  if (!raceId) {
    return '—'
  }
  const def = raceDefById.value.get(raceId)
  return def ? raceLabel(def) : raceId
}

function professionNameOf(professionId: string | null | undefined): string {
  if (!professionId) {
    // 批次 83（§80.1 / §36 R1）：无职业 = `profession_id` 为空 → 详情显示「无职业」
    return '无职业'
  }
  const def = professionDefById.value.get(professionId)
  return def ? professionLabel(def) : professionId
}

/** 定义列表读不到时的提示（降级为手填，不影响改卡）。 */
const defsErrorText = computed(() => {
  const parts = [raceDefsError.value, professionDefsError.value].filter(Boolean)
  return parts.length > 0 ? `${parts.join('；')}（已降级为手填 ID，不影响改卡）` : ''
})

interface NpcPatch {
  characterName?: string
  gender?: string
  raceId?: string
  professionId?: string
  portraitUrl?: string
  background?: string
}

function fill(c: NpcCharacterView): void {
  form.characterName = c.characterName
  form.gender = c.gender ?? ''
  form.raceId = c.raceId ?? ''
  form.professionId = c.professionId ?? ''
  // （§4.3）：回填的是**自定义**值（默认立绘 → 空串），见 customPortraitOf 的注释
  form.portraitUrl = customPortraitOf(c)
  form.background = c.background ?? ''
}

async function load(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    const c = await npcApi.get(props.characterId)
    detail.value = c
    fill(c)
    // 复制授权列表（只有卡主能看；非卡主会在服务端 40406 之前就看不到这张卡）
    await loadShares()
    // 人格绑定：读不到只影响这一块，不把整页打成错误
    await loadPersona()
  } catch (e) {
    // 不可见即 404（契约 §5：别人的卡对调用方返回 40406，不是 403）
    errorText.value = e instanceof ApiError ? e.message : '加载角色卡失败，请稍后再试'
  } finally {
    loading.value = false
  }
}

/** 读人格绑定（`GET /api/characters/{id}/persona`）。 */
async function loadPersona(): Promise<void> {
  personaLoading.value = true
  personaError.value = ''
  personaHint.value = ''
  try {
    const view = await aiApi.persona(props.characterId)
    personaValue.value = view.personaId ?? ''
    personaBound.value = view.personaId ?? ''
  } catch (e) {
    personaError.value = errText(e)
  } finally {
    personaLoading.value = false
  }
}

/** 保存人格（`PUT`）：**空串 = 解绑**；成功后回填服务端返回值。 */
async function savePersona(): Promise<void> {
  personaSaving.value = true
  personaError.value = ''
  personaHint.value = ''
  try {
    const view = await aiApi.bindPersona(props.characterId, personaValue.value.trim())
    personaValue.value = view.personaId ?? ''
    personaBound.value = view.personaId ?? ''
    personaHint.value = personaBound.value ? `已绑定人格：${personaBound.value}` : '已解绑人格（空串 = 解绑）'
    ElMessage.success(personaHint.value)
  } catch (e) {
    personaError.value = errText(e)
    ElMessage.error(personaError.value)
  } finally {
    personaSaving.value = false
  }
}

/** 读该 NPC 的复制授权记录（含已使用 / 已撤回；仅卡主）。 */
async function loadShares(): Promise<void> {
  sharesLoading.value = true
  sharesError.value = ''
  try {
    shares.value = (await npcApi.listShares(props.characterId)) ?? []
  } catch (e) {
    shares.value = []
    sharesError.value = errText(e)
  } finally {
    sharesLoading.value = false
  }
}

/** 授权给同组店家（一次性；重复授权复用同一行并置回 ACTIVE）。 */
async function doShare(): Promise<void> {
  const target = shareToUserId.value.trim()
  if (!target) {
    sharesError.value = '请填写被授权店家的用户ID'
    return
  }
  shareActing.value = true
  sharesError.value = ''
  try {
    await npcApi.share(props.characterId, target)
    ElMessage.success('已授权：对方可在「可复制的 NPC」里复制一次（同组店家；用掉后可再次授权）')
    shareToUserId.value = ''
    await loadShares()
  } catch (e) {
    sharesError.value = errText(e)
  } finally {
    shareActing.value = false
  }
}

/** 撤回授权（ACTIVE / USED → REVOKED，幂等；不影响已经复制出来的副本）。 */
function doRevoke(share: CharacterShareView): void {
  void (async () => {
    try {
      await ElMessageBox.confirm(
        `确定撤回对 ${share.toUserId} 的复制授权吗？撤回后对方不能再复制；已经复制出来的副本不受影响。`,
        '撤回复制授权',
        { type: 'warning', confirmButtonText: '确定', cancelButtonText: '取消' }
      )
    } catch {
      return // 用户取消
    }
    shareActing.value = true
    sharesError.value = ''
    try {
      await npcApi.revokeShare(props.characterId, share.shareId)
      ElMessage.success('已撤回授权')
      await loadShares()
    } catch (e) {
      // 40427：授权记录不存在 / 不属于这张卡
      sharesError.value = errText(e)
      ElMessage.error(sharesError.value)
    } finally {
      shareActing.value = false
    }
  })()
}

/**
 * 「复制我的 NPC」：卡主自复制，**不占授权、不消耗次数**（§43.4.5）。
 * 复制成功刷新本页（源卡不变），并把副本信息提示出来；副本 = 全卡复制，名字加「（副本）」。
 */
async function copySelf(): Promise<void> {
  copyActing.value = true
  copyError.value = ''
  try {
    const copied = await npcApi.copy(props.characterId)
    ElMessage.success(`已复制为「${copied.characterName}」（全卡复制；可到列表页打开副本）`)
    await load()
    reloadEffectiveAttrs()
  } catch (e) {
    copyError.value = errText(e)
    ElMessage.error(copyError.value)
  } finally {
    copyActing.value = false
  }
}

/**
 * 拉种族 / 职业**定义**（· 契约 §27.2）：本页用来看名称、改卡时换 ID。
 * 加载失败**不挡改卡**：对应项降级成手填 ID（§27.6）。两个请求互不牵连。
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

async function save(): Promise<void> {
  const c = detail.value
  if (!c) {
    return
  }
  const name = form.characterName.trim()
  if (!name) {
    ElMessage.warning('角色名不能为空（后端口径：空名 = 不改名字）')
    return
  }

  const patch: NpcPatch = {}
  const cleared: string[] = []

  if (name !== c.characterName) {
    patch.characterName = name
  }
  const gender = form.gender.trim()
  if (gender !== (c.gender ?? '')) {
    if (gender === '') {
      cleared.push('性别')
    } else {
      patch.gender = gender
    }
  }
  const raceId = form.raceId.trim()
  if (raceId !== (c.raceId ?? '')) {
    if (raceId === '') {
      cleared.push('种族ID')
    } else {
      patch.raceId = raceId
    }
  }
  const professionId = form.professionId.trim()
  if (professionId !== (c.professionId ?? '')) {
    if (professionId === '') {
      cleared.push('职业ID')
    } else {
      patch.professionId = professionId
    }
  }
  /**
   * 立绘（契约 §4.1 / §4.2）：这里**不同于**其它字段。
   *
   * 别的字段是「只改非空项」——清空没有口径，所以清空只提示不保存。
   * 立绘不一样：后端把 `portraitUrl` 传**空串**定义为「清空自定义、回到默认立绘」
   * （`DefaultAssets.portraitUrl` 里"非空白才用自定义值"的直接推论）。
   * 所以这里清空要**真的发空串**，否则「使用默认图」按钮在详情页等于没功能。
   */
  const portraitUrl = form.portraitUrl.trim()
  if (portraitUrl !== customPortraitOf(c)) {
    patch.portraitUrl = portraitUrl
  }
  const background = form.background.trim()
  if (background !== (c.background ?? '')) {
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

  saving.value = true
  try {
    const updated = await npcApi.update(props.characterId, patch)
    detail.value = updated
    fill(updated)
    ElMessage.success('已保存')
  } catch (e) {
    ElMessage.error(e instanceof ApiError ? e.message : '保存失败，请稍后再试')
  } finally {
    saving.value = false
  }
}

async function setStatus(next: 'enable' | 'disable'): Promise<void> {
  acting.value = true
  try {
    const updated = next === 'enable' ? await npcApi.enable(props.characterId) : await npcApi.disable(props.characterId)
    detail.value = updated
    ElMessage.success(next === 'enable' ? '已启用' : '已停用')
  } catch (e) {
    ElMessage.error(e instanceof ApiError ? e.message : '操作失败，请稍后再试')
  } finally {
    acting.value = false
  }
}

async function transfer(): Promise<void> {
  const target = toUserId.value.trim()
  if (!target) {
    ElMessage.warning('请填写接收方用户ID')
    return
  }
  try {
    await ElMessageBox.confirm(
      `确认把「${detail.value?.characterName ?? ''}」转让给用户 ${target}？转让后这张卡不再属于你（接收方必须是店家账号）。`,
      '转让角色卡',
      { type: 'warning' }
    )
  } catch {
    return
  }
  acting.value = true
  try {
    await npcApi.transfer(props.characterId, target)
    ElMessage.success('已转让，回列表页')
    await router.push('/npc-characters')
  } catch (e) {
    // 接收方不存在 → 40400；存在但不是店家 → 40000；一律照原样显示后端文案
    ElMessage.error(e instanceof ApiError ? e.message : '转让失败，请稍后再试')
  } finally {
    acting.value = false
  }
}

function fmt(t: string | null): string {
  return t ? t.replace('T', ' ').slice(0, 19) : '—'
}

/** 数值字段一律可空：**`null` 显示「—」，不要当 0**（§25.4）。 */
function num(value: number | null | undefined): string {
  return value === null || value === undefined ? '—' : String(value)
}

/**
 * 「当前 / 上限」成对显示（三类资源点都是这个形状，§25.3：当前值建卡时初始化为上限）。
 * 两边都没值 → 一个「—」；只有一边有值 → 缺的那边也显示「—」，免得误读成 0。
 */
function pair(current: number | null | undefined, max: number | null | undefined): string {
  if ((current === null || current === undefined) && (max === null || max === undefined)) {
    return '—'
  }
  return `${num(current)} / ${num(max)}`
}

/** 字典色值 → 标签内联样式；字典没给颜色就用 Element Plus 默认样式。 */
function dictTagStyle(dictType: string, code: string | null | undefined): Record<string, string> {
  const color = dict.color(dictType, code)
  return color ? { backgroundColor: color, borderColor: color, color: '#fff' } : {}
}

onMounted(() => {
  void load()
  void loadDefinitions()
})
</script>

<template>
  <div class="page">
    <el-card>
      <template #header>
        <div class="head">
          <span>NPC 角色卡详情</span>
          <div>
            <el-button @click="router.push('/npc-characters')">返回列表</el-button>
            <el-button :loading="loading" @click="refreshAll">刷新</el-button>
            <!-- 批次 30（§37.6 / D44-b）：角色卡天赋 / 技能（授予 / 装配 / 启停 / 刷新同步种族职业自带） -->
            <el-button type="primary" data-testid="npc-detail-abilities" @click="abilitiesVisible = true">
              天赋 / 技能
            </el-button>
            <!-- 批次 26（§33.4 / D16）：站位 = 放位 / 移动 / 离场（只读画布 + 点格选位） -->
            <el-button type="primary" data-testid="npc-detail-position" @click="positionVisible = true">站位</el-button>
          </div>
        </div>
      </template>

      <el-alert v-if="errorText" :title="errorText" type="error" :closable="false" class="alert" />
      <el-empty v-else-if="!detail && !loading" description="没有读到角色卡（可能不存在或不是你的）" />

      <template v-else-if="detail">
        <!--
          立绘大图（批次 63 · 契约 §6.2）：`portraitUrl` 是生效值（后端补好默认立绘），直接画；
          `portraitIsDefault` 为真时给「默认立绘」标签，让店家知道这卡还没专属立绘。
          `el-image` + `preview-src-list` 支持点开看原尺寸（立绘 512×512）。
        -->
        <div class="portrait-head" data-testid="npc-detail-portrait-wrap">
          <el-image
            :src="detail.portraitUrl"
            :preview-src-list="[detail.portraitUrl]"
            :preview-teleported="true"
            fit="cover"
            class="portrait-large"
            data-testid="npc-detail-portrait"
          />
          <el-tag
            v-if="detail.portraitIsDefault"
            size="small"
            type="info"
            effect="plain"
            data-testid="npc-detail-portrait-default"
          >
            默认立绘
          </el-tag>
        </div>

        <el-descriptions :column="2" border class="meta">
          <el-descriptions-item label="角色ID">{{ detail?.characterId }}</el-descriptions-item>
          <el-descriptions-item label="卡主(userId)">{{ detail?.userId }}</el-descriptions-item>
          <el-descriptions-item label="类别">
            {{ dict.label('CHARACTER_KIND', detail?.characterKind) }}
          </el-descriptions-item>
          <el-descriptions-item label="状态">
            <el-tag size="small" :style="dictTagStyle('CHARACTER_STATUS', detail?.status)">
              {{ dict.label('CHARACTER_STATUS', detail?.status) }}
            </el-tag>
          </el-descriptions-item>
          <!-- 批次 20 · §27.6：种族 / 职业**显示名称**（拿不到名称回退 ID）。 -->
          <el-descriptions-item label="种族">
            <span data-testid="npc-race-name">{{ raceNameOf(detail?.raceId) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="职业">
            <span data-testid="npc-profession-name">{{ professionNameOf(detail?.professionId) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="创建时间">{{ fmt(detail?.createdAt ?? null) }}</el-descriptions-item>
          <el-descriptions-item label="更新时间">{{ fmt(detail?.updatedAt ?? null) }}</el-descriptions-item>
        </el-descriptions>

        <!--
          数值区（§25.4 的 17 个字段）。**只读**：本批数值只在建卡时写入（§25.9），
          所以这里一个输入框都没有——不是"忘了加"，是加了就是错的。
        -->
        <el-descriptions :column="4" border class="meta" data-testid="npc-numbers">
          <el-descriptions-item label="等级">
            <span data-testid="npc-level">{{ num(detail?.level) }}</span>
          </el-descriptions-item>
          <!-- 批次 38（§45.4）：无职业不显示职业行；有职业时职业轨同样给「经验 / 到下一级还需」 -->
          <el-descriptions-item v-if="professionVisible" label="职业等级">
            <span data-testid="npc-profession-level">{{ num(detail?.professionLevel) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="经验（当前 / 到下一级还需）">
            <span data-testid="npc-exp-progress">{{ expProgressText(detail) }}</span>
          </el-descriptions-item>
          <el-descriptions-item v-if="professionVisible" label="职业经验（当前 / 到下一级还需）">
            <span data-testid="npc-profession-exp-progress">{{ professionExpProgressText(detail) }}</span>
          </el-descriptions-item>
          <!-- 批次 38（§45.3 ① / D66）：五项属性显示「当前值 / 上限 attrCap」（上限 = 等级 × 10，五项共用） -->
          <el-descriptions-item label="力量（当前 / 上限）">
            <span data-testid="npc-attr-strength">{{ attrWithCap(detail?.strength, detail?.attrCap) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="体质（当前 / 上限）">
            <span data-testid="npc-attr-constitution">{{ attrWithCap(detail?.constitution, detail?.attrCap) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="精神（当前 / 上限）">
            <span data-testid="npc-attr-spirit">{{ attrWithCap(detail?.spirit, detail?.attrCap) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="敏捷（当前 / 上限）">
            <span data-testid="npc-attr-agility">{{ attrWithCap(detail?.agility, detail?.attrCap) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="魅力（当前 / 上限）">
            <span data-testid="npc-attr-charm">{{ attrWithCap(detail?.charm, detail?.attrCap) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="属性上限（等级×10）">
            <span data-testid="npc-attr-cap">{{ numText(detail?.attrCap) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="心灵点">{{ num(detail?.mindPoint) }}</el-descriptions-item>
          <el-descriptions-item label="职业点">{{ num(detail?.professionPoint) }}</el-descriptions-item>
        </el-descriptions>

        <el-descriptions :column="3" border class="meta" data-testid="npc-resource-points">
          <el-descriptions-item label="生命（当前 / 上限）">
            <span data-testid="npc-health">{{ pair(detail?.healthPoint, detail?.maxHealthPoint) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="精神点（当前 / 上限）">
            <span data-testid="npc-spirit">{{ pair(detail?.spiritPoint, detail?.maxSpiritPoint) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="体力点（当前 / 上限）">
            <span data-testid="npc-stamina">{{ pair(detail?.staminaPoint, detail?.maxStaminaPoint) }}</span>
          </el-descriptions-item>
          <!-- 批次 86（D108）：行动点只展示，本批不消耗、不拦截动作；当前值 NULL 按上限读（历史卡不视为 0） -->
          <el-descriptions-item label="行动点（当前 / 上限）">
            <span data-testid="npc-detail-action-point">{{ pair(detail?.actionPoint ?? detail?.actionPointCap, detail?.actionPointCap) }}</span>
          </el-descriptions-item>
        </el-descriptions>
        <!-- 批次 86（D108）行动点口径注释：上限是等级 / 职业等级的推导值，不落库；每战役回合推进时回满 -->
        <el-text size="small" type="info" class="action-point-note" data-testid="npc-detail-action-point-note">
          行动点口径：上限 = 等级÷10 + 职业等级÷10 + 1（向下取整；无职业职业项为 0）；每回合回满。
        </el-text>

        <!--
          有效属性（批次 33 · §40.3 / §40.6 / D54）：基础五项 + 天赋（生效行）+ 已装配被动技能 + 已装备物品，
          由 `GET /api/characters/{id}/effective-attrs` 算；下面「属性来源」逐条列 来源名 · 属性 +N。
          授予 / 禁用天赋、装配 / 拆下技能、装备 / 卸下物品后面板会发 `changed` → 这里重新拉取。
        -->
        <div class="effective-block" data-testid="npc-effective-attrs">
          <CharacterEffectiveAttrs ref="effectiveAttrsRef" :character-id="characterId" />
        </div>

        <el-alert
          type="info"
          :closable="false"
          class="alert"
          title="数值只在建卡时写入（上限与资源点当前值由服务端按属性推导）；改卡表单不收数值字段，所以上面这些值本页不可编辑。显示「—」= 后端返回 null（建卡没填数值，或这是玩家卡）。「属性上限（等级×10）」是批次 38 的只读派生展示（D66），本批没有任何写入校验用它。"
        />
        <el-alert
          v-if="defsErrorText"
          type="warning"
          :closable="false"
          class="alert"
          :title="defsErrorText"
          data-testid="npc-detail-defs-error"
        />

        <el-form label-width="96px" class="form">
          <el-form-item label="角色名" required>
            <el-input v-model="form.characterName" maxlength="200" show-word-limit data-testid="npc-detail-name" />
          </el-form-item>
          <el-form-item label="性别">
            <el-select v-model="form.gender" clearable placeholder="取字典 GENDER" class="w240">
              <el-option
                v-for="item in genderItems"
                :key="item.itemCode"
                :label="item.itemLabel"
                :value="item.itemCode"
              />
            </el-select>
          </el-form-item>
          <!--
            种族 / 职业：**启用项下拉**（批次 20 · §27.6：选项显示名称、值用 ID）。
            改卡「只提交改动过的字段」的口径不变：清空仍不给保存（后端没有"清空"口径）。
            定义列表加载失败时降级为手填 ID，不挡改卡。
          -->
          <el-form-item label="种族">
            <el-select
              v-if="!raceDefsError"
              v-model="form.raceId"
              clearable
              filterable
              :loading="defsLoading"
              placeholder="选启用中的种族（可清空）"
              class="w240"
              data-testid="npc-detail-race-select"
            >
              <el-option v-for="r in raceDefs" :key="r.raceId" :label="raceLabel(r)" :value="r.raceId" />
            </el-select>
            <el-input
              v-else
              v-model="form.raceId"
              maxlength="32"
              placeholder="种族列表没读到：可手填种族ID（须真实存在，否则 40400）"
              data-testid="npc-detail-race-id"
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
              data-testid="npc-detail-profession-select"
            >
              <el-option
                v-for="p in professionDefs"
                :key="p.professionId"
                :label="professionLabel(p)"
                :value="p.professionId"
              />
              <!-- 批次 83（§80.1 / §36 R4）：显式「无职业」选项，值 = 空串（= 清空）。
                   NPC 不受玩家卡锁职业的限制，职业仍可改；本页既有「清空字段不保存」的口径不变。 -->
              <el-option label="无职业" value="" data-testid="npc-detail-profession-option-none" />
            </el-select>
            <el-input
              v-else
              v-model="form.professionId"
              maxlength="32"
              placeholder="职业列表没读到：可手填职业ID（须真实存在，否则 40400）"
              data-testid="npc-detail-profession-id"
            />
          </el-form-item>
          <!--
            批次 63（§6.1 / §6.2）：立绘控件替换掉原来那个「图片 URL」输入框。
            默认图显示这张卡当前生效的那张（`defaultPortraitUrl`），所以"取消自定义"时
            缩略图不会突然跳到兜底图——看到的就是它将会变成的样子。
            改卡这里「使用默认图」发的是**空串**（后端语义：清空自定义 = 回到默认），
            与其它字段「清空不发」的规则不同，见 save() 里的注释。
          -->
          <el-form-item label="立绘">
            <ImageUploadField
              v-model:custom-value="customPortrait"
              :default-url="defaultPortraitUrl"
              label="角色立绘"
              aspect="portrait"
              :disabled="saving"
              scope="npc-detail-portrait-upload"
            />
          </el-form-item>
          <el-form-item label="角色介绍">
            <el-input v-model="form.background" type="textarea" :rows="4" maxlength="2000" show-word-limit />
          </el-form-item>
          <el-form-item>
            <el-button type="primary" :loading="saving" @click="save">保存身份类字段</el-button>
            <el-text size="small" type="info" class="tip">只提交改动过的字段（后端「只改非空项」）</el-text>
          </el-form-item>
        </el-form>

        <el-divider />

        <div class="actions">
          <el-button v-if="isActive" :loading="acting" @click="setStatus('disable')">停用</el-button>
          <el-button v-else type="success" :loading="acting" @click="setStatus('enable')">启用</el-button>

          <div class="transfer">
            <el-input v-model="toUserId" placeholder="接收方 userId（必须是店家账号）" class="w300" />
            <el-button type="warning" :loading="acting" @click="transfer">转让</el-button>
          </div>
        </div>
      </template>
    </el-card>

    <!--
      AI 人格绑定（批次 39 · 契约 §46.4 第 13 行 / D28）：
      AI 托管只对**已绑定人格**的 NPC 发起决策（personaId 为空 → 40000）；空串 = 解绑。
    -->
    <el-card v-if="detail" data-testid="npc-persona-card">
      <template #header>
        <div class="head">
          <span>AI 人格绑定</span>
          <el-text size="small" type="info">
            当前：<span data-testid="npc-persona-current">{{ personaBound || '未绑定' }}</span>
          </el-text>
        </div>
      </template>

      <el-alert
        type="info"
        :closable="false"
        class="alert"
        title="AI 托管只对已绑定人格的 NPC 发起决策（人格 ID 由外部 AI 中心维护，项目只存字符串）；留空保存 = 解绑。"
      />
      <el-alert v-if="personaError" :title="personaError" data-testid="npc-persona-error" type="error" :closable="false" class="alert" />
      <el-alert v-if="personaHint" :title="personaHint" data-testid="npc-persona-hint" type="success" :closable="false" class="alert" />

      <div class="persona-row">
        <el-input
          v-model="personaValue"
          maxlength="128"
          show-word-limit
          :loading="personaLoading"
          placeholder="人格 ID（例如 persona-gatekeeper-01）；留空 = 解绑"
          data-testid="npc-persona-input"
          @keyup.enter="savePersona"
        />
        <el-button type="primary" :loading="personaSaving" data-testid="npc-persona-save" @click="savePersona">
          保存人格绑定
        </el-button>
        <el-button :loading="personaLoading" data-testid="npc-persona-refresh" @click="loadPersona">刷新</el-button>
      </div>
    </el-card>

    <!--
      复制授权（批次 36 · 契约 §43 / D61）：
      卡主自复制不占授权；授权是**一次性同组授权**（复制成功 → USED + usedAt，可再次授权复用同一行）。
      列表只对卡主开放；被授权者从 NPC 列表页的「可复制的 NPC」入口复制。
    -->
    <el-card v-if="detail" data-testid="npc-share-card">
      <template #header>
        <div class="head">
          <span>复制授权（一次性）</span>
          <div class="copy-actions">
            <el-button
              type="primary"
              :loading="copyActing"
              data-testid="npc-copy-self"
              @click="copySelf"
            >
              复制我的 NPC
            </el-button>
          </div>
        </div>
      </template>

      <el-alert
        type="info"
        :closable="false"
        class="alert"
        title="卡主可直接「复制我的 NPC」（不占授权、不消耗次数）。授权只给同组店家：对方在 NPC 列表页的「可复制的 NPC」里复制一次，复制成功该授权即变「已使用」；用掉后可再次授权（复用同一条记录）。复制 = 全卡复制（身份 / 数值 / 持有物品 / 天赋 / 技能），副本名固定加「（副本）」。"
      />
      <el-alert
        v-if="copyError"
        data-testid="npc-copy-error"
        :title="copyError"
        type="warning"
        :closable="false"
        class="alert"
      />

      <div class="share-row">
        <el-input
          v-model="shareToUserId"
          placeholder="被授权店家的用户ID（必须同组）"
          class="w300"
          data-testid="npc-share-to"
        />
        <el-button type="primary" :loading="shareActing" data-testid="npc-share-submit" @click="doShare">
          授权
        </el-button>
        <el-button :loading="sharesLoading" data-testid="npc-shares-refresh" @click="loadShares">刷新</el-button>
      </div>

      <el-alert
        v-if="sharesError"
        data-testid="npc-share-error"
        :title="sharesError"
        type="warning"
        :closable="false"
        class="alert share-error"
      />

      <el-table v-loading="sharesLoading" :data="shares" border class="table" data-testid="npc-share-table">
        <el-table-column label="被授权店家" min-width="290">
          <template #default="{ row }">
            <CopyableIdText :value="row.toUserId" testid="npc-share-row-to" name="被授权店家ID" />
          </template>
        </el-table-column>
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <el-tag
              size="small"
              :type="row.status === 'ACTIVE' ? 'success' : row.status === 'USED' ? 'warning' : 'info'"
              data-testid="npc-share-row-status"
            >
              {{ dict.label('CHARACTER_SHARE_STATUS', row.status) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="已使用时间" width="170">
          <template #default="{ row }">
            <span data-testid="npc-share-row-usedat">{{ fmt(row.usedAt) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="授权时间" width="170">
          <template #default="{ row }">{{ fmt(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="授权ID" min-width="290">
          <template #default="{ row }">
            <CopyableIdText :value="row.shareId" name="授权ID" />
          </template>
        </el-table-column>
        <el-table-column label="操作" width="100" fixed="right">
          <template #default="{ row }">
            <el-button
              link
              type="danger"
              :disabled="shareActing"
              data-testid="npc-share-revoke"
              @click="doRevoke(row)"
            >
              撤回
            </el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="还没有授权给任何店家（卡主自复制不需要授权）" />
        </template>
      </el-table>
    </el-card>

    <!--
      物品与装备面板（批次 18 · 契约 §26.3 / §26.5）：**卡主 = 店家**才用得上，
      所以只挂在 NPC 详情页。`character-kind="NPC"`（批次 24 · §31.5）：NPC 卡保留「加物品」入口、
      卸下回背包、移除 = 丢弃——玩家卡那一套（只能从仓库取出 / 回仓库）不适用于这里。
    -->
    <CharacterItemsPanel
      v-if="detail"
      :character-id="characterId"
      character-kind="NPC"
      :character-name="detail.characterName ?? ''"
      @changed="reloadEffectiveAttrs"
    />

    <!--
      天赋 / 技能面板（批次 30 · §37.3 / §37.6）：与玩家侧「我的角色卡」共用 CharacterAbilitiesPanel。
      `v-if="abilitiesVisible"` 是行为要求：关闭即卸载，再打开重新拉取（不展示陈旧行）。
    -->
    <el-dialog
      v-model="abilitiesVisible"
      :title="`天赋 / 技能：${detail?.characterName ?? ''}`"
      width="1080px"
      top="6vh"
      destroy-on-close
      data-testid="npc-abilities-dialog"
      @closed="reloadEffectiveAttrs"
    >
      <!-- 面板成功后发 `changed` → 本页重拉有效属性（§40.6：授予 / 禁用 / 装配 / 拆下后即更新） -->
      <CharacterAbilitiesPanel
        v-if="abilitiesVisible"
        :character-id="characterId"
        :character-name="detail?.characterName ?? ''"
        @changed="reloadEffectiveAttrs"
      />
    </el-dialog>

    <!-- 站位面板（批次 26 · §33.4 / D16）：放位 / 移动 / 离场；画布只读、点格选位 -->
    <PositionDialog
      v-model="positionVisible"
      :character-id="characterId"
      :character-name="detail?.characterName ?? ''"
    />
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
.alert {
  margin-bottom: 12px;
}
.meta {
  margin-bottom: 16px;
}
/* 批次 86（D108）：行动点口径注释；紧跟在资源点描述列表之后 */
.action-point-note {
  display: block;
  margin-bottom: 16px;
}
/* 立绘大图：128px 正方形，跟棋盘上的 1:1 立绘同比例 */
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
.effective-block {
  margin-bottom: 16px;
}
.form {
  max-width: 720px;
}
.actions {
  display: flex;
  align-items: center;
  gap: 16px;
  flex-wrap: wrap;
}
.transfer {
  display: flex;
  align-items: center;
  gap: 8px;
}
.copy-actions {
  display: inline-flex;
  gap: 8px;
}
.share-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.persona-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.share-error {
  margin-top: 12px;
}
.table {
  width: 100%;
  margin-top: 12px;
}
.w240 {
  width: 240px;
}
.w300 {
  width: 300px;
}
.tip {
  margin-left: 12px;
}
</style>
