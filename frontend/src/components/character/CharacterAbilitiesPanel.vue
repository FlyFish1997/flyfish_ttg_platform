<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { characterAbilityApi, skillApi, talentApi } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { dict } from '../../stores/dict'
import AbilityDetailDrawer from '../ability/AbilityDetailDrawer.vue'
import { skillCostText } from '../ability/abilityShared'
import type {
  CharacterAbilitiesView,
  CharacterSkillView,
  CharacterTalentView,
  SkillView,
  TalentView
} from '../../api/types'

/**
 * 角色卡的**天赋 / 技能面板**（`docs/接口契约.md` **§94**，取代 §37.3 的「授予 + 装配」两步）。
 *
 * 同一个组件挂两处（与 `CharacterItemsPanel` 同一套复用口径）：
 * - **NPC 详情页**（卡主 = 店家，弹窗）；
 * - **「我的角色卡」行内「天赋 / 技能」弹窗**（卡主 = 玩家）。
 * 端点全部按卡主判（非卡主 `40302` / 不可见 `40406`），组件不按登录角色猜权限。
 *
 * 用户 2026-11-17 的两条要求（契约 §94 / 业务规则 §46）：
 *
 * 1. **不区分授予与装配的区别，授予即装配，拆下即解除授予**：面板只有两个动作——
 *    「授予天赋 / 授予技能」（立即生效并占技能槽）与每一行的「解除授予」（腾出槽位、可重新授予）。
 *    技能列表里**不再有**「装配 / 拆下」按钮，也没有「已拆下」这个待办状态；
 * 2. **展示图标 + 点开看详情**：列表首列是图标（服务端生效值 `iconUrl`，§25 R4），
 *    点名称或图标打开只读详情抽屉（{@link AbilityDetailDrawer}）。
 *
 * 其它口径照抄契约，别在面板里另算：
 * - **槽位上限 = 卡当前职业的 `skill_slot_limit`**（库内空 / 无职业 → 3；0 = 一个都不能授）：
 *   `equippedSkillCount` 与上限都由后端给，面板只显示；到上限时授予按钮禁用并提示（服务端 `40933`）。
 * - **刷新 = 按种族 / 职业自带清单同步**：自带天赋 / 技能**直接授予并占槽**；槽位不足的自带技能
 *   **不授予**，由 `skippedSkills` 点名（契约 §94.3）。`MANUAL` 行永不被自动改动。
 * - **战役中的玩家卡不允许解除天赋 / 技能**（批次 110 / 契约 §102 / 业务规则 §43 R2 + §54）：
 *   战役桌面「技能 / 天赋」页签带 `campaignId` 进入时，玩家卡的「解除授予」按钮禁用并给出提示；
 *   服务端同样拒绝（即使带匹配的 `campaignId` → `40960`），本面板只做「点不出必然失败的操作」。
 * - **枚举中文一律走字典**（约定 6）。
 *
 * 错误码按 `code` 分支给「这一码该怎么办」：`40422` / `40423` 定义不存在、`40424` 角色能力行不存在、
 * `40933` 槽位已满、`40934` 当前已授予、`40000` 参数 / 定义未启用、`40302` 非卡主、`40406` 卡不可见、
 * `40938` 不可施放。
 */

