<script setup lang="ts">
/**
 * 战役桌面右侧的**两张并列短框**（行动记录 / 对话记录）。
 *
 * ## 为什么是两张独立短框，而不是一个「日志」大抽屉
 *
 * 行动记录是**已经发生的事实**（谁做了什么、结算出什么），对话记录是**正在说的话**。
 * 两者节奏不同：行动记录往往越积越长，对话记录可能一句话都没有。合在同一个抽屉里，
 * 只要其中一类不活跃，另一类也会被一起盖住。拆成两张卡、各自记自己的开合状态，
 * 用户就能只留自己关心的那一条，另一条收起成一行标题。
 *
 * ## 纯展示口径
 *
 * 不发请求、不读 store、不 import api：本组件只做「标题行 + 条数 + 开合」，
 * 列表内容（插槽）由父组件决定怎么渲染、数据从哪来。
 *
 * ## 开合口径
 *
 * 1. **整行标题都能点**（不是只能点右边那个「展开 / 收起」四个字）——
 *    右侧文字只是状态提示，不是唯一热区；把小按钮做成热区是常见的误点来源；
 * 2. 收起时**只留标题行**，正文连同插槽一起卸载（不是 display:none），
 *    长列表不会在收起状态下继续占内存 / 继续被内部组件渲染；
 * 3. 展开后正文区 `max-height: 40vh` + 纵向滚动，长记录不会把右侧栏撑到滚不动。
 */
const props = defineProps<{
  /** 行动记录条数（收起时也要能看到「有几条」，否则用户没有理由展开）。 */
  actionCount: number
  /** 对话记录条数。 */
  dialogueCount: number
  /** 行动记录是否展开（受控）。 */
  actionOpen: boolean
  /** 对话记录是否展开（受控）。 */
  dialogueOpen: boolean
}>()

const emit = defineEmits<{
  (e: 'update:actionOpen', v: boolean): void
  (e: 'update:dialogueOpen', v: boolean): void
}>()

/** 点整条标题行：只翻转自己这张卡，另一张卡的状态不受影响。 */
function toggleAction(): void {
  emit('update:actionOpen', !props.actionOpen)
}

function toggleDialogue(): void {
  emit('update:dialogueOpen', !props.dialogueOpen)
}
</script>

<template>
  <div class="log-dock" data-testid="v2-log-dock">
    <!-- 卡一：行动记录 -->
    <section class="log-box" data-testid="v2-log-box-action">
      <button
        type="button"
        class="log-head"
        data-testid="v2-log-toggle-action"
        :aria-expanded="actionOpen"
        @click="toggleAction"
      >
        <span class="head-name">行动记录</span>
        <span class="head-count" data-testid="v2-action-count">{{ actionCount }} 条</span>
        <span class="head-toggle">{{ actionOpen ? '收起' : '展开' }}</span>
      </button>
      <div v-if="actionOpen" class="log-body" data-testid="v2-log-body-action">
        <slot name="action" />
      </div>
    </section>

    <!-- 卡二：对话记录 -->
    <section class="log-box" data-testid="v2-log-box-dialogue">
      <button
        type="button"
        class="log-head"
        data-testid="v2-log-toggle-dialogue"
        :aria-expanded="dialogueOpen"
        @click="toggleDialogue"
      >
        <span class="head-name">对话记录</span>
        <span class="head-count" data-testid="v2-dialogue-count">{{ dialogueCount }} 条</span>
        <span class="head-toggle">{{ dialogueOpen ? '收起' : '展开' }}</span>
      </button>
      <div v-if="dialogueOpen" class="log-body" data-testid="v2-log-body-dialogue">
        <slot name="dialogue" />
      </div>
    </section>
  </div>
</template>

<style scoped>
.log-dock {
  display: flex;
  flex-direction: column;
  gap: 8px;
  width: 100%;
  min-width: 0;
}

.log-box {
  display: flex;
  flex-direction: column;
  border-radius: 10px;
  overflow: hidden;
  background: var(--el-bg-color);
  border: 1px solid var(--el-border-color-lighter);
  box-shadow: 0 2px 8px rgba(0, 0, 0, 0.06);
}

/* 标题行本身就是按钮：整行可点，高度统一，键盘可达。 */
.log-head {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  padding: 7px 10px;
  border: 0;
  background: var(--el-fill-color-light);
  color: inherit;
  font: inherit;
  text-align: left;
  cursor: pointer;
  appearance: none;
}

.log-head:hover {
  background: var(--el-fill-color);
}

.log-head:focus-visible {
  outline: 2px solid var(--el-color-primary);
  outline-offset: -2px;
}

.head-name {
  font-size: 13px;
  font-weight: 600;
  color: var(--el-text-color-primary);
  white-space: nowrap;
}

/* 条数：等宽数字，收起时也能一眼数出来 */
.head-count {
  font-size: 12px;
  font-variant-numeric: tabular-nums;
  color: var(--el-text-color-secondary);
}

.head-toggle {
  margin-left: auto;
  flex: 0 0 auto;
  font-size: 12px;
  color: var(--el-color-primary);
  white-space: nowrap;
}

/* 正文：与标题行一条分隔线分开；自身滚动，长记录不撑破右侧栏。 */
.log-body {
  border-top: 1px solid var(--el-border-color-lighter);
  max-height: 40vh;
  overflow-y: auto;
  overscroll-behavior: contain;
  padding: 8px 10px;
}
</style>
