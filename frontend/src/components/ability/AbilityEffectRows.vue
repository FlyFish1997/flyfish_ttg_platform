<script setup lang="ts">
import { computed } from 'vue'
import { dict } from '../../stores/dict'
import type { EffectFormRow } from './abilityShared'

/**
 * 「数值效果」行编辑器（契约 **§36.3 / §36.4**）：技能表单与天赋表单**共用**。
 *
 * 效果写 `T_ATTR_VALUE`（`owner_type = SKILL / TALENT`，属性取字典 `CHAR_ATTR`，整数、**可负**），
 * 本批**只存不算**（§36.6 效力边界③）。两页的行增删逻辑完全一样，只有 `data-testid` 前缀不同，
 * 所以抽成一个组件、由调用方传 `prefix`——复制一份就等于以后两处各改一遍。
 *
 * 组件只负责编辑 `rows` 数组本身（原地增删），**不做校验**：校验要跨行（同一属性不能重复），
 * 放在 `abilityShared.validateEffects` 里由页面在提交前统一调。
 */
const props = defineProps<{
  /** 效果行数组（`reactive` 里的数组，组件**原地**增删，不回写新数组）。 */
  rows: EffectFormRow[]
  /** `data-testid` 前缀：`skill-effect` / `talent-effect`（沿用既有冒烟判据名）。 */
  prefix: string
}>()

/** 字典 `CHAR_ATTR` 的启用码值（约定 6：枚举中文一律走字典）。 */
const attrItems = computed(() => dict.items('CHAR_ATTR'))

function add(): void {
  props.rows.push({ attrCode: '', numValue: undefined })
}

function remove(index: number): void {
  props.rows.splice(index, 1)
}
</script>

<template>
  <div class="effects">
    <div v-for="(effect, index) in rows" :key="index" class="effect-row">
      <el-select
        v-model="effect.attrCode"
        placeholder="属性（CHAR_ATTR）"
        class="effect-attr"
        :data-testid="`${prefix}-attr`"
      >
        <el-option v-for="o in attrItems" :key="o.itemCode" :label="o.itemLabel" :value="o.itemCode" />
      </el-select>
      <el-input-number
        v-model="effect.numValue"
        :step="1"
        :precision="0"
        placeholder="数值（可负）"
        :data-testid="`${prefix}-value`"
      />
      <el-button link type="danger" :data-testid="`${prefix}-remove`" @click="remove(index)">删掉</el-button>
    </div>
    <el-button :data-testid="`${prefix}-add`" @click="add">添加一条效果</el-button>
  </div>
</template>

<style scoped>
.effects {
  display: flex;
  flex-direction: column;
  gap: 8px;
  width: 100%;
}
.effect-row {
  display: flex;
  align-items: center;
  gap: 8px;
}
.effect-attr {
  width: 160px;
}
</style>
