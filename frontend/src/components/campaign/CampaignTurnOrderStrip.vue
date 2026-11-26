<script setup lang="ts">
/**
 * 战役桌面的**行动顺序带**（批次 127 / 契约 §120 / 业务规则 §72）。
 *
 * 用户原话（2026-11-26）：「左侧显示回合数，后面跟随的是所有参与行动排序的角色的立绘，
 * 立绘下面显示角色的名称，玩家角色卡和NPC角色卡要有区分度，当前行动者的立绘更大且名称高亮显示，
 * 要注意美观。在此处右键点击立绘，可以有选项展示角色详情，展示模块和桌面右键展示详情共用同一模块。」
 *
 * ## 组件边界（为什么单独抽出来）
 *
 * 只负责**画**「回合数 + 参与排序的角色立绘」；**不做**数据请求、不拥有抽屉。
 * 右键与左键都只往上抛事件——「角色详情」的唯一模块在页面里（CampaignWorkbenchView 的
 * 右键菜单 + el-drawer），桌面画布右键与这里右键**必须**走同一个模块，不能各写一份。
 *
 * ## 区分度怎么表达（不靠颜色这一个维度）
 *
 * - 玩家角色卡：实心描边 + 左上角「玩」角标（primary 色系）；
 * - NPC 角色卡：细描边 + 左上半透明「NPC」角标 + 立绘略降饱和；
 * - 当前行动者：立绘更大（46 → 58）、上浮、琥珀光圈，名称加粗高亮。
 *
 * ## 数据来源
 *
 * actors 由页面按 /board 的 characters[].turnOrder 过滤排序后传入（契约 §118：不参与者
 * turnOrder 为空，天然不在这一带里）。组件只按 turnOrder 显示顺序号，**不重排**。
 */
import type { CampaignBoardCharacterView } from '../../api/types'

const props = defineProps<{
  /** 参与行动排序的角色（已按 turnOrder 升序排好）。 */
  actors: CampaignBoardCharacterView[]
  /** 战役层回合号（/board 的 roundNo）；null = 读不到。 */
  roundNo: number | null
  /** 当前行动者的 campaignCharacterId；null = 没有当前行动者。 */
  currentId: string | null
  /** 没有角色时的说明文案（行动顺序未排 / 本回合已全部行动 / 先手未结算）。 */
  emptyText: string
}>()

const emit = defineEmits<{
  /** 右键立绘：交给页面弹**同一个**右键菜单（与桌面画布右键同模块）。 */
  (e: 'context-menu', payload: { campaignCharacterId: string; clientX: number; clientY: number }): void
  /** 左键立绘：直达角色详情抽屉（与右键菜单里的「查看详情」同一模块）。 */
  (e: 'open-detail', campaignCharacterId: string): void
}>()

function orderOf(char: CampaignBoardCharacterView, index: number): number {
  return char.turnOrder ?? index + 1
}

function isCurrent(char: CampaignBoardCharacterView): boolean {
  return !!props.currentId && char.campaignCharacterId === props.currentId
}

/** 立绘缺失 / 老后端没字段时的兜底：用名字首字做一个色块（不画破图）。 */
function initialOf(char: CampaignBoardCharacterView): string {
  const name = (char.characterName ?? '').trim()
  return name ? name.slice(0, 1) : '?'
}

function kindLabel(char: CampaignBoardCharacterView): string {
  return char.characterKind === 'PLAYER' ? '玩' : 'NPC'
}

function nameOf(char: CampaignBoardCharacterView): string {
  return char.characterName ?? char.campaignCharacterId
}

function hintOf(char: CampaignBoardCharacterView, index: number): string {
  const kind = char.characterKind === 'PLAYER' ? '玩家角色' : 'NPC 角色'
  const current = isCurrent(char) ? ' · 当前行动者' : ''
  return nameOf(char) + '（' + kind + '）· 行动顺序 ' + orderOf(char, index) + current
}

function onContextMenu(event: MouseEvent, char: CampaignBoardCharacterView): void {
  event.preventDefault()
  emit('context-menu', {
    campaignCharacterId: char.campaignCharacterId,
    clientX: event.clientX,
    clientY: event.clientY
  })
}

function onOpenDetail(char: CampaignBoardCharacterView): void {
  emit('open-detail', char.campaignCharacterId)
}
</script>

<template>
  <div class="turn-strip" data-testid="board-turn-roster">
    <!-- 左侧：回合数（唯一真源 = 战役层 roundNo，契约 §57.6） -->
    <div class="round-badge" data-testid="board-round-text">第 {{ roundNo === null ? '—' : roundNo }} 回合</div>

    <!-- 其后：所有参与行动排序的角色立绘（顺序号 + 名称） -->
    <div v-if="actors.length > 0" class="roster">
      <button
        v-for="(char, index) in actors"
        :key="char.campaignCharacterId"
        type="button"
        class="token"
        :class="{
          'is-current': isCurrent(char),
          'is-player': char.characterKind === 'PLAYER',
          'is-npc': char.characterKind !== 'PLAYER'
        }"
        :data-testid="isCurrent(char) ? 'board-current-actor' : 'board-turn-token'"
        :data-cc-id="char.campaignCharacterId"
        :data-kind="char.characterKind"
        :data-current="isCurrent(char) ? '1' : '0'"
        :title="hintOf(char, index)"
        @click="onOpenDetail(char)"
        @contextmenu="onContextMenu($event, char)"
      >
        <span class="frame">
          <img v-if="char.portraitUrl" :src="char.portraitUrl" :alt="nameOf(char)" class="portrait" />
          <span v-else class="portrait-fallback">{{ initialOf(char) }}</span>
          <span class="kind-chip">{{ kindLabel(char) }}</span>
          <span class="order-chip">{{ orderOf(char, index) }}</span>
        </span>
        <span class="name">{{ nameOf(char) }}</span>
      </button>
    </div>
    <div v-else class="roster-empty">
      <span data-testid="board-turn-hint">{{ emptyText }}</span>
    </div>

    <!-- 页面自有的状态标签（先手未结算 / 轮到你了 / 战斗状态 / 地图来源） -->
    <div class="strip-trailing">
      <slot name="trailing" />
    </div>
  </div>
