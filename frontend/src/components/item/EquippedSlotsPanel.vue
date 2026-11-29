<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ApiError } from '../../api/client'
import { characterItemApi } from '../../api/endpoints'
import type { CharacterItemView } from '../../api/types'
import { EQUIP_SLOTS, equipSlotLabel } from './equipSlots'
import ItemDetailDrawer from './ItemDetailDrawer.vue'

/**
 * **已装备物品的六槽展示**（批次 101 / 契约 §93.3）——角色卡详情与战役桌面共用同一个组件。
 *
 * 用户口径（2026-11-16）：「这个页面需要有位置展示角色已装备上的【装备】，要显示图标，要能查看装备的详情」。
 * 三条各自落成一个判据：
 * 1. **有位置展示已装备**：六个槽位是既有规则（§5.1 第 3 条：左手 / 右手 / 头 / 上身 / 下身 / 背包），
 *    空槽显示「空」而不是整块消失——否则「没装备」与「这块还没做」看起来一样；
 * 2. **显示图标**：图标取**服务端生效值**（持有行 `iconUrl`，批次 101 / §93.2；默认素材通用规则 §25 R3），
 *    前端不按 `itemType` 自己拼文件名——那会是第二份「码值 → 图片」映射，与后端分叉时界面上是碎图；
 * 3. **能看详情**：点槽位里的物品打开 {@link ItemDetailDrawer}（只读；数据 = `GET /api/items/{itemId}`
 *    + 持有行字段）。
 *
 * **只读**：真正的「装备 / 卸下」是写动作，入口在物品面板（NPC 详情「持有物品」/ 玩家「我的角色卡」）
 * 或战役桌面的「管理物品 / 装备」；这里不重复一套写入口（两个写口就是两套校验）。
 *
 * 数据源：`GET /api/characters/{characterId}/items`（与物品面板**同一个端点**，不新增接口）。
 * 汇总与槽位占用都由后端给的持有行推导：`equipSlot` 非空 = 已装备（§5.1 第 4 条）。
 */
const props = withDefaults(
  defineProps<{
    /** 角色卡 ID；为空则不读（显示空态，不发请求）。 */
    characterId: string | null
    /** 角色名（面板副标题用）。 */
    characterName?: string | null
    /** （批次 138 / D161 续）战役内 NPC 卡：读镜像副本的持有行；玩家卡 / 战役外传空。 */
    campaignCharacterId?: string | null
    /** 面板容器的 `data-testid`（两个调用方各用自己的，便于既有判据继续取证）。 */
    panelTestid?: string
    /** 单个槽位的 testid 前缀，拼成 `${前缀}${slot 小写}`。 */
    slotTestidPrefix?: string
    /** 槽位里物品按钮的 `data-testid`。 */
    itemTestid?: string
    /** 「刷新」按钮的 `data-testid`。 */
    refreshTestid?: string
  }>(),
  {
    characterName: null,
    campaignCharacterId: null,
    panelTestid: 'equip-slots-panel',
    slotTestidPrefix: 'equip-slot-',
    itemTestid: 'equip-slot-item',
    refreshTestid: 'equip-slots-refresh'
  }
)

const rows = ref<CharacterItemView[]>([])
const loading = ref(false)
const errorText = ref('')

/** 槽位 → 上面那件物品（同一槽最多一件，后端唯一索引保证；这里取第一条只为防御脏数据）。 */
const bySlot = computed(() => {
  const map = new Map<string, CharacterItemView>()
  for (const item of rows.value) {
    if (item.equipSlot && !map.has(item.equipSlot)) {
      map.set(item.equipSlot, item)
    }
  }
  return map
})

/**
 * 六个槽位的渲染数据。**顺序固定为 {@link EQUIP_SLOTS}**（左手→右手→头→上身→下身→背包），
 * 空槽也保留一格：用户要的是「有位置展示已装备」，空格本身也是信息。
 */
const slotRows = computed(() =>
  EQUIP_SLOTS.map((slot) => ({
    slot,
    label: equipSlotLabel(slot),
    item: bySlot.value.get(slot) ?? null
  }))
)

