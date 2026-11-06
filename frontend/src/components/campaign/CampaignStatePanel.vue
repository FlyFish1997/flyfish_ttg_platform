<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ApiError } from '../../api/client'
import { characterApi, positionApi } from '../../api/endpoints'
import type {
  CampaignBoardCharacterView,
  CharacterSkillView,
  CharacterTalentView,
  EffectiveAttrsView
} from '../../api/types'
import { dict } from '../../stores/dict'

/**
 * 当前行动者的**状态**面板（契约 §56.3 第 4 块；加角色详情；加天赋 / 技能）。
 *
 * 数据源有四处，**刻意分开**：
 * 1. **角色详情**（契约 **§60.1 第 3 条 / §21.3**）：等级 / 职业 / 职业等级 / 经验 /
 *    生命值 / 精神值 / 职业点 / 心灵点 / 体力 —— 全部取 `/board` 的角色聚合（`boardCharacter`），
 *    **不新增接口**、也不额外读角色卡详情；无值一律显示「—」。
 * 2. **天赋 / 技能列表**（契约 **§61.1**）：同样来自 `boardCharacter.talents` /
 *    `boardCharacter.skills`（与 `GET /api/characters/{id}/abilities` **同源同形状**，
 *    含失效天赋 / 已拆下技能），点击开只读详情抽屉；装配 / 拆下 / 启停仍走角色卡页（§61.3）。
 * 3. **有效属性**：`GET /api/characters/{characterId}/effective-attrs`（契约 §40.3）——
 *    `{characterId, base, modifiers, effective}`。这个端点**不带资源点**。
 * 4. **体力兜底**：`GET /api/characters/{characterId}/position?mapId=` 的
 *    `staminaPoint` / `maxStaminaPoint`——只在 `/board` 还没带体力字段（老后端）时才用。
 *
 * 为什么资源点不并进有效属性接口：那要改后端契约（§40.3 冻结了形状）；
 * 前端多读一次是只读、可接受。
 */
const props = defineProps<{
  characterId: string | null
  characterName: string | null
  /** 角色所在地图（体力兜底要用；为空则跳过）。 */
  mapId?: string | null
  /**
   * **`/board` 里这张卡的角色聚合**（契约 §60.1 第 3 条；§61 再加天赋 / 技能）。
   *
   * 详情区与天赋 / 技能列表的唯一数据源；`null` / 缺字段都按「—」/ 空列表显示（后端字段落地前也安全）。
   * 体力优先取这里的 `staminaPoint` / `maxStaminaPoint`（已是推导上限，§60.1 第 2 条）。
   */
  boardCharacter?: CampaignBoardCharacterView | null
}>()

type TagType = 'primary' | 'success' | 'warning' | 'info' | 'danger'

const attrs = ref<EffectiveAttrsView | null>(null)
/** 体力兜底（位置端点；只有 board 没带体力字段时才用）。 */
const positionStamina = ref<{ current: number | null; max: number | null }>({ current: null, max: null })
const loading = ref(false)
const errorText = ref('')

/** 五项属性（契约 §3.5 的顺序：力量 / 体质 / 精神 / 敏捷 / 魅力）。 */
const attrRows = computed(() => {
  const e = attrs.value?.effective
  if (!e) {
    return []
  }
  return [
    { code: 'STRENGTH', label: '力量', value: e.strength },
    { code: 'CONSTITUTION', label: '体质', value: e.constitution },
    { code: 'SPIRIT', label: '精神', value: e.spirit },
    { code: 'AGILITY', label: '敏捷', value: e.agility },
    { code: 'CHARM', label: '魅力', value: e.charm }
  ]
})

/** 无值一律「—」（契约 §60 「无值显示 —」）。 */
function nz(value: number | null | undefined): string {
  return value === null || value === undefined ? '—' : String(value)
}

/** 「当前 / 上限」；两边各自独立判空（只有上限有值时也照样显示）。 */
function pair(current: number | null | undefined, max: number | null | undefined): string {
  return `${nz(current)} / ${nz(max)}`
}

/** 体力：**board 优先**（店家也读得到，且上限是推导值），老后端才退回位置接口。 */
const stamina = computed<{ current: number | null; max: number | null }>(() => {
  const char = props.boardCharacter
  if (char && char.staminaPoint !== undefined) {
    return { current: char.staminaPoint ?? null, max: char.maxStaminaPoint ?? null }
  }
  if (char && char.maxStaminaPoint !== undefined) {
    return { current: null, max: char.maxStaminaPoint ?? null }
  }
  return positionStamina.value
})

