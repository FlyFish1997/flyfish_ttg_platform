<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { chapterApi, mapApi, scenarioApi } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { dict } from '../../stores/dict'
import type { MapView } from '../../api/types'

/**
 * 地图列表 + 建图（契约 §6）。
 *
 * 两条口径写死在界面上（不是我发明的规则，是契约 §6.2 冻结的）：
 * - 建图**一次性生成 n×m 个格子**，尺寸 `1..200` 且 `n×m ≤ 40000`，超限后端给 `40005`；
 * - 一个章节只能有一张图（`uq_t_map_chapter`），重复建图后端给 `40904`。
 */
const router = useRouter()

interface ChapterOption {
  chapterId: string
  label: string
}

interface MapForm {
  chapterId: string
  mapName: string
  rowCount: number | undefined
  colCount: number | undefined
  mapType: string
  effectDesc: string
}

const maps = ref<MapView[]>([])
const chapterOptions = ref<ChapterOption[]>([])
const loading = ref(false)
const chapterLoading = ref(false)
const errorText = ref('')
const chapterErrorText = ref('')

const dialogVisible = ref(false)
const saving = ref(false)

const form = reactive<MapForm>({
  chapterId: '',
  mapName: '',
  rowCount: 5,
  colCount: 5,
  mapType: '',
  effectDesc: ''
})

const mapTypeItems = computed(() => dict.items('MAP_TYPE'))
const chapterNameById = computed(() => {
  const m = new Map<string, string>()
  for (const opt of chapterOptions.value) {
    m.set(opt.chapterId, opt.label)
  }
  return m
})
const cellTotal = computed(() => (form.rowCount ?? 0) * (form.colCount ?? 0))

/** 与后端 `MapDefaults` 同一条判据：`1..200` 且 `n×m ≤ 40000`（越界 → 40005）。 */
const dimensionError = computed(() => {
  const r = form.rowCount
  const c = form.colCount
  if (r === undefined || c === undefined || !Number.isInteger(r) || !Number.isInteger(c) || r < 1 || c < 1) {
    return '行数与列数必须是 ≥1 的整数'
  }
  if (r > 200 || c > 200) {
    return '行数与列数各自最大 200（超出后端返回 40005）'
  }
  if (r * c > 40000) {
    return `格子总数 ${r * c} 超过上限 40000（后端返回 40005）`
  }
  return ''
})

async function loadMaps(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    maps.value = await mapApi.listMine()
  } catch (e) {
    errorText.value = e instanceof ApiError ? e.message : '加载地图列表失败，请稍后再试'
  } finally {
    loading.value = false
  }
}

/** 建图要选章节：可选范围 = 我名下剧本里的章节 ∪ 我建的独立章节。 */
async function loadChapters(): Promise<void> {
  chapterLoading.value = true
  chapterErrorText.value = ''
  try {
    const scenarios = await scenarioApi.listMine()
    const chapterLists = await Promise.all(scenarios.map((s) => scenarioApi.listChapters(s.scenarioId)))
    const standalone = await chapterApi.listMineStandalone()

    const options: ChapterOption[] = []
    scenarios.forEach((s, index) => {
      const chapters = chapterLists[index]
      if (!chapters) {
        return
      }
      for (const ch of chapters) {
        options.push({
          chapterId: ch.chapterId,
          label: `${s.scenarioName} / 第 ${ch.chapterNo ?? '?'} 章 ${ch.chapterName}`
        })
      }
    })
    for (const ch of standalone) {
      options.push({ chapterId: ch.chapterId, label: `独立章节 / ${ch.chapterName}` })
    }
    chapterOptions.value = options
  } catch (e) {
    chapterErrorText.value = e instanceof ApiError ? e.message : '加载章节列表失败，无法选章节建图'
  } finally {
    chapterLoading.value = false
  }
}

function openCreate(): void {
  form.chapterId = chapterOptions.value[0]?.chapterId ?? ''
  form.mapName = ''
  form.rowCount = 5
  form.colCount = 5
  form.mapType = mapTypeItems.value[0]?.itemCode ?? ''
  form.effectDesc = ''
  dialogVisible.value = true
}

async function submit(): Promise<void> {
  if (!form.chapterId) {
    ElMessage.warning('请选择章节')
    return
  }
  if (!form.mapName.trim()) {
    ElMessage.warning('地图名必填')
    return
  }
  if (!form.mapType) {
    ElMessage.warning('地图类型必填（取自字典 MAP_TYPE）')
    return
  }
  const rowCount = form.rowCount
  const colCount = form.colCount
  if (rowCount === undefined || colCount === undefined || dimensionError.value !== '') {
    ElMessage.warning(dimensionError.value || '行数与列数必填')
    return
  }

  saving.value = true
  try {
    const created = await mapApi.create({
      chapterId: form.chapterId,
      mapName: form.mapName.trim(),
      rowCount,
      colCount,
      mapType: form.mapType,
      effectDesc: form.effectDesc.trim() || undefined
    })
    ElMessage.success(`建图成功：服务端已一次性生成 ${created.rowCount}×${created.colCount} 个格子`)
    dialogVisible.value = false
    await loadMaps()
    await router.push(`/maps/${created.mapId}`)
  } catch (e) {
    // 章节已有地图 → 40904；不是我的章节 → 40302 / 40402；尺寸越界 → 40005。照原样显示后端文案
    ElMessage.error(e instanceof ApiError ? e.message : '建图失败，请稍后再试')
  } finally {
    saving.value = false
  }
}

