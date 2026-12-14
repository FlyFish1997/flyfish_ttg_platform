<script setup lang="ts">
/**
 * 战役桌面的**主持人面板**（新版桌面 / 截图七样式：左侧竖排分区、悬浮可拖动）。
 *
 * ## 为什么单独抽一个组件
 *
 * 「主持人能把这一桌推进到哪一步」是**独立于玩家行动面板**的一组动作：开桌、暂停、
 * 结算、推进回合、投放线索…… 它不该混进玩家看的那排页签里，也不该和地图抢固定位置，
 * 所以做成一块可拖动的浮板：位置由父组件持有（x / y 受控），组件只负责「拖」与「点」。
 *
 * ## 纯展示口径
 *
 * 不发请求、不读 store、不 import api。items 由父组件按当前权限与局面算好后传进来，
 * 点哪一项只往上抛 `action(key)`，真正调用哪个端点在页面里。
 *
 * ## 拖拽口径（为什么用 pointer 而不是 mouse）
 *
 * pointer 事件把鼠标 / 触屏 / 手写笔统一成一套，桌面平板都能拖。三个要点：
 *
 * 1. 只有**头部**是把手（data-testid=v2-host-drag），主体里的按钮不能被误拖；
 * 2. 移动中调用 `event.preventDefault()`：不阻断默认行为时，触屏会先滚动页面、
 *    桌面会先开始选中文字，面板跟不上指针（表现成「拖一下跳一下」）；
 * 3. 坐标**必须夹在视口内**：x ∈ [0, innerWidth - 面板宽]、y ∈ [0, innerHeight - 头部高]。
 *    面板宽/头部高用 offsetWidth / offsetHeight 实测（不是写死常量），
 *    否则一旦按钮文案变长、字号跟随系统放大，夹取就会算错，面板会被拖出屏幕再也拉不回来。
 *    实测值在 pointerdown 时取一次快照，避免每帧读布局触发重排。
 *
 * ## 默认插槽
 *
 * items 按钮列表**之后**留了一个默认插槽，给页面放自己的额外区块（例如「视野共享列表」）：
 * 那块内容的数据与交互都在页面侧，形态也和这里的整行按钮不一样，硬塞进 items 只会让
 * items 的契约越来越胖。放在 items 之后，是因为「先推进一步、再看视野共享给谁」是主持人
 * 真实的使用顺序。
 *
 * ## 空列表
 *
 * items 为空时**照常显示面板**（只剩下标题行 + 插槽内容）：面板在不在本身就是「这一桌有没有
 * 主持人权限」的信号，闪一下消失比空着更让人困惑。
 */
import { onBeforeUnmount, ref } from 'vue'

type HostItemType = 'default' | 'primary' | 'success' | 'warning' | 'danger'

interface HostPanelItem {
  /** 稳定 key：作为动作标识向上抛，同时拼进 data-testid。 */
  key: string
  /** 整行按钮文案。 */
  label: string
  /** el-button 的 type；缺省 default。 */
  type?: HostItemType
  /** 置灰不可点（例如「结算」在没开桌时）。 */
  disabled?: boolean
  /** 不可点的原因，用小字提示给用户看（只在 disabled 时有意义）。 */
  hint?: string
  /**
   * 可选的下一步动作（只在该条目 disabled 时出现）。
   *
   * 用户 2026-12-12：原文案只说「不能」，没说「怎么办」。凡是**有明确下一步**的禁用原因
   * （例如「战役还在筹备中」→ 去管理页排一场并点开始），就在这里给一条可点的出口，
   * 由父组件决定跳哪、做什么（组件只抛 key，不自己 push 路由）。
   */
  hintLink?: { label: string; action: string }
}

const props = defineProps<{
  /** 是否显示面板（受控）。 */
  visible: boolean
  /** 面板左上角 X（视口坐标，由父组件持有，可持久化）。 */
  x: number
  /** 面板左上角 Y。 */
  y: number
  /** 当前可执行的主持人动作（按父组件给的顺序竖排，组件不重排）。 */
  items: HostPanelItem[]
}>()

