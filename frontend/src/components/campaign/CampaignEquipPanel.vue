<script setup lang="ts">
import { computed, ref } from 'vue'
import EquippedSlotsPanel from '../item/EquippedSlotsPanel.vue'

/**
 * 当前行动者的**装备**面板（契约 §56.3 第 5 块；槽位物品可点开详情）。
 *
 * （批次 101 / 契约 §93.4）六槽渲染**收进共用组件** {@link EquippedSlotsPanel}：
 * 它现在同时服务「NPC / 玩家角色卡详情」与这里，槽位集合、中文兜底与「槽位 → 物品」的推导
 * 只有一份实现（此前这里另抄了一份 `SLOTS` + 兜底中文，批次 54 正是踩了这份副本的码值错误）。
 *
 * 本文件只保留**战役桌面这一侧的东西**：`board-*` 这批 testid 与既有判据逐字一致
 * （`board-equip-panel` / `board-slot-<slot>` / `board-equip-item` / `board-equip-refresh`；批次 58 验证记录取证用）。
 *
 * 这里**只读**展示谁占了哪个槽位——真正的「装备 / 卸下」是写动作，不在战役桌面里由本面板发起
 * （玩家在战役中的调整走「管理物品 / 装备」入口，§91.9）。
 */
const props = defineProps<{
  characterId: string | null
  characterName: string | null
  /** （批次 138 / D161 续）战役内 NPC 卡：读镜像副本的持有行；玩家卡 / 战役外传空。 */
  campaignCharacterId?: string | null
}>()

const panelRef = ref<InstanceType<typeof EquippedSlotsPanel> | null>(null)

/** 刷新：委托给子组件的 `reload`（本组件不再自己维护一份持有行，避免两个真源）。 */
function reload(): void {
  void panelRef.value?.reload()
}

defineExpose({ reload })

/** 没有选中角色卡时不发请求（与子组件的 `characterId` 判空同一条口径，这里只给一句空态）。 */
const hasCharacter = computed(() => !!props.characterId)
</script>

<template>
  <div class="equip-panel">
    <el-empty v-if="!hasCharacter" description="没有选中的角色卡" :image-size="60" data-testid="board-equip-empty" />
    <EquippedSlotsPanel
      v-else
      ref="panelRef"
      :character-id="props.characterId"
      :character-name="props.characterName"
      :campaign-character-id="props.campaignCharacterId ?? null"
      panel-testid="board-equip-panel"
      slot-testid-prefix="board-slot-"
      item-testid="board-equip-item"
      refresh-testid="board-equip-refresh"
    />
  </div>
</template>

<style scoped>
.equip-panel {
  min-height: 120px;
}
</style>
