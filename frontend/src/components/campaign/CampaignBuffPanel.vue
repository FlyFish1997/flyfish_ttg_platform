<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { buffApi, campaignBuffApi } from '../../api/endpoints'
import type { BuffView, CampaignBuffView } from '../../api/types'
import { PERMANENT_ROUNDS } from '../ability/abilityShared'
import {
  buffErrText,
  categoryLabelOf,
  categoryTagOf,
  effectsSummaryOf,
  roundsTextOf
} from '../../views/buff/buffShared'

/**
 * 战役桌面的**增减益**面板（契约 **§70.7 / §70.10**）。
 *
 * 两段固定标题（契约 §70.10 原文）：
 * 1. **地图格增减益**——按 `targetLabel` 分组（`"第 X 行第 Y 列"`，服务端拼好、**1 起**），
 *    显示**剩余回合**；
 * 2. **角色增减益**——按角色分组（`targetLabel` = 角色名），同样显示剩余回合。
 *
 * 数据只有一条来源：`GET /api/campaigns/{campaignId}/buffs`（可选 `?targetType=` 过滤）。
 * 这里**前端不再按章节 / 角色 join 别的接口**——实例行本身就是按战役隔离的（§28 R7）。
 *
 * 口径（照抄 §70.7，别在面板里另解释）：
 * - **到期即物理删除**（§28 R6）：`remaining_rounds` 每战役回合 −1、归零即删行，所以面板里
 *   正常不会出现 0 回合的行；递减发生在 `advanceCampaignRound`（先 tick 再 `+1`），
 *   **没有前端可调的 tick 端点**——面板只能「刷新」看最新值。
 * - **无限回合**（批次 81 / 契约 §78.1 / 业务规则契约 §35 R8）：`remainingRounds = -1` 的行
 *   （被动技能作用于自身的增减益）**永不递减、永不删除**，界面显示「无限回合」而不是
 *   `roundsTextOf` 的「—」（那个函数对非正数一律显示「—」，会把无限读成「不生效」）。
 * - 「施加」**只施加到角色**（`{campaignCharacterId, buffId, durationRounds?}`）：地图格的实例行由
 *   「章节开放时物化」产生，不从界面写（§70.1 第 10 条）。
 * - 即时结算类效果在**施加那一刻**就改角色卡当前值、到期不回滚；属性类只在实例存活期间生效（§28 R2）。
 * - 施加**不消耗回合**、不写行动记录（§70.7 施加行为第 5 条）。
 *
 * 权限：施加 / 移除是 `SHOP_OR_ADMIN`（该战役店家）；玩家模式（`canApply = false`）只读，
 * 不给「施加 / 移除」按钮——点不出必然 40300 / 40411 的动作。
 *
 * testid（契约 §70.10 **冻结**）：`campaign-buff-open` 在桌面工具栏（本组件由父层按钮唤起）；
 * 弹窗内 `campaign-buff-dialog` / `campaign-buff-cell-row` / `campaign-buff-char-row` /
 * `campaign-buff-apply-target` / `campaign-buff-apply-select` / `campaign-buff-apply-duration` /
 * `campaign-buff-apply-save` / `campaign-buff-error`。
 */
const props = withDefaults(
  defineProps<{
    campaignId: string
    /** 弹窗可见性（`v-model`）。 */
    modelValue: boolean
    /**
     * 本战役的角色卡（`/board` 的 `characters[]`）：施加弹窗的角色下拉用。
     * 只列**在用（`ACTIVE`）**的卡——不是 `ACTIVE` 的卡后端回 `40414`（§70.7 判序第 3 条）。
     */
    characters?: { campaignCharacterId: string; characterName: string | null; status?: string | null }[]
    /** 是否能施加 / 移除（店家模式）。玩家模式只读。 */
    canApply?: boolean
  }>(),
  { characters: () => [], canApply: false }
)

const emit = defineEmits<{
  (e: 'update:modelValue', visible: boolean): void
  /** 实例行变了（施加 / 移除后）→ 父层刷新桌面聚合（剩余回合也挂在 board 里）。 */
  (e: 'changed'): void
}>()

const dialogVisible = computed({
  get: () => props.modelValue,
  set: (v: boolean) => emit('update:modelValue', v)
})

const rows = ref<CampaignBuffView[]>([])
const buffOptions = ref<BuffView[]>([])
const loading = ref(false)
const errorText = ref('')
const actingId = ref('')