const emit = defineEmits<{
  (e: 'update:visible', v: boolean): void
  (e: 'update:x', v: number): void
  (e: 'update:y', v: number): void
  (e: 'action', key: string): void
  /** hintLink 被点：把它的 action 抛给父组件（与普通条目共用同一出口）。 */
  (e: 'hint-link', action: string): void
}>()

const rootRef = ref<HTMLElement | null>(null)
const headRef = ref<HTMLElement | null>(null)

let dragging = false
/** pointerdown 时的一次性快照：起点的面板位置、指针位置、面板实测尺寸。 */
let originX = 0
let originY = 0
let originPointerX = 0
let originPointerY = 0
let panelWidth = 0
let headHeight = 0

/** 夹取：[min, max]，且窗口比面板还小时退化为 0（不产生负数左边界）。 */
function clampRange(value: number, max: number): number {
  return Math.min(Math.max(value, 0), Math.max(0, max))
}

function onPointerDown(ev: PointerEvent): void {
  // 头部里的「收起」按钮是点击目标，不是拖拽起点。
  const target = ev.target as HTMLElement | null
  if (target && target.closest('[data-testid="v2-host-close"]')) return
  if (ev.button !== 0) return
  dragging = true
  originX = props.x
  originY = props.y
  originPointerX = ev.clientX
  originPointerY = ev.clientY
  panelWidth = rootRef.value?.offsetWidth ?? 0
  headHeight = headRef.value?.offsetHeight ?? 0
  window.addEventListener('pointermove', onPointerMove)
  window.addEventListener('pointerup', onPointerUp)
  window.addEventListener('pointercancel', onPointerUp)
}

function onPointerMove(ev: PointerEvent): void {
  if (!dragging) return
  // 必须阻断默认行为，否则触屏先滚动、桌面先选字，拖拽会跟手不良（见文件头第 2 条）。
  ev.preventDefault()
  const nextX = clampRange(originX + (ev.clientX - originPointerX), window.innerWidth - panelWidth)
  const nextY = clampRange(originY + (ev.clientY - originPointerY), window.innerHeight - headHeight)
  emit('update:x', Math.round(nextX))
  emit('update:y', Math.round(nextY))
}

function onPointerUp(): void {
  if (!dragging) return
  dragging = false
  window.removeEventListener('pointermove', onPointerMove)
  window.removeEventListener('pointerup', onPointerUp)
  window.removeEventListener('pointercancel', onPointerUp)
}

// 面板可能在拖动中被父组件卸载（切换场景 / 收起），这里兜底摘掉 window 监听。
onBeforeUnmount(onPointerUp)

function closePanel(): void {
  emit('update:visible', false)
}

function onAction(item: HostPanelItem): void {
  // 双保险：按钮 disabled 时浏览器已经不发 click，这里再判一次防键盘/程序触发。
  if (item.disabled === true) return
  emit('action', item.key)
}
</script>

<template>
  <aside
    v-if="visible"
    ref="rootRef"
    class="host-panel"
    data-testid="v2-host-panel"
    :style="{ left: `${x}px`, top: `${y}px` }"
  >
    <!-- 头部 = 拖拽把手 + 收起按钮；整条都可拖，按钮本身不会触发拖拽（见 onPointerDown） -->
    <header
      ref="headRef"
      class="panel-head"
      data-testid="v2-host-drag"
      title="按住拖动面板"
      @pointerdown="onPointerDown"
    >
      <span class="head-title">主持人面板</span>
      <button type="button" class="head-close" data-testid="v2-host-close" @click="closePanel">收起</button>
    </header>

    <div class="panel-body">
      <!-- 每个分区一行，分区之间一条分隔线；整行按钮，高度统一，便于快速点 -->
      <div v-for="item in items" :key="item.key" class="action-row">
        <el-button
          class="action-btn"
          :type="item.type ?? 'default'"
          :disabled="item.disabled === true"
          :data-testid="`v2-host-action-${item.key}`"
          @click="onAction(item)"
        >{{ item.label }}</el-button>
        <el-text
          v-if="item.disabled === true && item.hint"
          class="action-hint"
          size="small"
          type="info"
          :data-testid="`v2-host-hint-${item.key}`"
        >{{ item.hint }}</el-text>
        <!-- 禁用原因的下一步：给一条能点的出口，别让用户读完原因还得自己找路 -->
        <el-button
          v-if="item.disabled === true && item.hintLink"
          class="action-hint-link"
          link
          type="primary"
          size="small"
          :data-testid="`v2-host-hint-link-${item.key}`"
          @click="emit('hint-link', item.hintLink!.action)"
        >→ {{ item.hintLink.label }}</el-button>
      </div>

      <el-text v-if="items.length === 0" class="empty-text" size="small" type="info">
        暂无可以推进的主持人动作
      </el-text>

      <!-- 页面自己的额外区块（视野共享列表等）：排在动作之后，内容由父组件给 -->
      <div class="extra-block">
        <slot />
      </div>
    </div>
  </aside>
