<script setup lang="ts">
import { computed, reactive, watch } from 'vue'
import {
  GROWTH_ATTRS,
  attrsReadyOf,
  deltaTotalOf,
  growthLockedText,
  growthTestids,
  maxAttrDelta,
  type GrowthAttrKey,
  type GrowthAttrValues,
  type GrowthScope
} from './growthShared'

/**
 * 「升级与属性点」区块——**两处共用的唯一实现**（契约 **§81.6** 战役内 / **§98.1** 战役外）。
 *
 * 同一块 UI 出现在两个页面，因此**只写这一份**（§98.3 明令「禁止两份规则」）：
 * - 战役桌面「状态」页 {@link ../campaign/CampaignStatePanel.vue}（`mode="campaign"`，
 *   端点 `POST /api/campaigns/{id}/characters/{ccid}/level-up|attributes`）；
 * - 「我的角色卡」详情页 {@link ../../views/character/MyCharacterDetailView.vue}
 *   （`mode="player"`，端点 `POST /api/characters/{id}/level-up|attributes`）。
 *
 * 分工（刻意）：本组件**只管 UI 与输入校验**（五项顺序、单项 max、合计、按钮禁用、文案），
 * 不做 HTTP——两个端点的路径参数不同、成功后的刷新方式也不同（战役页重拉 `/board`、
 * 详情页就地刷新本页数值），所以请求与提示留给调用方，组件只 `emit` 两个动作。
 *
 * 事实口径由调用方以 props 传入（**组件不在前端重算规则**）：
 * - 属性上限 `attrCap` = 等级 × 10（后端唯一实现，五项共用）；
 * - 未分配属性点 `attrPoint`；
 * - 升级按钮是否可点 `levelUpEnabled`（战役内来自两条「可升级」标记；战役外没有该标记，
 *   恒可点、由后端 `40958` 兜底 —— 见 §98.1 判序 4）。
 */

const props = withDefaults(
  defineProps<{
    /** `campaign` = 战役桌面（§81）；`player` = 玩家卡详情页（§98.1）。决定 testid 前缀。 */
    mode: GrowthScope
    /** 区块标题（两页文案一致，默认「升级与属性点」）。 */
    title?: string
    /**
     * 五项**基础**属性当前值（战役内 = 生效值）。
     *
     * ⚠️ 本区块**不显示等级与经验进度**：两处页面（战役桌面「角色详情」区、玩家卡详情
     * 「数值只读区」）都已经各有一份，重复显示只会让同一页出现两行一样的数字
     * （Lead 2026-11-18 裁决）。区块只回答「现在有多少点、能加到哪里」。
     */
    attrs?: GrowthAttrValues | null
    /** 未分配属性点（`null` 按 0）。 */
    attrPoint?: number | null
    /** 属性上限 = 等级 × 10（`null` = 未知，输入框只按未分配点卡）。 */
    attrCap?: number | null
    /** 「升级」按钮是否可点（默认 false：宁可少给，点不出必然失败的请求）。 */
    levelUpEnabled?: boolean
    /**
     * 这两个动作在**本页有没有可操作的目标**（默认 true）。
     *
     * 与 {@link locked} 的区别：`locked` 是「有目标但正被战役锁着」（会给提示指路），
     * `editable = false` 是「本页现在根本没有可写的卡」（例如战役状态页还没绑定角色、
     * 或调用方拿不到 `campaignId`）——那种情况只该禁用，不该弹一句会被误解的「战役中」。
     */
    editable?: boolean
    /** 战役锁（§91.9 / §98.1 第 3 条）：两个动作都禁用。 */
    locked?: boolean
    /** 战役锁的提示文案（调用方给，与页内其它入口同一句）。 */
    lockHint?: string
    /**
     * 禁用原因的**完整一句话**（可选）。给了就用它，不再走 growthLockedText——
     * 有些锁定原因不是「战役中」（例：店家查看玩家卡时成长归卡主），两种原因不能共用一句文案。
     */
    lockedText?: string
    /** 请求进行中（按钮转圈 + 禁止重复提交）。 */
    busy?: boolean
    /** 错误文案（调用方用 {@link growthShared.growthErrText} 生成后传入）。 */
    error?: string
  }>(),
  {
    title: '升级与属性点',
    attrs: null,
    attrPoint: 0,
    attrCap: null,
    levelUpEnabled: false,
    editable: true,
    locked: false,
    lockHint: '',
    lockedText: '',
    busy: false,
    error: ''
  }
)

