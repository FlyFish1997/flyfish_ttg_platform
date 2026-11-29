<script setup lang="ts">
import { computed } from 'vue'
import { dict } from '../../stores/dict'
import { numText, skillCostText } from './abilityShared'
import type { CharacterSkillView, CharacterTalentView } from '../../api/types'

/**
 * 角色卡**天赋 / 技能只读详情抽屉**（契约 §94.2 第 4 条）。
 *
 * 点击能力列表里的名称 / 图标打开；字段全部来自 `GET /api/characters/{id}/abilities` 的行视图
 * （服务端已经把定义的展示字段摊进来），**抽屉不再发请求**——点开即开，也不会有第二套取数口径。
 *
 * 图标用**服务端生效值** `iconUrl`（默认素材通用规则 §25 R4：没自定义就是默认图）；
 * 前端不按类型拼文件名（那是第二份「码值 → 图片」映射）。
 */
const props = defineProps<{
  modelValue: boolean
  /** `'talent'` / `'skill'`（决定标题与展示的字段组）。 */
  kind: 'talent' | 'skill'
  talent: CharacterTalentView | null
  skill: CharacterSkillView | null
}>()

const emit = defineEmits<{ 'update:modelValue': [boolean] }>()

const visible = computed({
  get: () => props.modelValue,
  set: (v: boolean) => emit('update:modelValue', v)
})

const title = computed(() => (props.kind === 'skill' ? '技能详情' : '天赋详情'))

const name = computed(() =>
  props.kind === 'skill'
    ? props.skill?.skillName || props.skill?.skillId
    : props.talent?.talentName || props.talent?.talentId
)

const iconUrl = computed(() =>
  props.kind === 'skill' ? props.skill?.iconUrl ?? '' : props.talent?.iconUrl ?? ''
)

/**
 * 技能类型（`SKILL_TYPE`：主动 / 被动）→ 中文。
 * 天赋自批次 116 / 契约 §108 起**没有类型、没有等级**，所以这里只服务技能。
 */
const typeLabel = computed(
  () => dict.label('SKILL_TYPE', props.skill?.skillType ?? '') || props.skill?.skillType || '—'
)

/** 技能**基础伤害**（契约 §107）：0~999；定义物理缺失时行字段是 `null` → 「—」。 */
const skillDamage = computed(() => numText(props.skill?.damageValue))

const sourceLabel = computed(() => {
  const code = props.kind === 'skill' ? props.skill?.sourceType : props.talent?.sourceType
  return code ? dict.label('ABILITY_SOURCE', code) || code : '—'
})

const effectDesc = computed(() =>
  props.kind === 'skill' ? props.skill?.effectDesc : props.talent?.effectDesc
)

const effects = computed(() =>
  props.kind === 'skill' ? props.skill?.effects ?? [] : props.talent?.effects ?? []
)

const description = computed(() =>
  props.kind === 'skill' ? props.skill?.description : props.talent?.description
)

const costLabel = computed(() => {
  const row = props.skill
  if (!row) return '—'
  // 契约 §39.6：多条消耗明细，与技能列表 / 战斗面板同一格式（无消耗 = 「不消耗」）
  return skillCostText(row.costs)
})

const buffLabel = computed(() => {
  const rounds = props.skill?.buffDurationRounds
  return rounds && rounds > 0 ? `${rounds} 回合` : '不产生增益'
})

/** 技能**冷却时长**（回合）：`0 / null` = 可连续施放；定义物理缺失时按 0 读（详情文案与技能页同一口径）。 */
const cooldownLabel = computed(() => {
  const rounds = props.skill?.cooldownRounds
  if (rounds === null || rounds === undefined) return '—'
  return rounds > 0 ? `${rounds} 回合` : '0（可连续施放）'
})

const useRangeLabel = computed(() => {
  const v = props.skill?.useRange
  if (v === null || v === undefined) return '—'
  return v === 0 ? '0（只作用于自身）' : String(v)
})

const effectRangeLabel = computed(() => {
  const v = props.skill?.effectRange
  if (v === null || v === undefined) return '—'
  return v === 0 ? '0（只作用释放点那一格）' : String(v)
})

