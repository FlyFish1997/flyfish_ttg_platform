<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { characterApi, playerApi, professionApi, raceApi } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { dict } from '../../stores/dict'
import CharacterItemsPanel from './CharacterItemsPanel.vue'
import type { PlayerBriefView, PlayerCharacterView, ProfessionView, RaceView } from '../../api/types'

/**
 * 我的角色卡（`docs/接口契约.md` §14.2，`/api/characters`）。**玩家侧主页面**。
 *
 * 四条口径直接体现在实现里：
 * 1. **只有身份类字段**：数值（等级 / 经验 / 五项属性 / 资源点）**只在店家建 NPC 卡时写入**
 *    （契约 §25.9）；玩家卡建卡不写数值，出参里这 17 个字段恒为 `null`（§25.4），
 *    所以本页**一个数值输入框都没有**——不是漏了，是加了就是错的；
 * 2. **只改非空项**（与 NPC 共用同一套 `CharacterService`）：编辑**只提交真正改动过的字段**，
 *    "清空一个原有值"在后端没有口径（传空串会被当成值写进去），所以给明确提示而不是静默失败；
 * 3. **转让 = 这张卡不再属于我**：接收方必须是**玩家**账号（转给店家/管理员、转给自己都是 `40000`），
 *    选人走 §14.5 的 `GET /api/players?keyword=`（**keyword ≥ 2 字、最多 20 条**——这是契约里有意的隐私限制，
 *    所以下拉是"远程搜索"而不是一次性列全部玩家）。
 * 4. **物品面板复用 `CharacterItemsPanel`**（§26.5，批次 19 补上）：玩家卡与 NPC 卡共用同一条
 *    `/api/characters/{id}/items`（§26.3），权限按卡主由后端判；本页只在行上加「物品」入口，
 *    弹窗里挂同一个组件、**关闭即卸载**——再次打开重新拉取，避免展示上一次的陈旧行。
 * 5. **种族 / 职业是启用项下拉**（批次 20 · §27.6）：建卡表单不再手填 ID，选项显示名称、值用 ID；
 *    列表 / 详情显示名称，**拿不到名称回退 ID**。两个定义列表默认只返回启用项（§27.1）；
 *    加载失败时降级为手填 ID，**不挡建卡**。
 *
 * ⚠️ 交接点：本页 import 的 `characterApi` / `playerApi` / `PlayerCharacterView` / `PlayerBriefView`
 * 由 Lead 串行加进 `src/api/endpoints.ts` + `types.ts`（该目录是冻结契约，我不动）。
 */
const list = ref<PlayerCharacterView[]>([])
const loading = ref(false)
const errorText = ref('')

// ---- 新建 / 编辑 ----
const dialogVisible = ref(false)
const saving = ref(false)
/** 非空 = 编辑态；空 = 新建态。 */
const editingId = ref('')
const editingOriginal = ref<PlayerCharacterView | null>(null)
const form = reactive({
  characterName: '',
  gender: '',
  raceId: '',
  professionId: '',
  portraitUrl: '',
  background: ''
})

// ---- 详情（只读抽屉）----
const detailVisible = ref(false)
const detail = ref<PlayerCharacterView | null>(null)
const detailLoading = ref(false)

// ---- 物品（批次 19：复用 NPC 详情页那块面板，§26.5）----
const itemsVisible = ref(false)
const itemsRow = ref<PlayerCharacterView | null>(null)

// ---- 转让 ----
const transferVisible = ref(false)
const transferId = ref('')
const transferName = ref('')
const transferToUserId = ref('')
const acting = ref(false)
/** 选人下拉的候选（§14.5：只返回玩家，最多 20 条）。 */
const playerOptions = ref<PlayerBriefView[]>([])
const playerSearching = ref(false)
const playerSearchHint = ref('')

const genderItems = computed(() => dict.items('GENDER'))

/**
 * 种族 / 职业**定义**（批次 20 · 契约 §27）：建卡下拉的数据源，列表 / 详情也用它把 ID 显示成名称。
 *
 * 两个列表默认只返回**启用项**（§27.1）。加载失败**不挡建卡**：那一项降级成手填 ID
 * （§27.6「加载失败时降级为可手填输入」），显示处按「拿不到名称回退 ID」。
 */
