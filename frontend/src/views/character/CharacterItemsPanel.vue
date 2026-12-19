<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { characterItemApi, itemApi } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { dict } from '../../stores/dict'
import TakeToCharacterDialog from '../../components/warehouse/TakeToCharacterDialog.vue'
import { allowedSlotCodes as sharedAllowedSlotCodes, equipSlotLabel } from '../../components/item/equipSlots'
import type { CharacterItemView, CharacterItemsView, ItemView } from '../../api/types'

/**
 * 角色卡的**物品面板**（`docs/接口契约.md` **§26.3 / §26.5**）。
 *
 * 同一个组件挂两处：**NPC 详情页**（卡主 = 店家）与**「我的角色卡」列表的「物品」弹窗**
 * （卡主 = 玩家，补上，§26.5）。权限一律由后端按「卡主」判（不可见 `40406` / 非卡主 `40302`）。
 *
 * **（D34 / §31.5）起两类卡的物品来源与落点不同**，所以调用方必须显式传 `characterKind`：
 *
 * | 动作 | NPC 卡（行为不变） | 玩家卡（此后起） |
 * |---|---|---|
 * | 加物品 `POST .../items` | 保留入口 | **后端拒绝 `40000`** → 去掉入口，改「从仓库取出」 |
 * | 卸下 | 回背包散放；放不下报 `40013` / `40014` | 回背包散放；放不下**自动回仓库**（仓库满 `40017`） |
 * | 移除 | 丢弃（`REMOVED` + 清槽） | **回仓库**（可堆叠合并；仓库满 `40017` 整笔回滚） |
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
 * 4. **同槽重复 `40923`、超容量 `40014`**：这些后端会拒，本页按**后端错误码 + 文案**原样展示
 *    （见 `errText`），不自己编一套。
 * 4.5 **卸下 / 移除已装备背包且背包里有散放物品**（契约 §95.3，批次 103）：支持，但**必须人工确认**——
 *    本页先弹确认框（写明散放物品会全部退回仓库 / 被移除），确认后带 `confirm=true` 重发；
 *    缺确认时后端回 `40012`，本页也会再弹一次确认框（服务端才是最终防线）。
 *    换装背包（§95.2）**不需要**确认：旧背包只是变成散放，物品一件不少。
 * 5. **战斗外「使用」可指名目标**（§41.6 / D56）：默认自己；候选 = 该角色所在**未结束战役**的
 *    在用角色卡（从战役角色卡页进入时由调用方传 `campaignId` + `campaignCharacterId` **固定该战役**）。
 *    指名目标走**战役内端点**（`POST /api/campaigns/{cid}/characters/{casterCcId}/items/{ciId}/use`）：
 *    物品仍从**施放者卡**扣，治疗作用于**目标卡**；自用仍是 character-scoped 端点（行为同）。
 */

const props = defineProps<{
  characterId: string
  /**
   * 卡类别（§31.5）：决定「能不能直接加物品」与「卸下 / 移除往哪落」。
   * **必须由调用方传**（NPC 详情页 = NPC、「我的角色卡」= PLAYER），组件不按登录角色猜。
   */
  characterKind: 'PLAYER' | 'NPC'
  /** 卡名（只用于「取出到卡」弹窗里的说明文字，可缺省）。 */
  characterName?: string
  /**
   * （§41.6 / D56）：从**战役角色卡页**进入时固定该战役（不传 = 自动发现该角色所在的未结束战役）。
   * 固定时「使用」的目标候选只取这个战役的在用角色卡。
   *
   * <p>批次 99 第二部分（D122 / 契约 §91.9）起它还有第二个用途：**战役上下文**——
   * 玩家卡在战役中时，本面板的每次写（装备 / 卸下 / 移除 / 从仓库取出 / 加物品）都要带上它，
   * 服务端才放行；战役外的管理界面（「我的角色卡」）不传 → `40960`，且那里的按钮本来就禁用。
   */
  campaignId?: string
  /**
   * 本战役**角色行 ID**（缺省 / `null` = 不在战役内）。两个用途：
   * 1. 战役内端点的**施放者卡**；
   * 2. （批次 138 / D161 续，契约 §130.5）**战役内 NPC 卡**读列表时带它 → 读该战役的
   *    **物品镜像副本**（战役内会变的那份）；不传 = 读实际卡（旧行为）。
   *
   * 只有战役内的 NPC 卡才由调用方传；玩家卡 / 战役外一律 `null`（读实际卡）。
   */
  campaignCharacterId?: string | null
  /** 固定战役的战役名（只用于目标下拉文案，可缺省）。 */
  campaignName?: string
  /**
   * 只读查阅（默认 false，不影响既有调用方）：战役中的角色卡在「卡详情」里仍可查看持有物品，
   * 但不得调整。为 true 时不渲染任何写入口（从仓库取出 / 加物品 / 装备 / 卸下 / 移除等），
   * 各写函数也直接返回、不发请求；列表照常通过 GET 读取展示。
   */
  readonly?: boolean
}>()