/** 字典 `CAMPAIGN_BUFF_TARGET` 的两个码值（§70.2）。 */
const TARGET_MAP_CELL = 'MAP_CELL'
const TARGET_CHARACTER = 'CHARACTER'

/** 地图格实例行（按 `targetLabel` 分组）。 */
const cellRows = computed(() => rows.value.filter((r) => r.targetType === TARGET_MAP_CELL))
/** 角色实例行（按 `targetLabel` = 角色名分组）。 */
const charRows = computed(() => rows.value.filter((r) => r.targetType === TARGET_CHARACTER))

interface BuffGroup {
  label: string
  rows: CampaignBuffView[]
}

/** 按 `targetLabel` 分组（保持后端给的行顺序：同组的行挨在一起）。 */
function groupByLabel(list: CampaignBuffView[]): BuffGroup[] {
  const groups: BuffGroup[] = []
  const index = new Map<string, BuffGroup>()
  for (const row of list) {
    const label = row.targetLabel ?? row.targetId
    let group = index.get(label)
    if (!group) {
      group = { label, rows: [] }
      index.set(label, group)
      groups.push(group)
    }
    group.rows.push(row)
  }
  return groups
}

const cellGroups = computed(() => groupByLabel(cellRows.value))
const charGroups = computed(() => groupByLabel(charRows.value))

/** 在用角色（施加弹窗的角色下拉）：非 `ACTIVE` 的卡后端会回 `40414`，所以不给选。 */
const activeCharacters = computed(() =>
  props.characters.filter((c) => !c.status || c.status === 'ACTIVE')
)

// ---------- 施加表单 ----------

const applyForm = ref<{ campaignCharacterId: string; buffId: string; durationRounds: number | undefined }>({
  campaignCharacterId: '',
  buffId: '',
  durationRounds: undefined
})

function resetApply(): void {
  applyForm.value = { campaignCharacterId: '', buffId: '', durationRounds: undefined }
}

async function load(): Promise<void> {
  if (!props.campaignId) {
    rows.value = []
    return
  }
  loading.value = true
  errorText.value = ''
  try {
    // 一次拿全（不传 targetType）：两段都要用，分两次请求只是多一次往返
    const [list, buffs] = await Promise.all([campaignBuffApi.list(props.campaignId), buffApi.list()])
    rows.value = list ?? []
    buffOptions.value = buffs ?? []
  } catch (e) {
    rows.value = []
    errorText.value = buffErrText(e)
  } finally {
    loading.value = false
  }
}

/** 打开时读一次真值（弹窗是 `destroy-on-close`，每次打开都要重读）。 */
watch(
  () => [props.modelValue, props.campaignId] as const,
  ([visible]) => {
    if (visible) {
      resetApply()
      void load()
    }
  }
)

/** 施加到角色（`POST /campaigns/{campaignId}/buffs`）。 */
async function apply(): Promise<void> {
  errorText.value = ''
  const form = applyForm.value
  if (!form.campaignCharacterId) {
    errorText.value = '请先选要施加到哪个角色'
    return
  }
  if (!form.buffId) {
    errorText.value = '请先选要施加的增减益'
    return
  }
  const rounds = form.durationRounds
  if (rounds !== undefined && rounds !== null) {
    if (!Number.isInteger(rounds) || rounds < 1 || rounds > 99) {
      errorText.value = `持续回合必须是 1~99 的整数（空 = 用定义默认值）：实际 ${JSON.stringify(rounds)}`
      return
    }
  }
  actingId.value = 'apply'
  try {
    const created = await campaignBuffApi.apply(props.campaignId, {
      campaignCharacterId: form.campaignCharacterId,
      buffId: form.buffId,
      // 空 = 让后端取定义默认值；显式传 undefined 时 JSON 里不带这个字段（等价于缺省）
      durationRounds: rounds ?? undefined
    })
    ElMessage.success(
      `已施加「${created.buffName ?? form.buffId}」到「${created.targetLabel ?? form.campaignCharacterId}」` +
        '（施加不消耗回合；即时结算类效果已写入角色卡）'
    )
    resetApply()
    await load()
    emit('changed')
  } catch (e) {
    // 40411 战役不可见 / 不是该战役店家；40414 角色不在本战役在用；40432 增减益不存在；40000 停用 / 回合越界
    errorText.value = buffErrText(e)
  } finally {
    actingId.value = ''
  }
}

