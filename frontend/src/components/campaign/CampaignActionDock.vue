<script setup lang="ts">
/**
 * 战役桌面的**底部总面板 · 页签栏**（新版桌面 / 截图三样式：一排带图标的页签）。
 *
 * ## 为什么只做「页签栏」，不做正文
 *
 * 底部面板的正文（行动 / 背包 / 状态 / 装备 / 技能天赋五块）页面里**已经有一份**
 * 用得好好的 el-tabs 实现。如果这里再按页签 slot 复制一遍，等于把五个面板的交互
 * 与取数逻辑维护两份，任何一处改动都要改两个地方，很快就不一致。
 *
 * 所以这里只负责**界面骨架（chrome）**：排布 5 个页签、画选中态、画角标、
 * 提供「收起 / 展开」。正文由父组件在**本组件的下方**自己渲染，用同一份既有实现，
 * 并靠根节点上的 `is-collapsed` 类决定是否收起 —— 组件本身**不渲染任何 body**、
 * 不持有 slot，切页签也只往上抛事件，不承担「展开正文」的副作用。
 *
 * ## 纯展示口径（不发请求 / 不读 store / 不 import api）
 *
 * ## 交互口径
 *
 * 1. 点页签 → 只 emit `update:tab(key)`；是否因此展开正文，由父组件决定
 *    （页面通常会在同一个处理函数里把 collapsed 也置 false）；
 * 2. 右端「收起 / 展开」→ emit `update:collapsed(!collapsed)`，不动 tab；
 * 3. collapsed=true 时组件**照样渲染完整的页签栏**（标题、5 个页签、收起按钮），
 *    只在根节点加 `is-collapsed` 类给父级做样式钩子：收起后用户必须还能点页签
 *    重新展开，否则就再也回不到正文了。
 *
 * ## 视觉口径
 *
 * 当前页签用「主色下划线 + 主色文字 + 加粗」三重区分（不单靠颜色，色觉障碍也能分辨）；
 * 有 badges[key] 时在页签右上角挂计数角标。颜色一律取 Element Plus 的 CSS 变量，
 * 主题切换自动跟随，不写死色值。
 */
type DockTabKey = 'action' | 'bag' | 'state' | 'equip' | 'abilities'

const props = defineProps<{
  /** 当前页签（受控；由父组件持有）。 */
  tab: DockTabKey
  /** 是否收起：本组件不隐藏自己，只把状态挂成根节点的类名给父级用。 */
  collapsed: boolean
  /** 可选标题（当前角色名 / 场景名）；不传则不占位。 */
  title?: string
  /** 页签角标：行动待办数、背包新增件数、未分配技能点等；键缺省即不显示。 */
  badges?: Partial<Record<DockTabKey, string | number>>
}>()

const emit = defineEmits<{
  (e: 'update:tab', v: DockTabKey): void
  (e: 'update:collapsed', v: boolean): void
}>()

interface DockTabDef {
  key: DockTabKey
  label: string
  /** 内联 SVG 的 path 数据（24×24 视框、描边绘制）；不引第三方图标库。 */
  paths: string[]
}

/** 页签顺序固定为「行动 / 背包 / 状态 / 装备 / 技能天赋」，不跟数据顺序走。 */
const TABS: DockTabDef[] = [
  {
    key: 'action',
    label: '行动',
    paths: ['M13 2 4.5 13.5H10l-1 8.5 8.5-11.5H12z']
  },
  {
    key: 'bag',
    label: '背包',
    paths: ['M5 8h14l-1.2 12H6.2z', 'M9 8V6a3 3 0 0 1 6 0v2']
  },
  {
    key: 'state',
    label: '状态',
    paths: ['M12 20s-6.5-4.2-6.5-9A3.9 3.9 0 0 1 12 8a3.9 3.9 0 0 1 6.5 3c0 4.8-6.5 9-6.5 9z']
  },
  {
    key: 'equip',
    label: '装备',
    paths: ['M12 3 5 6v6c0 4.2 3 7.3 7 9 4-1.7 7-4.8 7-9V6z']
  },
  {
    key: 'abilities',
    label: '技能天赋',
    paths: ['M12 3.2l2.7 6.2 6.6.6-5 4.4 1.5 6.4L12 17.7l-5.8 3.1 1.5-6.4-5-4.4 6.6-.6z']
  }
]

/**
 * 角标文案：0 也要显示（「还有 0 条」与「没这个角标」是两种含义，不能靠 falsy 猜）；
 * 空串与 undefined 不显示，避免出现一个空圆点。
 */
function badgeText(key: DockTabKey): string {
  const raw = props.badges?.[key]
  if (raw === undefined || raw === null || raw === '') return ''
  return String(raw)
}

function selectTab(key: DockTabKey): void {
  emit('update:tab', key)
}

