<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { characterAbilityApi, skillApi, talentApi } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { dict } from '../../stores/dict'
import type {
  CharacterAbilitiesView,
  CharacterSkillView,
  CharacterTalentView,
  SkillView,
  TalentView
} from '../../api/types'

/**
 * 角色卡的**天赋 / 技能面板**（`docs/接口契约.md` **§37.3 / §37.6**，-b）。
 *
 * 同一个组件挂两处（与 `CharacterItemsPanel` 同一套复用口径）：
 * - **NPC 详情页**（卡主 = 店家，弹窗）；
 * - **「我的角色卡」行内「天赋 / 技能」弹窗**（卡主 = 玩家）。
 * 9 个端点（此后起多 1 个「战斗外施放技能」）**全部按卡主判**（非卡主 `40302` / 不可见 `40406`），
 * 组件不按登录角色猜权限。
 *
 * 四条口径照抄契约，别在面板里另算：
 * 1. **没有「收回 / 删除」**（§37.1）：天赋只能「禁用 / 启用」（`EFFECTIVE ↔ INVALID`）——
 *    失效行**仍算已拥有**，重复授予同一 `talentId` 仍 `40934`；技能只能「拆下 / 装配」。
 * 2. **装配数上限 = 卡当前职业的 `skill_slot_limit`**（库内空 / 无职业 → 3，§37.3）：
 *    `equippedSkillCount` 与上限都由后端给，面板只显示；**到达上限时装配按钮禁用并提示**
 *    （再装配服务端会回 `40933`）。
 * 3. **刷新 = 手动同步种族 / 职业自带**（§37.4）：只补 `RACE` / `PROFESSION` 来源行、
 *    把不在目标集合的来源行置失效 / 拆下；**`MANUAL` 行永不被自动改动，也不恢复手动禁用、不自动装配**。
 * 4. **枚举中文一律走字典**（约定 6）：天赋 / 技能类型 `TALENT_TYPE` / `SKILL_TYPE`、
 *    持有状态 `TALENT_HOLD_STATUS` / `SKILL_HOLD_STATUS`、来源 `ABILITY_SOURCE`、消耗点 `POINT_TYPE`。
 * 5. **被动技能不得施放**（§40.4 第 7 条 / §40.6）：`skillType = PASSIVE` 的行显示
 *    「被动 · 装配即生效」并**不渲染「施放」按钮**（直调施放接口回 `40938`）；主动技能行保留「施放」。
 * 6. **战斗外施放可指名目标**（§41.6 / D56）：默认「自己」；候选 = 该角色所在**未结束战役**的
 *    在用角色卡（从战役角色卡页进入时由调用方传 `campaignId` + `campaignCharacterId` **固定该战役**）。
 *    指名目标走**战役内端点**（`POST /api/campaigns/{cid}/characters/{casterCcId}/skills/{csId}/cast`），
 *    消耗从**施放者卡**扣、角色状态生成到**目标卡**；自用仍是 character-scoped 端点（行为同/33）。
 *    候选人由 {@link loadCampaignCastTargets} 用既有只读端点发现（不新增接口）。
 *
 * 错误码（§37.5 / §41.5）按 `code` 分支给「这一码该怎么办」：`40422` / `40423` 定义不存在、
 * `40424` 角色能力行不存在、`40933` 装配超上限、`40934` 重复授予、`40000` 参数 / 定义未启用、
 * `40302` 非卡主、`40406` 卡不可见、`40411` 战役不可见、`40414` 目标不在本战役在用、`40938` 不可施放。
 */