const emit = defineEmits<{
  (e: 'level-up'): void
  (e: 'allocate', deltas: Partial<Record<GrowthAttrKey, number>>): void
}>()

const t = computed(() => growthTestids(props.mode))

/** 五项加点输入（默认 0；`el-input-number` 清空时是 `undefined`）。 */
const inputs = reactive<Record<GrowthAttrKey, number | undefined>>({
  strength: 0,
  constitution: 0,
  spirit: 0,
  agility: 0,
  charm: 0
})

/** 五项基础属性是否都已初始化（未初始化不能加点：后端 `40000`）。 */
const attrsReady = computed(() => attrsReadyOf(props.attrs))

/** 未分配属性点（展示与计算同一口径：空按 0）。 */
const attrPoint = computed(() => props.attrPoint ?? 0)

/** 单项可加的最大值 = min(未分配点, 上限 − 当前值)；上限五项共用，所以只按「这一项当前值」算。 */
function maxOf(key: GrowthAttrKey): number {
  return maxAttrDelta(props.attrs?.[key], attrPoint.value, props.attrCap)
}

/** 本次要提交的增量：只收 **≥ 1 的整数**，全空 = 不提交（按钮先禁用）。 */
const deltas = computed<Partial<Record<GrowthAttrKey, number>>>(() => {
  const out: Partial<Record<GrowthAttrKey, number>> = {}
  for (const row of GROWTH_ATTRS) {
    const value = inputs[row.key]
    if (typeof value === 'number' && Number.isInteger(value) && value > 0) {
      out[row.key] = value
    }
  }
  return out
})

/** 增量合计（至少 1 项、且不超过剩余点时才该点「确定加点」）。 */
const deltaTotal = computed(() => deltaTotalOf(inputs))

/** 「确定加点」是否可点：没有可写目标 / 未初始化 / 没有增量 / 战役中 / 请求中 都禁用。 */
const canSubmit = computed(
  () => props.editable && !props.locked && !props.busy && attrsReady.value && deltaTotal.value > 0
)

/** 「升级」是否可点：战役锁与请求中同样禁用。 */
const canLevelUp = computed(
  () => props.editable && !props.locked && !props.busy && props.levelUpEnabled
)

/**
 * 「升级」按钮禁用时的悬浮说明。
 *
 * 三种原因要分开说，否则用户对着灰按钮不知道该干什么：
 * - 战役中 → 去战役桌面「状态」页（§91.9 / §98.1 第 3 条）；
 * - **经验不足**（`levelUpEnabled === false`，即 `roleLevelUpAvailable === false`）→ 后端会回 `40958`，
 *   界面先置灰，不让点出一个必然失败的请求；
 * - 请求中 → 不给额外提示（按钮自己在转圈）。
 */
/** 「战役中」的唯一一句话（与后端 40960 的错误文案同源，见 growthShared#growthLockedText）。 */
const lockedText = computed(() => props.lockedText || growthLockedText(props.lockHint))

const levelUpTitle = computed(() => {
  if (props.locked) {
    return lockedText.value
  }
  if (!props.levelUpEnabled) {
    return '经验不足：还没有达到升级门槛的等级（40958）'
  }
  return ''
})

/** 「确定加点」禁用时的悬浮说明（战役中 / 五项未初始化 / 还没填增量 三种原因分开说）。 */
const submitTitle = computed(() => {
  if (props.locked) {
    return lockedText.value
  }
  if (!attrsReady.value) {
    return '五项基础属性未初始化，不能加点（40000）'
  }
  return '先在五项里各填一个要加的点数（每项 ≥ 1 的整数，合计不超过未分配属性点）'
})

/** 数值空值按 0（与 `/board` 详情同一口径，契约 §88.2 第 2 条）。 */
function nz(value: number | null | undefined): string {
  return value === null || value === undefined ? '0' : String(value)
}

/** 「当前 / 上限」。 */
function pair(current: number | null | undefined, cap: number | null | undefined): string {
  return `${nz(current)} / ${nz(cap)}`
}

/** 清空五项输入（加点成功后 / 换角色时调用，避免把上一份输入用到下一份上）。 */
function resetInputs(): void {
  for (const row of GROWTH_ATTRS) {
    inputs[row.key] = 0
  }
}

