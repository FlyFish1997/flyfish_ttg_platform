<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ApiError } from '../../api/client'
import { characterItemApi } from '../../api/endpoints'
import type { CharacterItemView } from '../../api/types'
import { dict } from '../../stores/dict'
import CampaignItemDetailDrawer from '../item/ItemDetailDrawer.vue'

/**
 * 当前行动者的**背包**面板（契约 §56.3 第 3 块；只列散放物品 + 可点详情）。
 *
 * 数据源：`GET /api/characters/{characterId}/items`（角色持有列表 + 汇总）——
 * 与 NPC 详情页、玩家「我的角色卡」用的是**同一个端点**，这里只做只读展示。
 *
 * 两条口径（/ 用户要求）：
 * 1. **只列散放物品**（`equipSlot` 为空）。已装备的物品属于「装备」页签，背包里不再重复列，
 *    否则同一个东西在两处出现，用户分不清"背包里到底有什么"；
 * 2. 每一行**可点击**打开只读物品详情抽屉（数据 = `GET /api/items/{itemId}` + 持有行字段）。
 *
 * 只读的原因：装备 / 卸下 / 使用物品这些**写操作**在战役桌面里由「行动面板」统一发起
 * （战斗中走 `POST /battles/{id}/actions`，战斗外走角色物品端点），背包这一块只回答
 * 「这个人身上现在有什么」。
 */
const props = defineProps<{
  /** 角色卡 ID（`T_CHARACTER.character_id`）；为空则不读。 */
  characterId: string | null
  /** 角色名（面板标题用）。 */
  characterName: string | null
  /** （批次 138 / D161 续）战役内 NPC 卡：读镜像副本的持有行；玩家卡 / 战役外传空。 */
  campaignCharacterId?: string | null
}>()

const rows = ref<CharacterItemView[]>([])
const loading = ref(false)
const errorText = ref('')

/** 已装备的（`equipSlot` 非空）。只用于头部计数与空态引导——**不在背包里列出**。 */
const equipped = computed(() => rows.value.filter((r) => !!r.equipSlot))
/** 散放的（`equipSlot` 为空）：背包页签的**唯一**列表内容。 */
const loose = computed(() => rows.value.filter((r) => !r.equipSlot))

// ---------- 物品详情抽屉----------
const detailVisible = ref(false)
const detailRow = ref<CharacterItemView | null>(null)

function openDetail(item: CharacterItemView): void {
  detailRow.value = item
  detailVisible.value = true
}

async function load(): Promise<void> {
  if (!props.characterId) {
    rows.value = []
    return
  }
  loading.value = true
  errorText.value = ''
  try {
    const view = await characterItemApi.list(props.characterId, props.campaignCharacterId ?? null)
    rows.value = view?.items ?? []
  } catch (e) {
    rows.value = []
    errorText.value =
      e instanceof ApiError ? `${e.message}（${e.code}）` : '读取背包失败'
  } finally {
    loading.value = false
  }
}

watch(() => props.characterId, () => void load(), { immediate: true })

defineExpose({ reload: load })
</script>

<template>
  <div v-loading="loading" class="bag-panel" data-testid="board-bag-panel">
    <div class="panel-head">
      <span>背包</span>
      <el-text size="small" type="info" data-testid="board-bag-summary">
        {{ characterName ?? '—' }} · 散放 {{ loose.length }} · 已装备 {{ equipped.length }}（见装备页签）
      </el-text>
      <el-button link type="primary" data-testid="board-bag-refresh" @click="load">刷新</el-button>
    </div>

    <el-alert v-if="errorText" :title="errorText" type="warning" :closable="false" class="alert" />

    <el-empty
      v-if="!errorText && rows.length === 0 && !loading"
      description="这个人身上没有物品"
      :image-size="60"
    />

    <!-- 批次 58：背包只列散放物品；已装备的看「装备」页签 -->
    <el-empty
      v-else-if="!errorText && loose.length === 0 && !loading"
      description="背包里没有散放物品（已装备的物品请到「装备」页签查看）"
      :image-size="60"
      data-testid="board-bag-empty-loose"
    />

    <ul v-else class="bag-rows">
      <li v-for="item in loose" :key="item.characterItemId">
        <button
          type="button"
          class="bag-row"
          data-testid="board-bag-item-row"
          :title="item.itemName ?? ''"
          @click="openDetail(item)"
        >
          <span class="bag-row-name">{{ item.itemName ?? '—' }}</span>
          <span class="bag-row-qty">× {{ item.quantity ?? 1 }}</span>
          <el-tag size="small" type="info">{{ dict.label('ITEM_TYPE', item.itemType) || item.itemType || '—' }}</el-tag>
          <span class="bag-row-hint">详情</span>
        </button>
      </li>
    </ul>

    <el-text v-if="equipped.length > 0" size="small" type="info" class="loose-note">
      已装备的 {{ equipped.length }} 件（{{ equipped.map((i) => i.itemName ?? i.itemId).join('、') }}）不在背包里列出：
      到「装备」页签点开看详情。
    </el-text>

    <CampaignItemDetailDrawer v-model="detailVisible" :character-item="detailRow" />
  </div>
</template>

<style scoped>
.bag-panel {
  min-height: 120px;
}
.panel-head {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 8px;
  font-weight: 600;
}
.bag-rows {
  display: flex;
  flex-direction: column;
  gap: 6px;
  margin: 0;
  padding: 0;
  list-style: none;
}
.bag-row {
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
  padding: 6px 10px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 6px;
  background: var(--el-fill-color-blank);
  color: var(--el-text-color-primary);
  font-size: 13px;
  text-align: left;
  cursor: pointer;
}
.bag-row:hover {
  border-color: var(--el-color-primary);
  background: var(--el-color-primary-light-9);
}
.bag-row-name {
  font-weight: 600;
}
.bag-row-qty {
  color: var(--el-text-color-secondary);
}
.bag-row-hint {
  margin-left: auto;
  font-size: 12px;
  color: var(--el-color-primary);
}
.loose-note {
  display: block;
  margin-top: 8px;
}
.alert {
  margin-bottom: 8px;
}
</style>