</template>

<style scoped>
/* 固定定位浮在桌面左侧；left/top 由父组件通过 :style 注入（可持久化位置）。 */
.host-panel {
  position: fixed;
  z-index: 30;
  display: flex;
  flex-direction: column;
  /* D183：展开宽 50vw，严格 16:9；高度由宽度推导，不再写死 208px 宽 / 62vh 高 */
  width: 50vw;
  aspect-ratio: 16 / 9;
  max-height: calc(50vw * 9 / 16);
  border-radius: 10px;
  overflow: hidden;
  background: var(--el-bg-color);
  border: 1px solid var(--el-border-color-lighter);
  box-shadow: 0 6px 20px rgba(0, 0, 0, 0.16);
}

.panel-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 7px 10px;
  cursor: grab;
  user-select: none;
  /* 触屏拖拽时不要被浏览器当成滚动手势（否则 pointermove 会被 cancel）。 */
  touch-action: none;
  color: var(--el-text-color-primary);
  background: var(--el-fill-color-light);
  border-bottom: 1px solid var(--el-border-color-lighter);
}

.panel-head:active {
  cursor: grabbing;
}

.head-title {
  font-size: 13px;
  font-weight: 600;
  white-space: nowrap;
}

.head-close {
  flex: 0 0 auto;
  padding: 2px 6px;
  border: 0;
  border-radius: 5px;
  background: transparent;
  color: var(--el-text-color-secondary);
  font: inherit;
  font-size: 12px;
  line-height: 18px;
  cursor: pointer;
  appearance: none;
}

.head-close:hover {
  color: var(--el-color-primary);
  background: var(--el-fill-color);
}

.head-close:focus-visible {
  outline: 2px solid var(--el-color-primary);
  outline-offset: 1px;
}

.panel-body {
  display: flex;
  flex-direction: column;
  /* 16:9 定高后由 flex 吃掉头部之外的剩余高度；max-height 归零让位给 aspect-ratio */
  flex: 1;
  min-height: 0;
  padding: 2px 0;
  overflow-y: auto;
}

/* 分区行：统一内边距 + 下沿分隔线；最后一行不画线（避免和面板圆角叠在一起）。 */
.action-row {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 6px 10px;
  border-bottom: 1px solid var(--el-border-color-lighter);
}

.action-row:last-of-type {
  border-bottom: 0;
}

.action-btn {
  width: 100%;
  justify-content: center;
}

/*
 * 禁用原因下的「下一步」链接：紧贴原因、蓝色可点，不抢按钮主色。
 * `margin-top: -2px` 与上面的原因行贴紧，避免多占一行高度（面板窄，竖直空间很贵）。
 */
.action-hint-link {
  align-self: flex-start;
  padding: 0;
  height: auto;
  margin-top: -2px;
  font-size: 12px;
}
.action-hint {
  display: block;
  line-height: 16px;
  padding-left: 2px;
}

.empty-text {
  display: block;
  padding: 10px;
  text-align: center;
}

/* 默认插槽容器：内容为空时不占地（不画边框、不留内边距），有内容时由里面自己撑开。 */
.extra-block:empty {
  display: none;
}
</style>
