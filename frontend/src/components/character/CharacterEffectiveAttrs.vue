<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { characterApi } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { dict } from '../../stores/dict'
import type { EffectiveAttrModifierView, EffectiveAttrsView } from '../../api/types'

/**
 * 角色卡**有效属性**展示（`docs/接口契约.md` **§40.3 / §40.6**；
 *  加**角色状态 STATE**）。
 *
 * 同一个组件挂两处（与 `CharacterItemsPanel` / `CharacterAbilitiesPanel` 同一套复用口径）：
 * - **NPC 详情页**（卡主 = 店家）；
 * - **「我的角色卡」详情抽屉**（卡主 = 玩家）。
 *
 * 口径照抄契约，不在这里另算：
 * 1. **有效属性 = 基础五项 ＋ 天赋（`EFFECTIVE` 行）＋ 已装配被动技能 ＋ 已装备物品 ＋ 生效中的角色状态**
 *    （各来源**累加、不受属性上限约束**，§40.4 第 1–5 条 / §41.4 第 2 条）；**主动技能装配不并入**，
 *    **不含本场战斗增益**（增益只在战斗公式里，§40.4 第 6/7 条）；
 * 2. `base` / `effective` / `modifiers` **全部由后端算**（`GET /api/characters/{id}/effective-attrs`），
 *    本组件只显示；加成本列 = `effective − base`，不再自己求和（两处算就是两个真源）；
 * 3. 天赋 / 技能行状态变化、物品卸下、角色状态到期后**重新拉取**即变（后端无缓存）；
 *    本组件自带「刷新」按钮，调用方也可用 `ref` 调 `reload()`（例如面板操作成功后，§40.6 / §41.6）；
 * 4. `sourceType` = 契约冻结的 `TALENT / SKILL / ITEM / STATE`——**字典里没有这个联合枚举类型**
 *    （`BATTLE_BUFF_SOURCE` 只有 SKILL / ITEM，不能拿它套天赋 / 状态），所以中文标注用本文件的局部映射；
 *    **`remainingRounds` 仅 `STATE` 行非空**，界面显示「（剩余 N 回合）」；到期（`EXPIRED` / 0 回合）
 *    后端不再返回该行，所以刷新后自然从明细与加成里消失（§41.4 第 7 条）。属性名走字典 `CHAR_ATTR`。
 */

const props = defineProps<{
  characterId: string
  /**
   * `true` = **不渲染「基础 / 加成 / 有效」三列表格**，只保留「属性来源」明细。
   *
   * 为什么需要：2026-11-13 用户拍板——角色详情的五维格直接显示有效值（`4（3+1）`），
   * 那张表就与五维格完全重复；来源明细仍要留着（看是哪条天赋 / 技能 / 物品 / 状态加的）。
   */
  hideTable?: boolean
}>()

/**
 * 每次读到（或读不到）有效属性都通知调用方：页面用它给五维格算 `4（3+1）`。
 *
 * 不在页面另外再拉一遍同一端点——同一个数字两个请求，早晚有一个先返回、显示不一致。
 */
const emit = defineEmits<{ loaded: [EffectiveAttrsView | null] }>()

/** 五项属性的字段名（`T_CHARACTER` 列名 = `EffectiveAttrsView.base` 的键）与字典码值。 */
const ATTRS = [
  { key: 'strength', code: 'STRENGTH' },
  { key: 'constitution', code: 'CONSTITUTION' },
  { key: 'spirit', code: 'SPIRIT' },
  { key: 'agility', code: 'AGILITY' },
  { key: 'charm', code: 'CHARM' }
] as const

type AttrKey = (typeof ATTRS)[number]['key']

/** 字段名键（`strength` … `charm`）——`EffectiveAttrsView.base` / `.effective` 的键。 */
type AttrValues = EffectiveAttrsView['base' | 'effective']

function valueOf(values: AttrValues | undefined, key: AttrKey): number {
  return values?.[key] ?? 0
}

/**
 * `sourceType` 的中文标注（契约 §40.3 / §41.3 冻结的四个码值）。
 *
 * 字典里**没有**这个联合枚举类型（`BATTLE_BUFF_SOURCE` 只有技能 / 物品两类，缺天赋 / 状态），
 * 所以这里做局部映射；拿不到就回退码值本身，不猜。
 */
const SOURCE_TYPE_LABELS: Record<string, string> = {
  TALENT: '天赋',
  SKILL: '技能',
  ITEM: '物品',
  /** （§41.4）：跨战斗的**角色状态**（战斗外施放技能产生；含剩余回合）。 */
  STATE: '状态'
}

const loading = ref(false)
const errorText = ref('')
const data = ref<EffectiveAttrsView | null>(null)

function attrLabel(code: string): string {
  return dict.label('CHAR_ATTR', code) || code
}

function sourceTypeLabel(sourceType: string): string {
  return SOURCE_TYPE_LABELS[sourceType] ?? sourceType
}

/** 整数格式化：`+2` / `-1` / `0`（来源修正与加成本列同一写法）。 */
function signed(value: number): string {
  return value > 0 ? `+${value}` : String(value)
}

/** 五项一行：基础 / 加成（= 有效 − 基础）/ 有效。 */
const attrRows = computed(() =>
  ATTRS.map((attr) => {
    const base = valueOf(data.value?.base, attr.key)
    const effective = valueOf(data.value?.effective, attr.key)
    return {
      key: attr.key,
      code: attr.code,
      label: attrLabel(attr.code),
      base,
      bonus: effective - base,
      effective
    }
  })
)

