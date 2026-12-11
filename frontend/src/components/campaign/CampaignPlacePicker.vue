<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { campaignApi } from '../../api/endpoints'
import type { BoardChapterView, CampaignBoardView } from '../../api/types'
import CampaignBoardCanvas from './CampaignBoardCanvas.vue'
import CampaignBoard3D from './CampaignBoard3D.vue'
import type {
  BoardCanvasBuilding,
  BoardCanvasCell,
  BoardCanvasPreviewCharacter,
  BoardCanvasToken
} from './boardTypes'

/**
 * **战役桌面式的「点位选择器」**（批次 153 / 契约 §144.2、§144.7）。
 *
 * 用户原话（2026-12-07 第 6 条）：「换章落位功能不要用简陋的几行几列来表示换的位置，
 * 要改成战役桌面的立体形式，通过鼠标点击选择。」第 7 条对「新角色落位」提了同一要求。
 *
 * 所以本组件把**真正的战役桌面**（3D；没有 WebGL2 时回退 2D 等距图）搬进弹窗：
 * 选章节 → 加载那一章的 `/board` → 点格子选位置。语义上只负责「选点」，
 * 不发任何写请求（提交仍由页面按「换章落位 / 新角色落位」各自的端点做）。
 *
 * 画布数据直接透传 `/board` 的 `cells` / `buildings`，并把**已在图上的角色**画出来——
 * 主持人点格子时能看到哪一格已经有人（占格由后端判 40913，这里只是提前避开）。
 *
 * ## 批次 164：点中的格上**画出要落位的角色立绘**（用户 2026-12-11 第 1 条）
 *
 * 用户原话：「新角色落位时，点击具体位置，应将角色立绘显示在具体位置上，便于店家观察。」
 *
 * 做法是**往 `tokens` 里多投影一枚预览棋子**（而不是给两个渲染器各加一条绘制分支）：
 * 预览要画的东西就是棋子本身（立绘 + 底座 + 名字），复用 `tokens` 这条既有管线，
 * 2D / 3D 两个渲染器**一行都不用改**，也不会多出第三份投影逻辑。
 *
 * 「换角色要清掉上一个选择」由两处各自负责（不是重复）：
 * - 本组件在 `previewCharacter` 换成**另一个人**时清掉内部 `picked`（并沿用既有的
 *   `rowNo = -1` 清除协议通知父层），保证任何调用方都不会留着上一张卡的高亮；
 * - 父层清自己的 `placePick`（那是它的状态，本组件无权清）。
 *
 * 换章落位**不传** `previewCharacter`：那个弹窗的角色是固定的当前行动者，本来就画在图上；
 * 而「新角色落位」的对象在放上去之前**图上根本没有**，才需要预览。
 */
const props = withDefaults(
  defineProps<{
    /** 战役 ID（读 `/board` 用）。 */
    campaignId: string
    /** 可选章节（来自桌面聚合的 `chapters[]`，已限定 1..当前进度章节）。 */
    chapters: BoardChapterView[]
    /** 初始章节（默认取「当前进度章节」，没有就取第一项）。 */
    initialChapterNo?: number | null
    /**
     * 要在点中的格上**预览**的角色（批次 164 / 用户 2026-12-11 第 1 条）；`null` = 不画预览。
     *
     * 传 `/board.characters[]` 里的一项即可（结构上满足 {@link BoardCanvasPreviewCharacter}）。
     * 预览是**纯视觉**：不发请求、不改任何数据，服务端仍按 `40913` 等口径判占格。
     */
    previewCharacter?: BoardCanvasPreviewCharacter | null
  }>(),
  { initialChapterNo: null, previewCharacter: null }
)

const emit = defineEmits<{
  /** 点了某一格：`chapterNo` 是当前展示的章节，`rowNo` / `colNo` 是 0 起的坐标。 */
  (e: 'pick', payload: { chapterNo: number; rowNo: number; colNo: number }): void
}>()

const route = useRoute()
/** 3D 优先；`?renderer=2d` 或本机 WebGL 不可用 → 2D 等距图（与桌面同一条降级路径）。 */
const use3d = ref(route.query.renderer !== '2d')
const board3dRef = ref<unknown>(null)

/** 当前选中的章节号（`null` = 还没加载出来）。 */
const chapterNo = ref<number | null>(null)
const board = ref<CampaignBoardView | null>(null)
const loading = ref(false)
const errorText = ref('')
/** 已选中的格（点击后才有；坐标是 0 起）。 */
const picked = ref<{ rowNo: number; colNo: number } | null>(null)

const cells = computed<BoardCanvasCell[]>(() => board.value?.cells ?? [])
const buildings = computed<BoardCanvasBuilding[]>(() => board.value?.buildings ?? [])
const rowCount = computed(() => board.value?.rowCount ?? 0)
const colCount = computed(() => board.value?.colCount ?? 0)
const hasMap = computed(() => !!board.value?.mapId && rowCount.value > 0 && colCount.value > 0)

