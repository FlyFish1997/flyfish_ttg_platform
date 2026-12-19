<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { buffApi } from '../../api/endpoints'
import { auth } from '../../stores/auth'
import { dict } from '../../stores/dict'
import ListPagination from '../../components/common/ListPagination.vue'
import { useClientPagination } from '../../composables/useClientPagination'
import type { BuffEffectView, BuffView, SaveBuffRequest } from '../../api/types'
import {
  ATTR_TARGET,
  buffErrText,
  categoryLabelOf,
  categoryTagOf,
  effectsSummaryOf,
  fmtTime,
  roundsTextOf,
  statusCodeLabel,
  statusTagOf
} from './buffShared'

/**
 * 增减益定义（`docs/接口契约.md` **§70.3 / §70.4 / §70.10**）。
 *
 * 形制照抄最近的同类页 `views/skill/SkillListView.vue`（技能定义页）——两者权限口径
 * 逐行同构（§70.3 照 §68.3），所以控制点也放同一位置：
 * 1. **归属与写权限**（§70.3 / §70.5）：新建时 `creator_id` 由服务端按令牌填（请求体里没有这一项）；
 *    改 / 启停要求 `creator_id = 调用者`，管理员放行，否则 `40302`；`creatorId = null` 的历史定义
 *    **只有管理员**能维护。所以行内「编辑 / 停用 / 启用」只在 `isAdmin || creatorId === 我的 userId`
 *    时显示（**显示层**收窄，防线在后端）。
 * 2. **列表按组过滤**（§70.5，与 §68.4 同构）：店家看到「自己建的 ∪ 历史 ∪ 同组店家建的」，
 *    管理员看全部。列表 = 启用 ∪ 停用（`list()` 与 `listDisabled()` 按 `buffId` 合并去重）——
 *    停用项必须留在维护列表里，否则没有「启用」入口（§70.3 没有删除端点）。
 * 3. **新建恒 `status = ENABLED`**；`PUT` **整体替换**（`effects` 先删后插，不传 = 清空）；
 *    **不收 `status`**（启停走独立端点、幂等）；**没有删除**。
 * 4. **效果行编辑器**（本页的核心，§70.4 第 4 条）：可增删行；每行 = 目标下拉（字典
 *    `BUFF_EFFECT_TARGET`）→ 若目标是「五项属性」再选属性码（字典 `CHAR_ATTR`）→ 数值。
 *    目标是其它五项资源点时**不发 `attrCode`**（后端把空值归一为 `null`，非 ATTR 行给了属性会 `40000`）。
 * 5. **类别只是展示分类**（§28 R3）：`BUFF` / `DEBUFF` 不参与任何计算，方向由 `effectValue` 正负表达。
 *
 * 路由：`/buffs`，`meta.shopOnly`（店家 / 管理员可进；玩家敲 URL 会被守卫挡回玩家首页）。
 *
 * testid（契约 §70.10 **冻结**）：`buff-page` / `buff-new` / `buff-name` / `buff-category` /
 * `buff-duration` / `buff-effect-add` / `buff-effect-target-N` / `buff-effect-attr-N` /
 * `buff-effect-value-N` / `buff-save` / `buff-error` / `buff-row`（`N` 是效果行下标，**从 0 起**）。
 */

const isAdmin = computed(() => auth.isAdmin.value)
/** 当前登录用户的 `user_id`（§70.3：归属判定用它，不是登录名）。 */
const myUserId = computed(() => auth.state.user?.userId ?? '')

/**
 * 行操作可见性（§70.3）：`isAdmin || buff.creatorId === 当前用户 userId`。
 *
 * `creatorId` 为 `null` = 管理员创建 / 历史定义 → **只有管理员**能维护（店家看到「无权维护」）。
 * 这是**显示层**的收窄，真正的防线在后端（§70.4 判序：存在 → 写权 → 字段）。
 */
function canManage(row: { creatorId: string | null }): boolean {
  if (isAdmin.value) {
    return true
  }
  return row.creatorId !== null && row.creatorId !== '' && row.creatorId === myUserId.value
}

// ---------- 字典 ----------

