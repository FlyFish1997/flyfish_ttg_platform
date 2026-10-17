<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { characterItemApi, itemApi } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { dict } from '../../stores/dict'
import type { CharacterItemView, CharacterItemsView, ItemView } from '../../api/types'

/**
 * 角色卡的**物品面板**（`docs/接口契约.md` **§26.3 / §26.5**）。
 *
 * 同一个组件挂两处：**NPC 详情页**（卡主 = 店家，批次 18）与**「我的角色卡」列表的「物品」弹窗**
 * （卡主 = 玩家，批次 19 补上，§26.5）。本组件没有任何针对卡类别的分支——
 * 权限一律由后端按「卡主」判（不可见 `40406` / 非卡主 `40302`），前端只按错误码展示。
 *
 * 口径与后端逐条对应，别在前端另算一份：
 * 1. **汇总由后端算**：`backpackCapacity`（已装备背包的容量）与 `looseVolume`
 *    （散放体积之和 `Σ volume × quantity`）；前端只显示。两处都算就是两个真源。
 * 2. **加物品一律散放**（`equipSlot = null`）：没有背包时加**非背包**物品 → `40013`；
 *    背包类**豁免**（否则无法起步）。加完背包还得**装备**它，`backpackCapacity` 才不是 0。
 * 3. **装备槽按物品类型过滤**（校验 9）：手部槽只给武器、头 / 上身 / 下身只给**对应部位**防具、
 *    背包槽只给背包；**可堆叠物品不能上槽**（`40015`）——但「装备」按钮**照常渲染**
 *    （模板条件 = `isHeld(row) && row.equipSlot === null`，与 `stackable` 无关），
 *    点下去由 `openEquip` 前端拦下并提示 `40015`，服务端也兜底。
 *    槽位下拉过滤掉不匹配的项 = 让用户点不出必然 `40011` 的操作；后端的 `40011` 仍是最终防线。
 * 4. **同槽重复 `40923`、超容量 `40014`、背包里还有散放物品时卸下 / 移除背包 `40016`**：
 *    这些后端会拒，本页按**后端错误码 + 文案**原样展示（见 `errText`），不自己编一套。
 */

const props = defineProps<{ characterId: string }>()

type TagType = 'primary' | 'success' | 'warning' | 'info' | 'danger'

const loading = ref(false)
const acting = ref(false)
const data = ref<CharacterItemsView | null>(null)
/** 面板级错误（加载失败 / 加物品 / 卸下 / 移除失败都在这里显示；装备失败显示在装备弹窗里）。 */
const errorText = ref('')

// ---------- 错误文案 ----------