const props = defineProps<{
  characterId: string
  /** 卡名（只用于面板说明文字，可缺省）。 */
  characterName?: string
  /**
   * 卡类别（字典 `CHARACTER_KIND`）：`'NPC'` / `'PLAYER'`，缺省按 `'NPC'` 处理。
   *
   * 业务规则 §26 R8 / 接口契约 §68.5 末段：「授予天赋 / 授予技能」两个端点是**店家内部渠道**，
   * 只对 NPC 卡开放；玩家卡的能力必须在「技能天赋商城」购买后从「我的待授予」授予。
   * 所以玩家卡上**不渲染**这两个授予控件（渲染出来就是必然 40309 的死按钮），改显示一句引导。
   */
  characterKind?: string
  /**
   * （§41.6）：从**战役角色卡页**进入时固定该战役（不传 = 自动发现该角色所在的未结束战役）。
   * 固定时施放目标候选只取这个战役的在用角色卡。
   *
   * <p>批次 99 第二部分（D122 / 契约 §91.9）起它还是**战役上下文**：玩家卡在战役中时，本面板的
   * 每次写（授予 / 启停 / 装配 / 拆下 / 刷新同步）都要带上它，服务端才放行；战役外的管理界面不传
   * → `40960`（那里的按钮本来就禁用）。
   */
  campaignId?: string
  /** 固定战役时，**施放者**在本战役的角色卡行 ID（战役内端点要用它）。 */
  campaignCharacterId?: string
  /** 固定战役的战役名（只用于目标下拉文案，可缺省）。 */
  campaignName?: string
}>()

/**
 * 行状态变化通知（§40.6）：授予 / 禁用天赋、装配 / 拆下（被动）技能、刷新同步
 * 都可能改变**有效属性**（天赋生效行 + 已装配被动技能并进卡属性）。面板不自己算有效属性，
 * 只把「变了」告诉调用方，由调用方重拉 `GET /api/characters/{id}/effective-attrs`。
 */
const emit = defineEmits<{ changed: [] }>()


type TagType = 'primary' | 'success' | 'warning' | 'info' | 'danger'

const loading = ref(false)
const acting = ref(false)
const data = ref<CharacterAbilitiesView | null>(null)
/** 面板级错误（加载 / 刷新 / 授予 / 启停 / 装配失败都在这里显示；后端 message 原样展示 + 错误码提示）。 */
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
      return '参数不合法：天赋 / 技能必须存在且为**启用**状态；装配时定义也必须启用；战斗外施放时技能还必须**已装配**（EQUIPPED）'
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
    case 40937:
      return '点数不足，不能施放这个技能：先看「消耗」列的消耗点类型与数量（点数不足时先恢复点数）'
    case 40938:
      return '技能不可施放：被动技能**装配即生效、不得施放**；或技能定义没有「增益持续回合 ≥ 1 / 可施放效果行」'
    case 40411:
      return '战役不存在，或你不是它的店家 / 成员（战斗外指名目标只在你能看见的战役里可用）'
    case 40414:
      return '目标不是这个战役的**在用（ACTIVE）**角色卡：跨战役目标会被拒，先确认目标在本战役里且状态为「在用」'
    case 40933:
      return '技能装配数量已达职业上限（先「拆下」一些技能再装配；上限取卡当前职业的 skill_slot_limit）'
    case 40934:
      return '该角色已经拥有这个天赋 / 技能（**失效 / 已拆下的行也算拥有**，去对应行「启用」或「装配」，不要重复授予）'
    case 40960:
      return '这张卡在战役中：技能 / 天赋只能在**战役桌面**里调整（战役页签「技能 / 天赋」）'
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

function talentTypeLabel(row: CharacterTalentView): string {
  return row.talentType ? dict.label('TALENT_TYPE', row.talentType) || row.talentType : '—'
}

function skillTypeLabel(row: CharacterSkillView): string {
  return row.skillType ? dict.label('SKILL_TYPE', row.skillType) || row.skillType : '—'
}

function talentStatusLabel(row: CharacterTalentView): string {
  return row.status ? dict.label('TALENT_HOLD_STATUS', row.status) || row.status : '—'
}

