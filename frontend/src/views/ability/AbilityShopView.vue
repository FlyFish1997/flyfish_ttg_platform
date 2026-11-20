<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { abilityGrantApi, abilityShopApi, characterApi } from '../../api/endpoints'
import { dict } from '../../stores/dict'
import { abilityErrText, fmtTime, numText } from '../../components/ability/abilityShared'
import type { AbilityGrantView, AbilityShopItemView, PlayerCharacterView } from '../../api/types'

/**
 * 玩家 · 技能天赋商城（`docs/接口契约.md` **§68.7**，D91）。
 *
 * 一页两件事：
 * 1. **上方：本组可买的技能 / 天赋**（`GET /api/ability-shop/prices`）——
 *    只含启用定义（且在调用者可见范围内，§68.4 同口径）+ 启用价格行 + 本组状态正常店家；
 *    同一 `(定义, 货币)` 取**最低单价**；**无价不出现**。所以「未定价」的表现是**它不在列表里**；
 * 2. **下方：我已拥有**（`GET /api/ability-grants`）+「授予到卡」弹窗——
 *    买到的凭据先落这里，再由**玩家自己**授予自己名下的卡（§68.1 口径 4）。
 *
 * 口径（照抄契约，别在页面里另解释）：
 * - **购买不判组闸**（§68.5）：买到的只是凭据；越权在**授予**时按卡主组拒绝（`40308`）；
 * - 购买扣的是**本人仓库**里的货币（`40927` = 不够），数量恒 1（§68.11 不做批量 / 购物车）；
 * - **批次 106 / §98.2 起凭据不再是「一次性」**：一份凭据可以反复授予**自己名下任意多张卡**，
 *   同一张卡不能重复（`40934`）。所以「授予到卡」按钮**始终可点**，不再有「已用掉」这个终态：
 *   `PENDING` = 还没授予过任何卡，`GRANTED` = 已至少授予过一张（仍可继续授予别的卡），
 *   `grantedCharacterId` / `grantedAt` 记**最近一次**；
 * - **批次 109 起「状态」列与状态筛选已删**：`GRANTED` 不是终态，而「已授予 N 张卡」列已经表达同一件事，
 *   状态列不再有信息量；接口 `?status=` 保留（旧调用不破），界面不再使用；
 * - **战役中的卡不能授予**（业务规则 §43 R2 / 契约 §91.9 + §101）：卡在未结束战役里 `ACTIVE` 时，
 *   战役外不得调整技能 / 天赋——弹窗里这类卡置灰 + 标「战役中」，服务端 `40960` 兜底；
 * - 授予判序（§98.2；批次 109 插入战役锁）：行属于本人（`40430`）→ 目标卡是自己名下
 *   （`40406` / `40302`）→ **战役锁（`40960`）**→ 定义仍启用（`40000`）→ 组闸（`40308`）
 *   → **这张卡已拥有该能力**（`40934`）→ 落行；
 * - 弹窗里**已经拥有该能力的卡置灰并标「已拥有」**（依据是每行的 `grantedCards`，
 *   不是前端自己猜）——这样一次授予不会点出一个必然 `40934` 的请求；
 * - 角色卡**只能选自己名下的**（`characterApi.listMine`），不做「替别人授予」。
 *
 * 路由：`/ability-shop`，`meta.playerOnly`（店家 / 管理员敲 URL 会被守卫挡回自己首页）。
 * 视觉：卡片区比别处以「卡片感」呈现（§68.9 允许），但颜色 / 间距 / 字号全部沿用 Element Plus 的 token
 * （`var(--el-*)`），不引入新设计语言。
 */

// ---------- 字典文案 ----------

/** 能力类型 → 中文。字典 `ABILITY_TYPE`（`SKILL` 技能 / `TALENT` 天赋）。 */
function abilityTypeLabel(code: string | null | undefined): string {
  if (!code) {
    return '—'
  }
  return dict.label('ABILITY_TYPE', code) || code
}

