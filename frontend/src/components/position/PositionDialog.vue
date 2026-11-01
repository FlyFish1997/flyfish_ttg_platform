<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { positionApi } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { dict } from '../../stores/dict'
import PositionMapCanvas from './PositionMapCanvas.vue'
import type { PositionMapDetailView, PositionMapOptionView } from '../../api/types'

/**
 * 角色「站位」面板（`docs/接口契约.md` **§33.2 / §33.4**，批次 26 · D16）。
 *
 * 双端复用一个组件：**店家给 NPC 卡放位**、**玩家给自己的玩家卡放位**——权限由后端按卡主判
 * （读 `40406`、地图不在可用范围 `40407`），前端只在卡主可见的页面挂入口。
 *
 * 一条链路：
 * 1. 地图下拉 = `GET /api/characters/{id}/position/maps`（玩家只含在团且未结束战役的图；店家只含自己的图）；
 * 2. 网格 = `GET .../position/maps/{mapId}`（地形 + 生效落位 + 当前位置，服务端不合并，画布按落位覆盖地形画）；
 * 3. 点格子 = `PUT /api/characters/{id}/position` 放位 / 移动（写接口与判定**批次 7/8 冻结，一行未改**）；
 * 4. 「离场」= `POST .../position/leave?mapId=` → `status = OFF_MAP`（行保留，不物理删）。
 *
 * 口径照后端错误码给 hint（§33.4）：`40009` 目标不可通行 / `40913` 同格已有人 /
 * `40915` 体力不足 / `40909` 没进建筑不能走建筑格 / `40910` 建筑内不能直接走出去 /
 * `40911` 进出建筑必须经过出入口。失败一律显示后端 `message` + 错误码。
 */

const props = defineProps<{
  modelValue: boolean
  /** 要放位的角色卡（NPC / 玩家卡都走同一套端点）。 */
  characterId: string
  /** 卡名（标题用；可缺省）。 */
  characterName?: string
}>()

const emit = defineEmits<{ 'update:modelValue': [boolean] }>()

const visible = computed({
  get: () => props.modelValue,
  set: (v: boolean) => emit('update:modelValue', v)
})

// ---------- 错误文案 ----------

function hintOf(code: number): string {
  switch (code) {
    case 40000:
      return '参数不合法（mapId 必填 / 坐标必填）'
    case 40003:
      return '坐标超出地图范围（格子从 0 开始）'
    case 40009:
      return '目标格不可通行（墙 / 障碍 / 水域等）'
    case 40302:
      return '只有角色卡的卡主能放位 / 移动 / 离场'
    case 40406:
      return '角色卡不可见（不存在或不属于你）'
    case 40407:
      return '地图不在可用范围（店家只能用自己名下的图；玩家只能用自己在团且未结束战役的图）'
    case 40410:
      return '这张图上还没有位置记录（先点一个格子放位）'
    case 40909:
      return '还没进入建筑，不能在建筑格上行动（先从出入口进去）'
    case 40910:
      return '正在建筑内，不能直接走到建筑外（要从出入口格出去）'
    case 40911:
      return '进出建筑必须经过出入口格（▲）'
    case 40913:
      return '这一格已经有别的角色了'
    case 40915:
      return '体力点不足，走不进这一格（移动会扣体力）'
    // 批次 64（契约 §64.6 / ③.3）：本面板的地图下拉能选到别的图，但**跨图换位**要走主持人入口
    // `POST /campaigns/{id}/actions/transfer-chapter`（会消耗该角色本回合，且要求是它的回合）。
    case 40953:
      return '跨章节换位请用主持人的「换章落位」（会消耗该角色本回合）；这里只做同图移动'
    default:
      return ''
  }
}

function errText(e: unknown): string {
  if (e instanceof ApiError) {
    const hint = hintOf(e.code)
    return `${e.message}（错误码 ${e.code}）${hint ? '，' + hint : ''}`
  }
  return e instanceof Error ? e.message : '操作失败，请稍后再试'
}

// ---------- 状态 ----------

const maps = ref<PositionMapOptionView[]>([])
const mapId = ref('')
const detail = ref<PositionMapDetailView | null>(null)

const loadingMaps = ref(false)
const loadingMap = ref(false)
const acting = ref(false)
const errorText = ref('')

const currentMap = computed(() => maps.value.find((m) => m.mapId === mapId.value) ?? null)
const position = computed(() => detail.value?.position ?? null)

/** 地图来源：玩家看「战役」；店家看「剧本 / 章节」（独立章节的图没有剧本名）。 */
const mapSourceText = computed(() => {
  const m = currentMap.value
  if (!m) {
    return '—'
  }
  if (m.campaignName) {
    return `战役：${m.campaignName}`
  }
  const parts = [m.scenarioName, m.chapterName].filter(Boolean)
  return parts.length > 0 ? parts.join(' / ') : '独立章节'
})