function fmt(t: string | null): string {
  return t ? t.replace('T', ' ').slice(0, 19) : '—'
}

function dictTagStyle(dictType: string, code: string | null | undefined): Record<string, string> {
  const color = dict.color(dictType, code)
  return color ? { backgroundColor: color, borderColor: color, color: '#fff' } : {}
}

onMounted(() => {
  void loadMaps()
  void loadChapters()
})
</script>

<template>
  <div class="page">
    <el-card>
      <template #header>
        <div class="head">
          <span>我的地图</span>
          <el-button type="primary" :disabled="chapterOptions.length === 0" @click="openCreate">建图</el-button>
        </div>
      </template>

      <el-text size="small" type="info" class="hint">
        地图挂在章节上，一个章节只能有一张图（重复建图 → 40904）。建图时服务端<b>一次性生成 n×m 个格子</b>
        （默认 地面 / 可通行 / 消耗 1）；尺寸上限：行列各 1..200 且 n×m ≤ 40000。
      </el-text>

      <el-alert v-if="errorText" :title="errorText" type="error" :closable="false" class="alert" />
      <el-alert
        v-if="chapterErrorText"
        :title="`${chapterErrorText}（选章节下拉会是空的）`"
        type="warning"
        :closable="false"
        class="alert"
      />

      <el-table v-loading="loading" :data="maps" border>
        <el-table-column prop="mapName" label="地图名" min-width="160">
          <template #default="{ row }">
            <el-button link type="primary" @click="router.push(`/maps/${row.mapId}`)">{{ row.mapName }}</el-button>
          </template>
        </el-table-column>
        <el-table-column label="所属章节" min-width="220">
          <template #default="{ row }">
            {{ chapterNameById.get(row.chapterId) ?? row.chapterId }}
          </template>
        </el-table-column>
        <el-table-column label="类型" width="110">
          <template #default="{ row }">{{ dict.label('MAP_TYPE', row.mapType) }}</template>
        </el-table-column>
        <el-table-column label="尺寸(行×列)" width="120">
          <template #default="{ row }">{{ row.rowCount }} × {{ row.colCount }}</template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag size="small" :style="dictTagStyle('ENABLE_STATUS', row.status)">
              {{ dict.label('ENABLE_STATUS', row.status) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="创建时间" width="170">
          <template #default="{ row }">{{ fmt(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="120" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="router.push(`/maps/${row.mapId}`)">格子 / 落位</el-button>
          </template>
        </el-table-column>

        <template #empty>
          <el-empty description="还没有地图，点右上角「建图」（需要先有章节）" />
        </template>
      </el-table>
    </el-card>

    <el-dialog v-model="dialogVisible" title="建图" width="640px">
      <el-form label-width="110px">
        <el-form-item label="章节" required>
          <el-select
            v-model="form.chapterId"
            :loading="chapterLoading"
            filterable
            placeholder="选一个我名下的章节"
            class="w420"
          >
            <el-option v-for="opt in chapterOptions" :key="opt.chapterId" :label="opt.label" :value="opt.chapterId" />
          </el-select>
        </el-form-item>
        <el-form-item label="地图名" required>
          <el-input v-model="form.mapName" maxlength="200" show-word-limit placeholder="地图名" />
        </el-form-item>
        <el-form-item label="行数 × 列数" required>
          <div class="dims">
            <el-input-number v-model="form.rowCount" :min="1" :max="200" />
            <span class="times">×</span>
            <el-input-number v-model="form.colCount" :min="1" :max="200" />
            <el-text size="small" type="info">共 {{ cellTotal }} 格（上限 40000）</el-text>
          </div>
        </el-form-item>
        <el-form-item label="地图类型" required>
          <el-select v-model="form.mapType" placeholder="取字典 MAP_TYPE" class="w240">
            <el-option
              v-for="item in mapTypeItems"
              :key="item.itemCode"
              :label="item.itemLabel"
              :value="item.itemCode"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="效果说明">
          <el-input v-model="form.effectDesc" type="textarea" :rows="3" placeholder="可留空" />
        </el-form-item>
      </el-form>

      <el-alert v-if="dimensionError" :title="dimensionError" type="error" :closable="false" class="alert" />
      <el-alert
        type="info"
        :closable="false"
        title="尺寸建完不可改（后端 PUT 的入参里根本没有尺寸字段）——要改尺寸就换一张图。"
      />

      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" :disabled="dimensionError !== ''" @click="submit">
          建图（生成 {{ cellTotal }} 格）
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.page {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.hint {
  display: block;
  margin-bottom: 12px;
}
.alert {
  margin-bottom: 12px;
}
.w240 {
  width: 240px;
}
.w420 {
  width: 420px;
}
.dims {
  display: flex;
  align-items: center;
  gap: 8px;
}
.times {
  color: var(--el-text-color-secondary);
}
</style>