const firstStrikeLabel = computed(() => (props.skill?.firstStrike === 1 ? '是' : '否'))

function attrLabel(code: string): string {
  return dict.label('CHAR_ATTR', code) || code
}

function signed(v: number | null | undefined): string {
  if (v === null || v === undefined) return '—'
  return v > 0 ? `+${v}` : String(v)
}
</script>

<template>
  <el-drawer v-model="visible" :title="title" size="440px" data-testid="ability-detail-drawer">
    <div v-if="name" class="detail" data-testid="ability-detail">
      <div class="detail-head">
        <el-image
          v-if="iconUrl"
          :src="iconUrl"
          fit="cover"
          class="detail-icon"
          data-testid="ability-detail-icon"
        />
        <div class="detail-title">
          <div class="detail-name" data-testid="ability-detail-name">{{ name }}</div>
          <el-text v-if="kind === 'skill'" size="small" type="info">
            {{ typeLabel }} · 伤害 {{ skillDamage }}
          </el-text>
        </div>
      </div>

      <el-descriptions :column="1" border size="small">
        <el-descriptions-item v-if="kind === 'skill'" label="类型">
          <span data-testid="ability-detail-type">{{ typeLabel }}</span>
        </el-descriptions-item>
        <!-- 技能自 §107 起没有等级，改为「伤害」（0~999，只在「技能伤害」行动生效）；天赋两者都没有 -->
        <el-descriptions-item v-if="kind === 'skill'" label="伤害">
          <span data-testid="ability-detail-damage">{{ skillDamage }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="来源">
          <span data-testid="ability-detail-source">{{ sourceLabel }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="效果说明">
          <span data-testid="ability-detail-effect">{{ effectDesc || '—' }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="效果明细">
          <div class="effect-list" data-testid="ability-detail-effects">
            <div
              v-for="(effect, index) in effects"
              :key="index"
              class="effect-row"
              data-testid="ability-detail-effect-row"
            >
              {{ attrLabel(effect.attrCode) }} {{ signed(effect.numValue) }}
            </div>
            <span v-if="effects.length === 0">—</span>
          </div>
        </el-descriptions-item>

        <!-- 技能独有的字段（契约 §94.2） -->
        <template v-if="kind === 'skill'">
          <el-descriptions-item label="消耗">
            <span data-testid="ability-detail-cost">{{ costLabel }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="增益回合">
            <span data-testid="ability-detail-buff">{{ buffLabel }}</span>
          </el-descriptions-item>
          <!-- 冷却时长（回合）：0 = 可连续施放；1 = 下个战役回合才能再施放；按（战役角色卡, 技能）独立 -->
          <el-descriptions-item label="冷却时长">
            <span data-testid="ability-detail-cooldown">{{ cooldownLabel }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="释放距离">
            <span data-testid="ability-detail-use-range">{{ useRangeLabel }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="作用距离">
            <span data-testid="ability-detail-effect-range">{{ effectRangeLabel }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="必然先手">
            <span data-testid="ability-detail-first-strike">{{ firstStrikeLabel }}</span>
          </el-descriptions-item>
        </template>

        <el-descriptions-item label="描述">
          <span data-testid="ability-detail-desc">{{ description || '—' }}</span>
        </el-descriptions-item>
      </el-descriptions>

      <el-text size="small" type="info" class="note">
        只读详情：数据来自 GET /api/characters/{id}/abilities；授予 / 解除授予在面板里操作。
      </el-text>
    </div>
    <el-empty v-else description="没有可展示的天赋 / 技能详情" />
  </el-drawer>
</template>

<style scoped>
.detail {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.detail-head {
  display: flex;
  align-items: center;
  gap: 12px;
}
.detail-icon {
  width: 64px;
  height: 64px;
  border-radius: 8px;
  flex: 0 0 64px;
  background: var(--el-fill-color-light);
}
.detail-title {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}
.detail-name {
  font-weight: 600;
  font-size: 15px;
}
.effect-list {
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.note {
  display: block;
}
</style>
