<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { npcApi, raceAttrApi } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { dict } from '../../stores/dict'
import type { NpcCharacterCreateRequest, NpcCharacterView, RaceAttrView } from '../../api/types'
import {
  FREE_ATTR_POINTS,
  NPC_ATTR_KEYS,
  NPC_ATTR_LABELS,
  RACE_ATTR_ZERO,
  assignedPoints,
  attrDeltaOf,
  checkNpcAttrs,
  checkNpcLevel,
  filledAttrKeys,
  isAttrComplete,
  raceNumbersOf,
  remainingPoints
} from './attrRules'
import type { NpcAttrKey } from './attrRules'

/**
 * NPC 角色卡列表 + 新建（契约 §5 + **§25.2 / §25.8**）。
 *
 * 本页在建卡时能填**等级 + 五项属性**（批次 17 才打开写入）；上限与资源点当前值
 * **由服务端按公式推导**（§25.3），所以表单里**没有**这些输入框——加了就是错的。
 *
 * 三条口径直接体现在实现里：
 * 1. **旧行为一字不变**：数值一个都不填 = 请求里一个字不传 → 17 个数值字段全 `null`（§25.2 第 6 条）；
 * 2. **五项属性同给同省**：填一项就得五项都填，每项 ≥ 该种族族值，`Σ(属性−种族值)` 正好 10 点，
 *    否则点「创建」先被拦（同 §25.2 第 2/3/4/5 条，报文带 `40000` / `40010`，服务端仍兜底）；
 * 3. **种族值只是显示用的**：`raceId` 仍是自由文本，`GET /api/race-attrs` 按 `raceId` **精确匹配**，
 *    匹配不到（或该种族没有种族值行、列为 NULL）一律按 **0** 算（§25.1 的读法）。
 */
const router = useRouter()

const list = ref<NpcCharacterView[]>([])
const loading = ref(false)
const errorText = ref('')

const dialogVisible = ref(false)
const saving = ref(false)

/** 种族值表：**进页面拉一次**（§25.8 说来源就是这一个接口）。失败也不挡建卡，只是算不出种族值。 */
const raceAttrs = ref<RaceAttrView[]>([])
const raceLoading = ref(false)
const raceErrorText = ref('')

interface NpcCreateForm {
  characterName: string
  gender: string
  raceId: string
  professionId: string
  portraitUrl: string
  background: string
  /** 不填 = `null` / `undefined`（清空 `el-input-number` 给的是 `null`，初始值是 `undefined`）。 */
  level: number | null | undefined
  attrs: Record<NpcAttrKey, number | null | undefined>
}

function emptyAttrs(): Record<NpcAttrKey, number | null | undefined> {
  return { strength: undefined, constitution: undefined, spirit: undefined, agility: undefined, charm: undefined }
}

const form = reactive<NpcCreateForm>({
  characterName: '',
  gender: '',
  raceId: '',
  professionId: '',
  portraitUrl: '',
  background: '',
  level: undefined,
  attrs: emptyAttrs()
})

const genderItems = computed(() => dict.items('GENDER'))
const raceById = computed(() => {
  const m = new Map<string, RaceAttrView>()
  for (const r of raceAttrs.value) {
    m.set(r.raceId, r)
  }
  return m
})

/** 按 `raceId` **精确匹配**（不去空格以外做任何模糊匹配，也不拿 raceName 猜）。 */
const matchedRace = computed<RaceAttrView | null>(() => {
  const id = form.raceId.trim()
  return id ? (raceById.value.get(id) ?? null) : null
})

/** 五项种族值：匹配不到 → 全 0（不是"未知"，契约就是这么读的）。 */
const raceNumbers = computed(() => {
  const matched = matchedRace.value
  return matched ? raceNumbersOf(matched) : RACE_ATTR_ZERO
})