/** 玩家卡 = 物品只能来自本人仓库；卸下 / 移除回仓库（§31.5）。 */
const isPlayerCard = computed(() => props.characterKind === 'PLAYER')

/** 只读查阅：不渲染也不执行任何写入口（与 campaignId 战役内可写上下文互不替代）。 */
const readOnly = computed(() => props.readonly === true)

/**
 * 物品行变化通知（§40.6）：装备 / 卸下 / 移除 / 加物品都会改变**角色卡有效属性**
 * （已装备物品的 `T_ATTR_VALUE` 并入有效属性，§40.4 第 4 条）。面板不自己算有效属性，
 * 只把「变了」告诉调用方，由调用方重拉 `GET /api/characters/{id}/effective-attrs`。
 */
const emit = defineEmits<{ changed: [] }>()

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
      return '参数不合法（数量 / 物品未启用 / 槽位码值非法等；玩家卡不能直接加物品）'
    case 40011:
      return '装备槽与物品类型 / 部位不匹配：手部槽只放武器、头/上身/下身只放对应部位防具、背包槽只放背包'
    case 40013:
      return '未装备背包时只能先散放背包类物品（其余物品必须等背包装备后再放）'
    case 40014:
      return '散放物品体积之和超过背包容量（按 体积 × 数量 计算）'
    case 40015:
      return '可堆叠物品不能装上装备槽，只能放背包'
    case 40012:
      return '卸下 / 移除这个背包会把背包里的散放物品一并搬走（玩家卡退回仓库、店家卡移除），必须先在确认框里确认'
    case 40019:
      return '换装只能换成容量大于等于当前背包的背包：先腾空当前背包再换小的'
    case 40017:
      return '仓库剩余容量不足（玩家卡卸下 / 移除要回仓库时），物品没动、整笔回滚——先让店家调大仓库容量或取走些物品'
    case 40018:
      return '该物品不能使用：只有**启用**的消耗品且治疗量 ≥ 1 才能用（武器 / 防具 / 背包 / 材料 / 其它类型都不行）'
    case 40302:
      return '只有这张卡的卡主能修改它的物品'
    case 40406:
      return '角色卡不可见（不存在或不属于你）'
    case 40415:
      return '物品不存在（可能已被删除或停用后不可见）'
    case 40416:
      return '角色物品记录不存在 / 不属于这个角色 / 不是「持有中」/ 数量为 0（刷新后再试）'
    case 40420:
      return '仓库物品记录不存在，或不属于你（刷新后再试）'
    case 40411:
      return '战役不存在，或你不是它的店家 / 成员（战斗外指名目标只在你能看见的战役里可用）'
    case 40414:
      return '目标不是这个战役的**在用（ACTIVE）**角色卡：跨战役目标会被拒，先确认目标在本战役里且状态为「在用」'
    case 40923:
      return '该装备槽已经有一件物品（一个槽最多一件，先卸下再换）'
    case 40960:
      return '这张卡在战役中：物品 / 装备只能在**战役桌面**里调整（战役页签里的「物品 / 装备」入口）'
    case 40962:
      return '角色在战役中不能从仓库取物品——只能用卡上已有的物品，战役结束后再取'
    case 40963:
      return '角色在战役中不能卸下 / 移除背包——只能换成容量大于等于当前的背包（在装备弹窗里选背包槽）'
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
  // 槽位中文名的唯一实现（批次 101 / §93.4）：字典优先、兜底文案、空 = 散放
  return equipSlotLabel(row.equipSlot)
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
 *
 * （批次 101 / §93.4）规则本体已提到 `components/item/equipSlots.ts`——装备区（NPC 详情 /
 * 战役桌面）与这里用的是同一份实现，不再各抄一遍（批次 54 就因第二份副本的码值错误出过缺陷）。
 */
