<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { assetDefaults, talentApi } from '../../api/endpoints'
import { auth } from '../../stores/auth'
import { dict } from '../../stores/dict'
import ImageUploadField from '../../components/common/ImageUploadField.vue'
import AbilityEffectRows from '../../components/ability/AbilityEffectRows.vue'
import AbilityPriceDialog from '../../components/ability/AbilityPriceDialog.vue'
import AbilityGrantToPlayersDialog from '../../components/ability/AbilityGrantToPlayersDialog.vue'
import {
  abilityErrText,
  effectsLabelOf,
  effectsPayload,
  firstStrikeOf,
  levelCapOf,
  statusCodeLabel,
  statusTagOf,
  typeOptionLabel,
  validateEffects,
  type EffectFormRow
} from '../../components/ability/abilityShared'
import type { SaveTalentRequest, TalentView } from '../../api/types'

/**
 * 天赋定义（`docs/接口契约.md` **§36.3 / §36.5**，-a；**§68.3 / §68.9** 提级为独立页）。
 *
 * 本页是「基础数据维护」页第四页签的**整段搬出**（不是复制）：原来那一段的 script 状态、方法与
 * template 已从 `admin/BaseDataView.vue` 删除，那页现在只剩五个页签。搬出来是为了让**店家**能维护
 * 天赋定义（`/admin/base-data` 是 `adminOnly`，店家进不去）。
 *
 * 口径（照抄契约，别在页面里另解释）：
 * 1. **归属与写权限**（§68.3，与物品定义 §53.3 同形）：新建时 `creator_id` 由服务端按令牌填
 *    （请求体里没有这一项）；改 / 启停要求 `creator_id = 调用者`，管理员放行，否则 `40302`；
 *    `creatorId = null` 的历史天赋**只有管理员**能维护。所以行内「编辑 / 停用 / 启用 / 定价」
 *    只在 `isAdmin || creatorId === 我的 userId` 时显示（**显示层**收窄，防线在后端）。
 * 2. **列表按组过滤**（§68.4）：店家看到「自己建的 ∪ 历史 ∪ 同组店家建的」，管理员看全部。
 *    列表 = 启用 ∪ 停用（`list()` 与 `listDisabled()` 按 `talentId` 合并去重）——停用项必须留在维护
 *    列表里，否则没有「启用」入口（§36.1 没有删除端点）。
 * 3. **新建恒 `status = ENABLED`**；`PUT` **整体替换**（可空字段传 null = 清空、`effects` 不传 = 清空），
 *    **不收 `status`**（启停走独立端点、幂等）；**没有删除**。
 * 4. **等级上限取类型字典项的 `num_value`**（为空 = 不限）——前端用 max 先拦一次，后端仍独立判 `40000`。
 * 5. **图标**（默认素材通用规则 §25 R3 / R4 / R5）：表单恒带 1:1 图标控件，**空串 = 用默认天赋图标**
 *    （默认图地址绝不写进表单，否则保存一次就固化成自定义值）；列表显示服务端算出的生效值 + 「默认」角标。
 * 6. **定价在行内**（§68.9）：每行「定价」按钮打开价格弹窗（货币下拉只列 `is_currency = 1` 的启用物品 +
 *    单价 + 已有价格行 + 上架 / 下架）。
 *
 * 路由：`/talents`，`meta.shopOnly`（店家 / 管理员可进；玩家敲 URL 会被守卫挡回玩家首页）。
 */

const isAdmin = computed(() => auth.isAdmin.value)
/** 当前登录用户的 `user_id`（§68.3：归属判定用它，不是登录名）。 */
const myUserId = computed(() => auth.state.user?.userId ?? '')

/**
 * 行操作可见性（§68.3 / §68.9）：`isAdmin || talent.creatorId === 当前用户 userId`。
 *
 * `creatorId` 为 `null` = 本批之前创建的历史天赋 → **只有管理员**能维护（店家看到「无权维护」，
 * 点不出必然 `40302` 的按钮）。这是**显示层**的收窄，真正的防线在后端（§68.3 判序：存在 → 归属 → 字段）。
 */