const props = defineProps<{
  characterId: string
  /** 卡名（只用于面板说明文字，可缺省）。 */
  characterName?: string
  /**
   * 卡类别（字典 `CHARACTER_KIND`）：`'NPC'` / `'PLAYER'`，缺省按 `'NPC'` 处理。
   *
   * 业务规则 §26 R8 / 接口契约 §68.5 末段：「授予天赋 / 授予技能」两个端点是**店家内部渠道**，
   * 只对 NPC 卡开放；玩家卡的能力必须在「技能天赋商城」购买后从「我已拥有」（原「我的待授予」，
 * 契约 §98.2 起改名：一份凭据可授予多张卡）里授予。
   * 所以玩家卡上**不渲染**这两个授予控件（渲染出来就是必然 40309 的死按钮），改显示一句引导。
   */
  characterKind?: string
  /**
   * （§41.6）：从**战役角色卡页**进入时固定该战役（不传 = 自动发现该角色所在的未结束战役）。
   *
   * <p>批次 99 第二部分（D122 / 契约 §91.9）起它还是**战役上下文**：玩家卡在战役中时，本面板的
   * 每次写（授予 / 解除授予 / 刷新同步）都要带上它，服务端才放行；战役外的管理界面不传
   * → `40960`（那里的按钮本来就禁用）。
   */
  campaignId?: string
  /**
   * 本战役**角色行 ID**（缺省 / `null` = 不在战役内）。两个用途：
   * 1. 战役内端点的**施放者卡**；
   * 2. （批次 138 / D161 续，契约 §130.5）**战役内 NPC 卡**读本面板时带它 → 读该战役的
   *    **天赋 / 技能镜像副本**（战役内会变的那份）；不传 = 读实际卡（旧行为）。
   *
   * 只有战役内的 NPC 卡才由调用方传；玩家卡 / 战役外一律 `null`（读实际卡）。
   */
  campaignCharacterId?: string | null
  /** 固定战役的战役名（只用于目标下拉文案，可缺省）。 */
  campaignName?: string
  /**
   * 只读查阅（默认 false，不影响既有调用方）：战役中的角色卡在「卡详情」里仍可查看天赋 / 技能，
   * 但不得调整。为 true 时不渲染授予 / 解除授予控件，刷新同步按钮禁用，各写函数也直接返回、
   * 不发请求；列表与点名称 / 图标看只读详情照常可用。
   */
  readonly?: boolean
}>()

/**
 * 行状态变化通知（§40.6）：授予 / 解除授予、刷新同步都可能改变**有效属性**
 * （已授予天赋 + 已授予被动技能并进卡属性）。面板不自己算有效属性，只把「变了」告诉调用方，
 * 由调用方重拉 `GET /api/characters/{id}/effective-attrs`。
 */
const emit = defineEmits<{ changed: [] }>()

const loading = ref(false)
const acting = ref(false)
const data = ref<CharacterAbilitiesView | null>(null)
/** 面板级错误（加载 / 刷新 / 授予 / 解除授予失败都在这里显示；后端 message 原样展示 + 错误码提示）。 */
const errorText = ref('')
/** 授予下拉的候选：只列**启用**定义（`GET /api/talents` / `/api/skills` 默认口径）。 */
const talentOptions = ref<TalentView[]>([])
const skillOptions = ref<SkillView[]>([])
const talentGrantId = ref('')
const skillGrantId = ref('')

// ---------- 错误文案 ----------