/** 目标下拉（字典 `BUFF_EFFECT_TARGET`：五项资源点 + `ATTR`）。 */
const targetItems = computed(() => dict.items('BUFF_EFFECT_TARGET'))
/** 属性下拉（字典 `CHAR_ATTR`）：只在目标是 `ATTR` 时出现。 */
const attrItems = computed(() => dict.items('CHAR_ATTR'))
/** 类别下拉（字典 `BUFF_CATEGORY`：`BUFF` / `DEBUFF`）。 */
const categoryItems = computed(() => dict.items('BUFF_CATEGORY'))

// ---------- 列表 ----------

const buffs = ref<BuffView[]>([])
const loading = ref(false)
const listError = ref('')
/** 正在启用 / 停用的那一行（防连点）。 */
const actingId = ref('')

const rowViews = computed(() =>
  buffs.value.map((b) => ({
    ...b,
    /** §70.3：这一行能不能改 / 启停（`isAdmin || creatorId === 我的 userId`）。 */
    manageable: canManage(b),
    categoryText: categoryLabelOf(b.buffCategory),
    categoryTag: categoryTagOf(b.buffCategory),
    statusLabel: statusCodeLabel(b.status),
    statusTag: statusTagOf(b.status),
    isEnabled: b.status === 'ENABLED',
    durationText: roundsTextOf(b.durationRounds),
    effectsText: effectsSummaryOf(b.effects, b.effectDesc),
    /** 创建者列：`creatorId` 为空 = 管理员 / 历史定义（§70.2 列说明）。 */
    creatorText: b.creatorId ? b.creatorId : '（历史 / 管理员）',
    createdText: fmtTime(b.createdAt)
  }))
)

const { currentPage, pageSize, total, pagedRows, resetPage } = useClientPagination(rowViews)

/** 启用 ∪ 停用，按 `buffId` 去重合并（维护列表要含停用项，§70.3）。 */
async function load(): Promise<void> {
  if (!auth.isShop.value) {
    // 玩家不白跑一次必然 40300 的请求（路由守卫本来就会先挡下）
    buffs.value = []
    return
  }
  loading.value = true
  listError.value = ''
  try {
    const [enabled, disabled] = await Promise.all([buffApi.list(), buffApi.listDisabled()])
    const merged = new Map<string, BuffView>()
    for (const b of [...(enabled ?? []), ...(disabled ?? [])]) {
      if (b?.buffId && !merged.has(b.buffId)) {
        merged.set(b.buffId, b)
      }
    }
    buffs.value = Array.from(merged.values())
  } catch (e) {
    buffs.value = []
    listError.value = buffErrText(e)
  } finally {
    loading.value = false
  }
}

// ---------- 效果行编辑器（§70.4 第 4 条 / 契约 §70.10 的 testid）----------

/** 表单里的一条效果行：目标 + 属性（仅 `ATTR` 用）+ 数值。 */
interface EffectFormRow {
  effectTarget: string
  attrCode: string
  effectValue: number | undefined
}

function blankEffectRow(): EffectFormRow {
  return { effectTarget: '', attrCode: '', effectValue: undefined }
}

/** 目标是不是「五项属性」——只有它才显示属性码下拉、才提交 `attrCode`。 */
function isAttrRow(row: EffectFormRow): boolean {
  return row.effectTarget === ATTR_TARGET
}

/** 切换目标：离开 `ATTR` 时必须清掉 `attrCode`（非 ATTR 行带属性 → 后端 `40000`）。 */
function onTargetChange(row: EffectFormRow): void {
  if (!isAttrRow(row)) {
    row.attrCode = ''
  }
}


// ---------- 建 / 改（同一张弹窗）----------

interface BuffForm {
  buffName: string
  buffDesc: string
  buffCategory: string
  durationRounds: number | undefined
  effectDesc: string
  /** 能否对固定物建筑生效（D162 / 契约 §132）：0 不能 / 1 能；缺省 0。 */
  affectBuilding: number
  effects: EffectFormRow[]
}

const dialogVisible = ref(false)
const editingId = ref('')
const saving = ref(false)
const formError = ref('')
const form = reactive<BuffForm>({
  buffName: '',
  buffDesc: '',
  buffCategory: '',
  durationRounds: 1,
  effectDesc: '',
  // 契约 §132：缺省 0 = 不能对固定物建筑生效（用户 2026-11-30 拍板）
  affectBuilding: 0,
  effects: []
})