const allowedSlotCodes = sharedAllowedSlotCodes

/** 汇总两数：后端给 `null` 时按 0 显示（`0` = 还没有可用的背包容量 / 还没放东西）。 */
const backpackCapacity = computed(() => data.value?.backpackCapacity ?? 0)
const looseVolume = computed(() => data.value?.looseVolume ?? 0)
const rows = computed(() => data.value?.items ?? [])

// ---------- 战斗外使用消耗品（契约 §39.4 / §39.7）----------

/**
 * 物品定义候选（**只列启用项**，`GET /api/items` 默认口径）。
 *
 * 两个用途：① NPC 卡的「加物品」下拉；② 本批新增的「使用」按钮要用的 **`healAmount` / 物品名**
 * （持有行 `CharacterItemView` 只带 `itemType`，**不带治疗量**——契约 §39.3 也没给持有行加该字段）。
 * 玩家卡也要读（否则玩家卡上的消耗品出不了「使用」按钮），所以不再按卡类别跳过。
 */
const enabledItems = ref<ItemView[]>([])

// ---------- 读 ----------

// ---------- 加物品（**仅 NPC 卡**；玩家卡此后起没有这个入口）----------

/**
 * 读物品定义（启用项）：NPC 卡的「加物品」下拉 + 两种卡都要用的「使用」按钮（`healAmount`）。
 * 拿不到就退化成空列表，不让面板整体失败（面板自己的错误已由 `load()` 报）。
 */
async function loadEnabledItems(): Promise<void> {
  try {
    enabledItems.value = (await itemApi.list()) ?? []
  } catch {
    enabledItems.value = []
  }
}

/**
 * 战役镜像读的角色行 ID（批次 138 / D161 续）：`null` = 读实际卡（玩家卡 / 战役外，旧行为）。
 * 只有战役内的 NPC 卡由调用方传非空值。
 */
const mirrorCampaignCharacterId = computed(() => props.campaignCharacterId ?? null)

async function load(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    data.value = await characterItemApi.list(props.characterId, mirrorCampaignCharacterId.value)
  } catch (e) {
    data.value = null
    errorText.value = errText(e)
  } finally {
    loading.value = false
  }
}

const addForm = reactive<{ itemId: string; quantity: number | undefined }>({ itemId: '', quantity: 1 })

async function addItem(): Promise<void> {
  errorText.value = ''
  if (readOnly.value) {
    return
  }
  if (isPlayerCard.value) {
    // 双保险：模板已不给入口；这里再拦一次，避免将来有人把按钮加回来
    errorText.value = '玩家卡的物品只能从本人仓库取出（后端会拒绝直接加物品 40000），请用「从仓库取出」'
    return
  }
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
    await characterItemApi.add(props.characterId, { itemId: addForm.itemId, quantity }, props.campaignId)
    ElMessage.success('已加物品（新加的行是散放状态）')
    addForm.itemId = ''
    addForm.quantity = 1
    await load()
    emit('changed')
  } catch (e) {
    // 40013 未装备背包 / 40014 超容量 / 40000 数量或物品未启用 —— 文案按 code 分支
    errorText.value = errText(e)
  } finally {
    acting.value = false
  }
}

// ---------- 从仓库取出（**仅玩家卡**，§31.5 / §31.8）----------

const takeVisible = ref(false)

