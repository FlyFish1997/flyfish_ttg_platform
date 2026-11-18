<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { shopPlayerApi, skillApi, talentApi } from '../../api/endpoints'
import { abilityErrText } from './abilityShared'
import type { GrantToPlayersView, PlayerBriefView } from '../../api/types'

/**
 * 「授予给玩家」弹窗（契约 **§100.5**，批次 108）：技能定义页与天赋定义页**共用**这一个组件。
 *
 * 为什么是一个弹窗而不是行内展开：发放要**多选玩家**并给出「谁成功 / 谁被跳过」的回执，
 * 行内展开会把本来就有 9 列的定义列表挤得没法读；形态与 `AbilityPriceDialog`（§68.6）一致。
 *
 * 口径（照抄契约 §100 / 业务规则 §52，别在页面里另解释）：
 * 1. **发放 = 发凭据**（§100.1 q1 = A）：落点是玩家「我已拥有」里的一张 `PENDING` 凭据，
 *    **不直接装到角色卡**；玩家自己再「授予到卡」（§98.2）。本组件**不选卡**。
 * 2. **谁发给谁**（§100.3 ⑤ / §52 R2）：可发放的玩家名单 = `GET /api/shop/players`（§53.4：
 *    店家 → 同组玩家；管理员 → 全部玩家）。**后端已按角色过滤，前端不做二次过滤**——
 *    这里只做「本地关键字过滤」与「全选当前过滤结果」两个**纯前端便利**（§100.8 明确不做
 *    「全选所有玩家」按钮）。
 * 3. **重复发放 = 跳过**（§100.1 q4 = A）：已有该能力凭据（`PENDING` / `GRANTED` 任意状态）的玩家
 *    进 `skipped`（`reason = ALREADY_OWNED`）；回执里列出来，其余照发，可再次选择发放。
 * 4. **不扣货币 / 不写交易 / 不写操作日志**（§100.8）；错误码复用既有码（玩家 `40300`、跨组 `40308`、
 *    定义停用 / `playerIds` 不合法 `40000`、目标不是玩家 `40000`、账号不存在 `40400`），不新增错误码（§100.4）。
 */
const props = defineProps<{
  modelValue: boolean
  /** `skill` = 发放技能（`/api/skills/{id}/grant`）；`talent` = 发放天赋（`/api/talents/{id}/grant`）。 */
  abilityKind: 'skill' | 'talent'
  /** 被发放的定义 id。 */
  abilityId: string
  /** 定义名称（只用于标题 / 提示文案）。 */
  abilityName: string
}>()

const emit = defineEmits<{
  'update:modelValue': [boolean]
}>()

const visible = computed({
  get: () => props.modelValue,
  set: (v: boolean) => emit('update:modelValue', v)
})

/** 两个同形 API 的选路：只在**这一处**按 `abilityKind` 分支，页面与模板都不再判。 */
const grantApi = computed(() => (props.abilityKind === 'skill' ? skillApi : talentApi))
const kindLabel = computed(() => (props.abilityKind === 'skill' ? '技能' : '天赋'))

// ---------- 读：可发放的玩家名单（GET /api/shop/players，§53.4）----------

const players = ref<PlayerBriefView[]>([])
const loading = ref(false)
const listError = ref('')
/** 本地关键字（按昵称 / 登录名包含匹配，大小写不敏感；不发请求，§100.5）。 */
const keyword = ref('')

const filteredPlayers = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  if (kw === '') {
    return players.value
  }
  return players.value.filter((p) => {
    const nickname = (p.nickname ?? '').toLowerCase()
    const loginName = (p.loginName ?? '').toLowerCase()
    return nickname.includes(kw) || loginName.includes(kw)
  })
})

async function loadPlayers(): Promise<void> {
  if (!props.abilityId) {
    players.value = []
    return
  }
  loading.value = true
  listError.value = ''
  try {
    players.value = (await shopPlayerApi.list()) ?? []
  } catch (e) {
    players.value = []
    listError.value = abilityErrText(e)
  } finally {
    loading.value = false
  }
}

// ---------- 选人：多选 + 全选当前过滤结果（前端便利，不是新的接口能力，§100.8）----------

const selectedIds = ref<string[]>([])
const selectedCount = computed(() => selectedIds.value.length)
/** 当前过滤结果是否已**全部**选中（决定按钮文案：全选 / 取消全选）。 */
const allFilteredSelected = computed(
  () => filteredPlayers.value.length > 0 && filteredPlayers.value.every((p) => selectedIds.value.includes(p.userId))
)

function toggleSelectAll(): void {
  const ids = filteredPlayers.value.map((p) => p.userId)
  if (allFilteredSelected.value) {
    selectedIds.value = selectedIds.value.filter((id) => !ids.includes(id))
  } else {
    selectedIds.value = Array.from(new Set([...selectedIds.value, ...ids]))
  }
}

/** 行文案：昵称（登录名）；没有昵称就只显示登录名。 */
function playerLabel(p: PlayerBriefView): string {
  return p.nickname ? `${p.nickname}（${p.loginName}）` : p.loginName
}

// ---------- 写：发放（POST /api/skills|talents/{id}/grant，§100.2）----------

const submitting = ref(false)
const submitError = ref('')
/** 成功回执：原样留着展示（grantedCount / skippedCount / 两组名字），关弹窗或再次提交才变。 */
const result = ref<GrantToPlayersView | null>(null)
const errorText = computed(() => listError.value || submitError.value)