/** 定义类型（技能 `SKILL_TYPE` / 天赋 `TALENT_TYPE`）→ 中文；字典没加载时退回码值原文。 */
function typeLabelOf(row: { abilityType: 'SKILL' | 'TALENT'; typeCode: string | null }): string {
  if (!row.typeCode) {
    return '—'
  }
  const dictType = row.abilityType === 'SKILL' ? 'SKILL_TYPE' : 'TALENT_TYPE'
  return dict.label(dictType, row.typeCode) || row.typeCode
}

// 「状态」列与状态筛选已在批次 109 删除：§98.2 起 `GRANTED` 不是终态（一份凭据可继续授予别的卡），
// 「已授予 N 张卡」列已经完整表达同一件事。`GET /api/ability-grants?status=` 仍保留（旧调用不破），
// 只是界面不再显示、也不再拿它筛选（一个看不见的属性做筛选只会让人以为行丢了）。

// ---------- 商城（上半页）----------

const shopRows = ref<AbilityShopItemView[]>([])
const shopLoading = ref(false)
const shopError = ref('')
/** 正在购买的那一项（防连点）：存 `${abilityType}:${abilityId}`。 */
const buyingKey = ref('')
/** 购买弹窗的目标（点「购买」后才选货币）。 */
const buyTarget = ref<AbilityShopItemView | null>(null)
const buyVisible = ref(false)
const buyCurrencyId = ref('')
const buyError = ref('')

/** 技能一段、天赋一段（后端已按 `abilityType` → `abilityId` 排好序，前端只分组不再排）。 */
const skillRows = computed(() => shopRows.value.filter((r) => r.abilityType === 'SKILL'))
const talentRows = computed(() => shopRows.value.filter((r) => r.abilityType === 'TALENT'))

function keyOf(row: { abilityType: string; abilityId: string }): string {
  return `${row.abilityType}:${row.abilityId}`
}

/** 各货币价文案：「金币 100 / 银币 90」——多个货币都摆出来，买的时候在弹窗里选一种。 */
function priceText(row: AbilityShopItemView): string {
  const prices = row.prices ?? []
  if (prices.length === 0) {
    return '—'
  }
  return prices.map((p) => `${p.currencyName ?? p.currencyItemId} ${p.unitPrice}`).join(' / ')
}

async function loadShop(): Promise<void> {
  shopLoading.value = true
  shopError.value = ''
  try {
    await dict.load()
    shopRows.value = (await abilityShopApi.prices()) ?? []
  } catch (e) {
    shopRows.value = []
    shopError.value = abilityErrText(e)
  } finally {
    shopLoading.value = false
  }
}

function openBuy(row: AbilityShopItemView): void {
  if (!row.prices || row.prices.length === 0) {
    // 理论上不会出现（无价不出现），防御一下：不让打开一个必然失败的弹窗
    ElMessage.warning('这一项没有可用价格（未定价），暂时不能购买')
    return
  }
  buyTarget.value = row
  buyCurrencyId.value = row.prices[0]?.currencyItemId ?? ''
  buyError.value = ''
  buyVisible.value = true
}

/** 弹窗里选中的货币价（用于显示「要扣多少」）。 */
const selectedPrice = computed(() => {
  const target = buyTarget.value
  if (!target) {
    return null
  }
  return target.prices.find((p) => p.currencyItemId === buyCurrencyId.value) ?? null
})

async function submitBuy(): Promise<void> {
  buyError.value = ''
  const target = buyTarget.value
  if (!target) {
    buyError.value = '没有选中要购买的内容'
    return
  }
  if (!buyCurrencyId.value) {
    buyError.value = '请选择用哪种货币购买'
    return
  }
  buyingKey.value = keyOf(target)
  try {
    const resp = await abilityShopApi.buy({
      abilityType: target.abilityType,
      abilityId: target.abilityId,
      currencyItemId: buyCurrencyId.value
    })
    ElMessage.success(
      `已购买「${target.abilityName ?? target.abilityId}」，扣 ${resp.paidAmount}（已进「我已拥有」，下一步授予到卡）`
    )
    buyVisible.value = false
    // 购买改变了「待授予」清单；商城价不变，但一起重读保持与服务端同源
    await Promise.all([loadShop(), loadGrants()])
  } catch (e) {
    // 40000 未定价 / 40415 货币物品没了 / 40927 货币不够 / 40422 40423 定义不可见或停用
    buyError.value = abilityErrText(e)
  } finally {
    buyingKey.value = ''
  }
}