/** 种族值的显示说明——把「为什么是 0」讲明白，避免用户以为读到了真值。 */
const raceNote = computed(() => {
  if (raceErrorText.value) {
    return '种族值没读到（见上方提示），下面五项一律按 0 算——提交仍以服务端为准。'
  }
  const id = form.raceId.trim()
  if (!id) {
    return '还没填种族ID：五项种族值按 0 算。'
  }
  const matched = matchedRace.value
  if (!matched) {
    return `种族ID「${id}」不在种族表里 → 五项种族值按 0 算。`
  }
  // 后端说「无行或列为 NULL → null」（§25.5）：T_RACE_ATTR 本批种子为空，所以多数种族会落在这里。
  // 计算仍按 0（§25.1 的读法），但要把"还没配"说出来，别让人以为真值就是 0。
  const configured = NPC_ATTR_KEYS.some((key) => typeof matched[key] === 'number')
  const tail = configured ? '' : '；该种族还没配种族值，五项按 0 算'
  return `已匹配种族「${matched.raceName ?? matched.raceId}」（按 raceId 精确匹配）${tail}。`
})

const assigned = computed(() => assignedPoints(form.attrs, raceNumbers.value))
const remaining = computed(() => remainingPoints(form.attrs, raceNumbers.value))
const filledCount = computed(() => filledAttrKeys(form.attrs).length)
const attrsComplete = computed(() => isAttrComplete(form.attrs))

/** 提交前要拦的问题：等级（§25.2 第 1 条）+ 属性（第 2/3/4/5 条），顺序与服务端一致。 */
const precheckIssues = computed(() => {
  const attrIssues = checkNpcAttrs(form.attrs, raceNumbers.value)
  const levelIssue = checkNpcLevel(form.level)
  return levelIssue ? [levelIssue, ...attrIssues] : attrIssues
})

function openCreate(): void {
  form.characterName = ''
  form.gender = ''
  form.raceId = ''
  form.professionId = ''
  form.portraitUrl = ''
  form.background = ''
  form.level = undefined
  form.attrs = emptyAttrs()
  dialogVisible.value = true
}

async function load(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    list.value = await npcApi.listMine()
  } catch (e) {
    errorText.value = e instanceof ApiError ? e.message : '加载 NPC 列表失败，请稍后再试'
  } finally {
    loading.value = false
  }
}

/** 拉种族值表（§25.5 的 `GET /api/race-attrs`，登录即可）。失败只报警，**不挡建卡**。 */
async function loadRaceAttrs(): Promise<void> {
  raceLoading.value = true
  raceErrorText.value = ''
  try {
    raceAttrs.value = await raceAttrApi.list()
  } catch (e) {
    raceAttrs.value = []
    raceErrorText.value = e instanceof ApiError ? e.message : '读取种族值失败'
  } finally {
    raceLoading.value = false
  }
}

/**
 * 组装请求体：**没填的一律不传**。
 * 数值的三种形态对应 §25.2 的第 6/7 条：都不填 → 不传；只填等级 → 只传等级；
 * 五项都填 → 一起传（服务端才算上限）。
 */
function buildPayload(): NpcCharacterCreateRequest {
  const payload: NpcCharacterCreateRequest = {
    // 空串一律不传：后端把「不传」当"不引用"，把空串当字段值，两者不是一回事
    characterName: form.characterName.trim(),
    gender: form.gender || undefined,
    raceId: form.raceId.trim() || undefined,
    professionId: form.professionId.trim() || undefined,
    portraitUrl: form.portraitUrl.trim() || undefined,
    background: form.background.trim() || undefined
  }
  // 只有真拿到数字才传：`null` / `undefined` 都当"没填"（§25.2 第 6 条：一个字都不传）
  if (typeof form.level === 'number') {
    payload.level = form.level
  }
  if (attrsComplete.value) {
    for (const key of NPC_ATTR_KEYS) {
      const value = form.attrs[key]
      if (typeof value === 'number') {
        payload[key] = value
      }
    }
  }
  return payload
}

