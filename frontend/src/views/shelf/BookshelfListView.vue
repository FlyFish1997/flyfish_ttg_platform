<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { ApiError } from '../../api/client'
import { shelfApi } from '../../api/endpoints'
import type { BookshelfView } from '../../api/types'
import { dict } from '../../stores/dict'

/**
 * 我的书架（店家的东西）。
 *
 * 书架没有删除接口，所以本页只做「建 / 改名 / 启用停用」。
 * 批次 27（契约 §34.2 / D43-③）起「停用」有明确语义：**停用后不能开新团**（新建战役的下拉不再出现
 * 本书架上的剧本，后端也会拒 `40931`）；**进行中战役不受影响**，上架关系也不变。Q-58 的口径由本批补齐。
 */
const router = useRouter()

type TagType = 'primary' | 'success' | 'warning' | 'info' | 'danger'

const rows = ref<BookshelfView[]>([])
const loading = ref(false)
const acting = ref(false)
const errorText = ref('')

const createVisible = ref(false)
const createForm = reactive({ bookshelfName: '' })

const editVisible = ref(false)
const editId = ref('')
const editName = ref('')

function hintOf(code: number): string {
  switch (code) {
    case 40000:
      return '书架名称不合法（≤ 200 字）'
    case 40300:
      return '需要店家（或管理员）账号才能管理书架'
    case 40302:
      return '只能操作自己的书架'
    case 40403:
      return '书架不存在'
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

function fail(e: unknown): void {
  errorText.value = errText(e)
  ElMessage.error(errorText.value)
}

function fmt(v: string | null | undefined): string {
  return v ? new Date(v).toLocaleString() : '—'
}

function statusTag(status: string): TagType {
  return status === 'ENABLED' ? 'success' : 'info'
}

async function load(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    rows.value = (await shelfApi.listMine()) ?? []
  } catch (e) {
    errorText.value = errText(e)
  } finally {
    loading.value = false
  }
}

function openDetail(row: BookshelfView): void {
  void router.push({ name: 'bookshelf-detail', params: { bookshelfId: row.bookshelfId } })
}

function openEdit(row: BookshelfView): void {
  editId.value = row.bookshelfId
  editName.value = row.bookshelfName
  editVisible.value = true
}

async function doCreate(): Promise<void> {
  const name = createForm.bookshelfName.trim()
  if (!name) {
    ElMessage.warning('请填写书架名称')
    return
  }
  acting.value = true
  errorText.value = ''
  try {
    await shelfApi.create(name)
    ElMessage.success('书架已创建（默认启用）')
    createVisible.value = false
    createForm.bookshelfName = ''
    await load()
  } catch (e) {
    fail(e)
  } finally {
    acting.value = false
  }
}

async function doEdit(): Promise<void> {
  const name = editName.value.trim()
  if (!name) {
    ElMessage.warning('请填写书架名称')
    return
  }
  acting.value = true
  errorText.value = ''
  try {
    await shelfApi.update(editId.value, name)
    ElMessage.success('已保存')
    editVisible.value = false
    await load()
  } catch (e) {
    fail(e)
  } finally {
    acting.value = false
  }
}

async function doToggle(row: BookshelfView): Promise<void> {
  acting.value = true
  errorText.value = ''
  try {
    if (row.status === 'ENABLED') {
      await shelfApi.disable(row.bookshelfId)
      ElMessage.success('已停用：停用后不能开新团（进行中战役不受影响）')
    } else {
      await shelfApi.enable(row.bookshelfId)
      ElMessage.success('已启用：可以再开新团了')
    }
    await load()
  } catch (e) {
    fail(e)
  } finally {
    acting.value = false
  }
}

onMounted(() => {
  void dict.load()
  void load()
})
</script>

<template>
  <el-card>
    <template #header>
      <div class="card-header">
        <span>我的书架</span>
        <el-button type="primary" @click="createVisible = true">新建书架</el-button>
      </div>
    </template>

    <el-alert
      type="info"
      :closable="false"
      title="书架可以随时停用 / 启用。停用后不能开新团（进行中战役不受影响），上架关系不变；重新启用后即可再开新团。"
      class="alert"
    />
    <el-alert v-if="errorText" :title="errorText" type="error" :closable="false" class="alert" />

    <el-table v-loading="loading" :data="rows" border>
      <el-table-column label="书架名称" min-width="200">
        <template #default="{ row }">
          <el-link type="primary" @click="openDetail(row)">{{ row.bookshelfName }}</el-link>
        </template>
      </el-table-column>
      <el-table-column label="状态" min-width="240">
        <template #default="{ row }">
          <el-tag :type="statusTag(row.status)">{{ dict.label('BOOKSHELF_STATUS', row.status) }}</el-tag>
          <el-text v-if="row.status === 'DISABLED'" size="small" type="warning" class="status-hint">
            停用后不能开新团（进行中战役不受影响）
          </el-text>
        </template>
      </el-table-column>
      <el-table-column label="创建时间" width="180">
        <template #default="{ row }">{{ fmt(row.createdAt) }}</template>
      </el-table-column>
      <el-table-column label="更新时间" width="180">
        <template #default="{ row }">{{ fmt(row.updatedAt) }}</template>
      </el-table-column>
      <el-table-column label="书架ID" min-width="200" prop="bookshelfId" />
      <el-table-column label="操作" width="230" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" @click="openDetail(row)">详情 / 上架</el-button>
          <el-button link type="primary" @click="openEdit(row)">改名</el-button>
          <!-- 批次 27（§34.2 / D43-③）：按钮旁用 tooltip 说明「停用挡住什么」，停用状态的行另有文字提示。 -->
          <el-tooltip
            v-if="row.status === 'ENABLED'"
            content="停用后不能开新团（进行中战役不受影响）"
            placement="top"
          >
            <el-button link type="warning" @click="doToggle(row)">停用</el-button>
          </el-tooltip>
          <el-tooltip v-else content="启用后可以再开新团" placement="top">
            <el-button link type="success" @click="doToggle(row)">启用</el-button>
          </el-tooltip>
        </template>
      </el-table-column>
      <template #empty>
        <el-empty description="还没有书架。点右上角「新建书架」开始，然后在书架详情里上架剧本。" />
      </template>
    </el-table>

    <el-dialog v-model="createVisible" title="新建书架" width="480px">
      <el-form label-width="90px">
        <el-form-item label="书架名称">
          <el-input v-model="createForm.bookshelfName" placeholder="必填，≤ 200 字" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" :loading="acting" @click="doCreate">创建</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="editVisible" title="书架改名" width="480px">
      <el-form label-width="90px">
        <el-form-item label="书架名称">
          <el-input v-model="editName" placeholder="必填，≤ 200 字" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="editVisible = false">取消</el-button>
        <el-button type="primary" :loading="acting" @click="doEdit">保存</el-button>
      </template>
    </el-dialog>
  </el-card>
</template>

<style scoped>
.card-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.alert {
  margin-bottom: 12px;
}
.status-hint {
  display: block;
  margin-top: 4px;
  line-height: 1.4;
}
</style>