const raceDefs = ref<RaceView[]>([])
const professionDefs = ref<ProfessionView[]>([])
const defsLoading = ref(false)
const raceDefsError = ref('')
const professionDefsError = ref('')

const raceDefById = computed(() => {
  const m = new Map<string, RaceView>()
  for (const r of raceDefs.value) {
    m.set(r.raceId, r)
  }
  return m
})
const professionDefById = computed(() => {
  const m = new Map<string, ProfessionView>()
  for (const p of professionDefs.value) {
    m.set(p.professionId, p)
  }
  return m
})

/** 下拉选项文案：**显示名称，值用 ID**（§27.6）；名称取不到退成 ID。 */
function raceLabel(r: RaceView): string {
  return r.raceName?.trim() || r.raceId
}

function professionLabel(p: ProfessionView): string {
  return p.professionName?.trim() || p.professionId
}

/** 列表 / 详情显示用：先查名称，**拿不到名称回退 ID**（§27.6）。 */
function raceNameOf(raceId: string | null | undefined): string {
  if (!raceId) {
    return '—'
  }
  const def = raceDefById.value.get(raceId)
  return def ? raceLabel(def) : raceId
}

function professionNameOf(professionId: string | null | undefined): string {
  if (!professionId) {
    return '—'
  }
  const def = professionDefById.value.get(professionId)
  return def ? professionLabel(def) : professionId
}

/** 定义列表读不到时，在弹窗里说清「已降级为手填、不影响建卡」（§27.6）。 */
const defsErrorText = computed(() => {
  const parts = [raceDefsError.value, professionDefsError.value].filter(Boolean)
  return parts.length > 0 ? `${parts.join('；')}（已降级为手填 ID，不影响建卡）` : ''
})

const detailRows = computed<{ label: string; value: string }[]>(() => {
  const c = detail.value
  if (!c) {
    return []
  }
  return [
    { label: '角色卡ID', value: c.characterId },
    { label: '归属方(userId)', value: c.userId },
    { label: '类别', value: dict.label('CHARACTER_KIND', c.characterKind) },
    { label: '状态', value: dict.label('CHARACTER_STATUS', c.status) },
    { label: '角色名', value: c.characterName },
    { label: '性别', value: dict.label('GENDER', c.gender) || '—' },
    { label: '种族', value: raceNameOf(c.raceId) },
    { label: '职业', value: professionNameOf(c.professionId) },
    { label: '立绘地址', value: c.portraitUrl ?? '—' },
    { label: '角色介绍', value: c.background ?? '—' },
    { label: '创建时间', value: fmt(c.createdAt) },
    { label: '更新时间', value: fmt(c.updatedAt) }
  ]
})