function toggleCollapsed(): void {
  emit('update:collapsed', !props.collapsed)
}
</script>

<template>
  <div class="dock-chrome" :class="{ 'is-collapsed': collapsed }" data-testid="v2-action-dock">
    <div v-if="title" class="chrome-title">{{ title }}</div>

    <div class="chrome-tabs" role="tablist" aria-label="战役功能页签">
      <button
        v-for="t in TABS"
        :key="t.key"
        type="button"
        role="tab"
        class="dock-tab"
        :class="{ 'is-active': t.key === tab }"
        :data-testid="`v2-dock-tab-${t.key}`"
        :data-active="t.key === tab ? '1' : '0'"
        :aria-selected="t.key === tab"
        @click="selectTab(t.key)"
      >
        <svg
          class="tab-icon"
          viewBox="0 0 24 24"
          aria-hidden="true"
          fill="none"
          stroke="currentColor"
          stroke-width="1.7"
          stroke-linecap="round"
          stroke-linejoin="round"
        >
          <path v-for="(d, i) in t.paths" :key="i" :d="d" />
        </svg>
        <span class="tab-label">{{ t.label }}</span>
        <span v-if="badgeText(t.key)" class="tab-badge">{{ badgeText(t.key) }}</span>
      </button>
    </div>

    <button
      type="button"
      class="chrome-toggle"
      data-testid="v2-dock-toggle"
      :aria-expanded="!collapsed"
      @click="toggleCollapsed"
    >{{ collapsed ? '展开' : '收起' }}</button>
  </div>
</template>

<style scoped>
/*
 * 只有一行：标题（可选）+ 5 个页签 + 右端收起按钮。
 * 收起时这一行**照常显示**（见文件头「交互口径」第 3 条），所以收起按钮必须在这里，
 * 否则收起之后没有任何入口能再展开。
 */
.dock-chrome {
  display: flex;
  align-items: center;
  gap: 16px;
  width: 100%;
  padding: 4px 14px 0;
  min-height: 40px;
  color: var(--el-text-color-primary);
  background: var(--el-bg-color);
  border-top: 1px solid var(--el-border-color-lighter);
}

/* 收起态：只收紧内边距，让页签栏更矮一点；页签与按钮一个都不隐藏。 */
.dock-chrome.is-collapsed {
  padding-bottom: 2px;
}

.chrome-title {
  flex: 0 0 auto;
  max-width: 180px;
  font-size: 13px;
  font-weight: 600;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.chrome-tabs {
  display: flex;
  align-items: flex-end;
  gap: 4px;
  flex: 1;
  min-width: 0;
  overflow-x: auto;
}

.dock-tab {
  position: relative;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  flex: 0 0 auto;
  padding: 7px 10px 8px;
  border: 0;
  background: transparent;
  color: var(--el-text-color-secondary);
  font: inherit;
  font-size: 13px;
  line-height: 18px;
  cursor: pointer;
  appearance: none;
  outline: none;
  transition: color 0.16s ease;
}

/* 当前页签：主色下划线贴在页签条下沿，与主色文字、加粗一起用。 */
.dock-tab::after {
  content: '';
  position: absolute;
  left: 8px;
  right: 8px;
  bottom: 0;
  height: 2px;
  border-radius: 2px;
  background: transparent;
  transition: background 0.16s ease;
}

.dock-tab.is-active {
  color: var(--el-color-primary);
  font-weight: 600;
}

.dock-tab.is-active::after {
  background: var(--el-color-primary);
}

.dock-tab:hover {
  color: var(--el-color-primary);
}

.dock-tab:focus-visible {
  outline: 2px solid var(--el-color-primary);
  outline-offset: -2px;
  border-radius: 6px;
}

.tab-icon {
  width: 16px;
  height: 16px;
  flex: 0 0 auto;
}

.tab-label {
  white-space: nowrap;
}

/* 角标：页签右上角小计数，absolute 定位不占页签宽度，压不到标签文字。 */
.tab-badge {
  position: absolute;
  top: 0;
  right: 0;
  min-width: 15px;
  height: 15px;
  padding: 0 4px;
  border-radius: 8px;
  font-size: 10px;
  line-height: 15px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  text-align: center;
  color: var(--el-color-white);
  background: var(--el-color-danger);
}

.chrome-toggle {
  flex: 0 0 auto;
  padding: 4px 8px;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: var(--el-text-color-secondary);
  font: inherit;
  font-size: 12px;
  line-height: 18px;
  cursor: pointer;
  appearance: none;
}

.chrome-toggle:hover {
  color: var(--el-color-primary);
  background: var(--el-fill-color-light);
}

.chrome-toggle:focus-visible {
  outline: 2px solid var(--el-color-primary);
  outline-offset: 1px;
}
</style>