const dialogTitle = computed(() => (editingId.value === '' ? '新建增减益' : '编辑增减益'))

function resetForm(): void {
  form.buffName = ''
  form.buffDesc = ''
  form.buffCategory = ''
  // 契约 §70.1 第 4 条：默认持续回合 1（可被施加 / 挂靠覆盖）
  form.durationRounds = 1
  form.effectDesc = ''
  form.affectBuilding = 0
  form.effects = [blankEffectRow()]
  formError.value = ''
}

function openCreate(): void {
  editingId.value = ''
  resetForm()
  dialogVisible.value = true
}

function openEdit(row: BuffView): void {
  editingId.value = row.buffId
  resetForm()
  form.buffName = row.buffName
  form.buffDesc = row.buffDesc ?? ''
  form.buffCategory = row.buffCategory
  form.durationRounds = row.durationRounds ?? 1
  form.effectDesc = row.effectDesc ?? ''
  form.affectBuilding = row.affectBuilding ?? 0
  form.effects = (row.effects ?? []).map((e: BuffEffectView) => ({
    effectTarget: e.effectTarget,
    attrCode: e.attrCode ?? '',
    effectValue: e.effectValue
  }))
  if (form.effects.length === 0) {
    form.effects = [blankEffectRow()]
  }
  dialogVisible.value = true
}

function addEffect(): void {
  form.effects.push(blankEffectRow())
}

function removeEffect(index: number): void {
  form.effects.splice(index, 1)
}

/** 效果行校验（镜像 §70.4 第 4 条，逐条按后端同一口径拦）。 */
function validateEffects(): string {
  if (form.effects.length === 0) {
    return '至少要有一条效果行（§70.4 第 4 条）'
  }
  const seen = new Set<string>()
  for (const [index, row] of form.effects.entries()) {
    if (!row.effectTarget) {
      return `第 ${index + 1} 条效果没选目标（取字典 BUFF_EFFECT_TARGET）`
    }
    if (isAttrRow(row)) {
      if (!row.attrCode) {
        return `第 ${index + 1} 条效果的目标是「五项属性」，必须再选属性码（取字典 CHAR_ATTR）`
      }
    } else if (row.attrCode) {
      return `第 ${index + 1} 条效果的目标不是「五项属性」，不能带属性码（§70.4 第 4 条）`
    }
    const key = `${row.effectTarget}::${isAttrRow(row) ? row.attrCode : ''}`
    if (seen.has(key)) {
      return `第 ${index + 1} 条效果与前面的行重复：同一增减益内同一个（目标, 属性）只能有一条`
    }
    seen.add(key)
    const value = row.effectValue
    if (value === undefined || value === null || !Number.isFinite(value)) {
      return `第 ${index + 1} 条效果的数值必填（整数，可负）`
    }
    if (!Number.isInteger(value)) {
      return `第 ${index + 1} 条效果的数值必须是整数`
    }
    if (value === 0) {
      return `第 ${index + 1} 条效果的数值不能是 0（要表达「没效果」就删掉这一行）`
    }
    if (Math.abs(value) > 999) {
      return `第 ${index + 1} 条效果的数值绝对值不能超过 999`
    }
  }
  return ''
}

function validate(): string {
  const name = form.buffName.trim()
  if (name === '') {
    return '增减益名称必填'
  }
  if (name.length > 200) {
    return '增减益名称最长 200 个字符'
  }
  if (form.buffDesc.length > 2000) {
    return '描述最长 2000 个字符'
  }
  if (form.effectDesc.length > 2000) {
    return '效果说明最长 2000 个字符'
  }
  if (!form.buffCategory) {
    return '类别必填（取字典 BUFF_CATEGORY）'
  }
  // §70.4 第 3 条：durationRounds 可选、缺省 1；给了就必须 1..99
  const rounds = form.durationRounds
  if (rounds === undefined || rounds === null || !Number.isInteger(rounds) || rounds < 1 || rounds > 99) {
    return `默认持续回合必须是 1~99 的整数：实际 ${JSON.stringify(rounds)}`
  }
  return validateEffects()
}