/** 后端 message 已是人话，这里只补「这一码该怎么办」。 */
function hintOf(code: number): string {
  switch (code) {
    case 40000:
      return '参数不合法：转让对象必须是玩家账号、不能是你自己；搜索关键字至少 2 个字'
    case 40300:
      return '这个接口对账号类型有要求'
    case 40302:
      return '可见但没有写权限'
    case 40400:
      return '接收方账号不存在'
    case 40406:
      return '角色卡不存在，或它不是你的（别人的卡一律按不存在处理）'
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

function fmt(t: string | null): string {
  return t ? t.replace('T', ' ').slice(0, 19) : '—'
}

/** 字典色值 → 标签内联样式；字典没给颜色就用 Element Plus 默认样式。 */
function dictTagStyle(dictType: string, code: string | null | undefined): Record<string, string> {
  const color = dict.color(dictType, code)
  return color ? { backgroundColor: color, borderColor: color, color: '#fff' } : {}
}

async function load(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    list.value = (await characterApi.listMine()) ?? []
  } catch (e) {
    list.value = []
    errorText.value = errText(e)
  } finally {
    loading.value = false
  }
}

/**
 * 拉种族 / 职业**定义**（批次 20 · 契约 §27.2 的 `GET /api/races` 与 `/api/professions`）：
 * 建卡下拉 + 列表 / 详情显示名称都靠它。
 *
 * 加载失败**不挡建卡**：那一项降级成手填 ID（§27.6）。两个请求互不牵连。
 */
async function loadDefinitions(): Promise<void> {
  defsLoading.value = true
  raceDefsError.value = ''
  professionDefsError.value = ''
  try {
    try {
      raceDefs.value = (await raceApi.list()) ?? []
    } catch (e) {
      raceDefs.value = []
      raceDefsError.value = e instanceof ApiError ? e.message : '读取种族列表失败'
    }
    try {
      professionDefs.value = (await professionApi.list()) ?? []
    } catch (e) {
      professionDefs.value = []
      professionDefsError.value = e instanceof ApiError ? e.message : '读取职业列表失败'
    }
  } finally {
    defsLoading.value = false
  }
}

function resetForm(): void {
  form.characterName = ''
  form.gender = ''
  form.raceId = ''
  form.professionId = ''
  form.portraitUrl = ''
  form.background = ''
}

function openCreate(): void {
  editingId.value = ''
  editingOriginal.value = null
  resetForm()
  dialogVisible.value = true
}

function openEdit(row: PlayerCharacterView): void {
  editingId.value = row.characterId
  editingOriginal.value = row
  form.characterName = row.characterName
  form.gender = row.gender ?? ''
  form.raceId = row.raceId ?? ''
  form.professionId = row.professionId ?? ''
  form.portraitUrl = row.portraitUrl ?? ''
  form.background = row.background ?? ''
  dialogVisible.value = true
}

interface CharacterPatch {
  characterName?: string
  gender?: string
  raceId?: string
  professionId?: string
  portraitUrl?: string
  background?: string
}

async function submit(): Promise<void> {
  const name = form.characterName.trim()
  if (!name) {
    ElMessage.warning('角色名必填')
    return
  }

  const original = editingOriginal.value
  const patch: CharacterPatch = {}
  const cleared: string[] = []

  if (original) {
    // 编辑：**只提交改动过的字段**（后端「只改非空项」，清空没有口径）
    if (name !== original.characterName) {
      patch.characterName = name
    }
    const gender = form.gender.trim()
    if (gender !== (original.gender ?? '')) {
      if (gender === '') {
        cleared.push('性别')
      } else {
        patch.gender = gender
      }
    }
    const raceId = form.raceId.trim()
    if (raceId !== (original.raceId ?? '')) {
      if (raceId === '') {
        cleared.push('种族ID')
      } else {
        patch.raceId = raceId
      }
    }
    const professionId = form.professionId.trim()
    if (professionId !== (original.professionId ?? '')) {
      if (professionId === '') {
        cleared.push('职业ID')
      } else {
        patch.professionId = professionId
      }
    }
    const portraitUrl = form.portraitUrl.trim()
    if (portraitUrl !== (original.portraitUrl ?? '')) {
      if (portraitUrl === '') {
        cleared.push('立绘地址')
      } else {
        patch.portraitUrl = portraitUrl
      }
    }
    const background = form.background.trim()
    if (background !== (original.background ?? '')) {
      if (background === '') {
        cleared.push('角色介绍')
      } else {
        patch.background = background
      }
    }

    if (cleared.length > 0) {
      ElMessage.warning(`后端「只改非空项」：${cleared.join('、')} 的清空不会保存`)
    }
    if (Object.keys(patch).length === 0) {
      if (cleared.length === 0) {
        ElMessage.info('没有需要保存的改动')
      }
      return
    }
  }

  saving.value = true
  try {
    if (original) {
      await characterApi.update(original.characterId, patch)
      ElMessage.success('已保存')
    } else {
      // 新建：空串一律不传（后端把「不传」当"不引用"，空串是字段值，两者不是一回事）
      await characterApi.create({
        characterName: name,
        gender: form.gender || undefined,
        raceId: form.raceId.trim() || undefined,
        professionId: form.professionId.trim() || undefined,
        portraitUrl: form.portraitUrl.trim() || undefined,
        background: form.background.trim() || undefined
      })
      ElMessage.success('角色卡已创建（初始状态为「草稿」，可在列表里启用）')
    }
    dialogVisible.value = false
    resetForm()
    await load()
  } catch (e) {
    ElMessage.error(errText(e))
  } finally {
    saving.value = false
  }
}

async function openDetail(row: PlayerCharacterView): Promise<void> {
  detailVisible.value = true
  detail.value = null
  detailLoading.value = true
  try {
    // 详情按 id 现查，不直接拿列表行当详情
    detail.value = await characterApi.get(row.characterId)
  } catch (e) {
    ElMessage.error(errText(e))
  } finally {
    detailLoading.value = false
  }
}

/**
 * 打开某张卡的物品面板（§26.5 批次 19）。
 *
 * 面板内部自己按 `characterId` 拉 `/api/characters/{id}/items`；本页不预取、不缓存——
 * 关闭时 `v-if` 把面板卸载，下次点开是**新挂载**，天然重新加载（不会展示上一次的陈旧行）。
 */
function openItems(row: PlayerCharacterView): void {
  itemsRow.value = row
  itemsVisible.value = true
}

async function setStatus(row: PlayerCharacterView, next: 'enable' | 'disable'): Promise<void> {
  acting.value = true
  try {
    if (next === 'enable') {
      await characterApi.enable(row.characterId)
    } else {
      await characterApi.disable(row.characterId)
    }
    ElMessage.success(next === 'enable' ? '已启用' : '已停用')
    await load()
  } catch (e) {
    ElMessage.error(errText(e))
  } finally {
    acting.value = false
  }
}

function playerLabel(p: PlayerBriefView): string {
  return `${p.nickname ?? p.loginName}（${p.loginName}）`
}

/**
 * §14.5：`keyword` **必须 ≥ 2 字**（否则后端 `40000`），所以不足 2 字时**根本不发请求**，只给提示。
 * 最多 20 条是后端的隐私限制，前端不做"列全部玩家"的兜底。
 */
async function searchPlayers(keyword: string): Promise<void> {
  const kw = keyword.trim()
  if (kw.length < 2) {
    playerOptions.value = []
    playerSearchHint.value = '输入至少 2 个字（登录名或昵称）才能搜索玩家'
    return
  }
  playerSearching.value = true
  playerSearchHint.value = ''
  try {
    playerOptions.value = (await playerApi.search(kw)) ?? []
    if (playerOptions.value.length === 0) {
      playerSearchHint.value = '没有匹配的玩家账号'
    }
  } catch (e) {
    playerOptions.value = []
    playerSearchHint.value = errText(e)
  } finally {
    playerSearching.value = false
  }
}

function openTransfer(row: PlayerCharacterView): void {
  transferId.value = row.characterId
  transferName.value = row.characterName
  transferToUserId.value = ''
  playerOptions.value = []
  playerSearchHint.value = '输入至少 2 个字（登录名或昵称）才能搜索玩家'
  transferVisible.value = true
}

async function doTransfer(): Promise<void> {
  const target = transferToUserId.value
  if (!target) {
    ElMessage.warning('请先搜索并选中接收方玩家')
    return
  }
  const picked = playerOptions.value.find((p) => p.userId === target)
  const who = picked ? playerLabel(picked) : target
  try {
    await ElMessageBox.confirm(
      `确认把「${transferName.value}」转让给 ${who}？转让后这张卡不再属于你，你也看不到它了。` +
        '（接收方必须是玩家账号，且不能是你自己）',
      '转让角色卡',
      { type: 'warning', confirmButtonText: '确认转让', cancelButtonText: '取消' }
    )
  } catch {
    return // 用户取消：ElMessageBox 用 reject 表示取消，不是错误
  }

  acting.value = true
  try {
    await characterApi.transfer(transferId.value, target)
    ElMessage.success('已转让，这张卡不再属于你')
    transferVisible.value = false
    await load()
  } catch (e) {
    ElMessage.error(errText(e))
  } finally {
    acting.value = false
  }
}

onMounted(() => {
  void dict.load()
  void load()
  void loadDefinitions()
})
</script>

<template>
  <div class="page">
    <el-card>
      <template #header>
        <div class="head">
          <span>我的角色卡</span>
          <el-button type="primary" @click="openCreate">新建角色卡</el-button>
        </div>
      </template>

      <el-text size="small" type="info" class="hint">
        本期只落身份类字段（角色名 / 性别 / 种族 / 职业 / 立绘 / 介绍）。等级、经验、属性、资源点等数值
        <b>只在店家建 NPC 卡时写入</b>（玩家卡建卡不写数值），所以本页不提供任何数值输入框。
      </el-text>

      <el-alert v-if="errorText" :title="errorText" type="error" :closable="false" class="alert" />

      <el-table v-loading="loading" :data="list" border>
        <el-table-column prop="characterName" label="角色名" min-width="160" />
        <el-table-column label="性别" width="100">
          <template #default="{ row }">{{ dict.label('GENDER', row.gender) || '—' }}</template>
        </el-table-column>
        <el-table-column label="种族" min-width="110">
          <template #default="{ row }">{{ raceNameOf(row.raceId) }}</template>
        </el-table-column>
        <el-table-column label="职业" min-width="110">
          <template #default="{ row }">{{ professionNameOf(row.professionId) }}</template>
        </el-table-column>
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <el-tag size="small" :style="dictTagStyle('CHARACTER_STATUS', row.status)">
              {{ dict.label('CHARACTER_STATUS', row.status) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="创建时间" width="180">
          <template #default="{ row }">{{ fmt(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="更新时间" width="180">
          <template #default="{ row }">{{ fmt(row.updatedAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="340" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openDetail(row)">详情</el-button>
            <el-button link type="primary" @click="openEdit(row)">编辑</el-button>
            <el-button link type="primary" data-testid="my-card-items-button" @click="openItems(row)">物品</el-button>
            <el-button v-if="row.status === 'ACTIVE'" link :loading="acting" @click="setStatus(row, 'disable')">
              停用
            </el-button>
            <el-button v-else link type="success" :loading="acting" @click="setStatus(row, 'enable')">
              启用
            </el-button>
            <el-button link type="warning" @click="openTransfer(row)">转让</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="还没有角色卡。点右上角「新建角色卡」建一张。" />
        </template>
      </el-table>
    </el-card>

    <!-- 新建 / 编辑 -->
    <el-dialog v-model="dialogVisible" :title="editingId ? '编辑角色卡' : '新建角色卡'" width="620px">
      <el-form label-width="96px">
        <el-form-item label="角色名" required>
          <el-input v-model="form.characterName" maxlength="200" show-word-limit placeholder="必填" />
        </el-form-item>
        <el-form-item label="性别">
          <el-select v-model="form.gender" clearable placeholder="取字典 GENDER" class="w240">
            <el-option v-for="item in genderItems" :key="item.itemCode" :label="item.itemLabel" :value="item.itemCode" />
          </el-select>
        </el-form-item>
        <!--
          种族 / 职业：**启用项下拉**（批次 20 · 契约 §27.6）。选项显示名称、值用 ID，可清空。
          列表默认只返回启用项（§27.1）；**加载失败时降级为手填 ID**——建卡不能被列表接口挡住。
          编辑态同样用下拉：只提交改动过的字段，清空仍按「后端只改非空项」给提示。
        -->
        <el-form-item label="种族">
          <el-select
            v-if="!raceDefsError"
            v-model="form.raceId"
            clearable
            filterable
            :loading="defsLoading"
            placeholder="选启用中的种族（选填，可清空）"
            class="w240"
            data-testid="my-card-race-select"
          >
            <el-option v-for="r in raceDefs" :key="r.raceId" :label="raceLabel(r)" :value="r.raceId" />
          </el-select>
          <el-input
            v-else
            v-model="form.raceId"
            maxlength="32"
            placeholder="种族列表没读到：可手填种族ID（选填；须真实存在，否则 40400）"
            data-testid="my-card-race-id"
          />
        </el-form-item>
        <el-form-item label="职业">
          <el-select
            v-if="!professionDefsError"
            v-model="form.professionId"
            clearable
            filterable
            :loading="defsLoading"
            placeholder="选启用中的职业（选填，可清空）"
            class="w240"
            data-testid="my-card-profession-select"
          >
            <el-option
              v-for="p in professionDefs"
              :key="p.professionId"
              :label="professionLabel(p)"
              :value="p.professionId"
            />
          </el-select>
          <el-input
            v-else
            v-model="form.professionId"
            maxlength="32"
            placeholder="职业列表没读到：可手填职业ID（选填；须真实存在，否则 40400）"
            data-testid="my-card-profession-id"
          />
        </el-form-item>
        <el-form-item label="立绘地址">
          <el-input v-model="form.portraitUrl" maxlength="500" placeholder="选填" />
        </el-form-item>
        <el-form-item label="角色介绍">
          <el-input
            v-model="form.background"
            type="textarea"
            :rows="4"
            maxlength="2000"
            show-word-limit
            placeholder="选填"
          />
        </el-form-item>
      </el-form>
      <el-alert
        v-if="defsErrorText"
        :title="defsErrorText"
        type="warning"
        :closable="false"
        class="alert"
        data-testid="my-card-defs-error"
      />
      <el-text v-if="editingId" size="small" type="info">编辑只提交改动过的字段（后端「只改非空项」）。</el-text>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submit">{{ editingId ? '保存' : '创建' }}</el-button>
      </template>
    </el-dialog>

    <!-- 详情（只读） -->
    <el-drawer v-model="detailVisible" title="角色卡详情（只读）" size="460px">
      <el-skeleton v-if="detailLoading" :rows="6" animated />
      <el-descriptions v-else-if="detailRows.length > 0" :column="1" border>
        <el-descriptions-item v-for="d in detailRows" :key="d.label" :label="d.label">{{ d.value }}</el-descriptions-item>
      </el-descriptions>
      <el-empty v-else description="没有读到角色卡" />
    </el-drawer>

    <!-- 转让 -->
    <el-dialog v-model="transferVisible" title="转让角色卡" width="580px">
      <el-alert
        type="warning"
        :closable="false"
        title="转让后这张卡不再属于你，你也看不到它了。接收方必须是玩家账号，且不能是你自己；店家与管理员账号会被拒（40000）。"
        class="alert"
      />
      <el-form label-width="120px">
        <el-form-item label="角色卡">
          <el-text>{{ transferName }}</el-text>
        </el-form-item>
        <el-form-item label="接收方玩家">
          <el-select
            v-model="transferToUserId"
            filterable
            remote
            clearable
            reserve-keyword
            class="w300"
            placeholder="输入至少 2 个字搜索玩家"
            :remote-method="searchPlayers"
            :loading="playerSearching"
          >
            <el-option v-for="p in playerOptions" :key="p.userId" :label="playerLabel(p)" :value="p.userId" />
          </el-select>
        </el-form-item>
      </el-form>
      <el-text size="small" type="info">{{ playerSearchHint }}</el-text>
      <template #footer>
        <el-button @click="transferVisible = false">取消</el-button>
        <el-button type="warning" :loading="acting" @click="doTransfer">确认转让</el-button>
      </template>
    </el-dialog>

    <!-- 物品面板（批次 19，§26.5）：复用 CharacterItemsPanel，接口不变。
         `v-if="itemsVisible"` 是**行为要求**的一部分：关闭即卸载 → 再次打开重新拉取，不展示陈旧行。 -->
    <el-dialog
      v-model="itemsVisible"
      :title="`物品：${itemsRow?.characterName ?? ''}`"
      width="1100px"
      top="6vh"
      destroy-on-close
      data-testid="player-items-dialog"
    >
      <div data-testid="player-items-panel">
        <CharacterItemsPanel v-if="itemsVisible" :character-id="itemsRow?.characterId ?? ''" />
      </div>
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
.w300 {
  width: 300px;
}
</style>