function canManage(row: { creatorId: string | null }): boolean {
  if (isAdmin.value) {
    return true
  }
  return row.creatorId !== null && row.creatorId !== '' && row.creatorId === myUserId.value
}

// ---------- 字典 ----------

const talentTypeItems = computed(() => dict.items('TALENT_TYPE'))

// ---------- 列表 ----------

const talents = ref<TalentView[]>([])
const loading = ref(false)
const listError = ref('')
/** 正在启用 / 停用的那一行（防连点）。 */
const actingId = ref('')

const rowViews = computed(() =>
  talents.value.map((t) => ({
    ...t,
    /** §68.9：这一行能不能改 / 启停 / 定价（`isAdmin || creatorId === 我的 userId`）。 */
    manageable: canManage(t),
    typeLabel: dict.label('TALENT_TYPE', t.talentType),
    statusLabel: statusCodeLabel(t.status),
    statusTag: statusTagOf(t.status),
    isEnabled: t.status === 'ENABLED',
    effectsText: effectsLabelOf(t.effects, t.effectDesc)
  }))
)

/** 启用 ∪ 停用，按 `talentId` 去重合并（维护列表要含停用项，§36.3）。 */
async function load(): Promise<void> {
  if (!auth.isShop.value) {
    // 玩家不白跑一次必然 40300 的请求（路由守卫本来就会先挡下）
    talents.value = []
    return
  }
  loading.value = true
  listError.value = ''
  try {
    const [enabled, disabled] = await Promise.all([talentApi.list(), talentApi.listDisabled()])
    const merged = new Map<string, TalentView>()
    for (const t of [...(enabled ?? []), ...(disabled ?? [])]) {
      if (t?.talentId && !merged.has(t.talentId)) {
        merged.set(t.talentId, t)
      }
    }
    talents.value = Array.from(merged.values())
  } catch (e) {
    talents.value = []
    listError.value = abilityErrText(e)
  } finally {
    loading.value = false
  }
}

// ---------- 建 / 改（同一张弹窗）----------

interface TalentForm {
  talentName: string
  talentDesc: string
  effectDesc: string
  talentType: string
  talentLevel: number | undefined
  /** 必然先手（§52.2）：0 = 不声明（缺省）/ 1 = 声明。 */
  firstStrike: number
  /**
   * **天赋图标**（默认素材通用规则 §25 R3 / R5）：**空串 = 用默认天赋图标**
   * （与 `TalentView.iconUrl` 的生效值不是一回事）。
   *
   * 表单里绝不存默认图地址（`ImageUploadField` 头注释第 2 条）：一旦把默认图写进这里，
   * 用户保存一次就把它固化成了自定义值，以后换默认图历史天赋不跟着变。
   */
  iconUrl: string
  effects: EffectFormRow[]
}

const dialogVisible = ref(false)
const editingId = ref('')
const saving = ref(false)
const formError = ref('')
const form = reactive<TalentForm>({
  talentName: '',
  talentDesc: '',
  effectDesc: '',
  talentType: '',
  talentLevel: 1,
  firstStrike: 0,
  iconUrl: '',
  effects: []
})

const dialogTitle = computed(() => (editingId.value === '' ? '新建天赋' : '编辑天赋'))
const levelCap = computed(() => levelCapOf(talentTypeItems.value, form.talentType))

function resetForm(): void {
  form.talentName = ''
  form.talentDesc = ''
  form.effectDesc = ''
  form.talentType = ''
  form.talentLevel = 1
  form.firstStrike = 0
  // 空串 = 用默认天赋图标（默认图地址不进表单，见 `TalentForm.iconUrl` 的注释）
  form.iconUrl = ''
  form.effects = []
  formError.value = ''
}

/**
 * 从视图取**自定义**天赋图标（默认素材通用规则 §25 R4）：`iconIsDefault = true` → 空串。
 *
 * 回填不能直接用 `iconUrl`（生效值）：那会把服务端补的默认图标当成用户填的值，
 * 保存一次就固化下来，以后换默认图历史天赋不跟着变（§25 R3）。
 */
function customIconOf(row: TalentView): string {
  return row.iconIsDefault ? '' : (row.iconUrl ?? '')
}