async function submit(): Promise<void> {
  if (!form.characterName.trim()) {
    ElMessage.warning('角色名必填')
    return
  }
  // 先本地拦一次（§25.8 第 2 条）：报文与后端同码，服务端仍兜底
  const issue = precheckIssues.value[0]
  if (issue) {
    ElMessage.warning(issue.text)
    return
  }

  saving.value = true
  try {
    await npcApi.create(buildPayload())
    ElMessage.success('NPC 已创建（初始状态为「草稿」，可在详情页启用）')
    dialogVisible.value = false
    await load()
  } catch (e) {
    // 40000 / 40010 由服务端兜底；照原样显示后端文案（与本地提示同一套说法）
    ElMessage.error(e instanceof ApiError ? e.message : '创建失败，请稍后再试')
  } finally {
    saving.value = false
  }
}

/** 单个属性的净增量文案（种族值给的是下限，看这一行就知道每项分配了多少点）。 */
function deltaLabel(key: NpcAttrKey): string {
  const delta = attrDeltaOf(key, form.attrs, raceNumbers.value)
  return delta === null ? '未填' : `分配 ${delta > 0 ? '+' : ''}${delta}`
}

function fmt(t: string | null): string {
  return t ? t.replace('T', ' ').slice(0, 19) : '—'
}

/** 数值字段一律可空：**`null` 显示「—」，不要当 0**（§25.4）。 */
function num(value: number | null): string {
  return value === null ? '—' : String(value)
}

/** 字典色值 → 标签内联样式；字典没给颜色就返回空对象，用 Element Plus 默认样式。 */
function dictTagStyle(dictType: string, code: string | null | undefined): Record<string, string> {
  const color = dict.color(dictType, code)
  return color ? { backgroundColor: color, borderColor: color, color: '#fff' } : {}
}

onMounted(() => {
  void load()
  void loadRaceAttrs()
})
</script>