const modifiers = computed<EffectiveAttrModifierView[]>(() => data.value?.modifiers ?? [])

async function load(): Promise<void> {
  if (!props.characterId) {
    data.value = null
    emit('loaded', null)
    return
  }
  loading.value = true
  errorText.value = ''
  try {
    data.value = await characterApi.effectiveAttrs(props.characterId)
    emit('loaded', data.value)
  } catch (e) {
    data.value = null
    emit('loaded', null)
    errorText.value =
      e instanceof ApiError
        ? `${e.message}（错误码 ${e.code}）`
        : e instanceof Error
          ? e.message
          : '读取有效属性失败，请稍后再试'
  } finally {
    loading.value = false
  }
}

/** 供调用方在「授予 / 禁用天赋、装配 / 拆下技能、装备 / 卸下物品」成功后重新拉取（§40.6）。 */
async function reload(): Promise<void> {
  await load()
}

// 同一张卡不重复拉；换卡（例如详情抽屉换行）必须重拉，否则显示上一张卡的有效属性。
watch(
  () => props.characterId,
  () => {
    void load()
  }
)

onMounted(() => {
  void dict.load()
  void load()
})

defineExpose({ reload })
</script>

<template>
  <div class="effective" data-testid="effective-attrs">
    <div class="head">
      <!-- 五维格已直接显示有效值（`4（3+1）`），表格删掉后这一块只剩来源明细 -->
      <span class="title">{{ hideTable ? '属性来源' : '有效属性（基础 + 加成）' }}</span>
      <el-button size="small" :loading="loading" data-testid="effective-attrs-refresh" @click="reload">
        刷新
      </el-button>
    </div>

    <el-alert
      v-if="errorText"
      :title="errorText"
      type="error"
      :closable="false"
      data-testid="effective-attrs-error"
    />

    <template v-else>
      <el-table
        v-if="!hideTable"
        v-loading="loading"
        :data="attrRows"
        border
        size="small"
        data-testid="effective-attr-table"
      >
        <el-table-column label="属性" width="90">
          <template #default="{ row }">{{ row.label }}</template>
        </el-table-column>
        <el-table-column label="基础" width="80">
          <template #default="{ row }">
            <span :data-testid="`effective-attr-base-${row.key}`">{{ row.base }}</span>
          </template>
        </el-table-column>
        <el-table-column label="加成" width="90">
          <template #default="{ row }">
            <span :data-testid="`effective-attr-bonus-${row.key}`">{{ signed(row.bonus) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="有效" width="90">
          <template #default="{ row }">
            <b :data-testid="`effective-attr-${row.key}`">{{ row.effective }}</b>
          </template>
        </el-table-column>
      </el-table>

      <div v-if="!hideTable" class="sub-title">属性来源</div>
      <el-table
        v-if="modifiers.length > 0"
        :data="modifiers"
        border
        size="small"
        data-testid="effective-modifier-table"
      >
        <el-table-column label="类别" width="90">
          <template #default="{ row }">
            <el-tag
              size="small"
              :type="row.sourceType === 'STATE' ? 'warning' : 'info'"
              data-testid="effective-modifier-type"
            >
              {{ sourceTypeLabel(row.sourceType) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="来源" min-width="210">
          <template #default="{ row }">
            <span data-testid="effective-modifier-source">{{ row.sourceName || row.sourceId }}</span>
            <!-- 批次 34（§41.3 / §41.6）：状态来源显示「（剩余 N 回合）」；其它来源 remainingRounds = null -->
            <el-text
              v-if="row.remainingRounds !== null && row.remainingRounds !== undefined"
              size="small"
              type="warning"
              class="rounds"
              data-testid="effective-modifier-rounds"
            >
              （剩余 {{ row.remainingRounds }} 回合）
            </el-text>
          </template>
        </el-table-column>
        <el-table-column label="属性" width="90">
          <template #default="{ row }">
            <span data-testid="effective-modifier-attr">{{ attrLabel(row.attrCode) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="加成" width="90">
          <template #default="{ row }">
            <span data-testid="effective-modifier-value">{{ signed(row.value) }}</span>
          </template>
        </el-table-column>
      </el-table>
      <el-text v-else size="small" type="info" data-testid="effective-modifier-empty">无额外加成</el-text>

      <el-text size="small" type="info" class="note">
        有效属性 = 基础五项 + 天赋（生效行）+ 已装配的<b>被动</b>技能 + 已装备物品 + <b>生效中的角色状态</b>；
        不受属性上限约束。主动技能装配不并入（战斗内施放走战斗增益），<b>本场战斗的临时增益不计入这里</b>。
        角色状态由**战斗外施放技能**产生（跨战斗生效，只在<b>战役回合</b>推进时递减（有没有战斗一个样）；显示「剩余 N 回合」，到期后消失）。
      </el-text>
    </template>
  </div>
</template>

<style scoped>
.effective {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
.title {
  font-weight: 600;
}
.sub-title {
  margin-top: 4px;
  font-weight: 600;
  font-size: 13px;
  color: var(--el-text-color-regular);
}
.note {
  display: block;
  margin-top: 4px;
}
.rounds {
  margin-left: 4px;
  white-space: nowrap;
}
</style>