function openTakeFromWarehouse(): void {
  errorText.value = ''
  if (readOnly.value) {
    return
  }
  if (!isPlayerCard.value) {
    // 防御：NPC 卡没有仓库（§31.1「NPC 卡建仓库」明确不做）
    errorText.value = 'NPC 卡没有仓库，物品请用上方的「加物品」入口（玩家卡才从仓库取出）'
    return
  }
  takeVisible.value = true
}

function onTaken(): void {
  if (readOnly.value) {
    return
  }
  // 取货 = 仓库扣量 + 卡加行；卡这边必须重读汇总与行（接口是唯一真源）
  ElMessage.success('已从仓库取出到这张卡（散放状态，装到槽位请点「装备」）')
  void load()
  emit('changed')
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
  if (readOnly.value) {
    return
  }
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

/**
 * 换装提示（契约 §95.2 / 批次 103）：装的是背包、且当前已经装备了另一件背包 → 这是**换装**。
 *
 * 为什么只在弹窗里提示、不再弹确认框：换装不丢东西（旧背包变成散放），失败时后端整笔拒绝，
 * 属于可逆操作；而「卸下背包」会把散放物品搬走，那一步才需要人工确认（§95.3）。
 */
const swapNotice = computed(() => {
  const target = equipTarget.value
  const current = equippedBackpackRow.value
  if (!target || !current || target.itemType !== 'BACKPACK') {
    return ''
  }
  if (current.characterItemId === target.characterItemId) {
    return ''
  }
  const newCap = target.capacity ?? 0
  const oldCap = current.capacity ?? 0
  if (newCap < oldCap) {
    return (
      `当前背包「${current.itemName ?? '（未命名）'}」容量 ${oldCap}，要换的只有 ${newCap}：` +
      '换装只能换成容量大于等于当前的背包，提交后会被后端拒绝（40019）。'
    )
  }
  return (
    `当前背包「${current.itemName ?? '（未命名）'}」容量 ${oldCap}，换装成 ${newCap}；` +
    `提交后旧背包会变成卡上的散放物品（占 ${newCap} 容量里的一部分，超出会被拒 40014）。`
  )
})

async function submitEquip(): Promise<void> {
  if (readOnly.value) {
    return
  }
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
    await characterItemApi.equip(props.characterId, target.characterItemId, equipSlot.value, props.campaignId)
    ElMessage.success(
      equipSlot.value === 'BACKPACK' && equippedBackpackRow.value &&
        equippedBackpackRow.value.characterItemId !== target.characterItemId
        ? '已换装背包（原背包已回到散放）'
        : '已装备'
    )
    equipVisible.value = false
    await load()
    emit('changed')
  } catch (e) {
    // 40923 同槽已有物品 / 40011 不匹配 / 40015 可堆叠上槽 / 40019 换装容量变小 / 40014 旧包放不下
    // —— 弹窗不关，把后端文案显示出来
    equipError.value = errText(e)
  } finally {
    equipping.value = false
  }
}

/**
 * 这张卡是不是**正处于战役中**（批次 123，2026-11-23 用户口径）。
 *
 * 判据就一条：调用方传了 \`campaignId\`（战役桌面里的「管理物品 / 装备」会传，
 * 「我的角色卡」不传）。服务端才是最终防线（\`40962\` / \`40963\`），这里只负责把入口灰掉，
 * 免得用户点下去才吃错误码。
 */
const inCampaign = computed(() => !!props.campaignId)

// ---------- 卸下 / 移除（落点：NPC = 背包 / 丢弃；玩家 = 背包或回仓库，§31.5）----------

/** 背包里的散放物品（面板当前已知的那份数据；用来决定要不要弹确认框、文案写几件）。 */
const looseRows = computed(() => rows.value.filter((row) => row.status === 'HELD' && row.equipSlot === null))

/** 当前已装备的背包那一行（`null` = 没装备背包）。 */
const equippedBackpackRow = computed(
  () => rows.value.find((row) => row.status === 'HELD' && row.equipSlot === 'BACKPACK') ?? null
)