/** 效果行 → 请求体：只有 `ATTR` 行带 `attrCode`，其它一律 `null`（§70.4 第 4 条）。 */
function effectsPayload(): BuffEffectView[] {
  return form.effects.map((row) => ({
    effectTarget: row.effectTarget,
    attrCode: isAttrRow(row) ? row.attrCode : null,
    effectValue: Number(row.effectValue)
  }))
}

async function submit(): Promise<void> {
  formError.value = ''
  const invalid = validate()
  if (invalid !== '') {
    formError.value = invalid
    return
  }
  const body: SaveBuffRequest = {
    buffName: form.buffName.trim(),
    buffDesc: form.buffDesc.trim() || null,
    buffCategory: form.buffCategory,
    // PUT 整体替换：始终显式提交（缺省会退回 1）
    durationRounds: Number(form.durationRounds ?? 1),
    effectDesc: form.effectDesc.trim() || null,
    // 契约 §132：始终显式提交（PUT 整体替换，缺省会被服务端按 0 读）
    affectBuilding: form.affectBuilding === 1 ? 1 : 0,
    effects: effectsPayload()
  }
  saving.value = true
  try {
    if (editingId.value === '') {
      const created = await buffApi.create(body)
      ElMessage.success(`增减益「${created.buffName}」已创建（默认启用）`)
    } else {
      const updated = await buffApi.update(editingId.value, body)
      ElMessage.success(`增减益「${updated.buffName}」已保存`)
    }
    dialogVisible.value = false
    await load()
  } catch (e) {
    // 40000 = 字段 / 效果行非法；40302 = 不是自己建的；40432 = 增减益没了 / 不可见
    formError.value = buffErrText(e)
  } finally {
    saving.value = false
  }
}

async function toggleStatus(row: BuffView): Promise<void> {
  const enable = row.status !== 'ENABLED'
  try {
    await ElMessageBox.confirm(
      enable
        ? `确定启用增减益「${row.buffName}」吗？启用后才能新施加到角色、新挂到地图格上。`
        : `确定停用增减益「${row.buffName}」吗？停用只挡「新施加 / 新挂靠」，` +
            '已存在的战役实例行照原回合数走完（§70.4 第 6 条），随时可以重新启用。',
      enable ? '启用增减益' : '停用增减益',
      { type: enable ? 'info' : 'warning', confirmButtonText: enable ? '确认启用' : '确认停用', cancelButtonText: '取消' }
    )
  } catch {
    return
  }

  actingId.value = row.buffId
  listError.value = ''
  try {
    if (enable) {
      await buffApi.enable(row.buffId)
      ElMessage.success(`已启用「${row.buffName}」`)
    } else {
      await buffApi.disable(row.buffId)
      ElMessage.success(`已停用「${row.buffName}」`)
    }
    await load()
  } catch (e) {
    // 40302 = 不是自己建的（历史定义只有管理员能动）
    listError.value = buffErrText(e)
    ElMessage.error(listError.value)
  } finally {
    actingId.value = ''
  }
}

onMounted(() => {
  void dict.load()
  void load()
})
</script>