function openCreate(): void {
  editingId.value = ''
  resetForm()
  dialogVisible.value = true
}

function openEdit(row: TalentView): void {
  editingId.value = row.talentId
  resetForm()
  form.talentName = row.talentName
  form.talentDesc = row.talentDesc ?? ''
  form.effectDesc = row.effectDesc ?? ''
  form.talentType = row.talentType
  form.talentLevel = row.talentLevel
  form.firstStrike = firstStrikeOf(row.firstStrike)
  form.iconUrl = customIconOf(row)
  form.effects = (row.effects ?? []).map((e) => ({ attrCode: e.attrCode, numValue: e.numValue }))
  dialogVisible.value = true
}

/** 类型变化：若当前等级超过新类型的上限，就压到上限（后端仍会独立判 40000）。 */
function onTypeChange(): void {
  const cap = levelCap.value
  const level = form.talentLevel ?? 1
  if (level < 1) {
    form.talentLevel = 1
  } else if (cap !== null && level > cap) {
    form.talentLevel = cap
  }
}

function validate(): string {
  const name = form.talentName.trim()
  if (name === '') {
    return '天赋名称必填'
  }
  if (name.length > 200) {
    return '天赋名称最长 200 个字符'
  }
  if (form.talentDesc.length > 2000) {
    return '天赋描述最长 2000 个字符'
  }
  if (form.effectDesc.length > 2000) {
    return '效果说明最长 2000 个字符'
  }
  if (!form.talentType) {
    return '天赋类型必填（取字典 TALENT_TYPE）'
  }
  const level = form.talentLevel
  if (level === undefined || level === null || !Number.isInteger(level) || level < 1) {
    return '等级必须是 ≥ 1 的整数'
  }
  const cap = levelCap.value
  if (cap !== null && level > cap) {
    return `等级不能超过类型「${dict.label('TALENT_TYPE', form.talentType)}」的上限 ${cap}（取字典 TALENT_TYPE 的 num_value）`
  }
  // 图标地址可选、≤ 500 字符（§25 R5：超长后端回 40000，前端先按同一口径拦）
  if (form.iconUrl.length > 500) {
    return '天赋图标地址最长 500 个字符'
  }
  return validateEffects(form.effects)
}

async function submit(): Promise<void> {
  formError.value = ''
  const invalid = validate()
  if (invalid !== '') {
    formError.value = invalid
    return
  }
  const body: SaveTalentRequest = {
    talentName: form.talentName.trim(),
    talentDesc: form.talentDesc.trim() || null,
    talentType: form.talentType,
    talentLevel: Number(form.talentLevel),
    effectDesc: form.effectDesc.trim() || null,
    // §52.2 / §52.5：只收 0 / 1；PUT 整体替换，始终显式提交
    firstStrike: firstStrikeOf(form.firstStrike),
    // 图标地址可选、空串与 null 同等 = 用默认天赋图标（§25 R3 / R5）。
    // `PUT` 是整体替换，所以**始终显式提交**（用户点「使用默认图」时发空串，不是省略字段）
    iconUrl: form.iconUrl.trim(),
    effects: effectsPayload(form.effects)
  }
  saving.value = true
  try {
    if (editingId.value === '') {
      const created = await talentApi.create(body)
      ElMessage.success(`天赋「${created.talentName}」已创建（默认启用）`)
    } else {
      const updated = await talentApi.update(editingId.value, body)
      ElMessage.success(`天赋「${updated.talentName}」已保存`)
    }
    dialogVisible.value = false
    await load()
  } catch (e) {
    // 40000 = 等级超类型上限 / 效果属性非法；40302 = 不是自己建的；40422 = 天赋没了 / 不可见
    formError.value = abilityErrText(e)
  } finally {
    saving.value = false
  }
}