/** 角色详情区：契约 §60.1 第 3 条 / §21.3 列出的字段（外加卡主昵称）。 */
const detailRows = computed(() => {
  const char = props.boardCharacter ?? null
  return [
    { key: 'level', label: '等级', value: nz(char?.level) },
    { key: 'profession', label: '职业', value: char?.professionName ?? '—' },
    { key: 'profession-level', label: '职业等级', value: nz(char?.professionLevel) },
    { key: 'exp', label: '经验', value: nz(char?.exp) },
    { key: 'health', label: '生命值', value: pair(char?.healthPoint, char?.maxHealthPoint) },
    { key: 'spirit', label: '精神值', value: pair(char?.spiritPoint, char?.maxSpiritPoint) },
    {
      key: 'profession-point',
      label: '职业点',
      value: pair(char?.professionPoint, char?.maxProfessionPoint)
    },
    { key: 'mind-point', label: '心灵点', value: pair(char?.mindPoint, char?.maxMindPoint) },
    { key: 'stamina', label: '体力', value: pair(stamina.value.current, stamina.value.max) },
    { key: 'owner', label: '卡主', value: char?.ownerNickname ?? '—' }
  ]
})

// ---------- （契约 §61）：天赋 / 技能列表 + 只读详情抽屉 ----------

/**
 * 该角色卡**拥有的**天赋 / 技能（含 `INVALID` 失效天赋、`UNEQUIPPED` 已拆下技能）。
 *
 * 数据全部来自 `/board` 的角色聚合（与 abilities 端点同源，§61.1 第 3 条）；
 * 这里**不再单独请求 abilities**，避免同一份数据两个真源。
 */
const talents = computed<CharacterTalentView[]>(() => props.boardCharacter?.talents ?? [])
const skills = computed<CharacterSkillView[]>(() => props.boardCharacter?.skills ?? [])

/** 枚举中文一律走字典（约定 6）：没有码值时显示「—」，查不到时退回码值原文。 */
function dictLabel(dictType: string, code: string | null | undefined): string {
  if (!code) {
    return '—'
  }
  return dict.label(dictType, code) || code
}

/** 属性码 → 中文（字典 `CHAR_ATTR`）。 */
function attrLabelOf(attrCode: string): string {
  return dict.label('CHAR_ATTR', attrCode) || attrCode
}

/** 带符号整数：`+3` / `-1` / `0`（与有效属性 / 能力面板同一写法）。 */
function signedOf(value: number): string {
  return value > 0 ? `+${value}` : String(value)
}

function talentTypeLabel(row: CharacterTalentView): string {
  return dictLabel('TALENT_TYPE', row.talentType)
}

/** 天赋状态：字典 `TALENT_HOLD_STATUS`（`EFFECTIVE` 生效 / `INVALID` 失效）。 */
function talentStatusLabel(row: CharacterTalentView): string {
  return dictLabel('TALENT_HOLD_STATUS', row.status)
}

function talentStatusTag(row: CharacterTalentView): TagType {
  return row.status === 'EFFECTIVE' ? 'success' : 'info'
}

function skillTypeLabel(row: CharacterSkillView): string {
  return dictLabel('SKILL_TYPE', row.skillType)
}

/** 技能状态：字典 `SKILL_HOLD_STATUS`（`EQUIPPED` 已装配 / `UNEQUIPPED` 已拆下）。 */
function skillStatusLabel(row: CharacterSkillView): string {
  return dictLabel('SKILL_HOLD_STATUS', row.status)
}

function skillStatusTag(row: CharacterSkillView): TagType {
  return row.status === 'EQUIPPED' ? 'success' : 'info'
}

/** 来源：字典 `ABILITY_SOURCE`（`RACE` 种族自带 / `PROFESSION` 职业自带 / `MANUAL` 手动授予）。 */
function sourceLabel(row: CharacterTalentView | CharacterSkillView): string {
  return dictLabel('ABILITY_SOURCE', row.sourceType)
}

/**
 * 技能消耗点文案（与 `CharacterAbilitiesPanel` 同一口径）：
 * 不消耗点数时显式写「不消耗」，否则「职业点 2」（类型走字典 `POINT_TYPE`）。
 */