function hintOf(code: number): string {
  switch (code) {
    case 40000:
      return '参数不合法：天赋 / 技能必须存在且为启用状态'
    case 40302:
      return '只有这张卡的卡主能管理它的天赋 / 技能（店家只能管自己的 NPC 卡，玩家只能管自己的卡）'
    case 40406:
      return '角色卡不可见（不存在、类别不符或不是你的）'
    case 40422:
      return '天赋不存在（可能刚被管理员删除 / 停用后不可见）'
    case 40423:
      return '技能不存在，或技能定义已停用（可能刚被管理员处理过）'
    case 40424:
      return '角色能力行不存在，或不属于这张卡，刷新后再试'
    case 40933:
      return '技能槽已满：先「解除授予」一个技能，再授予新的'
    case 40934:
      return '这张卡当前已授予该天赋 / 技能；要重新来时先「解除授予」'
    case 40937:
      return '资源 / 物品不足，不能施放这个技能：先看「消耗」列（message 会写明缺哪种）'
    case 40938:
      return '技能不可施放：被动技能授予即生效、不得施放；或技能定义没有「增益持续回合 ≥ 1 / 可施放效果行」'
    case 40960:
      return '这张卡在战役中：技能 / 天赋只能在战役桌面里调整（战役页签「技能 / 天赋」）'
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

// ---------- 展示口径 ----------

function numText(v: number | null | undefined): string {
  return v === null || v === undefined ? '—' : String(v)
}

function skillTypeLabel(row: CharacterSkillView): string {
  return row.skillType ? dict.label('SKILL_TYPE', row.skillType) || row.skillType : '—'
}

/** 状态：契约 §94 起只有「已授予 / 已解除」两态（字典值仍是 EFFECTIVE / EQUIPPED 与 INVALID / UNEQUIPPED）。 */
function talentGranted(row: CharacterTalentView): boolean {
  return row.status === 'EFFECTIVE'
}

function skillGranted(row: CharacterSkillView): boolean {
  return row.status === 'EQUIPPED'
}

/**
 * **被动技能**（契约 §40.4 第 7 条）：`skillType = PASSIVE` 的技能**授予即生效**
 * （效果并入角色卡有效属性），**不得施放**——施放接口回 `40938`。
 * 判定只按字典 `SKILL_TYPE` 的码值，不按技能名 / 效果行内容猜。
 */
function isPassive(row: CharacterSkillView): boolean {
  return row.skillType === 'PASSIVE'
}

/** 来源：`RACE` 种族自带 / `PROFESSION` 职业自带 / `MANUAL` 手动授予（字典 ABILITY_SOURCE）。 */
function sourceLabel(row: CharacterTalentView | CharacterSkillView): string {
  return row.sourceType ? dict.label('ABILITY_SOURCE', row.sourceType) || row.sourceType : '—'
}

/** 技能消耗文案：多条明细用「、」连接（契约 §39.6）；无消耗 = 「不消耗」。 */
function costLabelOf(row: CharacterSkillView): string {
  return skillCostText(row.costs)
}

/** 增益持续回合（契约 §39.2 / §39.3）：`0` / `null` = 不产生增益。 */
function roundsLabelOf(row: CharacterSkillView): string {
  const rounds = row.buffDurationRounds
  return rounds && rounds > 0 ? `${rounds} 回合` : '不产生增益'
}

// ---------- 读 ----------

/** 只显示**已授予**的行：已解除的历史行还留在库里（唯一索引 + 来源字段），但界面上不该再列出。 */
const talents = computed(() => (data.value?.talents ?? []).filter(talentGranted))
const skills = computed(() => (data.value?.skills ?? []).filter(skillGranted))
const slotLimit = computed(() => data.value?.skillSlotLimit ?? 3)
const grantedCount = computed(() => data.value?.equippedSkillCount ?? 0)
/** 槽位已满：授予技能按钮禁用 + 提示（再授予服务端回 `40933`）。 */
const slotFull = computed(() => grantedCount.value >= slotLimit.value)
/**
 * 能否在本面板**直接授予**（业务规则 §26 R8）：只有 NPC 卡可以。
 * 玩家卡不渲染授予控件——渲染出来只会 40309（`ABILITY_NOT_OBTAINED`）。
 */
/**
 * **战役内 NPC 卡读的是镜像副本**（批次 137 / D161）：镜像行只读、不可授予 / 解除。
 * 判据 = 有战役上下文（`campaignId` + `campaignCharacterId`）且不是玩家卡。
 */
const campaignNpcMirror = computed(
  () => !!props.campaignId && !!props.campaignCharacterId && (props.characterKind ?? 'NPC') !== 'PLAYER'
)

/** 只读查阅：不渲染授予控件、不渲染解除授予操作列、刷新同步禁用；函数入口同样拦截。 */
const readOnly = computed(() => props.readonly === true)

const canDirectGrant = computed(
  () => (props.characterKind ?? 'NPC') !== 'PLAYER' && !campaignNpcMirror.value && !readOnly.value
)

/**
 * **战役中的玩家卡：不允许解除天赋 / 技能**（批次 110 / 契约 §102 / 业务规则 §43 R2 + §54）。
 *
 * 判据只用两个入参：`characterKind === 'PLAYER'`（玩家卡，店家 / NPC 卡不受本规则约束）且
 * `campaignId` 有值（本面板挂在战役桌面「技能 / 天赋」页签 = 战役内上下文）。
 * 战役外的入口（「我的角色卡」详情弹窗）不传 `campaignId`，所以那里照常可以解除。
 *
 * 不自己查战役表：服务端仍是唯一判据（`CharacterCampaignLockService#assertAdjustableIgnoringCampaign`）。
 */
const revokeLocked = computed(
  () => (((props.characterKind ?? 'NPC') === 'PLAYER' && !!props.campaignId) || campaignNpcMirror.value)
)

/** 解除授予入口是否隐藏：战役内玩家卡 / 镜像 NPC 卡（原有口径）或本面板处于只读查阅。 */
const revokeBlocked = computed(() => revokeLocked.value || readOnly.value)

/** 技能槽已满提示的文案：战役中「解除授予」不可用，不能再叫人「先解除腾名额」。 */
const slotFullTitle = computed(() =>
  revokeLocked.value
    ? `技能槽已满（${grantedCount.value} / ${slotLimit.value}）：战役中不能解除授予，等战役结束后再调整（业务规则 §43 R2）。`
    : `技能槽已满（${grantedCount.value} / ${slotLimit.value}）：授予按钮已禁用，再授予会被服务端拒绝 40933；先「解除授予」腾出名额。`
)

// ---------- 详情抽屉 ----------

const detailVisible = ref(false)
const detailKind = ref<'talent' | 'skill'>('talent')
const detailTalent = ref<CharacterTalentView | null>(null)
const detailSkill = ref<CharacterSkillView | null>(null)

function openTalent(row: CharacterTalentView): void {
  detailKind.value = 'talent'
  detailTalent.value = row
  detailSkill.value = null
  detailVisible.value = true
}

function openSkill(row: CharacterSkillView): void {
  detailKind.value = 'skill'
  detailTalent.value = null
  detailSkill.value = row
  detailVisible.value = true
}

// ---------- 读 ----------

/**
 * 战役镜像读的角色行 ID（批次 138 / D161 续）：`null` = 读实际卡（玩家卡 / 战役外，旧行为）。
 * 只有战役内的 NPC 卡由调用方传非空值；写接口（授予 / 解除 / 刷新）本批不变。
 */
const mirrorCampaignCharacterId = computed(() => props.campaignCharacterId ?? null)

async function load(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    data.value = await characterAbilityApi.get(props.characterId, mirrorCampaignCharacterId.value)
  } catch (e) {
    data.value = null
    errorText.value = errText(e)
  } finally {
    loading.value = false
  }
}

/**
 * 授予下拉的候选：拿不到就**退化成空下拉**，不让面板整体失败（面板自己的错误已由 `load()` 报）。
 * 这只是候选列表；真正能不能授予由服务端按「定义启用 / 已授予 / 槽位」判。
 */
async function loadOptions(): Promise<void> {
  try {
    const [talentList, skillList] = await Promise.all([talentApi.list(), skillApi.list()])
    talentOptions.value = talentList ?? []
    skillOptions.value = skillList ?? []
  } catch {
    talentOptions.value = []
    skillOptions.value = []
  }
}

/** 刷新 = 按种族 / 职业自带清单同步（§37.4 / §94.3）；返回与 GET 同一形状，直接用回包渲染。 */
async function refresh(): Promise<void> {
  if (readOnly.value) {
    return
  }
  // （批次 139 / D161 续）战役内查看 NPC 卡时禁止刷新同步：它改实际卡，而战役内读镜像副本。
  if (props.campaignCharacterId) {
    errorText.value = '战役内不可执行刷新同步（镜像卡不可调整）：请到角色卡详情页刷新'
    return
  }
  acting.value = true
  errorText.value = ''
  try {
    const view = await characterAbilityApi.refresh(
      props.characterId, props.campaignId, props.campaignCharacterId ?? undefined)
    data.value = view
    const skipped = view.skippedSkills ?? []
    if (skipped.length > 0) {
      // 槽位不足的自带技能不授予，点名提示（契约 §94.3 第 4 条）
      ElMessage.warning(
        `自带技能已同步；技能槽不足，以下技能**没有授予**：` +
          skipped.map((row) => row.skillName || row.skillId).join('、') +
          '（先「解除授予」别的技能再刷新）'
      )
    } else {
      ElMessage.success('已按种族 / 职业自带清单同步（自带天赋 / 技能已直接授予，占技能槽）')
    }
    emit('changed')
    await loadOptions()
  } catch (e) {
    errorText.value = errText(e)
  } finally {
    acting.value = false
  }
}

// ---------- 授予 / 解除授予 ----------

async function grantTalent(): Promise<void> {
  errorText.value = ''
  if (readOnly.value) {
    return
  }
  if (!talentGrantId.value) {
    errorText.value = '请先选择要授予的天赋（下拉只列启用项）'
    return
  }
  acting.value = true
  try {
    await characterAbilityApi.grantTalent(props.characterId, talentGrantId.value, props.campaignId)
    ElMessage.success('已授予天赋（立即生效）')
    talentGrantId.value = ''
    await load()
    emit('changed')
  } catch (e) {
    // 40934 当前已授予 / 40000 定义未启用 / 40302 非卡主
    errorText.value = errText(e)
  } finally {
    acting.value = false
  }
}

async function grantSkill(): Promise<void> {
  errorText.value = ''
  if (readOnly.value) {
    return
  }
  if (!skillGrantId.value) {
    errorText.value = '请先选择要授予的技能（下拉只列启用项）'
    return
  }
  if (slotFull.value) {
    // 前端拦截一次（模板里按钮此时是禁用的，这里兜底）：服务端同样会回 40933
    errorText.value = `技能槽已满（${grantedCount.value} / ${slotLimit.value}）：先「解除授予」一个技能，再授予新的`
    return
  }
  acting.value = true
  try {
    await characterAbilityApi.grantSkill(props.characterId, skillGrantId.value, props.campaignId)
    ElMessage.success('已授予技能（授予即装配，已占用一个技能槽）')
    skillGrantId.value = ''
    await load()
    emit('changed')
  } catch (e) {
    // 40933 槽位已满 / 40934 当前已授予 / 40000 定义未启用 / 40302 非卡主
    errorText.value = errText(e)
  } finally {
    acting.value = false
  }
}

async function revokeTalent(row: CharacterTalentView): Promise<void> {
  errorText.value = ''
  if (readOnly.value) {
    return
  }
  if (revokeLocked.value) {
    // 前端兜底（按钮此时已禁用）：服务端同样回 40960
    errorText.value = '战役中不允许解除天赋 / 技能：等战役结束后再到「我的角色卡」详情里操作'
    return
  }
  acting.value = true
  try {
    await characterAbilityApi.revokeTalent(props.characterId, row.characterTalentId, props.campaignId)
    ElMessage.success(`已解除授予天赋「${row.talentName ?? row.talentId}」`)
    await load()
    emit('changed')
  } catch (e) {
    // 40424 行不存在 / 40302 非卡主
    errorText.value = errText(e)
  } finally {
    acting.value = false
  }
}

async function revokeSkill(row: CharacterSkillView): Promise<void> {
  errorText.value = ''
  if (readOnly.value) {
    return
  }
  if (revokeLocked.value) {
    // 前端兜底（按钮此时已禁用）：服务端同样回 40960
    errorText.value = '战役中不允许解除天赋 / 技能：等战役结束后再到「我的角色卡」详情里操作'
    return
  }
  acting.value = true
  try {
    await characterAbilityApi.revokeSkill(props.characterId, row.characterSkillId, props.campaignId)
    ElMessage.success(`已解除授予技能「${row.skillName ?? row.skillId}」（腾出一个技能槽）`)
    await load()
    emit('changed')
  } catch (e) {
    errorText.value = errText(e)
  } finally {
    acting.value = false
  }
}

onMounted(() => {
  void dict.load()
  void load()
  void loadOptions()
})
</script>

<template>
  <el-card class="block" data-testid="ability-panel">
    <template #header>
      <div class="head">
        <span class="title">
          天赋 / 技能<template v-if="characterName">：{{ characterName }}</template>
        </span>
        <div class="head-right">
          <span class="summary">
            技能槽 <b data-testid="skill-slot-text">{{ grantedCount }} / {{ slotLimit }}</b>
          </span>
          <el-button
            :loading="loading || acting"
            :disabled="!!campaignCharacterId || readOnly"
            :title="
              readOnly
                ? '只读查看：战役中的卡不能在战役外刷新同步；调整请到战役桌面「技能 / 天赋」页签'
                : campaignCharacterId
                  ? '战役内不可执行刷新同步（镜像卡不可调整）：请到角色卡详情页刷新'
                  : ''
            "
            data-testid="ability-refresh"
            @click="refresh"
          >刷新</el-button>
        </div>
      </div>
    </template>

    <el-alert
      v-if="errorText"
      :title="errorText"
      type="error"
      :closable="false"
      class="alert"
      data-testid="ability-error"
    />

    <el-alert
      v-if="slotFull && skills.length > 0 && !readOnly"
      type="warning"
      :closable="false"
      class="alert"
      data-testid="ability-slot-full-hint"
      :title="slotFullTitle"
    />

    <el-alert
      v-if="revokeLocked && !readOnly"
      type="warning"
      :closable="false"
      class="alert"
      data-testid="ability-campaign-revoke-locked"
      title="战役中不允许解除天赋 / 技能：等战役结束后，到「我的角色卡」详情里操作（业务规则 §43 R2 / §54）。"
    />

    <!-- 只读查阅（战役中的卡在详情页）：明确说明为什么没有授予 / 解除授予 / 刷新同步入口 -->
    <el-alert
      v-if="readOnly"
      type="info"
      :closable="false"
      class="alert"
      data-testid="player-abilities-readonly-note"
      title="只读查看：这张卡在战役中，天赋 / 技能只能查看（点名称或图标可看详情），不能授予 / 解除授予 / 刷新同步；调整请到战役桌面「技能 / 天赋」页签。"
    />

    <el-text size="small" type="info" class="hint">
      授予即装配：授予后立刻生效并占用技能槽；「解除授予」腾出槽位、之后可重新授予。
      「刷新」= 按种族 / 职业自带清单同步：自带天赋 / 技能直接授予并占槽，槽位不足的不会授予（会点名提示）；
      手动授予的行不会被自动改动。
    </el-text>

    <!-- ================= 天赋 ================= -->
    <div class="section-head">
      <span class="section-title">天赋（{{ talents.length }}）</span>
      <el-text v-if="campaignNpcMirror" type="info" class="grant-row" data-testid="ability-mirror-readonly">
        战役内 NPC 的天赋 / 技能读镜像副本，只读；请到「角色卡详情页」（战役外）调整。
      </el-text>
      <div v-if="canDirectGrant" class="grant-row">
        <el-select
          v-model="talentGrantId"
          filterable
          clearable
          placeholder="选择要授予的天赋（只列启用项）"
          class="grant-select"
          data-testid="talent-grant-select"
        >
          <el-option
            v-for="t in talentOptions"
            :key="t.talentId"
            :label="t.talentName"
            :value="t.talentId"
          />
        </el-select>
        <el-button type="primary" :loading="acting" data-testid="talent-grant-button" @click="grantTalent">
          授予天赋
        </el-button>
      </div>
      <el-text v-else size="small" type="info" data-testid="ability-grant-via-shop-hint">
        玩家卡的能力通过「技能天赋商城」购买后，在商城的「我已拥有」里授予到这张卡（业务规则 §26 R8）。
      </el-text>
    </div>

    <el-table v-loading="loading" :data="talents" border data-testid="talent-table">
      <el-table-column label="图标" width="72" align="center">
        <template #default="{ row }">
          <el-image
            :src="row.iconUrl"
            fit="cover"
            class="row-icon"
            data-testid="talent-row-icon"
            @click="openTalent(row)"
          />
        </template>
      </el-table-column>
      <el-table-column label="名称" min-width="180">
        <template #default="{ row }">
          <el-button link type="primary" data-testid="talent-row-name" @click="openTalent(row)">
            {{ row.talentName || row.talentId }}
          </el-button>
        </template>
      </el-table-column>
      <el-table-column label="来源" width="120">
        <template #default="{ row }">
          <span data-testid="talent-row-source">{{ sourceLabel(row) }}</span>
        </template>
      </el-table-column>
      <!-- 批次 110 补充：战役中玩家卡不能解除授予 → 操作列整列不渲染（只有「刷新」仍可用） -->
      <el-table-column v-if="!revokeBlocked" label="操作" width="130" fixed="right">
        <template #default="{ row }">
          <el-button
            link
            type="danger"
            :loading="acting"
            data-testid="talent-revoke"
            @click="revokeTalent(row)"
          >
            解除授予
          </el-button>
        </template>
      </el-table-column>

      <template #empty>
        <el-empty description="这个角色还没有天赋（点「刷新」同步种族 / 职业自带，或在上方手动授予）" />
      </template>
    </el-table>

    <!-- ================= 技能 ================= -->
    <div class="section-head skill-head">
      <span class="section-title">技能（{{ skills.length }}）</span>
      <div v-if="canDirectGrant" class="grant-row">
        <el-select
          v-model="skillGrantId"
          filterable
          clearable
          placeholder="选择要授予的技能（只列启用项）"
          class="grant-select"
          data-testid="skill-grant-select"
        >
          <el-option
            v-for="s in skillOptions"
            :key="s.skillId"
            :label="`${s.skillName}（${dict.label('SKILL_TYPE', s.skillType) || s.skillType}）`"
            :value="s.skillId"
          />
        </el-select>
        <el-button
          type="primary"
          :loading="acting"
          :disabled="slotFull"
          :title="slotFull ? `技能槽已满（${grantedCount} / ${slotLimit}）：再授予会被服务端拒绝 40933` : ''"
          data-testid="skill-grant-button"
          @click="grantSkill"
        >
          授予技能
        </el-button>
      </div>
    </div>

    <el-table v-loading="loading" :data="skills" border data-testid="skill-table">
      <el-table-column label="图标" width="72" align="center">
        <template #default="{ row }">
          <el-image
            :src="row.iconUrl"
            fit="cover"
            class="row-icon"
            data-testid="skill-row-icon"
            @click="openSkill(row)"
          />
        </template>
      </el-table-column>
      <el-table-column label="名称" min-width="160">
        <template #default="{ row }">
          <el-button link type="primary" data-testid="skill-row-name" @click="openSkill(row)">
            {{ row.skillName || row.skillId }}
          </el-button>
        </template>
      </el-table-column>
      <el-table-column label="类型" width="100">
        <template #default="{ row }">
          <div class="status-cell">
            <span data-testid="skill-row-type">{{ skillTypeLabel(row) }}</span>
            <el-text
              v-if="isPassive(row)"
              size="small"
              type="info"
              class="passive-note"
              data-testid="skill-passive-note"
            >
              被动 · 授予即生效
            </el-text>
          </div>
        </template>
      </el-table-column>
      <!-- 契约 §107：技能没有等级（skillLevel 已删除），这一列换成「伤害」（0 = 不产伤害） -->
      <el-table-column label="伤害" width="75">
        <template #default="{ row }">
          <span data-testid="skill-row-damage">{{ numText(row.damageValue) }}</span>
        </template>
      </el-table-column>
      <el-table-column label="消耗" width="130">
        <template #default="{ row }">
          <span data-testid="skill-row-cost">{{ costLabelOf(row) }}</span>
        </template>
      </el-table-column>
      <el-table-column label="增益回合" width="100">
        <template #default="{ row }">
          <span data-testid="skill-row-rounds">{{ roundsLabelOf(row) }}</span>
        </template>
      </el-table-column>
      <el-table-column label="来源" width="110">
        <template #default="{ row }">
          <span data-testid="skill-row-source">{{ sourceLabel(row) }}</span>
        </template>
      </el-table-column>
      <!-- 批次 110 补充：战役中玩家卡不能解除授予 → 操作列整列不渲染 -->
      <el-table-column v-if="!revokeBlocked" label="操作" width="130" fixed="right">
        <template #default="{ row }">
          <el-button
            link
            type="danger"
            :loading="acting"
            data-testid="skill-revoke"
            @click="revokeSkill(row)"
          >
            解除授予
          </el-button>
        </template>
      </el-table-column>

      <template #empty>
        <el-empty description="这个角色还没有技能（点「刷新」同步种族 / 职业自带，或在上方手动授予）" />
      </template>
    </el-table>

    <el-text size="small" type="info" class="note">
      授予即装配，拆下即解除授予：没有「收回 / 删除」这种第三态——「解除授予」之后这张卡不再拥有它，
      可以重新授予（同一能力的旧行会被重新激活，不会撞唯一索引）。技能槽上限 = 卡当前职业的
      skill_slot_limit（空 / 无职业按 3；0 = 一个都不能授）。已授予的主动技能可战斗外施放：
      自用走 POST /api/characters/{id}/skills/{characterSkillId}/cast，
      指名目标走 POST /api/campaigns/{cid}/characters/{casterCcId}/skills/{characterSkillId}/cast；
      消耗（各资源点 / 物品）始终从施放者卡扣；物品消耗缺省自动扣，多件候选要在施放时指定。被动技能「授予即生效」（效果并入角色卡有效属性），
      不提供施放（直调施放接口回 40938）。
    </el-text>

    <AbilityDetailDrawer
      v-model="detailVisible"
      :kind="detailKind"
      :talent="detailTalent"
      :skill="detailSkill"
    />
  </el-card>
</template>

<style scoped>
.block {
  width: 100%;
}
.head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
.head-right {
  display: flex;
  align-items: center;
  gap: 12px;
}
.title {
  font-weight: 600;
}
.summary {
  font-size: 13px;
  color: var(--el-text-color-regular);
}
.alert {
  margin-bottom: 12px;
}
.hint {
  display: block;
  margin-bottom: 12px;
}
.section-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 8px;
}
.skill-head {
  margin-top: 20px;
}
.section-title {
  font-weight: 600;
}
.status-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
  align-items: flex-start;
}
.passive-note {
  line-height: 1.2;
}
.grant-row {
  display: flex;
  align-items: center;
  gap: 8px;
}
.grant-select {
  width: 320px;
}
.row-icon {
  width: 44px;
  height: 44px;
  border-radius: 6px;
  cursor: pointer;
  background: var(--el-fill-color-light);
}
.note {
  display: block;
  margin-top: 12px;
}
</style>