/** 已装备件数（面板副标题用：「已装备 N 件」）。 */
const equippedCount = computed(() => slotRows.value.filter((s) => !!s.item).length)

// ---------- 物品详情抽屉 ----------
const detailVisible = ref(false)
const detailRow = ref<CharacterItemView | null>(null)

function openDetail(item: CharacterItemView | null): void {
  if (!item) {
    return
  }
  detailRow.value = item
  detailVisible.value = true
}

async function load(): Promise<void> {
  if (!props.characterId) {
    rows.value = []
    errorText.value = ''
    return
  }
  loading.value = true
  errorText.value = ''
  try {
    const view = await characterItemApi.list(props.characterId, props.campaignCharacterId ?? null)
    rows.value = view?.items ?? []
  } catch (e) {
    rows.value = []
    errorText.value = e instanceof ApiError ? `${e.message}（${e.code}）` : '读取装备失败'
  } finally {
    loading.value = false
  }
}

watch(() => props.characterId, () => void load(), { immediate: true })

defineExpose({ reload: load })
</script>

<template>
  <div v-loading="loading" class="equip-slots" :data-testid="panelTestid">
    <div class="panel-head">
      <span>已装备</span>
      <el-text size="small" type="info" :data-testid="`${panelTestid}-summary`">
        {{ characterName || '—' }} · 已装备 {{ equippedCount }} / 6
      </el-text>
      <el-button link type="primary" :data-testid="refreshTestid" @click="load">刷新</el-button>
    </div>

    <el-alert v-if="errorText" :title="errorText" type="warning" :closable="false" class="alert" />

    <div class="slot-grid">
      <div
        v-for="row in slotRows"
        :key="row.slot"
        class="slot-cell"
        :class="{ 'is-empty': !row.item }"
        :data-testid="`${slotTestidPrefix}${row.slot.toLowerCase()}`"
      >
        <div class="slot-label">{{ row.label }}</div>
        <!-- 有物品：图标 + 名字一起做一个按钮（点开只读详情）。图标 src 就是服务端生效值 -->
        <button
          v-if="row.item"
          type="button"
          class="slot-item-button"
          :data-testid="itemTestid"
          :title="`${row.item.itemName ?? ''}（点击查看详情）`"
          @click="openDetail(row.item)"
        >
          <img
            v-if="row.item.iconUrl"
            :src="row.item.iconUrl"
            :alt="row.item.itemName ?? ''"
            loading="lazy"
            class="slot-icon"
            data-testid="equip-slot-icon"
          />
          <span v-else class="slot-icon slot-icon-placeholder" data-testid="equip-slot-icon-empty">?</span>
          <span class="slot-name">{{ row.item.itemName ?? '—' }}</span>
        </button>
        <span v-else class="slot-empty" data-testid="equip-slot-empty">空</span>
      </div>
    </div>

    <ItemDetailDrawer v-model="detailVisible" :character-item="detailRow" />
  </div>
</template>

<style scoped>
.equip-slots {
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
  grid-template-columns: repeat(auto-fit, minmax(150px, 1fr));
  gap: 8px;
}
.slot-cell {
  display: flex;
  flex-direction: column;
  gap: 4px;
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
.slot-item-button {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 0;
  border: none;
  background: transparent;
  color: var(--el-color-primary);
  font: inherit;
  text-align: left;
  cursor: pointer;
}
.slot-item-button:hover .slot-name {
  text-decoration: underline;
}
.slot-icon {
  width: 36px;
  height: 36px;
  object-fit: contain;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 4px;
  background: #fff;
  flex: none;
}
.slot-icon-placeholder {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  color: var(--el-text-color-placeholder);
  font-size: 16px;
}
.slot-name {
  font-size: 13px;
  font-weight: 500;
  /* 物品名可能很长（演示 / 冒烟数据带时间戳）：给两行再省略，避免只剩「批次101装备-179…」 */
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  word-break: break-all;
}
.slot-empty {
  color: var(--el-text-color-secondary);
  font-size: 13px;
  line-height: 36px;
}
.alert {
  margin-bottom: 8px;
}
</style>