<template>
  <div class="page">
    <el-card>
      <template #header>
        <div class="head">
          <span>NPC 角色卡</span>
          <el-button type="primary" @click="openCreate">新建 NPC</el-button>
        </div>
      </template>

      <el-text size="small" type="info" class="hint">
        建卡时可填<b>等级 + 五项属性</b>（属性 = 该种族值 + 自由分配的 {{ FREE_ATTR_POINTS }} 点）；
        上限与资源点当前值由<b>服务端按公式推导</b>，表单里没有这几项。一个数值都不填也可以建卡
        （旧行为不变，数值字段全为空）；改卡表单<b>不收</b>数值字段。
      </el-text>

      <el-alert v-if="errorText" :title="errorText" type="error" :closable="false" class="alert" />

      <el-table v-loading="loading" :data="list" border>
        <el-table-column prop="characterName" label="角色名" min-width="160">
          <template #default="{ row }">
            <el-button link type="primary" @click="router.push(`/npc-characters/${row.characterId}`)">
              {{ row.characterName }}
            </el-button>
          </template>
        </el-table-column>
        <el-table-column label="等级" width="80">
          <template #default="{ row }">{{ num(row.level) }}</template>
        </el-table-column>
        <el-table-column label="性别" width="90">
          <template #default="{ row }">{{ dict.label('GENDER', row.gender) || '—' }}</template>
        </el-table-column>
        <el-table-column label="种族ID" min-width="120">
          <template #default="{ row }">{{ row.raceId || '—' }}</template>
        </el-table-column>
        <el-table-column label="职业ID" min-width="120">
          <template #default="{ row }">{{ row.professionId || '—' }}</template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag size="small" :style="dictTagStyle('CHARACTER_STATUS', row.status)">
              {{ dict.label('CHARACTER_STATUS', row.status) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="类别" width="90">
          <template #default="{ row }">{{ dict.label('CHARACTER_KIND', row.characterKind) }}</template>
        </el-table-column>
        <el-table-column label="创建时间" width="170">
          <template #default="{ row }">{{ fmt(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="更新时间" width="170">
          <template #default="{ row }">{{ fmt(row.updatedAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="110" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="router.push(`/npc-characters/${row.characterId}`)">
              编辑 / 启停
            </el-button>
          </template>
        </el-table-column>

        <template #empty>
          <el-empty description="还没有 NPC 角色卡，点右上角「新建 NPC」" />
        </template>
      </el-table>
    </el-card>

    <el-dialog v-model="dialogVisible" title="新建 NPC 角色卡" width="680px">
      <el-form label-width="96px">
        <el-form-item label="角色名" required>
          <el-input v-model="form.characterName" maxlength="200" show-word-limit placeholder="角色名（必填）" />
        </el-form-item>
        <el-form-item label="性别">
          <el-select v-model="form.gender" clearable placeholder="取字典 GENDER" class="w240">
            <el-option
              v-for="item in genderItems"
              :key="item.itemCode"
              :label="item.itemLabel"
              :value="item.itemCode"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="种族ID">
          <el-input
            v-model="form.raceId"
            maxlength="32"
            placeholder="种族ID（须在种族表中真实存在，否则 40400）"
            data-testid="npc-race-id"
          />
        </el-form-item>
        <el-form-item label="职业ID">
          <el-input v-model="form.professionId" maxlength="32" placeholder="职业ID（须在职业表中真实存在，否则 40400）" />
        </el-form-item>

        <el-divider content-position="left">数值（可选；不填就是空）</el-divider>

        <el-form-item label="等级">
          <div class="inline">
            <el-input-number
              v-model="form.level"
              :precision="0"
              placeholder="不填"
              data-testid="npc-level-input"
            />
            <el-text size="small" type="info">
              不填 = 服务端存空（战斗按 1 读）；体力上限 = 等级×2 + 敏捷
            </el-text>
          </div>
        </el-form-item>

        <el-form-item label="五项属性">
          <div class="attrs" v-loading="raceLoading">
            <div v-for="key in NPC_ATTR_KEYS" :key="key" class="attr">
              <span class="attr-label">{{ NPC_ATTR_LABELS[key] }}</span>
              <el-input-number
                v-model="form.attrs[key]"
                :precision="0"
                placeholder="不填"
                class="attr-input"
                :data-testid="`npc-attr-${key}`"
              />
              <el-text size="small" type="info" class="attr-meta">
                种族 {{ raceNumbers[key] }} · {{ deltaLabel(key) }}
              </el-text>
            </div>
            <el-text size="small" type="info" class="race-note" data-testid="npc-race-note">
              {{ raceNote }}
            </el-text>
            <el-text size="small" type="info" data-testid="npc-points-summary">
              已分配 <b>{{ assigned }}</b> 点 · 剩余 <b>{{ remaining }}</b> 点（总点数固定 {{ FREE_ATTR_POINTS }} 点）
              <template v-if="filledCount > 0 && !attrsComplete">· 已填 {{ filledCount }}/5 项</template>
            </el-text>
            <el-text size="small" type="info">
              五项要么都不填（数值全空），要么全填；全填时每项 ≥ 种族值，且 Σ(属性 − 种族值) = {{ FREE_ATTR_POINTS }}。
            </el-text>
          </div>
        </el-form-item>

        <el-form-item label="立绘地址">
          <el-input v-model="form.portraitUrl" maxlength="500" placeholder="图片 URL，可留空" />
        </el-form-item>
        <el-form-item label="角色介绍">
          <el-input
            v-model="form.background"
            type="textarea"
            :rows="4"
            maxlength="2000"
            show-word-limit
            placeholder="背景 / 简介，可留空"
          />
        </el-form-item>
      </el-form>

      <el-alert
        v-if="raceErrorText"
        :title="`${raceErrorText}（种族值算不出来，五项按 0 显示；提交仍以服务端为准）`"
        type="warning"
        :closable="false"
        class="alert"
      />
      <el-alert
        v-if="precheckIssues.length > 0"
        :title="precheckIssues[0].text"
        type="error"
        :closable="false"
        class="alert"
        data-testid="npc-precheck-error"
      />

      <el-alert
        type="info"
        :closable="false"
        title="卡主由服务端按当前登录账号填写，请求体里没有这一项；新卡初始状态是「草稿」。"
      />

      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" data-testid="npc-create-submit" @click="submit">创建</el-button>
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
.inline {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.attrs {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.attr {
  display: flex;
  align-items: center;
  gap: 8px;
}
.attr-label {
  width: 44px;
  color: var(--el-text-color-regular);
}
.attr-input {
  width: 120px;
}
.attr-meta {
  white-space: nowrap;
}
.race-note {
  display: block;
}
</style>