</template>

<style scoped>
.turn-strip {
  display: flex;
  align-items: flex-end;
  gap: 14px;
  flex: 1;
  min-width: 0;
}

/* 回合数：小方牌，数字用等宽数字，一眼读到「打到第几回合」 */
.round-badge {
  flex: 0 0 auto;
  align-self: center;
  padding: 6px 12px;
  border-radius: 10px;
  font-size: 12px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  letter-spacing: 0.02em;
  color: var(--el-color-warning-dark-2);
  background: var(--el-color-warning-light-9);
  border: 1px solid var(--el-color-warning-light-5);
  white-space: nowrap;
}

.roster {
  display: flex;
  align-items: flex-end;
  gap: 10px;
  min-width: 0;
  overflow-x: auto;
  padding: 4px 2px 2px;
}

.roster-empty {
  align-self: center;
  font-size: 13px;
  color: var(--el-text-color-secondary);
}

.token {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 5px;
  flex: 0 0 auto;
  width: 62px;
  padding: 0;
  border: 0;
  background: transparent;
  cursor: pointer;
  font: inherit;
  color: inherit;
  /*
   * 去掉 UA 默认的按钮外观与焦点框：鼠标点完立绘会留下一圈深灰描边（包住立绘与名字），很脏。
   * 键盘可达性由下面 `.token:focus-visible .frame` 那道蓝框负责（只在键盘导航时出现）。
   */
  appearance: none;
  outline: none;
}

.frame {
  position: relative;
  display: block;
  width: 46px;
  height: 46px;
  border-radius: 10px;
  overflow: hidden;
  background: var(--el-fill-color-light);
  transition: transform 0.16s ease, box-shadow 0.16s ease, width 0.16s ease, height 0.16s ease;
}

.portrait {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.portrait-fallback {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 100%;
  height: 100%;
  font-size: 18px;
  font-weight: 600;
  color: var(--el-text-color-secondary);
}

/* 玩家角色卡：实心描边（primary）——与 NPC 的细边 + 降饱和形成「一眼可辨」 */
.token.is-player .frame {
  border: 2px solid var(--el-color-primary);
  box-shadow: 0 1px 3px rgba(0, 0, 0, 0.12);
}

/* NPC 角色卡：细描边 + 立绘略降饱和（不抢主角） */
.token.is-npc .frame {
  border: 1px solid var(--el-color-info-light-5);
  box-shadow: 0 1px 2px rgba(0, 0, 0, 0.08);
}

.token.is-npc .portrait {
  filter: saturate(0.78);
}

/* 类别角标：左上「玩」/「NPC」 */
.kind-chip {
  position: absolute;
  top: 0;
  left: 0;
  padding: 0 4px;
  font-size: 9px;
  line-height: 14px;
  border-bottom-right-radius: 6px;
  color: #fff;
  background: var(--el-color-info);
}

.token.is-player .kind-chip {
  background: var(--el-color-primary);
}

/* 顺序号角标：右下（行动顺序 1 起；顺序只显示、不在这里重排） */
.order-chip {
  position: absolute;
  right: 0;
  bottom: 0;
  min-width: 15px;
  padding: 0 3px;
  font-size: 9px;
  line-height: 14px;
  text-align: center;
  font-variant-numeric: tabular-nums;
  color: #fff;
  background: rgba(0, 0, 0, 0.42);
  border-top-left-radius: 6px;
}

.name {
  max-width: 62px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 11px;
  line-height: 14px;
  color: var(--el-text-color-regular);
}

/* 当前行动者：立绘更大 / 上浮 / 琥珀光圈 + 名称加粗高亮（用户第 3 条要求） */
.token.is-current {
  width: 72px;
}

.token.is-current .frame {
  width: 58px;
  height: 58px;
  border-radius: 12px;
  transform: translateY(-3px);
  box-shadow:
    0 0 0 2px var(--el-color-warning),
    0 0 0 6px var(--el-color-warning-light-9),
    0 6px 14px rgba(0, 0, 0, 0.18);
}

.token.is-current .name {
  max-width: 72px;
  font-size: 13px;
  line-height: 16px;
  font-weight: 700;
  color: var(--el-color-warning-dark-2);
}

.token:hover .frame {
  transform: translateY(-2px);
}

.token.is-current:hover .frame {
  transform: translateY(-4px);
}

.token:focus-visible .frame {
  outline: 2px solid var(--el-color-primary);
  outline-offset: 2px;
}

.strip-trailing {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-left: auto;
}
</style>