/** 图上的角色（占格参考；没位置的卡不画）。 */
const tokens = computed<BoardCanvasToken[]>(() =>
  (board.value?.characters ?? [])
    .filter((char) => char.rowNo !== null && char.colNo !== null)
    .map((char) => ({
      campaignCharacterId: char.campaignCharacterId,
      characterId: char.characterId,
      characterName: char.characterName ?? null,
      characterKind: char.characterKind ?? null,
      ownerUserId: char.ownerUserId ?? null,
      combatStatus: char.combatStatus ?? null,
      portraitUrl: char.portraitUrl ?? null,
      rowNo: char.rowNo as number,
      colNo: char.colNo as number,
      isCurrent: false,
      isMine: false
    }))
)

/** 选中的格画成「可达格」那一层（绿色），一眼看到点中了哪。 */
const pickedCells = computed(() =>
  picked.value ? [{ rowNo: picked.value.rowNo, colNo: picked.value.colNo }] : []
)

/**
 * 画布上真正要画的棋子 = **已在图上的角色** + （选了位置时）**要落位的那张卡的预览**。
 *
 * 预览棋子的 id 用 `previewCharacter.campaignCharacterId`：这个角色**还没有位置**，
 * 所以它不可能与 `tokens` 里已有的项重复（`mapId === null` 的卡不会出现在图上）。
 */
const canvasTokens = computed<BoardCanvasToken[]>(() => {
  const list = tokens.value
  const preview = props.previewCharacter
  const cell = picked.value
  if (!preview || !cell) {
    return list
  }
  return [
    ...list,
    {
      campaignCharacterId: preview.campaignCharacterId,
      characterId: preview.campaignCharacterId,
      characterName: preview.characterName,
      characterKind: preview.characterKind,
      ownerUserId: null,
      combatStatus: null,
      portraitUrl: preview.portraitUrl,
      rowNo: cell.rowNo,
      colNo: cell.colNo,
      isCurrent: false,
      // 自己名下的卡 → 渲染器按不透明画（预览要看清，不能是半透明）
      isMine: true
    }
  ]
})

/**
 * 预览棋子额外套一圈「目标环」（紫色，走既有的 `targetCharacterIds`）：
 * 与图上的真棋子区分开，店家一眼看出「这是我刚要放上去的，还没提交」。
 */
const previewTargetIds = computed<string[]>(() =>
  props.previewCharacter && picked.value ? [props.previewCharacter.campaignCharacterId] : []
)

/** 载入某一章的桌面数据（只读）。 */
async function load(): Promise<void> {
  const id = props.campaignId
  const no = chapterNo.value
  if (!id || no === null) {
    return
  }
  loading.value = true
  errorText.value = ''
  try {
    board.value = await campaignApi.board(id, no)
  } catch (e) {
    board.value = null
    errorText.value = e instanceof Error ? e.message : '读不到这一章的地图'
  } finally {
    loading.value = false
  }
}

function chapterLabel(ch: BoardChapterView): string {
  return `第 ${ch.chapterNo} 章 · ${ch.chapterName}${ch.hasMap ? '' : '（暂无地图）'}`
}

function onChapterChange(): void {
  picked.value = null
  void load()
}

/** 点格子 = 选位置；同一格再点一次不取消（避免误触后位置消失）。 */
function onCellClick(rowNo: number, colNo: number): void {
  picked.value = { rowNo, colNo }
  if (chapterNo.value !== null) {
    emit('pick', { chapterNo: chapterNo.value, rowNo, colNo })
  }
}

/**
 * 点到棋子（3D 射线 / 2D 命中都会先报棋子，再报格子）——批次 164。
 *
 * 两个渲染器的拾取口径都是「棋子优先」，所以点中预览立绘时**不会**再发 `cellClick`。
 * 这里把「点到预览棋子」当成「重新确认这一格」：否则用户点自己的预览立绘会像死按钮一样毫无反应。
 * 点到**别的**棋子（图上已有人的格）仍然什么都不做——那一格不能落位（后端 40913）。
 */
function onTokenClick(campaignCharacterId: string): void {
  const cell = picked.value
  const preview = props.previewCharacter
  if (!cell || !preview || preview.campaignCharacterId !== campaignCharacterId) {
    return
  }
  onCellClick(cell.rowNo, cell.colNo)
}

function clearPick(): void {
  picked.value = null
  emit('pick', { chapterNo: chapterNo.value ?? 0, rowNo: -1, colNo: -1 })
}

