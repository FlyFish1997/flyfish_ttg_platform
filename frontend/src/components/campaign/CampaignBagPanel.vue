<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ApiError } from '../../api/client'
import { characterItemApi } from '../../api/endpoints'
import type { CharacterItemView } from '../../api/types'
import { dict } from '../../stores/dict'

/**
 * 当前行动者的**背包**面板（批次 51 / 契约 §56.3 第 3 块）。
 *
 * 数据源：`GET /api/characters/{characterId}/items`（角色持有列表 + 汇总）——
 * 与 NPC 详情页、玩家「我的角色卡」用的是**同一个端点**，这里只做只读展示。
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
}>()

const rows = ref<CharacterItemView[]>([])
const loading = ref(false)
const errorText = ref('')

/** 已装备的（`equipSlot` 非空）与散放的（`equipSlot` 为空）分开列——界面读起来更顺。 */
const equipped = computed(() => rows.value.filter((r) => !!r.equipSlot))
const loose = computed(() => rows.value.filter((r) => !r.equipSlot))

const slotLabel = (slot: string | null): string =>
  slot ? dict.label('EQUIP_SLOT', slot) || slot : '散放'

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
      <el-text size="small" type="info">
        {{ characterName ?? '—' }} · 已装备 {{ equipped.length }} · 散放 {{ loose.length }}
      </el-text>
      <el-button link type="primary" data-testid="board-bag-refresh" @click="load">刷新</el-button>
    </div>

    <el-alert v-if="errorText" :title="errorText" type="warning" :closable="false" class="alert" />

    <el-empty v-if="!errorText && rows.length === 0 && !loading" description="这个人身上没有物品" :image-size="60" />

    <template v-else>
      <div v-if="equipped.length > 0" class="bag-group">
        <div class="group-title">已装备</div>
        <div class="bag-items">
          <el-tag
            v-for="item in equipped"
            :key="item.characterItemId"
            size="small"
            type="primary"
            :title="item.itemName ?? ''"
          >
            {{ slotLabel(item.equipSlot) }}：{{ item.itemName ?? '—' }}
          </el-tag>
        </div>
      </div>

      <div v-if="loose.length > 0" class="bag-group">
        <div class="group-title">散放（未装备）</div>
        <div class="bag-items">
          <el-tag
            v-for="item in loose"
            :key="item.characterItemId"
            size="small"
            type="info"
            :title="item.itemName ?? ''"
          >
            {{ item.itemName ?? '—' }} × {{ item.quantity }}
          </el-tag>
        </div>
      </div>
    </template>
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
.group-title {
  margin: 6px 0 4px;
  font-size: 12px;
  color: #64748b;
}
.bag-items {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
.alert {
  margin-bottom: 8px;
}
</style>