function costLabelOf(row: CharacterSkillView): string {
  if (!row.costPointType) {
    return '不消耗'
  }
  return `${dictLabel('POINT_TYPE', row.costPointType)} ${nz(row.costAmount)}`
}

/** 增益持续回合（`0` / `null` = 不产生增益）。 */
function buffLabelOf(row: CharacterSkillView): string {
  const rounds = row.buffDurationRounds
  return rounds && rounds > 0 ? `${rounds} 回合` : '不产生增益'
}

/** 抽屉里要展示的是哪一类能力（天赋 / 技能）以及对应的行数据。 */
type AbilityKind = 'talent' | 'skill'

interface AbilityDetailState {
  kind: AbilityKind
  talent: CharacterTalentView | null
  skill: CharacterSkillView | null
}

const abilityDrawerVisible = ref(false)
const abilityDetail = ref<AbilityDetailState | null>(null)

const detailTalent = computed(() =>
  abilityDetail.value?.kind === 'talent' ? abilityDetail.value.talent : null
)
const detailSkill = computed(() =>
  abilityDetail.value?.kind === 'skill' ? abilityDetail.value.skill : null
)
const abilityDrawerTitle = computed(() =>
  abilityDetail.value?.kind === 'skill' ? '技能详情' : '天赋详情'
)

function openTalentDetail(row: CharacterTalentView): void {
  abilityDetail.value = { kind: 'talent', talent: row, skill: null }
  abilityDrawerVisible.value = true
}

function openSkillDetail(row: CharacterSkillView): void {
  abilityDetail.value = { kind: 'skill', talent: null, skill: row }
  abilityDrawerVisible.value = true
}

async function load(): Promise<void> {
  if (!props.characterId) {
    attrs.value = null
    positionStamina.value = { current: null, max: null }
    return
  }
  loading.value = true
  errorText.value = ''
  try {
    attrs.value = await characterApi.effectiveAttrs(props.characterId)
  } catch (e) {
    attrs.value = null
    errorText.value =
      e instanceof ApiError ? `${e.message}（${e.code}）` : '读取角色状态失败'
  } finally {
    loading.value = false
  }

  // 体力兜底：位置端点（卡主 / 该战役店家可读）。board 带了体力时它只作备用。
  if (props.characterId && props.mapId) {
    try {
      const pos = await positionApi.get(props.characterId, props.mapId)
      positionStamina.value = {
        current: pos?.staminaPoint ?? null,
        max: pos?.maxStaminaPoint ?? null
      }
    } catch {
      positionStamina.value = { current: null, max: null }
    }
  }
}

watch(() => [props.characterId, props.mapId], () => void load(), { immediate: true })

defineExpose({ reload: load })
</script>