/** 移除一条实例行（物理删除；后端对不存在的行幂等成功）。 */
async function removeRow(row: CampaignBuffView): Promise<void> {
  errorText.value = ''
  actingId.value = row.campaignBuffId
  try {
    await campaignBuffApi.remove(props.campaignId, row.campaignBuffId)
    ElMessage.success(`已移除「${row.buffName ?? row.buffId}」（到期即删，不留痕迹，§28 R6）`)
    await load()
    emit('changed')
  } catch (e) {
    errorText.value = buffErrText(e)
  } finally {
    actingId.value = ''
  }
}

/** 某一行右侧的说明：效果摘要 + 分类标签（纯展示，方向由数值正负表达，§28 R3）。 */
function rowEffectText(row: CampaignBuffView): string {
  return effectsSummaryOf(row.effects, null)
}

/**
 * 实例行剩余回合的展示（契约 **§78.1** / 业务规则契约 **§35 R8**）：
 * `remainingRounds = -1` = **无限回合**（被动技能作用于自身）→ 直接显示「无限回合」；
 * 有限回合 → 「剩余 N 回合」。为 0 的行已被物理删除（§28 R6），正常读不到。
 *
 * 注意不能用 `buffShared.roundsTextOf` 单打：它对「非正数」一律显示「—」，
 * 把无限回合显示成「—」读起来像「不生效」（§78.1 新口径要求界面显示「无限」）。
 */
function roundsLabelOf(rounds: number | null | undefined): string {
  return rounds === PERMANENT_ROUNDS ? '无限回合' : `剩余 ${roundsTextOf(rounds)} 回合`
}
</script>