function talentStatusTag(row: CharacterTalentView): TagType {
  return row.status === 'EFFECTIVE' ? 'success' : 'info'
}

function skillStatusLabel(row: CharacterSkillView): string {
  return row.status ? dict.label('SKILL_HOLD_STATUS', row.status) || row.status : '—'
}

function skillStatusTag(row: CharacterSkillView): TagType {
  return row.status === 'EQUIPPED' ? 'success' : 'info'
}

/**
 * **被动技能**（契约 §40.4 第 7 条 / ）：`skillType = PASSIVE` 的技能
 * **装配即生效**（效果并入角色卡有效属性），**不得施放**——施放接口回 `40938`。
 *
 * 判定只按字典 `SKILL_TYPE` 的码值，不按技能名 / 效果行内容猜（§40.7 效力边界 ⑥）。
 */
function isPassive(row: CharacterSkillView): boolean {
  return row.skillType === 'PASSIVE'
}


/** 来源：`RACE` 种族自带 / `PROFESSION` 职业自带 / `MANUAL` 手动授予（字典 ABILITY_SOURCE）。 */
function sourceLabel(row: CharacterTalentView | CharacterSkillView): string {
  return row.sourceType ? dict.label('ABILITY_SOURCE', row.sourceType) || row.sourceType : '—'
}

/** 技能消耗文案：不消耗点数时显式写「不消耗」，否则「职业点 2」（中文取字典 POINT_TYPE）。 */
function costLabelOf(row: CharacterSkillView): string {
  if (!row.costPointType) {
    return '不消耗'
  }
  return `${dict.label('POINT_TYPE', row.costPointType) || row.costPointType} ${numText(row.costAmount)}`
}

/**
 * 增益持续回合（契约 §39.2 / §39.3）：`0` / `null` = 不产生增益。
 * 战斗外施放不生成增益，这个值只在**战斗内**施放（战斗页）时生效；面板里照样展示，免得看不出技能用途。
 */
function roundsLabelOf(row: CharacterSkillView): string {
  const rounds = row.buffDurationRounds
  return rounds && rounds > 0 ? `${rounds} 回合` : '不产生增益'
}

// ---------- 读 ----------

const talents = computed(() => data.value?.talents ?? [])
const skills = computed(() => data.value?.skills ?? [])
const slotLimit = computed(() => data.value?.skillSlotLimit ?? 3)
const equippedCount = computed(() => data.value?.equippedSkillCount ?? 0)
/** 到达装配上限：装配按钮禁用 + 提示（再装配服务端回 `40933`）。 */
const slotFull = computed(() => equippedCount.value >= slotLimit.value)
/**
 * 能否在本面板**直接授予**（业务规则 §26 R8）：只有 NPC 卡可以。
 * 玩家卡不渲染授予控件——渲染出来只会 40309（`ABILITY_NOT_OBTAINED`）。
 */
const canDirectGrant = computed(() => (props.characterKind ?? 'NPC') !== 'PLAYER')

async function load(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    data.value = await characterAbilityApi.get(props.characterId)
  } catch (e) {
    data.value = null
    errorText.value = errText(e)
  } finally {
    loading.value = false
  }
}

/**
 * 授予下拉的候选：拿不到就**退化成空下拉**，不让面板整体失败（面板自己的错误已由 `load()` 报）。
 * 这只是候选列表；真正能不能授予由服务端按「定义启用」判（`40000` / `40934`）。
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

/** 刷新 = 手动同步种族 / 职业自带（§37.4）；返回与 GET 同一形状，直接用回包渲染。 */
async function refresh(): Promise<void> {
  acting.value = true
  errorText.value = ''
  try {
    data.value = await characterAbilityApi.refresh(props.characterId, props.campaignId)
    ElMessage.success('已按种族 / 职业自带清单同步（手动授予的行不会被改动，也不会自动装配）')
    // 同步可能改变天赋生效行 / 技能装配行 → 让调用方重拉有效属性（§40.6）
    emit('changed')
    // 定义可能刚被管理员改过：候选也重读一次
    await loadOptions()
  } catch (e) {
    errorText.value = errText(e)
  } finally {
    acting.value = false
  }
}

