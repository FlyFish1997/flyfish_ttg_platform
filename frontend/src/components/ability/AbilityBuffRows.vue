<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { buffApi } from '../../api/endpoints'
import { dict } from '../../stores/dict'
import type { BuffView } from '../../api/types'
import { categoryLabelOf } from '../../views/buff/buffShared'
import {
  blankBuffRow,
  BUFF_TARGET_SELF,
  BUFF_TARGET_USE,
  BUFF_TIMING_USE,
  MAX_BUFF_ROWS,
  type BuffFormRow
} from './abilityShared'

/**
 * 「增减益」行编辑器（契约 **§78.2**，批次 81 / D102）：技能表单与物品表单**共用**。
 *
 * 一行 = 增减益定义 + 作用回合数 + 作用对象（物品再加作用时点）。口径照抄契约，别在组件里另解释：
 * 1. **增减益下拉只列启用项**（`buffApi.list()` 只回 `status = ENABLED`）；编辑**已停用定义**的旧行时
 *    **保留原值**并把选项文案标成「…（已停用）」（不静默清空用户的既有配置；保存时后端会按
 *    「定义启用」校验回 `40000`，那是契约 §78.2 校验第 4 条的口径）。
 * 2. **作用回合数 1~99**，空 = 取增减益定义的默认回合（§78.2 校验第 6 条）。
 *    **被动技能**的行恒为**无限回合**（§78.2 校验第 7 条）：显示「无限」标签，**不给输入框**
 *    （不用 `:disabled`——本仓库 `el-input-number` 只在挂载时写 `aria-disabled`，disabled → enabled
 *    会让 ARIA 停在旧值，见 SkillListView「消耗数量」的注释）。
 * 3. **作用对象**：技能 = 自身 / 被施放对象（字典 `SKILL_BUFF_TARGET`）；
 *    物品 = 自身 / 被使用对象（字典 `ITEM_BUFF_TARGET`）。
 * 4. **物品作用时点**（字典 `ITEM_BUFF_TIMING`：持有 / 使用）：作用对象 = **被使用对象时锁定「使用」**
 *    （§78.2 校验第 9 条：无第二个时点）。
 * 5. **行 key 用稳定 key 不用 index**：删行后 Vue 不会把下一行的输入串到上一行文本框里。
 *
 * 组件只负责编辑 `rows` 数组本身（`reactive` 里的数组，**原地**增删）与「被使用对象 → 锁定时点」
 * 这种行内联动，**不做跨行校验**：行数上限 / 重复行 / 被动只允许自身 / 非消耗品不能有「使用」行
 * 都在 `abilityShared.validateBuffRows` 里由页面提交前统一调（两页一份实现）。
 */
const props = withDefaults(
  defineProps<{
    /** 增减益行数组（`reactive` 里的数组，组件**原地**增删）。行必须有稳定 `key`。 */
    rows: BuffFormRow[]
    /** `data-testid` 前缀：`skill-buff` / `item-buff`（与两页既有命名一致）。 */
    prefix: string
    /** `skill` = 技能（作用对象：自身 / 被施放对象）；`item` = 物品（另加作用时点）。 */
    kind: 'skill' | 'item'
    /** 技能类型 = `PASSIVE`：所有行恒「无限回合」、作用对象只允许自身（§78.2 校验第 7 条）。 */
    passive?: boolean
    /** 物品类型 = `CONSUMABLE`：只有消耗品能配「作用时点 = 使用」的行（§78.2 校验第 10 条）。 */
    consumable?: boolean
  }>(),
  { passive: false, consumable: true }
)

/** 启用中的增减益定义（下拉数据源）。 */
const buffOptions = ref<BuffView[]>([])
const loading = ref(false)
const loadError = ref('')

async function loadBuffs(): Promise<void> {
  loading.value = true
  loadError.value = ''
  try {
    buffOptions.value = (await buffApi.list()) ?? []
  } catch {
    // 下拉失败不阻塞表单：用户仍可编辑既有行；新行选不到定义时保存会被后端 40000 兜住
    buffOptions.value = []
    loadError.value = '增减益定义加载失败：下拉暂时为空（刷新页面或稍后重试）'
  } finally {
    loading.value = false
  }
}

onMounted(() => {
  void dict.load()
  void loadBuffs()
})

/** 作用对象下拉（字典：技能 `SKILL_BUFF_TARGET` / 物品 `ITEM_BUFF_TARGET`）。 */
const targetItems = computed(() => dict.items(props.kind === 'skill' ? 'SKILL_BUFF_TARGET' : 'ITEM_BUFF_TARGET'))
/** 物品作用时点下拉（字典 `ITEM_BUFF_TIMING`；技能行不渲染）。 */
const timingItems = computed(() => dict.items('ITEM_BUFF_TIMING'))

/** 被动技能 = 无限回合（整张表单都是被动时，每一行都显示「无限」）。 */
const infinite = computed(() => props.kind === 'skill' && props.passive)

/** 启用定义的 id 集合（判断某行是不是「已停用 / 不可见」的旧值）。 */
const enabledIds = computed(() => new Set(buffOptions.value.map((b) => b.buffId)))

/** 该行是不是编辑回显出来的、当前不可选的增减益（停用或已不在可见范围）。 */
function isStaleBuff(row: BuffFormRow): boolean {
  return row.buffId !== '' && !enabledIds.value.has(row.buffId)
}