const hasPosition = computed(() => position.value !== null)
const onMap = computed(() => position.value?.status === 'ON_MAP')

/** 地图下拉文案：玩家带战役名；店家带剧本 / 章节名（都没有就只显示图名）。 */
function mapLabel(m: PositionMapOptionView): string {
  const parts: string[] = [m.mapName]
  if (m.campaignName) {
    parts.push(`战役：${m.campaignName}`)
  } else if (m.scenarioName || m.chapterName) {
    parts.push([m.scenarioName, m.chapterName].filter(Boolean).join(' / '))
  }
  return parts.join(' · ')
}

function numText(v: number | null | undefined): string {
  return v === null || v === undefined ? '—' : String(v)
}

const coordText = computed(() => {
  const p = position.value
  if (!p || p.rowNo === null || p.colNo === null) {
    return '未放位'
  }
  return `(${p.rowNo}, ${p.colNo})`
})

const insideText = computed(() => {
  const p = position.value
  if (!p) {
    return '—'
  }
  return p.insideBuilding ? '是（建筑内）' : '否'
})

const staminaText = computed(() => {
  const p = position.value
  if (!p) {
    return '—'
  }
  return `${numText(p.staminaPoint)} / ${numText(p.maxStaminaPoint)}`
})

const statusText = computed(() => {
  const p = position.value
  if (!p) {
    return '未放位'
  }
  return dict.label('POSITION_STATUS', p.status) || p.status
})

// ---------- 读 ----------

/**
 * 读请求的**代次**（两个独立计数器）：
 * - `mapSeq`：面板打开时先自动载入第一张图，用户可能立刻改选另一张——两个 `mapDetail`
 *   响应回来的顺序不保证，晚到的旧响应会把新图覆盖掉；不是最新代次的响应直接丢弃。
 * - `mapsSeq`：同样防「重开面板后旧的地图列表响应晚到」。
 * 丢弃时**连错误与 loading 标志一起不管**（由最新那次请求负责收尾）。
 */
let mapSeq = 0
let mapsSeq = 0

async function loadMap(): Promise<void> {
  const seq = ++mapSeq
  if (!mapId.value || !props.characterId) {
    detail.value = null
    loadingMap.value = false
    return
  }
  loadingMap.value = true
  errorText.value = ''
  try {
    const data = await positionApi.mapDetail(props.characterId, mapId.value)
    if (seq !== mapSeq) {
      return
    }
    detail.value = data
  } catch (e) {
    if (seq !== mapSeq) {
      return
    }
    detail.value = null
    errorText.value = errText(e)
  } finally {
    if (seq === mapSeq) {
      loadingMap.value = false
    }
  }
}

async function loadMaps(): Promise<void> {
  const seq = ++mapsSeq
  loadingMaps.value = true
  errorText.value = ''
  detail.value = null
  maps.value = []
  mapId.value = ''
  try {
    await dict.load()
    const list = (await positionApi.maps(props.characterId)) ?? []
    if (seq !== mapsSeq) {
      return
    }
    maps.value = list
    if (maps.value.length > 0) {
      mapId.value = maps.value[0].mapId
      await loadMap()
    }
  } catch (e) {
    if (seq !== mapsSeq) {
      return
    }
    maps.value = []
    errorText.value = errText(e)
  } finally {
    if (seq === mapsSeq) {
      loadingMaps.value = false
    }
  }
}

watch(
  () => props.modelValue,
  (open) => {
    if (open) {
      void loadMaps()
    }
  }
)

function onMapChange(): void {
  void loadMap()
}

// ---------- 写：放位 / 移动 / 离场 ----------

function onCellClick(rowNo: number, colNo: number): void {
  void placeAt(rowNo, colNo)
}

async function placeAt(rowNo: number, colNo: number): Promise<void> {
  if (!mapId.value) {
    errorText.value = '请先选择地图'
    return
  }
  if (position.value && position.value.rowNo === rowNo && position.value.colNo === colNo) {
    ElMessage.info(`角色已经站在 (${rowNo}, ${colNo}) 这一格`)
    return
  }
  acting.value = true
  errorText.value = ''
  try {
    const placed = await positionApi.place(props.characterId, { mapId: mapId.value, rowNo, colNo })
    const moved = hasPosition.value
    ElMessage.success(
      moved
        ? `已移动到 (${placed.rowNo}, ${placed.colNo})；体力 ${numText(placed.staminaPoint)} / ${numText(
            placed.maxStaminaPoint
          )}`
        : `已放置到 (${placed.rowNo}, ${placed.colNo})；体力 ${numText(placed.staminaPoint)} / ${numText(
            placed.maxStaminaPoint
          )}`
    )
    await loadMap()
  } catch (e) {
    // 40009 / 40913 / 40915 / 40909-40911 —— 面板不关，显示后端文案与错误码
    errorText.value = errText(e)
  } finally {
    acting.value = false
  }
}

