<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ApiError } from '../../api/client'
import { characterApi, positionApi } from '../../api/endpoints'
import type { CampaignBoardCharacterView, EffectiveAttrsView } from '../../api/types'
import { dict } from '../../stores/dict'

/**
 * 当前行动者的**状态**面板（批次 51 / 契约 §56.3 第 4 块；批次 56 加角色详情）。
 *
 * 数据源有三处，**刻意分开**：
 * 1. **角色详情**（批次 56 / 契约 **§60.1 第 3 条 / §21.3**）：等级 / 职业 / 职业等级 / 经验 /
 *    生命值 / 精神值 / 职业点 / 心灵点 / 体力 —— 全部取 `/board` 的角色聚合（`boardCharacter`），
 *    **不新增接口**、也不额外读角色卡详情；无值一律显示「—」。
 * 2. **有效属性**：`GET /api/characters/{characterId}/effective-attrs`（契约 §40.3）——
 *    `{characterId, base, modifiers, effective}`。这个端点**不带资源点**。
 * 3. **体力兜底**：`GET /api/characters/{characterId}/position?mapId=` 的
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
   * **`/board` 里这张卡的角色聚合**（批次 56 / 契约 §60.1 第 3 条）。
   *
   * 详情区的唯一数据源；`null` / 缺字段都按「—」显示（后端字段落地前也安全）。
   * 体力优先取这里的 `staminaPoint` / `maxStaminaPoint`（已是推导上限，§60.1 第 2 条）。
   */
  boardCharacter?: CampaignBoardCharacterView | null
}>()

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