<template>
  <div class="page" data-testid="buff-page">
    <el-card class="block">
      <template #header>
        <div class="card-header">
          <span class="title">增减益定义（{{ rowViews.length }}）</span>
          <div class="actions">
            <el-button :loading="loading" data-testid="buff-refresh" @click="load">刷新</el-button>
            <el-button type="primary" data-testid="buff-new" @click="openCreate">新建增减益</el-button>
          </div>
        </div>
      </template>

      <el-alert
        v-if="listError"
        :title="listError"
        type="error"
        :closable="false"
        class="alert"
        data-testid="buff-list-error"
      />

      <el-text size="small" type="info" class="note">
        列表 = 启用 ∪ 停用（§70.3：维护列表要含停用项，否则没有「启用」入口）；可见范围按组过滤（§70.5）：
        店家看到「自己建的 ∪ 历史 ∪ 同组店家建的」。类别（字典 BUFF_CATEGORY）**只是展示分类**，
        效果方向由数值的正负表达（§28 R3）。
      </el-text>

      <el-table v-loading="loading" :data="pagedRows" border data-testid="buff-table">
        <el-table-column label="名称" min-width="180">
          <template #default="{ row }">
            <!-- 行锚点：契约 §70.10 冻结的 `buff-row`（每行一个，供冒烟按名称定位） -->
            <span data-testid="buff-row">{{ row.buffName }}</span>
            <el-text v-if="row.buffDesc" size="small" type="info" class="row-desc">{{ row.buffDesc }}</el-text>
          </template>
        </el-table-column>
        <el-table-column label="类别" width="100">
          <template #default="{ row }">
            <el-tag size="small" :type="row.categoryTag" data-testid="buff-row-category">
              {{ row.categoryText }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="默认持续回合" width="130">
          <template #default="{ row }">
            <span data-testid="buff-row-duration">{{ row.durationText }}</span>
          </template>
        </el-table-column>
        <el-table-column label="效果行" min-width="240">
          <template #default="{ row }">
            <span data-testid="buff-row-effects">{{ row.effectsText }}</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag size="small" :type="row.statusTag" data-testid="buff-row-status">
              {{ row.statusLabel }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="创建者" min-width="240">
          <template #default="{ row }">
            <span data-testid="buff-row-creator" class="mono">{{ row.creatorText }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="170" fixed="right">
          <template #default="{ row }">
            <!--
              §70.3：写权限按创建者归属收窄。能改的行给按钮；
              别人的 / 历史定义（`creatorId = null`）只给「无权维护」提示——点不出必然 40302 的按钮。
            -->
            <template v-if="row.manageable">
              <el-button link type="primary" data-testid="buff-edit" @click="openEdit(row)">编辑</el-button>
              <el-button
                v-if="row.isEnabled"
                link
                type="danger"
                :loading="actingId === row.buffId"
                data-testid="buff-disable"
                @click="toggleStatus(row)"
              >
                停用
              </el-button>
              <el-button
                v-else
                link
                type="success"
                :loading="actingId === row.buffId"
                data-testid="buff-enable"
                @click="toggleStatus(row)"
              >
                启用
              </el-button>
            </template>
            <el-text v-else size="small" type="info" data-testid="buff-no-permission">无权维护</el-text>
          </template>
        </el-table-column>

        <template #empty>
          <el-empty :description="listError ? '加载失败，点上面的「刷新」重试' : '还没有增减益，点右上角「新建增减益」'" />
        </template>
      </el-table>

      <ListPagination
        v-model:current-page="currentPage"
        v-model:page-size="pageSize"
        :total="total"
        testid="buff-pagination"
        @size-change="resetPage"
      />

      <el-text size="small" type="info" class="note">
        增减益定义（`T_BUFF` + 效果行写 `T_BUFF_EFFECT`）：**只停用、不删除**。
        两条语义混不得（§28 R2）：**即时结算类**（生命值 / 精神值 / 体力点 / 心灵点 / 职业点）
        在施加那一刻直接改角色卡当前值、到期**不回滚**；**属性类**（五项属性）只在实例存活期间并入有效属性。
        「默认持续回合」可被地图挂靠与战役施加覆盖；挂到地图格还要过组闸（§28 R5，不同组回 40311）。
      </el-text>
    </el-card>

    <!-- 新建 / 编辑增减益：含效果行编辑器 -->
    <el-dialog v-model="dialogVisible" :title="dialogTitle" width="820px" destroy-on-close>
      <el-form label-width="120px">
        <el-form-item label="名称" required>
          <el-input
            v-model="form.buffName"
            maxlength="200"
            show-word-limit
            placeholder="必填，≤ 200 字"
            data-testid="buff-name"
          />
        </el-form-item>
        <el-form-item label="类别" required>
          <el-select v-model="form.buffCategory" placeholder="取字典 BUFF_CATEGORY" data-testid="buff-category">
            <el-option v-for="o in categoryItems" :key="o.itemCode" :label="o.itemLabel" :value="o.itemCode" />
          </el-select>
          <el-text v-if="!categoryItems.length" size="small" type="warning" class="tip">
            字典 BUFF_CATEGORY 未加载（刷新页面重试）
          </el-text>
          <el-text v-else size="small" type="info" class="tip">类别只是展示分类，不影响数值正负</el-text>
        </el-form-item>
        <el-form-item label="默认持续回合">
          <el-input-number
            v-model="form.durationRounds"
            :min="1"
            :max="99"
            :step="1"
            :precision="0"
            data-testid="buff-duration"
          />
          <el-text size="small" type="info" class="tip">
            1~99；施加到角色 / 挂到地图格时可覆盖这个默认值（§70.1 第 4 条）
          </el-text>
        </el-form-item>
        <el-form-item label="描述">
          <el-input
            v-model="form.buffDesc"
            type="textarea"
            :rows="2"
            maxlength="2000"
            show-word-limit
            placeholder="可选，≤ 2000 字"
            data-testid="buff-desc"
          />
        </el-form-item>
        <el-form-item label="可对固定物建筑生效">
          <el-switch
            v-model="form.affectBuilding"
            :active-value="1"
            :inactive-value="0"
            data-testid="buff-affect-building"
          />
          <el-text size="small" type="info" class="tip">
            缺省<b>关</b>：这个增减益不能施加到「固定物建筑」类别的角色卡上（契约 §132）；开启后才可生效。
          </el-text>
        </el-form-item>
        <el-form-item label="效果说明">
          <el-input
            v-model="form.effectDesc"
            type="textarea"
            :rows="2"
            maxlength="2000"
            show-word-limit
            placeholder="可选，≤ 2000 字（纯文本，不影响计算）"
            data-testid="buff-effect-desc"
          />
        </el-form-item>

        <!-- 效果行编辑器（§70.4 第 4 条）：目标 → 若为五项属性再选属性码 → 数值 -->
        <el-form-item label="效果行" required>
          <div class="effect-editor">
            <div v-for="(row, index) in form.effects" :key="index" class="effect-row">
              <span class="effect-index">{{ index }}</span>
              <el-select
                v-model="row.effectTarget"
                placeholder="目标（BUFF_EFFECT_TARGET）"
                class="effect-target"
                :data-testid="`buff-effect-target-${index}`"
                @change="onTargetChange(row)"
              >
                <el-option v-for="o in targetItems" :key="o.itemCode" :label="o.itemLabel" :value="o.itemCode" />
              </el-select>
              <!-- 只有目标是「五项属性」(ATTR) 才出现属性码下拉 -->
              <el-select
                v-if="isAttrRow(row)"
                v-model="row.attrCode"
                placeholder="属性（CHAR_ATTR）"
                class="effect-attr"
                :data-testid="`buff-effect-attr-${index}`"
              >
                <el-option v-for="o in attrItems" :key="o.itemCode" :label="o.itemLabel" :value="o.itemCode" />
              </el-select>
              <el-input-number
                v-model="row.effectValue"
                :step="1"
                :precision="0"
                :min="-999"
                :max="999"
                placeholder="数值（可负）"
                class="effect-value"
                :data-testid="`buff-effect-value-${index}`"
              />
              <el-button
                link
                type="danger"
                :data-testid="`buff-effect-remove-${index}`"
                @click="removeEffect(index)"
              >
                删掉
              </el-button>
            </div>
            <el-button data-testid="buff-effect-add" @click="addEffect">添加一条效果</el-button>
            <el-text size="small" type="info" class="tip">
              至少 1 条；数值非 0、绝对值 ≤ 999；目标是「五项属性」时必须再选属性码，其它目标不能带属性码；
              同一（目标, 属性）只能出现一次（§70.4 第 4 条）
            </el-text>
          </div>
        </el-form-item>
      </el-form>

      <el-alert
        v-if="formError"
        :title="formError"
        type="error"
        :closable="false"
        class="alert"
        data-testid="buff-error"
      />

      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" data-testid="buff-save" @click="submit">
          {{ editingId === '' ? '创建' : '保存' }}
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
.block {
  width: 100%;
}
.card-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
.title {
  font-weight: 600;
}
.actions {
  display: flex;
  align-items: center;
  gap: 8px;
}
.alert {
  margin-bottom: 12px;
}
.note {
  display: block;
  margin-bottom: 12px;
}
.tip {
  margin-left: 12px;
}
.row-desc {
  display: block;
  margin-top: 2px;
}
.mono {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
/* 效果行编辑器：一行 = 下标 + 目标 + （属性）+ 数值 + 删掉 */
.effect-editor {
  display: flex;
  flex-direction: column;
  gap: 8px;
  width: 100%;
}
.effect-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.effect-index {
  width: 20px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  text-align: right;
}
.effect-target {
  width: 200px;
}
.effect-attr {
  width: 150px;
}
.effect-value {
  width: 140px;
}
</style>