async function doLeave(): Promise<void> {
  if (!mapId.value) {
    return
  }
  try {
    await ElMessageBox.confirm(
      `确定让「${props.characterName || '这个角色'}」从这张地图离场吗？离场后状态变为「已离场」（${dict.label(
        'POSITION_STATUS',
        'OFF_MAP'
      ) || 'OFF_MAP'}），历史行保留；再次放位可以重新站上去。`,
      '离场',
      { type: 'warning', confirmButtonText: '确认离场', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  acting.value = true
  errorText.value = ''
  try {
    await positionApi.leave(props.characterId, mapId.value)
    ElMessage.success('已离场（OFF_MAP）：这张图上的位置状态不再是「在图上」')
    await loadMap()
  } catch (e) {
    errorText.value = errText(e)
  } finally {
    acting.value = false
  }
}
</script>

<template>
  <el-dialog
    v-model="visible"
    :title="`站位：${characterName || characterId}`"
    width="880px"
    top="5vh"
    data-testid="position-dialog"
  >
    <el-alert v-if="errorText" :title="errorText" type="error" :closable="false" class="alert" data-testid="position-error" />

    <div class="toolbar">
      <span class="label">地图</span>
      <el-select
        v-model="mapId"
        filterable
        clearable
        :loading="loadingMaps"
        placeholder="选择地图（按你的可用范围列出）"
        class="map-select"
        data-testid="position-map-select"
        @change="onMapChange"
      >
        <el-option v-for="m in maps" :key="m.mapId" :label="mapLabel(m)" :value="m.mapId" />
      </el-select>
      <el-button :loading="loadingMap" data-testid="position-refresh" @click="loadMap">刷新</el-button>
      <el-button
        type="warning"
        :loading="acting"
        :disabled="!hasPosition || !onMap || !mapId"
        data-testid="position-leave"
        @click="doLeave"
      >
        离场
      </el-button>
    </div>

    <el-alert
      v-if="!loadingMaps && maps.length === 0"
      type="info"
      :closable="false"
      class="alert"
      data-testid="position-no-maps"
      title="没有可用的地图：店家需要先有自己的地图；玩家需要先在团（且战役未结束）的战役所挂剧本下已有地图。"
    />

    <el-skeleton v-if="loadingMaps || loadingMap" :rows="6" animated />

    <template v-else-if="detail">
      <el-descriptions :column="3" border class="summary" data-testid="position-summary">
        <el-descriptions-item label="当前地图">
          <span data-testid="position-current-map">{{ detail.map.mapName }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="地图来源">
          <span data-testid="position-map-source">{{ mapSourceText }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="地图尺寸">
          {{ detail.map.rowCount }} × {{ detail.map.colCount }}
        </el-descriptions-item>
        <el-descriptions-item label="当前坐标">
          <b data-testid="position-coord">{{ coordText }}</b>
        </el-descriptions-item>
        <el-descriptions-item label="在建筑内">
          <span data-testid="position-inside">{{ insideText }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="位置状态">
          <span data-testid="position-status">{{ statusText }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="体力">
          <span data-testid="position-stamina">{{ staminaText }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="地图类型">
          {{ dict.label('MAP_TYPE', detail.map.mapType) || detail.map.mapType }}
        </el-descriptions-item>
        <el-descriptions-item label="操作提示">
          点格子 = 放位 / 移动（红色描边 ◆ 是当前站位）
        </el-descriptions-item>
      </el-descriptions>

      <PositionMapCanvas :detail="detail" :busy="acting || loadingMap" @cell-click="onCellClick" />

      <el-text size="small" type="info" class="note">
        只读画布：点一格发出「放位 / 移动」，判定全在服务端（不可通行 40009、同格已有人 40913、
        体力不足 40915、进出建筑 40909 / 40910 / 40911）。移动会**扣体力**；▲ 是出入口，◆ 是当前站位。
        离场只改状态为「已离场」，不删历史行。
      </el-text>
    </template>

    <el-empty v-else-if="!loadingMaps && maps.length > 0" description="没有读到这张图的定位数据" />

    <template #footer>
      <el-button data-testid="position-close" @click="visible = false">关闭</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.alert {
  margin-bottom: 12px;
}
.toolbar {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 12px;
}
.label {
  font-size: 13px;
  color: var(--el-text-color-regular);
}
.map-select {
  width: 360px;
}
.summary {
  margin-bottom: 12px;
}
.note {
  display: block;
  margin-top: 10px;
}
</style>