async function submit(): Promise<void> {
  if (submitting.value) {
    return
  }
  submitError.value = ''
  if (selectedIds.value.length === 0) {
    submitError.value = '先勾选至少 1 个玩家再点「确认发放」'
    return
  }
  submitting.value = true
  try {
    const receipt = await grantApi.value.grant(props.abilityId, selectedIds.value)
    result.value = receipt
    // 发完清空勾选：同一个弹窗里可以继续选下一批（§100.5「可再次选择发放」）
    selectedIds.value = []
    ElMessage.success(`已发放 ${receipt.grantedCount} 人，跳过 ${receipt.skippedCount} 人`)
  } catch (e) {
    // 40300 玩家 / 40308 跨组 / 40000 定义停用或 playerIds 不合法 / 40400 账号不存在 / 40422 40423 定义不可见
    submitError.value = abilityErrText(e)
  } finally {
    submitting.value = false
  }
}

/**
 * 打开弹窗时：清掉上一次的关键字 / 勾选 / 回执，再重新读一次玩家名单。
 * 名单**不缓存**：管理员刚建的玩家、店家刚拉进组的玩家，重开就该出现（§53.4 名单由后端定）。
 */
watch(
  () => props.modelValue,
  (open) => {
    if (!open) {
      return
    }
    keyword.value = ''
    selectedIds.value = []
    result.value = null
    submitError.value = ''
    void loadPlayers()
  }
)
</script>

<template>
  <el-dialog
    v-model="visible"
    :title="`授予${kindLabel}给玩家：${abilityName || abilityId}`"
    width="680px"
    destroy-on-close
    data-testid="ability-grant-players-dialog"
  >
    <el-alert
      v-if="errorText"
      :title="errorText"
      type="error"
      :closable="false"
      class="alert"
      data-testid="ability-grant-players-error"
    />

    <el-text size="small" type="info" class="note">
      发放 = 给玩家发一张 PENDING 凭据、落到玩家的「我已拥有」，**不直接装到角色卡**（§100.1 q1 = A）；
      名单来自 GET /api/shop/players（§53.4：店家 → 同组玩家；管理员 → 全部玩家）。
      玩家已有该能力的凭据 → 跳过并在回执列出（§52 R4）；发放不扣货币、不写交易（§100.8）。
    </el-text>

    <div class="toolbar">
      <el-input
        v-model="keyword"
        class="search"
        placeholder="按昵称 / 登录名过滤（本地过滤，不发请求）"
        clearable
        data-testid="ability-grant-players-search"
      />
      <el-button
        :disabled="filteredPlayers.length === 0"
        data-testid="ability-grant-players-select-all"
        @click="toggleSelectAll"
      >
        {{ allFilteredSelected ? '取消全选当前结果' : '全选当前结果' }}
      </el-button>
      <el-button :loading="loading" data-testid="ability-grant-players-refresh" @click="loadPlayers">刷新名单</el-button>
      <el-text size="small" type="info" class="count">已选 {{ selectedCount }} 人</el-text>
    </div>

    <div v-loading="loading" class="player-box">
      <el-checkbox-group v-if="filteredPlayers.length > 0" v-model="selectedIds" class="player-group">
        <el-checkbox
          v-for="p in filteredPlayers"
          :key="p.userId"
          :value="p.userId"
          :data-testid="`ability-grant-player-${p.userId}`"
          class="player-item"
        >
          {{ playerLabel(p) }}
        </el-checkbox>
      </el-checkbox-group>
      <el-empty
        v-else
        :description="
          loading
            ? '正在读取玩家名单…'
            : listError
              ? '名单加载失败，点上面的「刷新名单」重试'
              : keyword.trim() !== ''
                ? '没有匹配的玩家（清掉搜索框看全部）'
                : '没有可发放的玩家（店家只能发给本组玩家，§53.4）'
        "
      />
    </div>

    <!-- 回执（§100.5）：已发放 N 人 / 跳过 M 人（已拥有）+ 两组名字列表；可再次选择发放 -->
    <div v-if="result" class="receipt" data-testid="ability-grant-players-result">
      <div class="receipt-line">已发放 {{ result.grantedCount }} 人 / 跳过 {{ result.skippedCount }} 人</div>
      <div v-if="result.granted.length > 0" class="receipt-line">
        本次发放：<span class="names">{{ result.granted.map((g) => g.playerName).join('、') }}</span>
      </div>
      <div v-if="result.skipped.length > 0" class="receipt-line">
        已拥有（跳过）：<span class="names">{{ result.skipped.map((s) => s.playerName).join('、') }}</span>
      </div>
      <el-text size="small" type="info" class="receipt-tip">
        名字取昵称、空则登录名；玩家在「技能天赋商城 → 我已拥有」里看到它，再自己「授予到卡」。
      </el-text>
    </div>

    <template #footer>
      <el-button @click="visible = false">关闭</el-button>
      <el-button
        type="primary"
        :loading="submitting"
        :disabled="selectedCount === 0 || loading"
        data-testid="ability-grant-players-submit"
        @click="submit"
      >
        确认发放
      </el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.alert {
  margin-bottom: 12px;
}
.note {
  display: block;
  margin-bottom: 12px;
}
.toolbar {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 10px;
}
.search {
  width: 300px;
}
.count {
  margin-left: auto;
}
/* 名单区：玩家多时滚动，避免弹窗顶到屏幕外 */
.player-box {
  min-height: 120px;
  max-height: 320px;
  overflow-y: auto;
  border: 1px solid var(--el-border-color-light);
  border-radius: 4px;
  padding: 8px 12px;
}
.player-group {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.player-item {
  margin-right: 0;
}
.receipt {
  margin-top: 12px;
  padding: 10px 12px;
  border-radius: 4px;
  background-color: var(--el-fill-color-light);
}
.receipt-line {
  line-height: 1.8;
}
.names {
  font-weight: 600;
}
.receipt-tip {
  display: block;
  margin-top: 4px;
}
</style>