<template>
  <el-dialog
    v-model="dialogVisible"
    title="战役增减益"
    width="820px"
    destroy-on-close
    data-testid="campaign-buff-dialog"
  >
    <el-alert
      v-if="errorText"
      :title="errorText"
      type="error"
      :closable="false"
      class="alert"
      data-testid="campaign-buff-error"
    />

    <el-alert
      type="info"
      :closable="false"
      class="alert"
      title="实例按战役隔离（§28 R7）：每战役回合结束、下一回合开始前剩余回合 −1，归零即**删除该行**（§28 R6，全库唯一到期删行的表）。改成定义只影响未到期实例的效果展开，不会回填历史。批次 81 起：剩余回合 = -1 是**无限回合**（被动技能作用于自身的增减益），永不递减、永不删除，界面显示「无限回合」（契约 §78.1 / 业务规则 §35 R8）。"
    />

    <div class="panel-head">
      <span>本战役增减益（{{ rows.length }}）</span>
      <el-button size="small" :loading="loading" data-testid="campaign-buff-refresh" @click="load">刷新</el-button>
    </div>

    <!-- ========== 段 1：地图格增减益（按 targetLabel 分组） ========== -->
    <div class="segment" data-testid="campaign-buff-cell-section">
      <div class="segment-title">
        地图格增减益
        <el-text size="small" type="info">（{{ cellRows.length }} 条 · 由「章节开放时物化」产生）</el-text>
      </div>
      <el-empty
        v-if="cellGroups.length === 0 && !loading"
        description="本战役的地图格上没有增减益（模板挂靠在地图编辑页里配，章节开放时才物化）"
        :image-size="50"
      />
      <div v-for="group in cellGroups" :key="`cell-${group.label}`" class="group">
        <div class="group-label">{{ group.label }}</div>
        <div v-for="row in group.rows" :key="row.campaignBuffId" class="buff-row" data-testid="campaign-buff-cell-row">
          <el-tag size="small" :type="categoryTagOf(row.buffCategory)" effect="plain">
            {{ categoryLabelOf(row.buffCategory) }}
          </el-tag>
          <span class="buff-name">{{ row.buffName ?? row.buffId }}</span>
          <span class="buff-effects">{{ rowEffectText(row) }}</span>
          <el-tag size="small" type="warning" effect="dark" data-testid="campaign-buff-cell-rounds">
            {{ roundsLabelOf(row.remainingRounds) }}
          </el-tag>
          <el-button
            v-if="canApply"
            link
            type="danger"
            :loading="actingId === row.campaignBuffId"
            class="row-action"
            @click="removeRow(row)"
          >
            移除
          </el-button>
        </div>
      </div>
    </div>

    <!-- ========== 段 2：角色增减益（按角色分组） ========== -->
    <div class="segment" data-testid="campaign-buff-char-section">
      <div class="segment-title">
        角色增减益
        <el-text size="small" type="info">（{{ charRows.length }} 条 · 即时结算类已在施加时写入角色卡）</el-text>
      </div>
      <el-empty
        v-if="charGroups.length === 0 && !loading"
        description="本战役的角色身上没有增减益（用下面的「施加增减益」加一条）"
        :image-size="50"
      />
      <div v-for="group in charGroups" :key="`char-${group.label}`" class="group">
        <div class="group-label">{{ group.label }}</div>
        <div v-for="row in group.rows" :key="row.campaignBuffId" class="buff-row" data-testid="campaign-buff-char-row">
          <el-tag size="small" :type="categoryTagOf(row.buffCategory)" effect="plain">
            {{ categoryLabelOf(row.buffCategory) }}
          </el-tag>
          <span class="buff-name">{{ row.buffName ?? row.buffId }}</span>
          <span class="buff-effects">{{ rowEffectText(row) }}</span>
          <el-tag size="small" type="warning" effect="dark" data-testid="campaign-buff-char-rounds">
            {{ roundsLabelOf(row.remainingRounds) }}
          </el-tag>
          <el-button
            v-if="canApply"
            link
            type="danger"
            :loading="actingId === row.campaignBuffId"
            class="row-action"
            @click="removeRow(row)"
          >
            移除
          </el-button>
        </div>
      </div>
    </div>

    <el-divider content-position="left">施加增减益</el-divider>

    <el-alert
      v-if="!canApply"
      type="info"
      :closable="false"
      class="alert"
      title="施加 / 移除只有该战役店家能做（§70.7）。玩家在这里只读。"
    />

    <el-form v-else label-width="110px">
      <el-form-item label="角色" required>
        <el-select
          v-model="applyForm.campaignCharacterId"
          filterable
          class="w320"
          placeholder="选本战役在用的角色卡"
          data-testid="campaign-buff-apply-target"
        >
          <el-option
            v-for="c in activeCharacters"
            :key="c.campaignCharacterId"
            :label="c.characterName ?? c.campaignCharacterId"
            :value="c.campaignCharacterId"
          />
        </el-select>
        <el-text v-if="!activeCharacters.length" size="small" type="warning" class="tip">
          本战役没有「在用」的角色卡（施加要求 `ACTIVE`，否则 40414）
        </el-text>
      </el-form-item>
      <el-form-item label="增减益" required>
        <el-select
          v-model="applyForm.buffId"
          filterable
          class="w320"
          placeholder="选一个启用中的增减益"
          data-testid="campaign-buff-apply-select"
        >
          <el-option
            v-for="b in buffOptions"
            :key="b.buffId"
            :label="`${b.buffName}（${categoryLabelOf(b.buffCategory)} · 默认 ${b.durationRounds} 回合）`"
            :value="b.buffId"
          />
        </el-select>
        <el-text v-if="!buffOptions.length" size="small" type="warning" class="tip">
          没有可选增减益：可能一个都没建，或它们都被停用了（停用的不能新施加，§70.4 第 6 条）
        </el-text>
      </el-form-item>
      <el-form-item label="持续回合">
        <el-input-number
          v-model="applyForm.durationRounds"
          :min="1"
          :max="99"
          :step="1"
          :precision="0"
          placeholder="空 = 用定义默认值"
          data-testid="campaign-buff-apply-duration"
        />
        <el-text size="small" type="info" class="tip">
          留空 = 取增减益定义上的默认值；同一角色同一增减益只有一份，重复施加 = **刷新剩余回合**
          （即时结算类效果每次都会再结算一次，§70.14 第 1 条）
        </el-text>
      </el-form-item>
    </el-form>

    <template #footer>
      <el-button @click="dialogVisible = false">关闭</el-button>
      <el-button
        v-if="canApply"
        type="primary"
        :loading="actingId === 'apply'"
        data-testid="campaign-buff-apply-save"
        @click="apply"
      >
        施加
      </el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.alert {
  margin-bottom: 12px;
}
.panel-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 8px;
  font-weight: 600;
}
.segment {
  margin-bottom: 12px;
}
.segment-title {
  display: flex;
  align-items: center;
  gap: 8px;
  font-weight: 600;
  margin-bottom: 6px;
}
.group {
  margin-bottom: 8px;
}
.group-label {
  font-size: 12px;
  color: var(--el-text-color-secondary);
  margin: 4px 0;
}
.buff-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  padding: 6px 10px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 6px;
  margin-bottom: 6px;
  background: var(--el-fill-color-blank);
}
.buff-name {
  font-weight: 600;
}
.buff-effects {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
.row-action {
  margin-left: auto;
}
.tip {
  margin-left: 12px;
}
.w320 {
  width: 320px;
}
</style>