async function toggleStatus(row: TalentView): Promise<void> {
  const enable = row.status !== 'ENABLED'
  try {
    await ElMessageBox.confirm(
      enable
        ? `确定启用天赋「${row.talentName}」吗？启用后它才会出现在「自带能力」的可选列表与商城里。`
        : `确定停用天赋「${row.talentName}」吗？停用只挡「新授予 / 新写入 / 商城上架」，已有清单与历史行不重写（§36.6），随时可以重新启用。`,
      enable ? '启用天赋' : '停用天赋',
      { type: enable ? 'info' : 'warning', confirmButtonText: enable ? '确认启用' : '确认停用', cancelButtonText: '取消' }
    )
  } catch {
    return
  }

  actingId.value = row.talentId
  listError.value = ''
  try {
    if (enable) {
      await talentApi.enable(row.talentId)
      ElMessage.success(`已启用「${row.talentName}」`)
    } else {
      await talentApi.disable(row.talentId)
      ElMessage.success(`已停用「${row.talentName}」`)
    }
    await load()
  } catch (e) {
    // 40302 = 不是自己建的（历史定义只有管理员能动）
    listError.value = abilityErrText(e)
    ElMessage.error(listError.value)
  } finally {
    actingId.value = ''
  }
}

// ---------- 定价（§68.6 / §68.9）----------

const priceVisible = ref(false)
const priceTarget = ref<TalentView | null>(null)

function openPrice(row: TalentView): void {
  priceTarget.value = row
  priceVisible.value = true
}

// ---------- 授予给玩家（契约 §100.5，批次 108：店家 / 管理员把定义发给玩家）----------

const grantVisible = ref(false)
const grantTarget = ref<TalentView | null>(null)

/**
 * 打开「授予给玩家」弹窗（行内按钮在**所有可见行**都显示，停用行禁用；见模板注释与 §100.5）。
 * 弹窗自己读玩家名单（`GET /api/shop/players`，§53.4）并调 `talentApi.grant`，本页不重复实现。
 */
function openGrant(row: TalentView): void {
  grantTarget.value = row
  grantVisible.value = true
}

onMounted(() => {
  void dict.load()
  void load()
})
</script>