// ---------- 我已拥有（下半页；§98.2 起由「我的待授予」改名）----------

const grants = ref<AbilityGrantView[]>([])
const grantsLoading = ref(false)
const grantsError = ref('')

async function loadGrants(): Promise<void> {
  grantsLoading.value = true
  grantsError.value = ''
  try {
    // 批次 109：状态筛选已删（`?status=` 仍可用，界面不再传）
    grants.value = (await abilityGrantApi.list()) ?? []
  } catch (e) {
    grants.value = []
    grantsError.value = abilityErrText(e)
  } finally {
    grantsLoading.value = false
  }
}

const grantRowViews = computed(() =>
  grants.value.map((g) => {
    // §98.2：这条凭据已经授予到的卡（只列本人名下、且该卡现在仍有这条能力行的）。
    const cards = g.grantedCards ?? []
    return {
      ...g,
      abilityTypeLabel: abilityTypeLabel(g.abilityType),
      typeLabel: typeLabelOf(g),
      /** 已授予到几张卡 + 卡名（行内展示 / tooltip）。 */
      grantedCount: cards.length,
      grantedCardNames: cards.map((c) => c.characterName ?? c.characterId),
      grantedCardsText: cards.length === 0 ? '还没授予到任何卡' : cards.map((c) => c.characterName ?? c.characterId).join('、'),
      grantedAtLabel: fmtTime(g.grantedAt),
      createdAtLabel: fmtTime(g.createdAt)
    }
  })
)

// ---------- 授予到卡 ----------

const cards = ref<PlayerCharacterView[]>([])
const cardsLoading = ref(false)
const cardsError = ref('')
const grantVisible = ref(false)
const grantTarget = ref<AbilityGrantView | null>(null)
const grantForm = reactive<{ characterId: string }>({ characterId: '' })
const granting = ref(false)
const grantError = ref('')

/**
 * 这条凭据**已经授予到**的卡 id（§98.2 `grantedCards`）。
 *
 * 用途只有一处：弹窗里把这些卡置灰 + 标「已拥有」，让用户点不出一个必然 `40934` 的请求。
 * 判据**只信后端**（同源是「该卡现在仍有这条能力行」），前端不自己查卡上的能力列表——
 * 那会变成第二个真源，解除授予之后就会与清单打架。
 */
const alreadyOwnedIds = computed(() => new Set((grantTarget.value?.grantedCards ?? []).map((c) => c.characterId)))

/** 这张卡是否已经拥有该能力（已拥有 → 下拉项置灰、不可选）。 */
function cardOwned(c: PlayerCharacterView): boolean {
  return alreadyOwnedIds.value.has(c.characterId)
}

/**
 * 这张卡是否**被战役锁住**（批次 109 / 业务规则 §43 R2 / 契约 §91.9 + §101）：
 * `campaignLocked = true` = 它在未结束战役里 `ACTIVE`——战役外不得调整它的技能 / 天赋，
 * 所以「授予到卡」也不能点（服务端同样回 `40960`）。
 *
 * 判定只信服务端给的视图字段（唯一实现 `CharacterCampaignLockService`），前端不自己查战役表。
 */
function cardLocked(c: PlayerCharacterView): boolean {
  return c.campaignLocked === true
}

/** 这张卡能否授予：既没拥有该能力（否则 40934）、也不在战役中（否则 40960）。 */
function cardSelectable(c: PlayerCharacterView): boolean {
  return !cardOwned(c) && !cardLocked(c)
}