/** 这一行是不是「已装备的背包」——只有它会触发 §95.3 的确认。 */
function isEquippedBackpack(row: CharacterItemView): boolean {
  return row.itemType === 'BACKPACK' && row.equipSlot === 'BACKPACK'
}

/**
 * 战役中「卸下 / 移除已装备背包」两个按钮要灰掉（批次 123，用户原话「不允许卸下背包」）。
 *
 * 只拦**已装备的背包**：散放的背包本来就不提供容量，卸下 / 移除它没有语义，
 * 而且那一行本来就没有「卸下」按钮（只有散放行才有「装备」）。
 * 替代路径是装备弹窗里「换装」——新背包容量 ≥ 当前即可（§95.2 既有口径，不变）。
 */
function isDetachBlockedInCampaign(row: CharacterItemView): boolean {
  return inCampaign.value && isEquippedBackpack(row)
}

/**
 * 卸下 / 移除已装备背包前的人工确认（契约 §95.3 / 批次 103）。
 *
 * 返回 `true` = 用户确认、可以带 `confirm=true` 发请求；`false` = 用户取消或不适用。
 * **不适用**（背包里没有散放物品）时直接返回 `true`——没有连带动作就不该多一次点击。
 */
async function confirmDetachBackpack(row: CharacterItemView, action: '卸下' | '移除'): Promise<boolean> {
  if (!isEquippedBackpack(row) || looseRows.value.length === 0) {
    return true
  }
  const names = looseRows.value
    .map((r) => `${r.itemName ?? '（未命名）'}${(r.quantity ?? 1) > 1 ? ` ×${r.quantity}` : ''}`)
    .join('、')
  const consequence = isPlayerCard.value
    ? '这些物品会**全部退回你的仓库**（仓库容量不足时后端会拒绝并整笔回滚，40017），背包随之卸下。'
    : '这些物品会**全部被移除**（店家卡没有仓库，移除 = 改状态为「已移除」），背包随之卸下。'
  try {
    await ElMessageBox.confirm(
      `「${row.itemName ?? '这个背包'}」里还有 ${looseRows.value.length} 件散放物品：${names}。\n\n` +
        `${action}这个背包后，${consequence}\n\n` +
        '这一步不可撤销，确认继续吗？',
      `${action}背包并清空背包内容`,
      { type: 'warning', confirmButtonText: `确认${action}`, cancelButtonText: '取消' }
    )
    return true
  } catch {
    return false
  }
}

async function unequip(row: CharacterItemView): Promise<void> {
  errorText.value = ''
  if (readOnly.value) {
    return
  }
  if (!(await confirmDetachBackpack(row, '卸下'))) {
    return
  }
  acting.value = true
  try {
    await characterItemApi.unequip(props.characterId, row.characterItemId, props.campaignId, true)
    ElMessage.success(
      isPlayerCard.value
        ? '已卸下（回到背包散放；背包放不下时后端会自动改道回仓库）'
        : '已卸下（回到散放）'
    )
    await load()
    emit('changed')
  } catch (e) {
    // 40012 缺确认（服务端兜底）/ 40017 仓库不足（玩家卡回仓失败，整笔回滚）
    errorText.value = errText(e)
  } finally {
    acting.value = false
  }
}