// 3D 不可用 → 回退 2D（与桌面同一条 watch：组件把 webglFailed 暴露成 ref）。
watch(
  () => (board3dRef.value as { webglFailed?: boolean } | null)?.webglFailed,
  (failed) => {
    if (failed) {
      use3d.value = false
    }
  }
)

/**
 * 换要落位的角色 → **清掉上一个选择**（批次 164 / 用户 2026-12-11 第 2 条）。
 *
 * 只认「换成了另一个人」：`null` ↔ 某人、A ↔ B 都算换；同一个人重新传（父层重算对象）
 * 不算换，否则点完格子一次无关的重渲染就会把选择抹掉。
 */
watch(
  () => props.previewCharacter?.campaignCharacterId ?? null,
  (next, prev) => {
    if (next === prev || picked.value === null) {
      return
    }
    picked.value = null
    // 沿用既有的「清除选择」协议（rowNo = -1），父层据此把自己的 placePick 也清掉
    emit('pick', { chapterNo: chapterNo.value ?? 0, rowNo: -1, colNo: -1 })
  }
)

watch(
  () => [props.campaignId, props.chapters, props.initialChapterNo] as const,
  () => {
    const preferred = props.initialChapterNo
      ?? props.chapters.find((ch) => ch.isCurrent)?.chapterNo
      ?? props.chapters[0]?.chapterNo
      ?? null
    chapterNo.value = preferred
    picked.value = null
    void load()
  },
  { immediate: true, deep: true }
)

/** 父层提交成功后清空选择（弹窗再打开时不带着上一次的格）。 */
function resetPick(): void {
  picked.value = null
}

defineExpose({ resetPick })
</script>

<template>
  <div
    class="place-picker"
    data-testid="campaign-place-picker"
    :data-preview-character-id="previewCharacter?.campaignCharacterId ?? ''"
    :data-preview-cell="picked ? `${picked.rowNo},${picked.colNo}` : ''"
    :data-canvas-token-count="canvasTokens.length"
  >
    <div class="place-picker-head">
      <el-text size="small" type="info">章节</el-text>
      <el-select
        v-model="chapterNo"
        class="place-picker-chapter"
        placeholder="选择章节"
        data-testid="campaign-place-picker-chapter"
        @change="onChapterChange"
      >
        <el-option
          v-for="ch in chapters"
          :key="ch.chapterNo"
          :label="chapterLabel(ch)"
          :value="ch.chapterNo"
        />
      </el-select>
      <el-text size="small" type="info" data-testid="campaign-place-picker-hint">
        在地图上点一格选中位置（0 起坐标；绿色格 = 已选）
        <template v-if="previewCharacter">；点中的格上会画出「{{ previewCharacter.characterName ?? previewCharacter.campaignCharacterId }}」的立绘</template>
      </el-text>
    </div>

    <div v-loading="loading" class="place-picker-canvas">
      <el-empty v-if="errorText" :description="errorText" :image-size="60" />
      <el-empty v-else-if="!hasMap" description="这一章还没有地图" :image-size="60" />
      <template v-else>
        <CampaignBoard3D
          v-if="use3d"
          ref="board3dRef"
          :row-count="rowCount"
          :col-count="colCount"
          :chapter-no="chapterNo"
          :cells="cells"
          :buildings="buildings"
          :tokens="canvasTokens"
          :reachable="pickedCells"
          reachable-label="已选格"
          :target-character-ids="previewTargetIds"
          :busy="loading"
          @cell-click="onCellClick"
          @token-click="onTokenClick"
        />
        <CampaignBoardCanvas
          v-else
          :row-count="rowCount"
          :col-count="colCount"
          :chapter-no="chapterNo"
          :cells="cells"
          :buildings="buildings"
          :tokens="canvasTokens"
          :reachable="pickedCells"
          reachable-label="已选格"
          :target-character-ids="previewTargetIds"
          :busy="loading"
          @cell-click="onCellClick"
          @token-click="onTokenClick"
        />
      </template>
    </div>

    <div class="place-picker-foot">
      <el-text v-if="picked" size="small" type="success" data-testid="campaign-place-picker-picked">
        已选：第 {{ chapterNo }} 章 ({{ picked.rowNo }}, {{ picked.colNo }})
      </el-text>
      <el-text v-else size="small" type="info">还没有选位置</el-text>
      <el-button v-if="picked" link type="primary" data-testid="campaign-place-picker-clear" @click="clearPick">
        清除选择
      </el-button>
    </div>
  </div>
</template>

<style scoped>
.place-picker {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.place-picker-head {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.place-picker-chapter {
  width: 260px;
}
/* 画布要一个确定高度：three 的 canvas 不会按内容撑开 */
.place-picker-canvas {
  height: 400px;
  min-height: 400px;
}
.place-picker-foot {
  display: flex;
  align-items: center;
  gap: 10px;
}
</style>