/** 卡片下拉文案：名字 + 等级（同名卡靠等级区分）+ 已拥有 / 战役中标记。 */
function cardLabel(c: PlayerCharacterView): string {
  const level = c.level === null || c.level === undefined ? '' : ` · 等级 ${c.level}`
  const owned = cardOwned(c) ? ' · 已拥有' : ''
  const locked = cardLocked(c) ? ' · 战役中' : ''
  return `${c.characterName || c.characterId}${level}${owned}${locked}`
}

/**
 * 选中一张卡：已拥有的卡直接拦下（后端也会 `40934`，这里只是不让点出一个必然失败的请求）。
 */
function onGrantCardPicked(characterId: string): void {
  const picked = cards.value.find((c) => c.characterId === characterId)
  if (picked && cardLocked(picked)) {
    grantForm.characterId = ''
    grantError.value = `「${picked.characterName || picked.characterId}」在战役中：战役结束前不能调整它的技能 / 天赋（40960）`
    return
  }
  if (picked && cardOwned(picked)) {
    grantForm.characterId = ''
    grantError.value = `「${picked.characterName || picked.characterId}」已经拥有这个技能 / 天赋了，换一张卡（40934）`
    return
  }
  grantError.value = ''
}

/** 可选的第一张卡：跳过已拥有与战役中的（一张都没有时留空，按钮禁用）。 */
function firstSelectableCardId(): string {
  return cards.value.find(cardSelectable)?.characterId ?? ''
}

async function openGrant(row: AbilityGrantView): Promise<void> {
  grantTarget.value = row
  grantForm.characterId = ''
  grantError.value = ''
  grantVisible.value = true
  cardsLoading.value = true
  cardsError.value = ''
  try {
    cards.value = (await characterApi.listMine()) ?? []
    grantForm.characterId = firstSelectableCardId()
  } catch (e) {
    cards.value = []
    cardsError.value = abilityErrText(e)
  } finally {
    cardsLoading.value = false
  }
}

/** 本人卡里是否还有可授予的卡（没拥有该能力、也不在战役中）——没有就明确提示，别让人对着灰项发愣。 */
const hasSelectableCard = computed(() => cards.value.some(cardSelectable))
/** 名下战役中的卡数：提示语要把「战役中（40960）」与「已拥有（40934）」分开说。 */
const lockedCardCount = computed(() => cards.value.filter(cardLocked).length)

const grantTargetName = computed(() => {
  const t = grantTarget.value
  if (!t) {
    return ''
  }
  return t.abilityName ?? t.abilityId
})

async function submitGrant(): Promise<void> {
  grantError.value = ''
  const target = grantTarget.value
  if (!target) {
    grantError.value = '没有选中要授予的记录'
    return
  }
  if (!grantForm.characterId) {
    grantError.value = hasSelectableCard.value
      ? '请选择要授予到的角色卡（只能选自己名下的卡）'
      : lockedCardCount.value > 0
        ? '名下可授予的卡都在战役中：战役结束前不能授予技能 / 天赋（战役中不允许调整，40960）'
        : '你名下没有可以再授予的卡了：每张卡都已经拥有这个技能 / 天赋（40934）'
    return
  }
  const picked = cards.value.find((c) => c.characterId === grantForm.characterId)
  if (picked && cardLocked(picked)) {
    grantForm.characterId = ''
    grantError.value = `「${picked.characterName || picked.characterId}」在战役中：战役结束前不能调整它的技能 / 天赋（40960）`
    return
  }
  if (picked && cardOwned(picked)) {
    grantError.value = `「${picked.characterName || picked.characterId}」已经拥有这个技能 / 天赋了，换一张卡（40934）`
    return
  }
  granting.value = true
  try {
    const updated = await abilityGrantApi.grant(target.grantId, grantForm.characterId)
    ElMessage.success(
      `已把「${updated.abilityName ?? target.abilityId}」授予到「${picked?.characterName ?? grantForm.characterId}」` +
        `（这份凭据还可以继续授予其它卡）`
    )
    grantVisible.value = false
    // 授予改了「我已拥有」清单的状态与 grantedCards；商城不变，一起重读保持与服务端同源
    await Promise.all([loadGrants(), loadShop()])
  } catch (e) {
    // §98.2 判序：40430 行不属于本人 / 40406 40302 卡不是自己的 / 40000 定义停用 /
    // 40308 组闸 / 40934 这张卡已拥有（40954 自批次 106 起不再抛出）
    grantError.value = abilityErrText(e)
  } finally {
    granting.value = false
  }
}