/** 增量超过当前可加值时就地夹回（后端改口径 / 另开页面加点后，前端不能停留在非法值上）。 */
watch(
  () => [attrPoint.value, props.attrCap, props.attrs] as const,
  () => {
    for (const row of GROWTH_ATTRS) {
      const value = inputs[row.key]
      if (typeof value === 'number' && value > maxOf(row.key)) {
        inputs[row.key] = Math.min(value, maxOf(row.key))
      }
    }
  },
  { deep: true }
)

function doLevelUp(): void {
  if (!canLevelUp.value) {
    return
  }
  emit('level-up')
}

function doSubmit(): void {
  if (!canSubmit.value) {
    return
  }
  emit('allocate', { ...deltas.value })
}

defineExpose({ resetInputs })
</script>

<template>
  <div class="growth-block" :data-testid="t.root">
    <div class="group-title">{{ title }}</div>

    <!--
      只留「未分配属性点 + 属性上限 + 五项当前/上限」：等级与经验进度在本页的只读数值区已有，
      不重复（Lead 2026-11-18 裁决）。
    -->
    <el-descriptions :column="2" border size="small" class="growth-summary">
      <el-descriptions-item label="未分配属性点">
        <span :data-testid="t.attrPoint">{{ attrPoint }}</span>
      </el-descriptions-item>
      <el-descriptions-item label="属性上限（等级 × 10）">
        <span :data-testid="t.attrCap">{{ nz(attrCap) }}</span>
      </el-descriptions-item>
    </el-descriptions>

    <div class="growth-attr-grid">
      <div v-for="row in GROWTH_ATTRS" :key="row.code" class="growth-attr-cell">
        <div class="attr-label">{{ row.label }}</div>
        <div class="attr-value" :data-testid="t.value(row.code)">
          {{ pair(attrs?.[row.key], attrCap) }}
        </div>
        <el-input-number
          v-model="inputs[row.key]"
          :min="0"
          :max="maxOf(row.key)"
          :precision="0"
          :step="1"
          :disabled="locked || busy || !attrsReady"
          size="small"
          controls-position="right"
          :data-testid="t.input(row.key)"
        />
      </div>
    </div>

    <div class="growth-actions">
      <el-button
        type="primary"
        :loading="busy"
        :disabled="!canLevelUp"
        :title="levelUpTitle"
        :data-testid="t.levelUp"
        @click="doLevelUp"
      >
        升级
      </el-button>
      <el-button
        type="primary"
        plain
        :loading="busy"
        :disabled="!canSubmit"
        :title="canSubmit ? '' : submitTitle"
        :data-testid="t.submit"
        @click="doSubmit"
      >
        确定加点
      </el-button>
    </div>

    <el-alert
      v-if="error"
      :title="error"
      type="warning"
      :closable="false"
      class="alert"
      :data-testid="t.error"
    />

    <el-text
      v-if="locked"
      size="small"
      type="warning"
      class="growth-note"
      :data-testid="t.locked"
    >
      {{ lockedText }}
    </el-text>
    <el-text
      v-else-if="attrs && !attrsReady"
      size="small"
      type="info"
      class="growth-note"
      :data-testid="t.note"
    >
      这张角色卡五项基础属性未初始化，不能加点。
    </el-text>
    <el-text v-else size="small" type="info" class="growth-note" :data-testid="t.note">
      每升 1 级 +5 点未分配属性点；加点受「等级 × 10」上限约束；只增不减。
      经验达门槛后可手动升级（不再自动升级）。
    </el-text>
  </div>
</template>

<style scoped>
.growth-block {
  margin-bottom: 10px;
}
/* 区块标题与状态页其它分组标题同款（grep .group-title：契约 §60.1 的角色详情 / 天赋技能分组） */
.group-title {
  font-weight: 600;
  font-size: 13px;
  color: var(--el-text-color-primary);
  margin-bottom: 6px;
}
.growth-summary {
  margin-top: 4px;
}
.growth-attr-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(140px, 1fr));
  gap: 8px;
  margin-top: 8px;
}
.growth-attr-cell {
  padding: 6px 8px;
  background: var(--el-fill-color-light);
  border-radius: 6px;
}
.attr-label {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
.attr-value {
  font-size: 13px;
  color: var(--el-text-color-primary);
  margin-bottom: 4px;
}
.growth-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 10px;
}
.growth-note {
  display: block;
  margin-top: 8px;
}
.alert {
  margin-top: 10px;
}
</style>