/**
 * 某一行的下拉选项：启用项 + （该行专用的）停用旧值。
 *
 * 停用旧值只加在**它自己那一行**，不污染其它行的下拉；文案标「已停用」让用户知道为什么保存会失败，
 * 也让自己能原样保留不动。
 */
function buffOptionsOf(row: BuffFormRow): { value: string; label: string; disabled: boolean }[] {
  const list = buffOptions.value.map((b) => ({
    value: b.buffId,
    label: `${b.buffName}（${categoryLabelOf(b.buffCategory)}）`,
    disabled: false
  }))
  if (isStaleBuff(row) && !list.some((o) => o.value === row.buffId)) {
    list.push({ value: row.buffId, label: `${row.buffName || row.buffId}（已停用）`, disabled: false })
  }
  return list
}

/** 作用对象变化：物品的「被使用对象」→ 作用时点锁定「使用」（§78.2 校验第 9 条）。 */
function onTargetChange(row: BuffFormRow): void {
  if (props.kind === 'item' && row.targetType === BUFF_TARGET_USE) {
    row.timingType = BUFF_TIMING_USE
  }
}

/** 作用时点是否被锁定（物品 + 被使用对象 → 恒「使用」）。 */
function timingLocked(row: BuffFormRow): boolean {
  return props.kind === 'item' && row.targetType === BUFF_TARGET_USE
}

/** 选中增减益时带出定义名（编辑回显与「已停用」判断都要它）。 */
function onBuffChange(row: BuffFormRow): void {
  const matched = buffOptions.value.find((b) => b.buffId === row.buffId)
  row.buffName = matched?.buffName ?? ''
}

function add(): void {
  if (props.rows.length >= MAX_BUFF_ROWS) {
    return
  }
  props.rows.push(blankBuffRow(props.kind))
}

function remove(index: number): void {
  props.rows.splice(index, 1)
}
</script>

<template>
  <div class="buff-rows">
    <el-text v-if="loadError" size="small" type="warning" class="load-error" :data-testid="`${prefix}-load-error`">
      {{ loadError }}
    </el-text>

    <div v-for="(row, index) in rows" :key="row.key" class="buff-row" :data-testid="`${prefix}-row`">
      <el-select
        v-model="row.buffId"
        filterable
        placeholder="加减益（只列启用项）"
        class="buff-select"
        :data-testid="`${prefix}-select`"
        @change="onBuffChange(row)"
      >
        <el-option
          v-for="o in buffOptionsOf(row)"
          :key="o.value"
          :label="o.label"
          :value="o.value"
          :disabled="o.disabled"
        />
      </el-select>

      <!-- 被动技能 = 无限回合：只显示标签，不给输入框（§78.2 校验第 7 条；避免 el-input-number 的 ARIA 坑） -->
      <el-tag
        v-if="infinite"
        size="small"
        type="info"
        effect="plain"
        class="buff-rounds-infinite"
        :data-testid="`${prefix}-infinite`"
      >
        无限
      </el-tag>
      <el-input-number
        v-else
        v-model="row.durationRounds"
        :min="1"
        :max="99"
        :step="1"
        :precision="0"
        placeholder="空 = 定义默认"
        class="buff-rounds"
        :data-testid="`${prefix}-rounds`"
      />

      <el-select
        v-model="row.targetType"
        placeholder="作用对象"
        class="buff-target"
        :data-testid="`${prefix}-target`"
        @change="onTargetChange(row)"
      >
        <el-option
          v-for="o in targetItems"
          :key="o.itemCode"
          :label="o.itemLabel"
          :value="o.itemCode"
          :disabled="passive && o.itemCode !== BUFF_TARGET_SELF"
        />
      </el-select>

      <!-- 物品作用时点（持有 / 使用）：作用对象 = 被使用对象时锁定「使用」（§78.2 校验第 9 条） -->
      <el-select
        v-if="kind === 'item'"
        v-model="row.timingType"
        placeholder="作用时点"
        class="buff-timing"
        :disabled="timingLocked(row)"
        :data-testid="`${prefix}-timing`"
      >
        <el-option
          v-for="o in timingItems"
          :key="o.itemCode"
          :label="o.itemLabel"
          :value="o.itemCode"
          :disabled="!consumable && o.itemCode === BUFF_TIMING_USE"
        />
      </el-select>

      <el-button link type="danger" :data-testid="`${prefix}-remove`" @click="remove(index)">删掉</el-button>
    </div>

    <el-button :disabled="rows.length >= MAX_BUFF_ROWS" :data-testid="`${prefix}-add`" @click="add">
      添加一条增减益
    </el-button>
    <el-text size="small" type="info" class="tip">
      最多 {{ MAX_BUFF_ROWS }} 条；同一增减益 + 同一作用对象{{ kind === 'item' ? ' + 同一作用时点' : '' }}
      只能配一行。生效时点是战役内的事（业务规则 §35）：被动技能 / 持有物品在**战役回合开始**挂载，
      施放 / 使用时按作用对象挂载（对自身行立即结算一次）。
    </el-text>
  </div>
</template>

<style scoped>
.buff-rows {
  display: flex;
  flex-direction: column;
  gap: 8px;
  width: 100%;
}
.buff-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.buff-select {
  width: 200px;
}
.buff-rounds {
  width: 130px;
}
.buff-target {
  width: 140px;
}
.buff-timing {
  width: 120px;
}
.buff-rounds-infinite {
  width: 64px;
  justify-content: center;
}
.load-error {
  display: block;
}
.tip {
  display: block;
  line-height: 1.6;
}
</style>