async function removeItem(row: CharacterItemView): Promise<void> {
  errorText.value = ''
  if (readOnly.value) {
    return
  }
  try {
    await ElMessageBox.confirm(
      isPlayerCard.value
        ? `确定移除「${row.itemName ?? '这件物品'}」吗？玩家卡移除 = 物品**回仓库**（可堆叠合并、不是丢弃），` +
            '并**同时清空它占的装备槽**（槽位随之空出）；仓库剩余容量不足时后端会拒绝（40017）并整笔回滚。'
        : `确定移除「${row.itemName ?? '这件物品'}」吗？移除是**改状态**（已移除）不是删行，` +
            '并且会**同时清空它占的装备槽**（槽位随之空出）。',
      isPlayerCard.value ? '移除物品（回仓库）' : '移除物品',
      { type: 'warning', confirmButtonText: '确认移除', cancelButtonText: '取消' }
    )
  } catch {
    return // 用户取消
  }
  // 已装备背包 + 背包里有散放物品 → 还要再确认一次（§95.3 的连带动作）
  if (!(await confirmDetachBackpack(row, '移除'))) {
    return
  }
  acting.value = true
  try {
    await characterItemApi.remove(props.characterId, row.characterItemId, props.campaignId, true)
    ElMessage.success(
      isPlayerCard.value ? '已移除（物品已回仓库，槽位已清空）' : '已移除（槽位已清空）'
    )
    await load()
    emit('changed')
  } catch (e) {
    // 40012 缺确认（服务端兜底）/ 40017 仓库剩余容量不足（整笔回滚）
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

/** 刷新按钮：物品定义可能刚被管理员改过（停用 / 新建），选择器与目标候选也要跟着重读。 */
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

    <!-- 只读查阅（战役中的卡在详情页）：明确说明为什么没有写入口，避免误以为功能缺失 -->
    <el-alert
      v-if="readOnly"
      type="info"
      :closable="false"
      class="alert"
      data-testid="player-items-readonly-note"
      title="只读查看：这张卡在战役中，持有物品只能查看，不能从仓库取出 / 加物品 / 装备 / 卸下 / 移除 / 使用；调整请到战役桌面「物品 / 装备」页签。"
    />

            <!-- 加物品（**NPC 卡**）：玩家卡批次 24 起没有这个入口，改「从仓库取出」（§31.5）；只读时不渲染 -->
    <div v-if="!isPlayerCard && !readOnly" class="add-row">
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

    <!--
      从仓库取出（**玩家卡**）：物品只能来自本人仓库，「加物品」入口已废弃（§31.5）。

      批次 123（2026-11-23 用户口径「角色处于战役中时，不允许从仓库取物品」+ 追加「既然这里不能从
      仓库取东西，就把这个按钮去掉」）：**战役中整个按钮不渲染**，只留一行说明。
      只「置灰」是不够的——用户看到按钮还在就会去点；入口既然在战役里永远不可用，就不该出现在那里。
      服务端仍以 40962 兜底（界面隐藏不等于接口放开）。
    -->
    <div v-else-if="isPlayerCard && !readOnly" class="add-row" data-testid="player-items-warehouse-row">
      <template v-if="!inCampaign">
        <el-button
          type="primary"
          data-testid="player-items-from-warehouse"
          @click="openTakeFromWarehouse"
        >
          从仓库取出
        </el-button>
        <el-text size="small" type="info" class="tip">
          玩家卡的物品**只能从本人仓库取出**（直接加物品会被后端拒绝 40000）；取出后是散放状态，装槽请点「装备」
        </el-text>
      </template>
      <el-text v-else size="small" type="info" class="tip" data-testid="player-items-campaign-no-take">
        角色在战役中：**不能从仓库取物品**，只能用卡上已有的物品（战役结束后再取）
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
      <!-- 只读查阅（战役中的卡在详情页）：操作列整列不渲染，不留下任何写按钮 -->
      <el-table-column v-if="!readOnly" label="操作" width="270" fixed="right">
        <template #default="{ row }">
          <template v-if="isHeld(row)">
                        <el-button v-if="row.equipSlot === null" link type="primary" data-testid="npc-items-equip" @click="openEquip(row)">
              装备
            </el-button>
            <el-button
              v-else
              link
              type="warning"
              data-testid="npc-items-unequip"
              :disabled="isDetachBlockedInCampaign(row)"
              :title="isDetachBlockedInCampaign(row) ? '角色在战役中不能卸下背包，只能换成容量 ≥ 当前的背包' : ''"
              @click="unequip(row)"
            >卸下</el-button>
            <el-button
              link
              type="danger"
              data-testid="npc-items-remove"
              :disabled="isDetachBlockedInCampaign(row)"
              :title="isDetachBlockedInCampaign(row) ? '角色在战役中不能移除背包，只能换成容量 ≥ 当前的背包' : ''"
              @click="removeItem(row)"
            >移除</el-button>
          </template>
          <el-text v-else size="small" type="info">—</el-text>
        </template>
      </el-table-column>

      <template #empty>
        <el-empty
          :description="
            isPlayerCard
              ? '这个角色还没有物品（到「我的仓库」取出到卡后再装备）'
              : '这个角色还没有物品（先加背包并装备，再加其它物品）'
          "
        />
      </template>
    </el-table>

    <el-text size="small" type="info" class="note">
      一个装备槽最多一件物品；手部槽只放武器（左右手各一个槽）、头/上身/下身只放对应部位防具、背包槽只放背包。
      可堆叠物品不能上槽。「使用」只对**启用 + 治疗量 > 0 的消耗品**出现：
      **物品始终从施放者卡（本卡）扣 1 件**，默认治疗自己；选了「战斗外使用目标」则治疗该卡
      （批次 34 · §41.3 战役内端点：目标必须是本战役在用角色卡，跨战役 → 40414）。
      治疗后生命 > 0 会把进行中战役的「不可战斗」置回「可战斗」（武器 / 防具 / 材料等使用会被拒 40018）。
      <template v-if="isPlayerCard">
        卸下 = 回背包散放（放不下时自动回仓库）；移除 = **回仓库**并同时清空装备槽（不是丢弃）。
        已装备的背包装了散放物品时也能卸下 / 移除，但**必须先确认**——那些物品会全部退回仓库。
      </template>
      <template v-else>
        移除 = 改状态为「已移除」并同时清空装备槽（不物理删除）。
        已装备的背包装了散放物品时也能卸下 / 移除，但**必须先确认**——那些物品会全部被移除。
      </template>
      背包可以换装：已装备背包时再装另一件背包，**新背包容量必须 ≥ 当前**，旧背包变散放。
    </el-text>

    <!-- 装备弹窗：槽位下拉**只列匹配的槽**（不匹配的选项压根不出现） -->
    <!-- data-testid：这个弹窗现在**嵌在 NPC 详情的「持有物品」弹窗里**（2026-11-14 起），
         按标题文字定位会同时命中外层弹窗（祖先元素也含这段文字），所以给内层一个确定的选择器。 -->
    <el-dialog
      v-if="!readOnly"
      v-model="equipVisible"
      :title="`装备「${equipTarget?.itemName ?? ''}」`"
      width="480px"
      data-testid="npc-items-equip-dialog"
    >
      <el-form label-width="90px">
        <el-form-item label="装备槽" required>
          <el-select v-model="equipSlot" placeholder="选择装备槽" data-testid="npc-items-slot-select">
            <el-option v-for="o in equipSlotOptions" :key="o.code" :label="o.label" :value="o.code" />
          </el-select>
        </el-form-item>
        <el-text size="small" type="info">
          下拉里只有与该物品类型 / 部位匹配的槽；同一个槽已经有物品时后端会回 40923。
          背包槽例外：已装备背包时可以直接装另一件背包（换装），旧背包会变成散放。
        </el-text>
      </el-form>

      <el-alert
        v-if="swapNotice"
        :title="swapNotice"
        :type="(equipTarget?.capacity ?? 0) < (equippedBackpackRow?.capacity ?? 0) ? 'warning' : 'info'"
        :closable="false"
        class="alert"
        show-icon
        data-testid="npc-items-swap-notice"
      />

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

    <!-- 「从仓库取出」弹窗（**仅玩家卡**，批次 24 · §31.5）：卡固定，选仓库里的物品 + 数量 -->
    <TakeToCharacterDialog
      v-if="isPlayerCard && !readOnly"
      v-model="takeVisible"
      :character-id="props.characterId"
      :character-name="props.characterName"
      :campaign-id="props.campaignId"
      @taken="onTaken"
    />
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
.use-target-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 12px;
}
.use-target-label {
  font-size: 13px;
  color: var(--el-text-color-regular);
}
.use-target-select {
  width: 300px;
}
.use-target-hint {
  flex: 1;
  min-width: 240px;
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