// ---------- 授予 ----------

async function grantTalent(): Promise<void> {
  errorText.value = ''
  if (!talentGrantId.value) {
    errorText.value = '请先选择要授予的天赋（下拉只列启用项）'
    return
  }
  acting.value = true
  try {
    await characterAbilityApi.grantTalent(props.characterId, talentGrantId.value, props.campaignId)
    ElMessage.success('已授予天赋（来源：手动授予，默认生效）')
    talentGrantId.value = ''
    await load()
    emit('changed')
  } catch (e) {
    // 40934 重复授予（失效行也算拥有）/ 40000 定义未启用 / 40302 非卡主
    errorText.value = errText(e)
  } finally {
    acting.value = false
  }
}

async function grantSkill(): Promise<void> {
  errorText.value = ''
  if (!skillGrantId.value) {
    errorText.value = '请先选择要授予的技能（下拉只列启用项）'
    return
  }
  acting.value = true
  try {
    await characterAbilityApi.grantSkill(props.characterId, skillGrantId.value, props.campaignId)
    ElMessage.success('已授予技能（来源：手动授予，默认「已拆下」，需要再点「装配」）')
    skillGrantId.value = ''
    await load()
    emit('changed')
  } catch (e) {
    errorText.value = errText(e)
  } finally {
    acting.value = false
  }
}

// ---------- 天赋启停（不删行；失效行仍算拥有）----------

async function toggleTalent(row: CharacterTalentView, enable: boolean): Promise<void> {
  errorText.value = ''
  acting.value = true
  try {
    if (enable) {
      await characterAbilityApi.talentEnable(props.characterId, row.characterTalentId, props.campaignId)
      ElMessage.success(`已启用天赋「${row.talentName ?? row.talentId}」`)
    } else {
      await characterAbilityApi.talentDisable(props.characterId, row.characterTalentId, props.campaignId)
      ElMessage.success(`已禁用天赋「${row.talentName ?? row.talentId}」（失效行仍算拥有，不能再重复授予）`)
    }
    await load()
    emit('changed')
  } catch (e) {
    // 40424 行不存在 / 40302 非卡主
    errorText.value = errText(e)
  } finally {
    acting.value = false
  }
}

// ---------- 技能装配 / 拆下 ----------

async function equipSkill(row: CharacterSkillView): Promise<void> {
  errorText.value = ''
  if (row.status === 'EQUIPPED') {
    return
  }
  if (slotFull.value) {
    // 前端拦截一次（模板里按钮此时是禁用的，这里兜底）：服务端同样会回 40933
    errorText.value = `技能装配数量已达职业上限（${equippedCount.value} / ${slotLimit.value}）：再装配会被服务端拒绝（40933），先「拆下」一些技能`
    return
  }
  acting.value = true
  try {
    await characterAbilityApi.equip(props.characterId, row.characterSkillId, props.campaignId)
    ElMessage.success(`已装配技能「${row.skillName ?? row.skillId}」`)
    await load()
    emit('changed')
  } catch (e) {
    // 40933 超上限 / 40000 定义未启用 / 40424 行不存在
    errorText.value = errText(e)
  } finally {
    acting.value = false
  }
}