<template>
  <div class="page">
    <el-card class="block">
      <template #header>
        <div class="card-header">
          <span class="title" data-testid="talent-list-title">天赋定义（{{ rowViews.length }}）</span>
          <div class="actions">
            <el-button :loading="loading" data-testid="talent-refresh" @click="load">刷新</el-button>
            <el-button type="primary" data-testid="talent-create-button" @click="openCreate">新建天赋</el-button>
          </div>
        </div>
      </template>

      <el-alert
        v-if="listError"
        :title="listError"
        type="error"
        :closable="false"
        class="alert"
        data-testid="talent-list-error"
      />

      <el-text size="small" type="info" class="note">
        列表 = 启用 ∪ 停用（§36.3：维护列表要含停用项，否则没有「启用」入口）；可见范围按组过滤（§68.4）：
        店家看到「自己建的 ∪ 历史 ∪ 同组店家建的」。等级上限取类型字典项的 num_value（为空 = 不限）。
      </el-text>

      <el-table v-loading="loading" :data="rowViews" border data-testid="talent-table">
        <!-- 图标列显示服务端给的**生效值**（默认素材通用规则 §25 R4：没自定义图标时就是默认天赋图标）。
             用原生 `<img>`：要断言的正是 `src` 本身，`el-image` 会再包一层、判据得往下钻一层。 -->
        <el-table-column label="图标" width="88">
          <template #default="{ row }">
            <div class="row-icon-cell">
              <img
                :src="row.iconUrl"
                :alt="row.talentName"
                loading="lazy"
                class="row-icon"
                data-testid="talent-icon-cell"
              />
              <el-tag
                v-if="row.iconIsDefault"
                size="small"
                type="info"
                effect="plain"
                class="row-icon-badge"
                data-testid="talent-icon-default-badge"
              >
                默认
              </el-tag>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="名称" min-width="180">
          <template #default="{ row }">
            <span data-testid="talent-row-name">{{ row.talentName }}</span>
          </template>
        </el-table-column>
        <el-table-column label="类型" width="120">
          <template #default="{ row }">
            <span data-testid="talent-row-type">{{ row.typeLabel }}</span>
          </template>
        </el-table-column>
        <el-table-column label="等级" width="80">
          <template #default="{ row }">
            <span data-testid="talent-row-level">{{ row.talentLevel }}</span>
          </template>
        </el-table-column>
        <el-table-column label="效果" min-width="200">
          <template #default="{ row }">
            <span data-testid="talent-row-effect">{{ row.effectsText }}</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag size="small" :type="row.statusTag" data-testid="talent-row-status">
              {{ row.statusLabel }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="230" fixed="right">
          <template #default="{ row }">
            <!--
              §68.3 / §68.9：写权限按创建者归属收窄。能改的行给按钮；
              别人的 / 历史天赋（`creatorId = null`）只给「无权维护」提示——点不出必然 40302 的按钮。
            -->
            <!--
              契约 §100.5（批次 108）：**所有可见行都显示「授予」**（可发范围 = §68.4 的可见范围，
              q3 = A），**停用行按钮禁用**（§100.3 判序 ②：定义必须启用才能发）。
              「授予」与「维护」是两条权力线——发放不按 creatorId 收窄，所以它在 manageable 分支之外，
              非可维护行也照常显示在「无权维护」提示左边。
            -->
            <el-button
              link
              type="success"
              :disabled="!row.isEnabled"
              data-testid="talent-grant"
              @click="openGrant(row)"
            >
              授予
            </el-button>
            <template v-if="row.manageable">
              <el-button link type="primary" data-testid="talent-edit" @click="openEdit(row)">编辑</el-button>
              <el-button link type="warning" data-testid="talent-price" @click="openPrice(row)">定价</el-button>
              <el-button
                v-if="row.isEnabled"
                link
                type="danger"
                :loading="actingId === row.talentId"
                data-testid="talent-disable"
                @click="toggleStatus(row)"
              >
                停用
              </el-button>
              <el-button
                v-else
                link
                type="success"
                :loading="actingId === row.talentId"
                data-testid="talent-enable"
                @click="toggleStatus(row)"
              >
                启用
              </el-button>
            </template>
            <el-text v-else size="small" type="info" data-testid="talent-no-permission">无权维护</el-text>
          </template>
        </el-table-column>

        <template #empty>
          <el-empty :description="listError ? '加载失败，点上面的「刷新」重试' : '还没有天赋，点右上角「新建天赋」'" />
        </template>
      </el-table>

      <el-text size="small" type="info" class="note">
        天赋定义（`T_TALENT` + 效果写 `T_ATTR_VALUE`，owner_type = TALENT）：**只停用、不删除**；
        等级上限来自类型字典项 `num_value`（为空 = 不限）；效果本批只存不算（§36.6，D42 再改公式）。
        「定价」（§68.6）= 给这个天赋配「货币物品 + 单价」：定价权 = 定义写权，店家只能给自己建的天赋定价；
        下架只是 status = DISABLED，价格行不删除。商城里只出现**启用且有启用价格行**的天赋（§68.7）。
        「授予」（§100.5）= 把本行天赋发给玩家，落点是玩家的「我已拥有」凭据（PENDING，玩家自己再授予到卡）；
        可发范围 = 本页可见范围（§68.4），停用行不能发。
      </el-text>
    </el-card>

    <!-- 新建 / 编辑天赋（§36.3：类型下拉显示等级上限 + 效果行编辑器） -->
    <el-dialog v-model="dialogVisible" :title="dialogTitle" width="700px" destroy-on-close>
      <el-form label-width="96px">
        <!--
          §25 R5「上传或默认二选一」由**这个控件**保证——
          天赋表单恒带图标控件，默认值就是默认天赋图标（`customValue` 为空时预览 `defaultUrl`）。
          所以「没传图标」不是缺值，而是「用默认图」这一合法选择，提交时发空串。
        -->
        <el-form-item label="图标">
          <ImageUploadField
            v-model:custom-value="form.iconUrl"
            :default-url="assetDefaults.talentIcon"
            label="天赋图标"
            aspect="portrait"
            :disabled="saving"
            scope="talent-icon"
          />
        </el-form-item>
        <el-form-item label="名称" required>
          <el-input
            v-model="form.talentName"
            maxlength="200"
            show-word-limit
            placeholder="必填，≤ 200 字"
            data-testid="talent-form-name"
          />
        </el-form-item>
        <el-form-item label="类型" required>
          <el-select
            v-model="form.talentType"
            placeholder="取字典 TALENT_TYPE"
            data-testid="talent-form-type"
            @change="onTypeChange"
          >
            <el-option
              v-for="o in talentTypeItems"
              :key="o.itemCode"
              :label="typeOptionLabel(talentTypeItems, o.itemCode)"
              :value="o.itemCode"
            />
          </el-select>
          <el-text v-if="!talentTypeItems.length" size="small" type="warning" class="tip">
            字典 TALENT_TYPE 未加载（刷新页面重试）
          </el-text>
        </el-form-item>
        <el-form-item label="等级" required>
          <el-input-number
            v-model="form.talentLevel"
            :min="1"
            :max="levelCap ?? 9999"
            :step="1"
            :precision="0"
            data-testid="talent-form-level"
          />
          <el-text size="small" type="info" class="tip" data-testid="talent-form-level-hint">
            {{ levelCap === null ? '该类型不限等级（类型字典项 num_value 为空）' : `该类型等级上限 ${levelCap}` }}
          </el-text>
        </el-form-item>
        <!-- §52.2：必然先手（0/1，缺省关）——角色持有该天赋且生效时先手结算排进「必然先手」组 -->
        <el-form-item label="必然先手">
          <el-switch
            v-model="form.firstStrike"
            :active-value="1"
            :inactive-value="0"
            data-testid="talent-form-first-strike"
          />
          <el-text size="small" type="info" class="tip">
            角色持有该天赋且生效（定义启用）时，先手结算把它排进「必然先手」组（§52.3）；缺省关。
          </el-text>
        </el-form-item>
        <el-form-item label="描述">
          <el-input
            v-model="form.talentDesc"
            type="textarea"
            :rows="2"
            maxlength="2000"
            show-word-limit
            placeholder="可选，≤ 2000 字"
            data-testid="talent-form-desc"
          />
        </el-form-item>
        <el-form-item label="效果说明">
          <el-input
            v-model="form.effectDesc"
            type="textarea"
            :rows="2"
            maxlength="2000"
            show-word-limit
            placeholder="可选，≤ 2000 字"
            data-testid="talent-form-effect-desc"
          />
        </el-form-item>
        <el-form-item label="数值效果">
          <AbilityEffectRows :rows="form.effects" prefix="talent-effect" />
        </el-form-item>
      </el-form>

      <el-alert
        v-if="formError"
        :title="formError"
        type="error"
        :closable="false"
        class="alert"
        data-testid="talent-form-error"
      />

      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" data-testid="talent-submit" @click="submit">
          {{ editingId === '' ? '创建' : '保存' }}
        </el-button>
      </template>
    </el-dialog>

    <!-- 行内定价（§68.6）：技能页与天赋页共用同一个弹窗组件 -->
    <AbilityPriceDialog
      v-model="priceVisible"
      ability-kind="talent"
      :ability-id="priceTarget?.talentId ?? ''"
      :ability-name="priceTarget?.talentName ?? ''"
    />

    <!-- 授予给玩家（契约 §100.5，批次 108）：技能页与天赋页共用同一个弹窗组件 -->
    <AbilityGrantToPlayersDialog
      v-model="grantVisible"
      ability-kind="talent"
      :ability-id="grantTarget?.talentId ?? ''"
      :ability-name="grantTarget?.talentName ?? ''"
    />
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
/* 图标格——1:1 缩略图 + 「默认」角标（§25 R4 的可见标记；角标压在盒内左下，照物品定义页的写法） */
.row-icon-cell {
  position: relative;
  width: 40px;
  height: 40px;
}
.row-icon {
  display: block;
  width: 40px;
  height: 40px;
  object-fit: cover;
  border: 1px solid var(--el-border-color-light);
  border-radius: 4px;
  background-color: var(--el-fill-color-light);
}
.row-icon-badge {
  position: absolute;
  left: 0;
  bottom: 0;
  transform: scale(0.66);
  transform-origin: left bottom;
}
</style>