onMounted(() => {
  void loadShop()
  void loadGrants()
})
</script>

<template>
  <div class="page" data-testid="ability-shop-page">
    <!-- ================= 上半页：本组可买的技能 / 天赋 ================= -->
    <el-card class="block">
      <template #header>
        <div class="card-header">
          <span class="title" data-testid="ability-shop-title">技能天赋商城</span>
          <div class="actions">
            <el-button :loading="shopLoading" data-testid="ability-shop-refresh" @click="loadShop">刷新</el-button>
          </div>
        </div>
      </template>

      <el-alert
        v-if="shopError"
        :title="shopError"
        type="error"
        :closable="false"
        class="alert"
        data-testid="ability-shop-error"
      />

      <el-text size="small" type="info" class="note">
        只列**本组可买**（本组店家已定价）的技能与天赋；价格是**本组最低价**，同一项可能有多条货币价。
        购买扣的是**我的仓库**里的货币，买到的先入下面**「我已拥有」**，下一步再授予到卡（一份凭据可授予多张卡）。
        未定价的技能 / 天赋不会出现在这里（无价不出现）。
      </el-text>

      <!-- 技能段 -->
      <div v-loading="shopLoading" class="section">
        <div class="section-head">
          <span class="section-title" data-testid="ability-shop-skill-title">技能</span>
          <el-text size="small" type="info">共 {{ skillRows.length }} 项可买</el-text>
        </div>

        <div v-if="skillRows.length === 0" class="empty" data-testid="ability-shop-skill-empty">
          <el-empty description="本组还没有可买的技能（等店家在「技能定义」里定价）" :image-size="72" />
        </div>
        <div v-else class="cards" data-testid="ability-shop-skill-cards">
          <div
            v-for="row in skillRows"
            :key="keyOf(row)"
            class="card"
            :data-testid="`ability-shop-skill-card-${row.abilityId}`"
          >
            <div class="card-icon-box">
              <img
                :src="row.iconUrl ?? undefined"
                :alt="row.abilityName ?? row.abilityId"
                loading="lazy"
                class="card-icon"
                :data-testid="`ability-shop-skill-icon-${row.abilityId}`"
              />
            </div>
            <div class="card-body">
              <div class="card-name" :data-testid="`ability-shop-skill-name-${row.abilityId}`">
                {{ row.abilityName ?? '—' }}
              </div>
              <div class="card-meta">
                <el-tag size="small" type="primary" effect="plain" data-testid="ability-shop-skill-type">
                  {{ typeLabelOf(row) }}
                </el-tag>
                <span class="card-level" data-testid="ability-shop-skill-level">
                  <!-- 契约 §107：技能没有等级；天赋才有 -->
                  {{ row.abilityLevel == null ? '无等级' : '等级 ' + numText(row.abilityLevel) }}
                </span>
              </div>
              <div class="card-prices" data-testid="ability-shop-skill-prices">{{ priceText(row) }}</div>
            </div>
            <div class="card-action">
              <el-button
                type="primary"
                size="small"
                :loading="buyingKey === keyOf(row)"
                :data-testid="`ability-shop-buy-${row.abilityId}`"
                @click="openBuy(row)"
              >
                购买
              </el-button>
            </div>
          </div>
        </div>
      </div>

      <!-- 天赋段 -->
      <div v-loading="shopLoading" class="section">
        <div class="section-head">
          <span class="section-title" data-testid="ability-shop-talent-title">天赋</span>
          <el-text size="small" type="info">共 {{ talentRows.length }} 项可买</el-text>
        </div>

        <div v-if="talentRows.length === 0" class="empty" data-testid="ability-shop-talent-empty">
          <el-empty description="本组还没有可买的天赋（等店家在「天赋定义」里定价）" :image-size="72" />
        </div>
        <div v-else class="cards" data-testid="ability-shop-talent-cards">
          <div
            v-for="row in talentRows"
            :key="keyOf(row)"
            class="card"
            :data-testid="`ability-shop-talent-card-${row.abilityId}`"
          >
            <div class="card-icon-box">
              <img
                :src="row.iconUrl ?? undefined"
                :alt="row.abilityName ?? row.abilityId"
                loading="lazy"
                class="card-icon"
                :data-testid="`ability-shop-talent-icon-${row.abilityId}`"
              />
            </div>
            <div class="card-body">
              <div class="card-name" :data-testid="`ability-shop-talent-name-${row.abilityId}`">
                {{ row.abilityName ?? '—' }}
              </div>
              <div class="card-meta">
                <el-tag size="small" type="success" effect="plain" data-testid="ability-shop-talent-type">
                  {{ typeLabelOf(row) }}
                </el-tag>
                <span class="card-level" data-testid="ability-shop-talent-level">
                  等级 {{ numText(row.abilityLevel) }}
                </span>
              </div>
              <div class="card-prices" data-testid="ability-shop-talent-prices">{{ priceText(row) }}</div>
            </div>
            <div class="card-action">
              <el-button
                type="primary"
                size="small"
                :loading="buyingKey === keyOf(row)"
                :data-testid="`ability-shop-buy-${row.abilityId}`"
                @click="openBuy(row)"
              >
                购买
              </el-button>
            </div>
          </div>
        </div>
      </div>
    </el-card>

    <!-- ================= 下半页：我已拥有（§98.2 改名；原名「我的待授予」） ================= -->
    <el-card class="block">
      <template #header>
        <div class="card-header">
          <span class="title" data-testid="ability-grant-title">我已拥有</span>
          <div class="actions">
            <el-button :loading="grantsLoading" data-testid="ability-grant-refresh" @click="loadGrants">刷新</el-button>
          </div>
        </div>
      </template>

      <el-alert
        v-if="grantsError"
        :title="grantsError"
        type="error"
        :closable="false"
        class="alert"
        data-testid="ability-grant-error"
      />

      <el-text size="small" type="info" class="note">
        买到的技能 / 天赋先躺在这里，点「授予到卡」选一张**自己名下**的卡才算真正装上。
        一份凭据可以**反复授予给自己名下任意多张卡**（同一张卡不能重复，后端回 40934）；
        只能授予给**同组**的卡（定义来自别的组的店家时后端回 40308）；
        **处于战役中的卡不能授予**（战役结束前不允许调整天赋、技能，后端回 40960）。
      </el-text>

      <el-table v-loading="grantsLoading" :data="grantRowViews" border data-testid="ability-grant-table">
        <el-table-column label="类型" width="100">
          <template #default="{ row }">
            <el-tag size="small" :type="row.abilityType === 'SKILL' ? 'primary' : 'success'" data-testid="ability-grant-row-type">
              {{ row.abilityTypeLabel }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="名称" min-width="180">
          <template #default="{ row }">
            <span data-testid="ability-grant-row-name">{{ row.abilityName ?? '—' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="等级" width="80">
          <template #default="{ row }">
            <span data-testid="ability-grant-row-level">{{
          row.abilityLevel == null ? '—' : numText(row.abilityLevel)
        }}</span>
          </template>
        </el-table-column>
        <el-table-column label="已授予卡" min-width="160">
          <template #default="{ row }">
            <el-tooltip
              placement="top"
              :content="row.grantedCardsText"
              :disabled="row.grantedCount === 0"
            >
              <span data-testid="ability-grant-row-cards">已授予 {{ row.grantedCount }} 张卡</span>
            </el-tooltip>
          </template>
        </el-table-column>
        <el-table-column label="最近授予时间" width="180">
          <template #default="{ row }">
            <span data-testid="ability-grant-row-granted-at">{{ row.grantedAtLabel }}</span>
          </template>
        </el-table-column>
        <el-table-column label="获得时间" width="180">
          <template #default="{ row }">
            <span data-testid="ability-grant-row-created-at">{{ row.createdAtLabel }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="130" fixed="right">
          <template #default="{ row }">
            <!-- §98.2：**始终可点**（凭据可反复授予多张卡，不再有「已用掉」） -->
            <el-button
              link
              type="primary"
              :data-testid="`ability-grant-to-card-${row.grantId}`"
              @click="openGrant(row)"
            >
              授予到卡
            </el-button>
          </template>
        </el-table-column>

        <template #empty>
          <el-empty
            :description="grantsError ? '加载失败，点上面的「刷新」重试' : '还没有待授予的技能 / 天赋（去上面买一个）'"
          />
        </template>
      </el-table>
    </el-card>

    <!-- ================= 购买弹窗（选货币）================= -->
    <el-dialog
      v-model="buyVisible"
      :title="`购买：${buyTarget?.abilityName ?? buyTarget?.abilityId ?? ''}`"
      width="520px"
      destroy-on-close
      data-testid="ability-shop-buy-dialog"
    >
      <el-form v-if="buyTarget" label-width="96px">
        <el-form-item label="类型">
          <el-text data-testid="ability-shop-buy-type">{{ abilityTypeLabel(buyTarget.abilityType) }}</el-text>
          <el-text size="small" type="info" class="tip">
            {{ typeLabelOf(buyTarget) }}{{ buyTarget.abilityLevel == null ? '' : ' · 等级 ' + numText(buyTarget.abilityLevel) }}
          </el-text>
        </el-form-item>
        <el-form-item label="计价货币" required>
          <el-select
            v-model="buyCurrencyId"
            class="w-full"
            placeholder="选择用哪种货币支付"
            data-testid="ability-shop-buy-currency"
          >
            <el-option
              v-for="p in buyTarget.prices"
              :key="p.currencyItemId"
              :label="`${p.currencyName ?? p.currencyItemId}（${p.unitPrice}）`"
              :value="p.currencyItemId"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="应付">
          <el-text type="danger" data-testid="ability-shop-buy-amount">
            {{ selectedPrice ? selectedPrice.unitPrice : '—' }}
          </el-text>
          <el-text size="small" type="info" class="tip">从我的仓库扣；数量恒 1（本批不做批量购买）</el-text>
        </el-form-item>
      </el-form>

      <el-alert
        v-if="buyError"
        :title="buyError"
        type="error"
        :closable="false"
        class="alert"
        data-testid="ability-shop-buy-error"
      />

      <template #footer>
        <el-button @click="buyVisible = false">取消</el-button>
        <el-button type="primary" :loading="!!buyingKey" data-testid="ability-shop-buy-submit" @click="submitBuy">
          确认购买
        </el-button>
      </template>
    </el-dialog>

    <!-- ================= 授予到卡弹窗（只列自己名下的卡）================= -->
    <el-dialog
      v-model="grantVisible"
      :title="`授予到卡：${grantTargetName}`"
      width="560px"
      destroy-on-close
      data-testid="ability-grant-dialog"
    >
      <el-alert
        v-if="cardsError"
        :title="cardsError"
        type="error"
        :closable="false"
        class="alert"
        data-testid="ability-grant-cards-error"
      />

      <el-form label-width="96px">
        <el-form-item label="授予到卡" required>
          <el-select
            v-model="grantForm.characterId"
            filterable
            :loading="cardsLoading"
            placeholder="选择自己的角色卡"
            class="w-full"
            data-testid="ability-grant-card-select"
            @change="onGrantCardPicked"
          >
            <!-- §98.2：已拥有该能力的卡置灰 + 标「已拥有」，点不出必然 40934 的请求；
                 批次 109 / §43 R2：战役中的卡也置灰 + 标「战役中」，点不出必然 40960 的请求 -->
            <el-option
              v-for="c in cards"
              :key="c.characterId"
              :label="cardLabel(c)"
              :value="c.characterId"
              :disabled="!cardSelectable(c)"
            >
              <span class="card-option">{{ cardLabel(c) }}</span>
              <el-tag v-if="cardOwned(c)" size="small" type="info" effect="plain" class="card-option-tag">
                已拥有
              </el-tag>
              <el-tag
                v-else-if="cardLocked(c)"
                size="small"
                type="warning"
                effect="plain"
                class="card-option-tag"
                data-testid="ability-grant-card-locked"
              >
                战役中
              </el-tag>
            </el-option>
          </el-select>
          <el-text v-if="!cardsLoading && cards.length === 0" size="small" type="warning" class="tip">
            还没有自己的角色卡：先去「我的角色卡」建一张
          </el-text>
          <!-- 批次 109：没有任何可授予的卡时，先说清「为什么」——战役中（40960）与已拥有（40934）分开说 -->
          <el-text
            v-else-if="!cardsLoading && !hasSelectableCard && lockedCardCount > 0"
            size="small"
            type="warning"
            class="tip"
            data-testid="ability-grant-all-locked"
          >
            名下可授予的卡都在战役中：战役结束前不能给它们授予技能 / 天赋（战役中不允许调整，后端回 40960）
          </el-text>
          <el-text
            v-else-if="!cardsLoading && !hasSelectableCard"
            size="small"
            type="warning"
            class="tip"
            data-testid="ability-grant-all-owned"
          >
            名下每张卡都已经拥有这个技能 / 天赋了（40934），换一张卡或换一项
          </el-text>
        </el-form-item>
      </el-form>

      <el-text size="small" type="info" class="note">
        只能授予给**自己名下**的卡；定义来自**别的组**的店家时后端按卡主的组拒绝（40308）。
        授予出去的是**一份凭据可反复使用**的能力：这次授予到卡 A 之后，同一行还能再授予卡 B；
        同一张卡已经拥有该技能 / 天赋时后端回 40934（上面已置灰的卡就是这类）；
        处于**战役中**的卡不能授予（40960）：战役结束前不允许调整天赋、技能，等战役结束再来。
      </el-text>

      <el-alert
        v-if="grantError"
        :title="grantError"
        type="error"
        :closable="false"
        class="alert"
        data-testid="ability-grant-error-submit"
      />

      <template #footer>
        <el-button @click="grantVisible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="granting"
          :disabled="cardsLoading || !grantForm.characterId || !hasSelectableCard"
          data-testid="ability-grant-submit"
          @click="submitGrant"
        >
          确认授予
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
  margin-left: 10px;
}
.w-full {
  width: 100%;
}
.card-option {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.card-option-tag {
  margin-left: 8px;
  flex: none;
}

/* ---------- 商城卡片区（§68.9 允许卡片感，但只用既有 token）---------- */
.section {
  margin-bottom: 20px;
}
.section:last-child {
  margin-bottom: 0;
}
.section-head {
  display: flex;
  align-items: baseline;
  gap: 10px;
  margin-bottom: 10px;
}
.section-title {
  font-weight: 600;
  font-size: 15px;
  color: var(--el-text-color-primary);
}
.empty {
  padding: 4px 0;
}
.cards {
  display: grid;
  /* 卡片自适应换行：每张最小 240px，窄屏自然变成一列 */
  grid-template-columns: repeat(auto-fill, minmax(240px, 1fr));
  gap: 12px;
}
.card {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 10px;
  border: 1px solid var(--el-border-color-light);
  border-radius: 6px;
  background-color: var(--el-fill-color-blank);
}
.card-icon-box {
  flex: none;
  width: 48px;
  height: 48px;
}
.card-icon {
  display: block;
  width: 48px;
  height: 48px;
  object-fit: cover;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 4px;
  background-color: var(--el-fill-color-light);
}
.card-body {
  flex: 1;
  min-width: 0;
}
.card-name {
  font-weight: 600;
  font-size: 14px;
  line-height: 1.3;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.card-meta {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 4px;
}
.card-level {
  font-size: 12px;
  color: var(--el-text-color-regular);
}
.card-prices {
  margin-top: 6px;
  font-size: 12px;
  line-height: 1.5;
  color: var(--el-color-danger);
  word-break: break-all;
}
.card-action {
  flex: none;
  align-self: center;
}
</style>
