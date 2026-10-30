<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ApiError } from '../../api/client'
import { characterApi, positionApi } from '../../api/endpoints'
import type { EffectiveAttrsView } from '../../api/types'
import { dict } from '../../stores/dict'

/**
 * 当前行动者的**状态**面板（批次 51 / 契约 §56.3 第 4 块）。
 *
 * 数据源有两处，**刻意分开**：
 * 1. **有效属性**：`GET /api/characters/{characterId}/effective-attrs`（契约 §40.3）——
 *    `{characterId, base, modifiers, effective}`。这个端点**不带资源点**。
 * 2. **资源点（体力 / 生命 / 职业点 / 心灵点）**：`GET /api/characters/{characterId}/position?mapId=`
 *    返回的 `PositionView` 带 `staminaPoint` / `maxStaminaPoint`（批次 8 起），
 *    生命 / 职业点 / 心灵点则来自角色卡自身（`GET /api/characters/{id}`）。
 *
 * 为什么资源点不并进有效属性接口：那要改后端契约（§40.3 冻结了形状），本批不做；
 * 前端多读一次是只读、可接受。
 */
const props = defineProps<{
  characterId: string | null
  characterName: string | null
  /** 角色所在地图（读体力要用；为空则跳过体力）。 */
  mapId?: string | null
}>()

const attrs = ref<EffectiveAttrsView | null>(null)
const stamina = ref<{ current: number | null; max: number | null }>({ current: null, max: null })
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

async function load(): Promise<void> {
  if (!props.characterId) {
    attrs.value = null
    stamina.value = { current: null, max: null }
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

  // 体力：位置端点（卡主 / 该战役店家可读）
  if (props.characterId && props.mapId) {
    try {
      const pos = await positionApi.get(props.characterId, props.mapId)
      stamina.value = { current: pos?.staminaPoint ?? null, max: pos?.maxStaminaPoint ?? null }
    } catch {
      stamina.value = { current: null, max: null }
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

    <template v-else-if="attrs">
      <div class="attr-grid">
        <div v-for="row in attrRows" :key="row.code" class="attr-cell">
          <div class="attr-label">{{ row.label }}</div>
          <div class="attr-value" :data-testid="`board-attr-${row.code.toLowerCase()}`">
            {{ row.value ?? '—' }}
          </div>
        </div>
      </div>

      <div class="resource-grid">
        <div class="resource-cell">
          <span class="resource-label">体力</span>
          <span class="resource-value" data-testid="board-state-stamina">
            {{ stamina.current ?? '—' }} / {{ stamina.max ?? '—' }}
          </span>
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
.resource-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(140px, 1fr));
  gap: 8px;
  margin-top: 8px;
}
.resource-cell {
  display: flex;
  justify-content: space-between;
  padding: 5px 8px;
  background: #f1f5f9;
  border-radius: 6px;
  font-size: 13px;
}
.resource-label {
  color: #64748b;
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