function hintOf(code: number): string {
  switch (code) {
    case 40000:
      return '参数不合法（数量 / 物品未启用 / 槽位码值非法等）'
    case 40011:
      return '装备槽与物品类型 / 部位不匹配：手部槽只放武器、头/上身/下身只放对应部位防具、背包槽只放背包'
    case 40013:
      return '未装备背包时只能先散放背包类物品（其余物品必须等背包装备后再放）'
    case 40014:
      return '散放物品体积之和超过背包容量（按 体积 × 数量 计算）'
    case 40015:
      return '可堆叠物品不能装上装备槽，只能放背包'
    case 40016:
      return '背包里还有散放物品，不能卸下 / 移除这个背包（那些物品会失去容量来源）'
    case 40302:
      return '只有这张卡的卡主能修改它的物品'
    case 40406:
      return '角色卡不可见（不存在或不属于你）'
    case 40415:
      return '物品不存在（可能已被删除或停用后不可见）'
    case 40416:
      return '角色物品记录不存在，或不属于这个角色（刷新后再试）'
    case 40923:
      return '该装备槽已经有一件物品（一个槽最多一件，先卸下再换）'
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

// ---------- 展示口径 ----------

function numText(v: number | null | undefined): string {
  return v === null || v === undefined ? '—' : String(v)
}

function typeLabel(row: CharacterItemView): string {
  return row.itemType ? dict.label('ITEM_TYPE', row.itemType) || row.itemType : '—'
}

function armorPartLabel(row: CharacterItemView): string {
  return row.armorPart ? dict.label('ARMOR_PART', row.armorPart) || row.armorPart : '—'
}

function slotLabel(row: CharacterItemView): string {
  return row.equipSlot ? dict.label('EQUIP_SLOT', row.equipSlot) || row.equipSlot : '散放'
}

function holdStatusLabel(row: CharacterItemView): string {
  return row.status ? dict.label('HOLD_STATUS', row.status) || row.status : '—'
}

function holdStatusTag(row: CharacterItemView): TagType {
  return row.status === 'HELD' ? 'success' : row.status === 'REMOVED' ? 'info' : 'info'
}

function isHeld(row: CharacterItemView): boolean {
  return row.status === 'HELD'
}

/**
 * 六槽里这件物品**能**上哪些槽（校验 9 + Q-29）。
 *
 * 空数组 = **没有可选的槽**，但「装备」按钮仍然渲染（模板条件 = `isHeld(row) && equipSlot === null`）：
 * 点下去由 {@link openEquip} 前端拦下并提示（可堆叠 `40015` / 类型部位不匹配 `40011`），不发请求。
 */
function allowedSlotCodes(row: CharacterItemView): string[] {
  if (row.stackable === 1) {
    return [] // 可堆叠物品不得上槽（40015）
  }
  switch (row.itemType) {
    case 'WEAPON':
      return ['LEFT_HAND', 'RIGHT_HAND']
    case 'ARMOR':
      switch (row.armorPart) {
        case 'HEAD':
          return ['HEAD']
        case 'BODY':
          return ['BODY']
        case 'LEG':
          return ['LEG']
        default:
          return []
      }
    case 'BACKPACK':
      return ['BACKPACK']
    default:
      return [] // 消耗品 / 材料 / 其他：不可上槽
  }
}

/** 汇总两数：后端给 `null` 时按 0 显示（`0` = 还没有可用的背包容量 / 还没放东西）。 */
const backpackCapacity = computed(() => data.value?.backpackCapacity ?? 0)
const looseVolume = computed(() => data.value?.looseVolume ?? 0)
const rows = computed(() => data.value?.items ?? [])

// ---------- 读 ----------

/** 加物品下拉的候选：**只列启用项**（`GET /api/items` 默认就只返回启用项）。 */
const enabledItems = ref<ItemView[]>([])

async function loadEnabledItems(): Promise<void> {
  try {
    enabledItems.value = (await itemApi.list()) ?? []
  } catch {
    // 选择器拿不到候选不该让面板整体失败：面板自己的错误已经由 load() 报，这里静默退化成空下拉
    enabledItems.value = []
  }
}

async function load(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    data.value = await characterItemApi.list(props.characterId)
  } catch (e) {
    data.value = null
    errorText.value = errText(e)
  } finally {
    loading.value = false
  }
}

// ---------- 加物品 ----------

const addForm = reactive<{ itemId: string; quantity: number | undefined }>({ itemId: '', quantity: 1 })

async function addItem(): Promise<void> {
  errorText.value = ''
  if (!addForm.itemId) {
    errorText.value = '请先选择要加的物品（只列启用项）'
    return
  }
  const quantity = addForm.quantity === undefined ? 0 : Number(addForm.quantity)
  if (!Number.isInteger(quantity) || quantity < 1) {
    errorText.value = '数量必须是 ≥ 1 的整数（不可堆叠物品只能填 1）'
    return
  }
  acting.value = true
  try {
    await characterItemApi.add(props.characterId, { itemId: addForm.itemId, quantity })
    ElMessage.success('已加物品（新加的行是散放状态）')
    addForm.itemId = ''
    addForm.quantity = 1
    await load()
  } catch (e) {
    // 40013 未装备背包 / 40014 超容量 / 40000 数量或物品未启用 —— 文案按 code 分支
    errorText.value = errText(e)
  } finally {
    acting.value = false
  }
}

// ---------- 装备（弹窗：槽位下拉按物品类型过滤）----------

const equipVisible = ref(false)
const equipTarget = ref<CharacterItemView | null>(null)
const equipSlot = ref('')
const equipError = ref('')
const equipping = ref(false)

const equipSlotOptions = computed(() => {
  const target = equipTarget.value
  if (!target) {
    return []
  }
  return allowedSlotCodes(target).map((code) => ({
    code,
    label: dict.label('EQUIP_SLOT', code) || code
  }))
})

/**
 * 点「装备」：先看有没有可上的槽——没有就**前端拦截**（可堆叠 `40015` / 类型部位不匹配 `40011`），
 * 不开弹窗、不发请求；有才打开装备弹窗。前端拦一次 + 服务端兜底，与契约 §26.3 的校验 9 / Q-29 一致。
 */
function openEquip(row: CharacterItemView): void {
  errorText.value = ''
  const codes = allowedSlotCodes(row)
  if (codes.length === 0) {
    errorText.value =
      row.stackable === 1
        ? '可堆叠物品不能装上装备槽（40015），只能放背包'
        : '这件物品不能上装备槽（槽位与物品类型 / 部位不匹配，40011）'
    return
  }
  equipTarget.value = row
  equipSlot.value = ''
  equipError.value = ''
  equipVisible.value = true
}

async function submitEquip(): Promise<void> {
  const target = equipTarget.value
  if (!target) {
    return
  }
  equipError.value = ''
  if (!equipSlot.value) {
    equipError.value = '请选择装备槽（下拉里只有与物品类型 / 部位匹配的槽）'
    return
  }
  equipping.value = true
  try {
    await characterItemApi.equip(props.characterId, target.characterItemId, equipSlot.value)
    ElMessage.success('已装备')
    equipVisible.value = false
    await load()
  } catch (e) {
    // 40923 同槽已有物品 / 40011 不匹配 / 40015 可堆叠上槽 —— 弹窗不关，把后端文案显示出来
    equipError.value = errText(e)
  } finally {
    equipping.value = false
  }
}

// ---------- 卸下 / 移除 ----------

async function unequip(row: CharacterItemView): Promise<void> {
  errorText.value = ''
  acting.value = true
  try {
    await characterItemApi.unequip(props.characterId, row.characterItemId)
    ElMessage.success('已卸下（回到散放）')
    await load()
  } catch (e) {
    // 40016：卸下的是背包、且该角色还有散放物品
    errorText.value = errText(e)
  } finally {
    acting.value = false
  }
}

async function removeItem(row: CharacterItemView): Promise<void> {
  errorText.value = ''
  try {
    await ElMessageBox.confirm(
      `确定移除「${row.itemName ?? '这件物品'}」吗？移除是**改状态**（已移除）不是删行，` +
        '并且会**同时清空它占的装备槽**（槽位随之空出）。',
      '移除物品',
      { type: 'warning', confirmButtonText: '确认移除', cancelButtonText: '取消' }
    )
  } catch {
    return // 用户取消
  }
  acting.value = true
  try {
    await characterItemApi.remove(props.characterId, row.characterItemId)
    ElMessage.success('已移除（槽位已清空）')
    await load()
  } catch (e) {
    // 40016：移除的是背包、且该角色还有散放物品
    errorText.value = errText(e)
  } finally {
    acting.value = false
  }
}

onMounted(() => {
  void dict.load()
  void load()
  void loadEnabledItems()
})

/** 刷新按钮：物品定义可能刚被管理员改过（停用 / 新建），选择器也要跟着重读。 */
async function refresh(): Promise<void> {
  await load()
  await loadEnabledItems()
}
</script>

<template>
  <el-card class="block" data-testid="npc-items-panel">
    <template #header>
      <div class="head">
        <span class="title">持有物品（物品与装备）</span>
        <div class="head-right">
          <span class="summary" data-testid="npc-items-summary">
            背包容量 <b data-testid="npc-items-capacity">{{ numText(backpackCapacity) }}</b>
            / 已用体积 <b data-testid="npc-items-used">{{ numText(looseVolume) }}</b>
          </span>
          <el-button :loading="loading" data-testid="npc-items-refresh" @click="refresh">刷新</el-button>
        </div>
      </div>
    </template>

    <el-alert
      v-if="errorText"
      :title="errorText"
      type="error"
      :closable="false"
      class="alert"
      data-testid="npc-items-error"
    />

    <!-- 加物品 -->
    <div class="add-row">
      <el-select
        v-model="addForm.itemId"
        filterable
        placeholder="选择物品（只列启用项）"
        class="add-select"
        data-testid="npc-items-add-select"
      >
        <el-option
          v-for="item in enabledItems"
          :key="item.itemId"
          :label="`${item.itemName}（${dict.label('ITEM_TYPE', item.itemType) || item.itemType}）`"
          :value="item.itemId"
        />
      </el-select>
      <el-input-number
        v-model="addForm.quantity"
        :min="1"
        :step="1"
        :precision="0"
        class="add-qty"
        data-testid="npc-items-qty"
      />
      <el-button type="primary" :loading="acting" data-testid="npc-items-add-button" @click="addItem">加物品</el-button>
      <el-text size="small" type="info" class="tip">
        新加的行一律散放；没有可用的背包容量时只能先加背包类物品（否则 40013）
      </el-text>
    </div>

    <el-table v-loading="loading" :data="rows" border row-class-name="npc-items-row" data-testid="npc-items-table">
      <el-table-column label="名称" min-width="170">
        <template #default="{ row }">
          <span data-testid="npc-items-name">{{ row.itemName ?? '—' }}</span>
        </template>
      </el-table-column>
      <el-table-column label="类型" width="100">
        <template #default="{ row }">
          <span data-testid="npc-items-type">{{ typeLabel(row) }}</span>
        </template>
      </el-table-column>
      <el-table-column label="部位" width="100">
        <template #default="{ row }">
          <span data-testid="npc-items-armor-part">{{ armorPartLabel(row) }}</span>
        </template>
      </el-table-column>
      <el-table-column label="装备槽" width="120">
        <template #default="{ row }">
          <span data-testid="npc-items-slot">{{ slotLabel(row) }}</span>
        </template>
      </el-table-column>
      <el-table-column label="数量" width="80">
        <template #default="{ row }">
          <span data-testid="npc-items-qty-cell">{{ numText(row.quantity) }}</span>
        </template>
      </el-table-column>
      <el-table-column label="体积（每件）" width="110">
        <template #default="{ row }">
          <span data-testid="npc-items-volume">{{ numText(row.volume) }}</span>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="100">
        <template #default="{ row }">
          <el-tag size="small" :type="holdStatusTag(row)" data-testid="npc-items-status">{{ holdStatusLabel(row) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="210" fixed="right">
        <template #default="{ row }">
          <template v-if="isHeld(row)">
            <el-button v-if="row.equipSlot === null" link type="primary" data-testid="npc-items-equip" @click="openEquip(row)">
              装备
            </el-button>
            <el-button v-else link type="warning" data-testid="npc-items-unequip" @click="unequip(row)">卸下</el-button>
            <el-button link type="danger" data-testid="npc-items-remove" @click="removeItem(row)">移除</el-button>
          </template>
          <el-text v-else size="small" type="info">—</el-text>
        </template>
      </el-table-column>

      <template #empty>
        <el-empty description="这个角色还没有物品（先加背包并装备，再加其它物品）" />
      </template>
    </el-table>

    <el-text size="small" type="info" class="note">
      一个装备槽最多一件物品；手部槽只放武器（左右手各一个槽）、头/上身/下身只放对应部位防具、背包槽只放背包。
      可堆叠物品不能上槽。移除 = 改状态为「已移除」并同时清空装备槽（不物理删除）。
    </el-text>

    <!-- 装备弹窗：槽位下拉**只列匹配的槽**（不匹配的选项压根不出现） -->
    <el-dialog v-model="equipVisible" :title="`装备「${equipTarget?.itemName ?? ''}」`" width="480px">
      <el-form label-width="90px">
        <el-form-item label="装备槽" required>
          <el-select v-model="equipSlot" placeholder="选择装备槽" data-testid="npc-items-slot-select">
            <el-option v-for="o in equipSlotOptions" :key="o.code" :label="o.label" :value="o.code" />
          </el-select>
        </el-form-item>
        <el-text size="small" type="info">
          下拉里只有与该物品类型 / 部位匹配的槽；同一个槽已经有物品时后端会回 40923。
        </el-text>
      </el-form>

      <el-alert
        v-if="equipError"
        :title="equipError"
        type="error"
        :closable="false"
        class="alert"
        data-testid="npc-items-equip-error"
      />

      <template #footer>
        <el-button @click="equipVisible = false">取消</el-button>
        <el-button type="primary" :loading="equipping" data-testid="npc-items-equip-submit" @click="submitEquip">
          确认装备
        </el-button>
      </template>
    </el-dialog>
  </el-card>
</template>

<style scoped>
.block {
  width: 100%;
}
.head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
.title {
  font-weight: 600;
}
.head-right {
  display: flex;
  align-items: center;
  gap: 12px;
}
.summary {
  font-size: 13px;
  color: var(--el-text-color-regular);
}
.add-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 12px;
}
.add-select {
  width: 300px;
}
.add-qty {
  width: 130px;
}
.alert {
  margin-bottom: 12px;
}
.note {
  display: block;
  margin-top: 8px;
}
.tip {
  margin-left: 4px;
}
</style>
