<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ApiError } from '../../api/client'
import { characterItemApi } from '../../api/endpoints'
import type { CharacterItemView } from '../../api/types'
import { dict } from '../../stores/dict'

/**
 * 当前行动者的**装备**面板（批次 51 / 契约 §56.3 第 5 块）。
 *
 * 六个槽位是既有规则（§5.1 第 3 条）：左手 / 右手 / 头部 / 上身 / 下身 / 背包。
 * 这里**只读展示**谁占了哪个槽位——真正的「装备 / 卸下」是战斗外的写动作，
 * 不在战役桌面里发起（战斗内的装备变化由战斗规则决定）。
 */
const props = defineProps<{
  characterId: string | null
  characterName: string | null
}>()

/**
 * 六个槽位（契约 §5.1 第 3 条的槽位集合）。
 *
 * ⚠️ **码值必须与字典 `EQUIP_SLOT` 完全一致**：字典里是 `HEAD` / `BODY` / `LEG`。
 * 批次 54 修：这里原先写的是 `UPPER_BODY` / `LOWER_BODY`，字典查不到 → 界面直接显示英文码值，
 * 而真正的 `BODY` / `LEG` 槽位上装备的物品反而永远不显示。
 */
const SLOTS = ['LEFT_HAND', 'RIGHT_HAND', 'HEAD', 'BODY', 'LEG', 'BACKPACK'] as const

/** 字典未加载时的兜底中文（与字典种子逐字一致；只用于首帧，不替代字典）。 */
const SLOT_FALLBACK: Record<string, string> = {
  LEFT_HAND: '左手武器',
  RIGHT_HAND: '右手武器',
  HEAD: '头部防具',
  BODY: '上身防具',
  LEG: '下身防具',
  BACKPACK: '背包'
}

const rows = ref<CharacterItemView[]>([])
const loading = ref(false)
const errorText = ref('')

/** 槽位 → 上面那件物品。 */
const bySlot = computed(() => {
  const map = new Map<string, CharacterItemView>()
  for (const item of rows.value) {
    if (item.equipSlot && !map.has(item.equipSlot)) {
      map.set(item.equipSlot, item)
    }
  }
  return map
})

const slotRows = computed(() =>
  SLOTS.map((slot) => ({
    slot,
    label: dict.label('EQUIP_SLOT', slot) || SLOT_FALLBACK[slot] || slot,
    item: bySlot.value.get(slot) ?? null
  }))
)

async function load(): Promise<void> {
  if (!props.characterId) {
    rows.value = []
    return
  }
  loading.value = true
  errorText.value = ''
  try {
    const view = await characterItemApi.list(props.characterId)
    rows.value = view?.items ?? []
  } catch (e) {
    rows.value = []
    errorText.value =
      e instanceof ApiError ? `${e.message}（${e.code}）` : '读取装备失败'
  } finally {
    loading.value = false
  }
}

watch(() => props.characterId, () => void load(), { immediate: true })

defineExpose({ reload: load })
</script>

<template>
  <div v-loading="loading" class="equip-panel" data-testid="board-equip-panel">
    <div class="panel-head">
      <span>装备</span>
      <el-text size="small" type="info">{{ characterName ?? '—' }}</el-text>
      <el-button link type="primary" data-testid="board-equip-refresh" @click="load">刷新</el-button>
    </div>

    <el-alert v-if="errorText" :title="errorText" type="warning" :closable="false" class="alert" />

    <div class="slot-grid">
      <div v-for="row in slotRows" :key="row.slot" class="slot-cell" :class="{ 'is-empty': !row.item }">
        <div class="slot-label">{{ row.label }}</div>
        <div class="slot-item" :data-testid="`board-slot-${row.slot.toLowerCase()}`">
          {{ row.item?.itemName ?? '空' }}
        </div>
      </div>
    </div>
  </div>
</template>

<style scoped>
.equip-panel {
  min-height: 120px;
}
.panel-head {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 8px;
  font-weight: 600;
}
.slot-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(130px, 1fr));
  gap: 8px;
}
.slot-cell {
  padding: 6px 8px;
  background: #f8fafc;
  border-radius: 6px;
  border: 1px solid #e2e8f0;
}
.slot-cell.is-empty {
  background: #fcfcfd;
  border-style: dashed;
}
.slot-label {
  font-size: 12px;
  color: #64748b;
}
.slot-item {
  font-size: 14px;
  font-weight: 500;
}
.alert {
  margin-bottom: 8px;
}
</style>
