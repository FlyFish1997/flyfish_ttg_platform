<script setup lang="ts">
/**
 * 战役桌面的**角色状态表**（从页面里抽出来的唯一实现）。
 *
 * ## 为什么抽成组件（用户 2026-12-12 第 2、6 条）
 *
 * 新版桌面把「行动者面板」归拢到桌面底部的总面板，并要求**这张表不要跟着进底部面板**；
 * 而老版桌面又必须逐字保留原样。两处都要这张表，唯一的做法是把它抽成一个组件，
 * 两个版本各自决定**放在哪、用哪个 testid 前缀**——否则就是把同一份 el-table 列定义
 * 复制两份，以后加一列要改两处。
 *
 * ## 口径
 *
 * 纯展示：不发请求、不读 store、不重新算位置/战斗状态——行数据由页面用 `characterRows`
 * 算好后传进来（位置文案、类别中文、鬼魂态都来自那里）。这里只负责画列。
 */
import type { CampaignBoardCharacterView } from '../../api/types'

/**
 * 行形状 = `/board` 的角色行 + 页面算好的中文与标记。
 * `<script setup>` 里不能写 `export`，所以这里只做**局部**类型；页面侧靠结构兼容传入。
 */
interface CharacterRosterRow extends CampaignBoardCharacterView {
  /** 这张卡是不是「我」的（玩家模式下只列自己的卡）。 */
  isMine: boolean
  /** 类别中文（字典 CHARACTER_KIND）。 */
  kindLabel: string
  /** 战斗状态中文（字典 CAMPAIGN_COMBAT_STATUS）。 */
  combatLabel: string
  /** 位置文案：`(r, c)` / `第 N 章` / `未放位`。 */
  coordLabel: string
  /** 先手（行动顺序）；没有则 `—`。 */
  initiativeLabel: string
  /** 是不是当前行动者。 */
  isCurrent: boolean
  /** 鬼魂态（生效生命值 ≤ 0）来自 `/board` 角色行本身，这里不重复声明。 */
}

const props = defineProps<{
  /** 要展示的行。 */
  rows: CharacterRosterRow[]
  /** testid 前缀：老版传 `board-roster`（沿用既有冒烟读点），新版传 `v2-roster`。 */
  testid?: string
  /** 空态文案。 */
  emptyText?: string
}>()
</script>

<template>
  <div class="panel-roster" :data-testid="props.testid ?? 'board-roster'">
    <div class="sub-title">
      角色状态
      <el-text size="small" type="info">（{{ rows.length }}）</el-text>
    </div>
    <el-table :data="rows" size="small" border :data-testid="`${props.testid ?? 'board-roster'}-table`">
      <el-table-column label="角色" min-width="120">
        <template #default="{ row }">
          <span :data-testid="row.isCurrent ? 'board-roster-current' : 'board-roster-name'">
            {{ row.characterName ?? row.characterId }}
          </span>
          <el-tag v-if="row.isMine" size="small" type="success" class="inline-tag">我的</el-tag>
          <el-tag
            v-if="Number(row.aiHosted ?? 0) === 1"
            size="small"
            type="primary"
            class="inline-tag"
            data-testid="board-ai-hosted-badge"
          >
            AI 托管
          </el-tag>
          <!-- 契约 §75.3 / 业务规则 §32 R1：鬼魂态（生效生命值 ≤ 0）在花名册里给可见标记 -->
          <el-tag
            v-if="row.ghost"
            size="small"
            type="info"
            effect="dark"
            class="inline-tag"
            data-testid="board-ghost-badge"
          >
            鬼魂
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="类别" width="80">
        <template #default="{ row }">{{ row.kindLabel }}</template>
      </el-table-column>
      <el-table-column label="位置" width="100">
        <template #default="{ row }">{{ row.coordLabel }}</template>
      </el-table-column>
      <el-table-column label="战斗状态" width="100">
        <template #default="{ row }">{{ row.combatLabel }}</template>
      </el-table-column>
      <el-table-column label="先手" width="70">
        <template #default="{ row }">{{ row.initiativeLabel }}</template>
      </el-table-column>
      <template #empty>
        <el-empty :description="props.emptyText ?? '这个战役还没有角色卡（店家在「战役角色卡」里放卡）'" />
      </template>
    </el-table>
  </div>
</template>

<style scoped>
.panel-roster {
  margin-top: 6px;
}
.sub-title {
  font-weight: 600;
  margin-bottom: 6px;
}
.inline-tag {
  margin-left: 6px;
}
</style>