<template>
  <div v-loading="loading" class="state-panel" data-testid="board-state-panel">
    <div class="panel-head">
      <span>状态</span>
      <el-text size="small" type="info">{{ characterName ?? '—' }}</el-text>
      <!-- 契约 §75.3 / 业务规则 §32 R1：鬼魂态（生效生命值 ≤ 0）在状态面板同样给可见标记；
           生命值行在下方「角色详情」里（`board-state-health`），两处说的是同一张生效卡面。 -->
      <el-tag
        v-if="boardCharacter?.ghost"
        size="small"
        type="info"
        effect="dark"
        data-testid="board-ghost-badge"
      >
        鬼魂
      </el-tag>
      <el-button link type="primary" data-testid="board-state-refresh" @click="load">刷新</el-button>
    </div>

    <el-alert v-if="errorText" :title="errorText" type="warning" :closable="false" class="alert" />

    <!-- 批次 56（契约 §60.1 第 3 条 / §21.3）：角色详情区，数据全部来自 `/board` 的角色聚合 -->
    <div class="detail-block" data-testid="board-state-detail">
      <div class="group-title">角色详情</div>
      <el-descriptions :column="2" border size="small" class="detail-grid">
        <el-descriptions-item v-for="row in detailRows" :key="row.key" :label="row.label">
          <span :data-testid="`board-state-${row.key}`">{{ row.value }}</span>
        </el-descriptions-item>
      </el-descriptions>
    </div>

    <!--
      批次 57（契约 §61.1 第 2 条）：状态页的**天赋 / 技能只读列表**。
      每项 = 名称 + 等级 + 状态标签；点击任意一项打开详情抽屉（本页只读，写操作仍走角色卡页）。
    -->
    <div class="ability-block" data-testid="board-state-talents">
      <div class="group-title">天赋（{{ talents.length }}）</div>
      <div v-if="talents.length === 0" class="empty-line" data-testid="board-state-talents-empty">
        暂无天赋
      </div>
      <ul v-else class="ability-list">
        <li v-for="row in talents" :key="row.characterTalentId">
          <button
            type="button"
            class="ability-row"
            data-testid="board-talent-row"
            @click="openTalentDetail(row)"
          >
            <span class="ability-name" data-testid="board-talent-name">
              {{ row.talentName || row.talentId }}
            </span>
            <span class="ability-level" data-testid="board-talent-level">
              等级 {{ nz(row.talentLevel) }}
            </span>
            <el-tag size="small" :type="talentStatusTag(row)" data-testid="board-talent-status">
              {{ talentStatusLabel(row) }}
            </el-tag>
          </button>
        </li>
      </ul>
    </div>

    <div class="ability-block" data-testid="board-state-skills">
      <div class="group-title">技能（{{ skills.length }}）</div>
      <div v-if="skills.length === 0" class="empty-line" data-testid="board-state-skills-empty">
        暂无技能
      </div>
      <ul v-else class="ability-list">
        <li v-for="row in skills" :key="row.characterSkillId">
          <button
            type="button"
            class="ability-row"
            data-testid="board-skill-row"
            @click="openSkillDetail(row)"
          >
            <span class="ability-name" data-testid="board-skill-name">
              {{ row.skillName || row.skillId }}
            </span>
            <span class="ability-level" data-testid="board-skill-level">
              等级 {{ nz(row.skillLevel) }}
            </span>
            <el-tag size="small" :type="skillStatusTag(row)" data-testid="board-skill-status">
              {{ skillStatusLabel(row) }}
            </el-tag>
          </button>
        </li>
      </ul>
    </div>

    <template v-if="attrs">
      <div class="group-title">有效属性</div>
      <div class="attr-grid">
        <div v-for="row in attrRows" :key="row.code" class="attr-cell">
          <div class="attr-label">{{ row.label }}</div>
          <div class="attr-value" :data-testid="`board-attr-${row.code.toLowerCase()}`">
            {{ row.value ?? '—' }}
          </div>
        </div>
      </div>

      <div v-if="attrs.modifiers && attrs.modifiers.length > 0" class="modifier-list">
        <div class="group-title">修正来源</div>
        <el-tag v-for="(mod, index) in attrs.modifiers" :key="index" size="small" type="info">
          {{ dict.label('CHAR_ATTR', mod.attrCode) || mod.attrCode }}
          {{ mod.value > 0 ? '+' : '' }}{{ mod.value }}
          <span v-if="mod.sourceName">（{{ mod.sourceName }}）</span>
        </el-tag>
      </div>
    </template>

    <!--
      批次 57：天赋 / 技能**只读详情抽屉**（沿用桌面右键详情抽屉的 `el-drawer` + `el-descriptions` 风格）。
      字段 testid 见设计：`board-ability-*`；技能多「消耗点数 / 增益回合」两项。
    -->
    <el-drawer
      v-model="abilityDrawerVisible"
      :title="abilityDrawerTitle"
      size="420px"
      data-testid="board-ability-drawer"
    >
      <div data-testid="board-ability-detail">
        <!-- 天赋详情 -->
        <el-descriptions v-if="detailTalent" :column="1" border size="small">
          <el-descriptions-item label="名称">
            <span data-testid="board-ability-name">{{ detailTalent.talentName || detailTalent.talentId }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="类型">
            <span data-testid="board-ability-type">{{ talentTypeLabel(detailTalent) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="等级">
            <span data-testid="board-ability-level">{{ nz(detailTalent.talentLevel) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="状态">
            <el-tag size="small" :type="talentStatusTag(detailTalent)">
              <span data-testid="board-ability-status">{{ talentStatusLabel(detailTalent) }}</span>
            </el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="效果说明">
            <span data-testid="board-ability-effect">{{ detailTalent.effectDesc || '—' }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="效果明细">
            <div class="effect-list" data-testid="board-ability-effects">
              <div
                v-for="(effect, index) in detailTalent.effects || []"
                :key="index"
                class="effect-row"
                data-testid="board-ability-effect-row"
              >
                {{ attrLabelOf(effect.attrCode) }} {{ signedOf(effect.numValue) }}
              </div>
              <span v-if="!detailTalent.effects || detailTalent.effects.length === 0">—</span>
            </div>
          </el-descriptions-item>
          <el-descriptions-item label="来源">
            <span data-testid="board-ability-source">{{ sourceLabel(detailTalent) }}</span>
          </el-descriptions-item>
        </el-descriptions>

        <!-- 技能详情（比天赋多「消耗点数 / 增益回合」） -->
        <el-descriptions v-else-if="detailSkill" :column="1" border size="small">
          <el-descriptions-item label="名称">
            <span data-testid="board-ability-name">{{ detailSkill.skillName || detailSkill.skillId }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="类型">
            <span data-testid="board-ability-type">{{ skillTypeLabel(detailSkill) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="等级">
            <span data-testid="board-ability-level">{{ nz(detailSkill.skillLevel) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="状态">
            <el-tag size="small" :type="skillStatusTag(detailSkill)">
              <span data-testid="board-ability-status">{{ skillStatusLabel(detailSkill) }}</span>
            </el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="效果说明">
            <span data-testid="board-ability-effect">{{ detailSkill.effectDesc || '—' }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="效果明细">
            <div class="effect-list" data-testid="board-ability-effects">
              <div
                v-for="(effect, index) in detailSkill.effects || []"
                :key="index"
                class="effect-row"
                data-testid="board-ability-effect-row"
              >
                {{ attrLabelOf(effect.attrCode) }} {{ signedOf(effect.numValue) }}
              </div>
              <span v-if="!detailSkill.effects || detailSkill.effects.length === 0">—</span>
            </div>
          </el-descriptions-item>
          <el-descriptions-item label="消耗点数">
            <span data-testid="board-ability-cost">{{ costLabelOf(detailSkill) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="增益回合">
            <span data-testid="board-ability-buff">{{ buffLabelOf(detailSkill) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="来源">
            <span data-testid="board-ability-source">{{ sourceLabel(detailSkill) }}</span>
          </el-descriptions-item>
        </el-descriptions>

        <el-empty v-else description="没有可展示的天赋 / 技能详情" />
      </div>
      <el-text size="small" type="info" class="note">
        只读详情：数据来自桌面聚合（`GET /campaigns/{id}/board`，契约 §61.1）；装配 / 拆下 / 启停仍走角色卡页。
      </el-text>
    </el-drawer>
  </div>
</template>

<style scoped>
.state-panel {
  min-height: 120px;
}
.panel-head {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 8px;
  font-weight: 600;
}
.detail-block {
  margin-bottom: 10px;
}
.detail-grid {
  margin-top: 4px;
}
/* ：天赋 / 技能只读列表（横向排布，窄屏自然折行） */
.ability-block {
  margin-bottom: 10px;
}
.ability-list {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin: 4px 0 0;
  padding: 0;
  list-style: none;
}
.ability-row {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 5px 10px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 6px;
  background: var(--el-fill-color-blank);
  color: var(--el-text-color-primary);
  font-size: 13px;
  cursor: pointer;
  text-align: left;
}
.ability-row:hover {
  border-color: var(--el-color-primary);
  background: var(--el-color-primary-light-9);
}
.ability-name {
  font-weight: 600;
}
.ability-level {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}
.empty-line {
  margin-top: 4px;
  font-size: 13px;
  color: var(--el-text-color-secondary);
}
.effect-list {
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.effect-row {
  font-size: 13px;
}
.note {
  display: block;
  margin-top: 10px;
}
.attr-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(84px, 1fr));
  gap: 8px;
}
.attr-cell {
  padding: 6px 8px;
  background: #f8fafc;
  border-radius: 6px;
}
.attr-label {
  font-size: 12px;
  color: #64748b;
}
.attr-value {
  font-size: 18px;
  font-weight: 600;
}
.modifier-list {
  margin-top: 8px;
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  align-items: center;
}
.group-title {
  font-size: 12px;
  color: #64748b;
  width: 100%;
}
.alert {
  margin-bottom: 8px;
}
</style>