async function unequipSkill(row: CharacterSkillView): Promise<void> {
  errorText.value = ''
  acting.value = true
  try {
    await characterAbilityApi.unequip(props.characterId, row.characterSkillId, props.campaignId)
    ElMessage.success(`已拆下技能「${row.skillName ?? row.skillId}」`)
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
            技能装配 <b data-testid="skill-slot-text">{{ equippedCount }} / {{ slotLimit }}</b>
          </span>
          <el-button :loading="loading || acting" data-testid="ability-refresh" @click="refresh">刷新</el-button>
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
      v-if="slotFull && skills.length > 0"
      type="warning"
      :closable="false"
      class="alert"
      data-testid="ability-slot-full-hint"
      :title="`技能装配数已达职业上限（${equippedCount} / ${slotLimit}）：装配按钮已禁用，再装配会被服务端拒绝 40933；先「拆下」腾出名额。`"
    />

    <el-text size="small" type="info" class="hint">
      「刷新」= 手动同步**种族 / 职业自带**：只补 `RACE` / `PROFESSION` 来源的行、把来源已不在的行置失效 / 拆下；
      **手动授予的行不会被自动改动，也不会自动装配**（契约 §37.4）。
    </el-text>

    <!-- ================= 天赋 ================= -->
    <div class="section-head">
      <span class="section-title">天赋（{{ talents.length }}）</span>
      <div v-if="canDirectGrant" class="grant-row">
        <el-select
          v-model="talentGrantId"
          filterable
          clearable
          placeholder="选择要手动授予的天赋（只列启用项）"
          class="grant-select"
          data-testid="talent-grant-select"
        >
          <el-option
            v-for="t in talentOptions"
            :key="t.talentId"
            :label="`${t.talentName}（${dict.label('TALENT_TYPE', t.talentType) || t.talentType}）`"
            :value="t.talentId"
          />
        </el-select>
        <el-button type="primary" :loading="acting" data-testid="talent-grant-button" @click="grantTalent">
          授予天赋
        </el-button>
      </div>
      <el-text v-else size="small" type="info" data-testid="ability-grant-via-shop-hint">
        玩家卡的能力通过「技能天赋商城」购买后，在商城的「我的待授予」里授予到这张卡（业务规则 §26 R8）。
      </el-text>
    </div>

    <el-table v-loading="loading" :data="talents" border data-testid="talent-table">
      <el-table-column label="名称" min-width="180">
        <template #default="{ row }">
          <span data-testid="talent-row-name">{{ row.talentName || row.talentId }}</span>
        </template>
      </el-table-column>
      <el-table-column label="类型" width="110">
        <template #default="{ row }">
          <span data-testid="talent-row-type">{{ talentTypeLabel(row) }}</span>
        </template>
      </el-table-column>
      <el-table-column label="等级" width="80">
        <template #default="{ row }">
          <span data-testid="talent-row-level">{{ numText(row.talentLevel) }}</span>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="100">
        <template #default="{ row }">
          <el-tag size="small" :type="talentStatusTag(row)" data-testid="talent-row-status">
            {{ talentStatusLabel(row) }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="来源" width="120">
        <template #default="{ row }">
          <span data-testid="talent-row-source">{{ sourceLabel(row) }}</span>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="120" fixed="right">
        <template #default="{ row }">
          <el-button
            v-if="row.status === 'EFFECTIVE'"
            link
            type="danger"
            :loading="acting"
            data-testid="talent-disable"
            @click="toggleTalent(row, false)"
          >
            禁用
          </el-button>
          <el-button
            v-else
            link
            type="success"
            :loading="acting"
            data-testid="talent-enable"
            @click="toggleTalent(row, true)"
          >
            启用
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
          placeholder="选择要手动授予的技能（只列启用项）"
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
        <el-button type="primary" :loading="acting" data-testid="skill-grant-button" @click="grantSkill">
          授予技能
        </el-button>
      </div>
    </div>

        <el-table v-loading="loading" :data="skills" border data-testid="skill-table">
      <el-table-column label="名称" min-width="160">
        <template #default="{ row }">
          <span data-testid="skill-row-name">{{ row.skillName || row.skillId }}</span>
        </template>
      </el-table-column>
      <el-table-column label="类型" width="100">
        <template #default="{ row }">
          <span data-testid="skill-row-type">{{ skillTypeLabel(row) }}</span>
        </template>
      </el-table-column>
      <el-table-column label="等级" width="75">
        <template #default="{ row }">
          <span data-testid="skill-row-level">{{ numText(row.skillLevel) }}</span>
        </template>
      </el-table-column>
      <el-table-column label="消耗" width="130">
        <template #default="{ row }">
          <span data-testid="skill-row-cost">{{ costLabelOf(row) }}</span>
        </template>
      </el-table-column>
      <!-- 批次 32（§39.2 / §39.3）：技能定义上的增益持续回合（0 / 空 = 不产生增益） -->
      <el-table-column label="增益回合" width="100">
        <template #default="{ row }">
          <span data-testid="skill-row-rounds">{{ roundsLabelOf(row) }}</span>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="150">
        <template #default="{ row }">
          <div class="status-cell">
            <el-tag size="small" :type="skillStatusTag(row)" data-testid="skill-row-status">
              {{ skillStatusLabel(row) }}
            </el-tag>
            <!--
              批次 33（§40.4 第 7 条 / §40.6）：被动技能**装配即生效**（效果并入角色卡有效属性），
              且**不得施放**（施放接口回 40938），所以这一行只给状态文案、不给「施放」按钮。
            -->
            <el-text
              v-if="isPassive(row)"
              size="small"
              type="info"
              class="passive-note"
              data-testid="skill-passive-note"
            >
              被动 · 装配即生效
            </el-text>
          </div>
        </template>
      </el-table-column>
      <el-table-column label="来源" width="110">
        <template #default="{ row }">
          <span data-testid="skill-row-source">{{ sourceLabel(row) }}</span>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="200" fixed="right">
        <template #default="{ row }">
          <template v-if="row.status === 'EQUIPPED'">
                        <el-button
              link
              type="warning"
              :loading="acting"
              data-testid="skill-unequip"
              @click="unequipSkill(row)"
            >
              拆下
            </el-button>
          </template>
          <el-button
            v-else
            link
            type="primary"
            :loading="acting"
            :disabled="slotFull"
            :title="slotFull ? `装配数已达职业上限（${equippedCount} / ${slotLimit}）：再装配会被服务端拒绝 40933` : ''"
            data-testid="skill-equip"
            @click="equipSkill(row)"
          >
            装配
          </el-button>
        </template>
      </el-table-column>

      <template #empty>
        <el-empty description="这个角色还没有技能（点「刷新」同步种族 / 职业自带，或在上方手动授予）" />
      </template>
    </el-table>

    <el-text size="small" type="info" class="note">
      不提供「收回 / 删除」：天赋「禁用 / 启用」、技能「拆下 / 装配」；同一能力**重复授予会被拒 40934**
      （失效 / 已拆下的行也算已拥有）。装配数上限 = 卡当前职业的 `skill_slot_limit`（空 / 无职业按 3）。
      已装配的**主动**技能可**战斗外施放**：自用走 `POST /api/characters/{id}/skills/{characterSkillId}/cast`，
      指名目标走 `POST /api/campaigns/{cid}/characters/{casterCcId}/skills/{characterSkillId}/cast`；
      **消耗（点数）始终从施放者卡扣**，成功后会为**目标**生成**跨战斗的角色状态**（按技能效果行，
      持续回合取技能定义；只在战役回合推进时递减（有没有战斗一个样），到期消失）；战斗内施放请到战斗页。点数不足 40937。
      **被动**技能「装配即生效」（效果并入角色卡有效属性），**不提供施放**（直调施放接口回 40938）。
    </el-text>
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
.cast-target-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 8px;
}
.cast-target-label {
  font-size: 13px;
  color: var(--el-text-color-regular);
}
.cast-target-select {
  width: 320px;
}
.cast-target-hint {
  flex: 1;
  min-width: 240px;
}
.note {
  display: block;
  margin-top: 12px;
}
</style>
