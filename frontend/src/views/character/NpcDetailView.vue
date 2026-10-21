<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { npcApi, professionApi, raceApi } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { dict } from '../../stores/dict'
import CharacterItemsPanel from './CharacterItemsPanel.vue'
import CharacterAbilitiesPanel from '../../components/character/CharacterAbilitiesPanel.vue'
import CharacterEffectiveAttrs from '../../components/character/CharacterEffectiveAttrs.vue'
import PositionDialog from '../../components/position/PositionDialog.vue'
import type { NpcCharacterView, ProfessionView, RaceView } from '../../api/types'

/**
 * NPC 角色卡详情（契约 §5 + **§25.4** 的数值展示）：改身份类字段 / 启用停用 / 转让。
 *
 * 四条口径直接体现在实现里：
 * 1. **只改非空项**：`PUT` 里没传的字段保持原样，所以这里**只提交真正改动过的字段**；
 *    清空一个原来有值的字段在后端没有口径（传空串会被当成值写进去），所以本页给出明确提示而不是静默失败。
 * 2. **数值只读**：等级 / 五项属性 / 三类资源点及上限**都只在建卡时写**（§25.9：改卡接口不收数值字段），
 *    所以本页把它们**显示出来但不给输入框**——放了输入框就是骗人。
 * 3. **`null` 显示「—」不是 0**：建卡没填数值、或这是玩家卡时后端给 `null`（§25.4），别当 0 看。
 * 4. **转让后就不是我的卡了**：读接口对非卡主返回 40406，所以转让成功后回列表页。
 * 5. **种族 / 职业显示名称、改卡用启用项下拉**（批次 20 · §27.6）：上面只读区显示名称
 *    （拿不到名称回退 ID），下面的表单从手填 ID 改成下拉（选项显示名称、值用 ID）；
 *    定义列表加载失败时降级为手填，**不挡改卡**。
 */
const props = defineProps<{ characterId: string }>()

const router = useRouter()

const detail = ref<NpcCharacterView | null>(null)
const loading = ref(false)
const saving = ref(false)
const acting = ref(false)
const errorText = ref('')
const toUserId = ref('')

/** 站位面板（批次 26 · §33.4 / D16）：店家给自己的 NPC 卡放位 / 移动 / 离场。 */
const positionVisible = ref(false)

/**
 * 天赋 / 技能面板（批次 30 · §37.6 / D44-b）：卡主 = 店家（NPC 卡），弹窗里挂
 * `CharacterAbilitiesPanel`（与玩家侧「我的角色卡」共用同一个组件）。
 * 关闭即卸载（`v-if`）→ 再次打开重新拉取，不展示陈旧行。
 */
const abilitiesVisible = ref(false)

/**
 * 有效属性区（批次 33 · §40.3 / §40.6）：基础五项 + 天赋（生效行）+ 已装配被动技能 + 已装备物品。
 *
 * 授予 / 禁用天赋、装配 / 拆下技能、装备 / 卸下物品都会改变它，所以两个面板成功后都调
 * {@link reloadEffectiveAttrs} 重新拉取（面板只发 `changed`，不自己算有效属性——两处算就是两个真源）。
 */
const effectiveAttrsRef = ref<InstanceType<typeof CharacterEffectiveAttrs> | null>(null)

function reloadEffectiveAttrs(): void {
  void effectiveAttrsRef.value?.reload()
}

/** 页面「刷新」：角色卡本体与有效属性一起重读。 */
async function refreshAll(): Promise<void> {
  await load()
  reloadEffectiveAttrs()
}

const form = reactive({
  characterName: '',
  gender: '',
  raceId: '',
  professionId: '',
  portraitUrl: '',
  background: ''
})

const genderItems = computed(() => dict.items('GENDER'))
const isActive = computed(() => detail.value?.status === 'ACTIVE')

/**
 * 种族 / 职业**定义**（批次 20 · 契约 §27）：本页用来看名称、改卡时换 ID。
 *
 * 两个列表默认只返回**启用项**（§27.1）。加载失败**不挡改卡**：对应项降级成手填 ID
 * （§27.6「加载失败时降级为可手填输入」）；名称显示按「拿不到名称回退 ID」。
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

/** 详情显示用：先查名称，**拿不到名称回退 ID**（§27.6）。 */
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

/** 定义列表读不到时的提示（降级为手填，不影响改卡）。 */
const defsErrorText = computed(() => {
  const parts = [raceDefsError.value, professionDefsError.value].filter(Boolean)
  return parts.length > 0 ? `${parts.join('；')}（已降级为手填 ID，不影响改卡）` : ''
})

interface NpcPatch {
  characterName?: string
  gender?: string
  raceId?: string
  professionId?: string
  portraitUrl?: string
  background?: string
}

function fill(c: NpcCharacterView): void {
  form.characterName = c.characterName
  form.gender = c.gender ?? ''
  form.raceId = c.raceId ?? ''
  form.professionId = c.professionId ?? ''
  form.portraitUrl = c.portraitUrl ?? ''
  form.background = c.background ?? ''
}

async function load(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    const c = await npcApi.get(props.characterId)
    detail.value = c
    fill(c)
  } catch (e) {
    // 不可见即 404（契约 §5：别人的卡对调用方返回 40406，不是 403）
    errorText.value = e instanceof ApiError ? e.message : '加载角色卡失败，请稍后再试'
  } finally {
    loading.value = false
  }
}

/**
 * 拉种族 / 职业**定义**（批次 20 · 契约 §27.2）：本页用来看名称、改卡时换 ID。
 * 加载失败**不挡改卡**：对应项降级成手填 ID（§27.6）。两个请求互不牵连。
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

async function save(): Promise<void> {
  const c = detail.value
  if (!c) {
    return
  }
  const name = form.characterName.trim()
  if (!name) {
    ElMessage.warning('角色名不能为空（后端口径：空名 = 不改名字）')
    return
  }

  const patch: NpcPatch = {}
  const cleared: string[] = []

  if (name !== c.characterName) {
    patch.characterName = name
  }
  const gender = form.gender.trim()
  if (gender !== (c.gender ?? '')) {
    if (gender === '') {
      cleared.push('性别')
    } else {
      patch.gender = gender
    }
  }
  const raceId = form.raceId.trim()
  if (raceId !== (c.raceId ?? '')) {
    if (raceId === '') {
      cleared.push('种族ID')
    } else {
      patch.raceId = raceId
    }
  }
  const professionId = form.professionId.trim()
  if (professionId !== (c.professionId ?? '')) {
    if (professionId === '') {
      cleared.push('职业ID')
    } else {
      patch.professionId = professionId
    }
  }
  const portraitUrl = form.portraitUrl.trim()
  if (portraitUrl !== (c.portraitUrl ?? '')) {
    if (portraitUrl === '') {
      cleared.push('立绘地址')
    } else {
      patch.portraitUrl = portraitUrl
    }
  }
  const background = form.background.trim()
  if (background !== (c.background ?? '')) {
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

  saving.value = true
  try {
    const updated = await npcApi.update(props.characterId, patch)
    detail.value = updated
    fill(updated)
    ElMessage.success('已保存')
  } catch (e) {
    ElMessage.error(e instanceof ApiError ? e.message : '保存失败，请稍后再试')
  } finally {
    saving.value = false
  }
}

async function setStatus(next: 'enable' | 'disable'): Promise<void> {
  acting.value = true
  try {
    const updated = next === 'enable' ? await npcApi.enable(props.characterId) : await npcApi.disable(props.characterId)
    detail.value = updated
    ElMessage.success(next === 'enable' ? '已启用' : '已停用')
  } catch (e) {
    ElMessage.error(e instanceof ApiError ? e.message : '操作失败，请稍后再试')
  } finally {
    acting.value = false
  }
}

async function transfer(): Promise<void> {
  const target = toUserId.value.trim()
  if (!target) {
    ElMessage.warning('请填写接收方用户ID')
    return
  }
  try {
    await ElMessageBox.confirm(
      `确认把「${detail.value?.characterName ?? ''}」转让给用户 ${target}？转让后这张卡不再属于你（接收方必须是店家账号）。`,
      '转让角色卡',
      { type: 'warning' }
    )
  } catch {
    return
  }
  acting.value = true
  try {
    await npcApi.transfer(props.characterId, target)
    ElMessage.success('已转让，回列表页')
    await router.push('/npc-characters')
  } catch (e) {
    // 接收方不存在 → 40400；存在但不是店家 → 40000；一律照原样显示后端文案
    ElMessage.error(e instanceof ApiError ? e.message : '转让失败，请稍后再试')
  } finally {
    acting.value = false
  }
}

function fmt(t: string | null): string {
  return t ? t.replace('T', ' ').slice(0, 19) : '—'
}

/** 数值字段一律可空：**`null` 显示「—」，不要当 0**（§25.4）。 */
function num(value: number | null | undefined): string {
  return value === null || value === undefined ? '—' : String(value)
}

/**
 * 「当前 / 上限」成对显示（三类资源点都是这个形状，§25.3：当前值建卡时初始化为上限）。
 * 两边都没值 → 一个「—」；只有一边有值 → 缺的那边也显示「—」，免得误读成 0。
 */
function pair(current: number | null | undefined, max: number | null | undefined): string {
  if ((current === null || current === undefined) && (max === null || max === undefined)) {
    return '—'
  }
  return `${num(current)} / ${num(max)}`
}

/** 字典色值 → 标签内联样式；字典没给颜色就用 Element Plus 默认样式。 */
function dictTagStyle(dictType: string, code: string | null | undefined): Record<string, string> {
  const color = dict.color(dictType, code)
  return color ? { backgroundColor: color, borderColor: color, color: '#fff' } : {}
}

onMounted(() => {
  void load()
  void loadDefinitions()
})
</script>

<template>
  <div class="page">
    <el-card>
      <template #header>
        <div class="head">
          <span>NPC 角色卡详情</span>
          <div>
            <el-button @click="router.push('/npc-characters')">返回列表</el-button>
            <el-button :loading="loading" @click="refreshAll">刷新</el-button>
            <!-- 批次 30（§37.6 / D44-b）：角色卡天赋 / 技能（授予 / 装配 / 启停 / 刷新同步种族职业自带） -->
            <el-button type="primary" data-testid="npc-detail-abilities" @click="abilitiesVisible = true">
              天赋 / 技能
            </el-button>
            <!-- 批次 26（§33.4 / D16）：站位 = 放位 / 移动 / 离场（只读画布 + 点格选位） -->
            <el-button type="primary" data-testid="npc-detail-position" @click="positionVisible = true">站位</el-button>
          </div>
        </div>
      </template>

      <el-alert v-if="errorText" :title="errorText" type="error" :closable="false" class="alert" />
      <el-empty v-else-if="!detail && !loading" description="没有读到角色卡（可能不存在或不是你的）" />

      <template v-else-if="detail">
        <el-descriptions :column="2" border class="meta">
          <el-descriptions-item label="角色ID">{{ detail?.characterId }}</el-descriptions-item>
          <el-descriptions-item label="卡主(userId)">{{ detail?.userId }}</el-descriptions-item>
          <el-descriptions-item label="类别">
            {{ dict.label('CHARACTER_KIND', detail?.characterKind) }}
          </el-descriptions-item>
          <el-descriptions-item label="状态">
            <el-tag size="small" :style="dictTagStyle('CHARACTER_STATUS', detail?.status)">
              {{ dict.label('CHARACTER_STATUS', detail?.status) }}
            </el-tag>
          </el-descriptions-item>
          <!-- 批次 20 · §27.6：种族 / 职业**显示名称**（拿不到名称回退 ID）。 -->
          <el-descriptions-item label="种族">
            <span data-testid="npc-race-name">{{ raceNameOf(detail?.raceId) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="职业">
            <span data-testid="npc-profession-name">{{ professionNameOf(detail?.professionId) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="创建时间">{{ fmt(detail?.createdAt ?? null) }}</el-descriptions-item>
          <el-descriptions-item label="更新时间">{{ fmt(detail?.updatedAt ?? null) }}</el-descriptions-item>
        </el-descriptions>

        <!--
          数值区（§25.4 的 17 个字段）。**只读**：本批数值只在建卡时写入（§25.9），
          所以这里一个输入框都没有——不是"忘了加"，是加了就是错的。
        -->
        <el-descriptions :column="4" border class="meta" data-testid="npc-numbers">
          <el-descriptions-item label="等级">
            <span data-testid="npc-level">{{ num(detail?.level) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="职业等级">{{ num(detail?.professionLevel) }}</el-descriptions-item>
          <el-descriptions-item label="经验">{{ num(detail?.exp) }}</el-descriptions-item>
          <el-descriptions-item label="职业经验">{{ num(detail?.professionExp) }}</el-descriptions-item>
          <el-descriptions-item label="力量">{{ num(detail?.strength) }}</el-descriptions-item>
          <el-descriptions-item label="体质">{{ num(detail?.constitution) }}</el-descriptions-item>
          <el-descriptions-item label="精神">{{ num(detail?.spirit) }}</el-descriptions-item>
          <el-descriptions-item label="敏捷">{{ num(detail?.agility) }}</el-descriptions-item>
          <el-descriptions-item label="魅力">{{ num(detail?.charm) }}</el-descriptions-item>
          <el-descriptions-item label="心灵点">{{ num(detail?.mindPoint) }}</el-descriptions-item>
          <el-descriptions-item label="职业点">{{ num(detail?.professionPoint) }}</el-descriptions-item>
        </el-descriptions>

        <el-descriptions :column="3" border class="meta" data-testid="npc-resource-points">
          <el-descriptions-item label="生命（当前 / 上限）">
            <span data-testid="npc-health">{{ pair(detail?.healthPoint, detail?.maxHealthPoint) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="精神点（当前 / 上限）">
            <span data-testid="npc-spirit">{{ pair(detail?.spiritPoint, detail?.maxSpiritPoint) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="体力点（当前 / 上限）">
            <span data-testid="npc-stamina">{{ pair(detail?.staminaPoint, detail?.maxStaminaPoint) }}</span>
          </el-descriptions-item>
        </el-descriptions>

        <!--
          有效属性（批次 33 · §40.3 / §40.6 / D54）：基础五项 + 天赋（生效行）+ 已装配被动技能 + 已装备物品，
          由 `GET /api/characters/{id}/effective-attrs` 算；下面「属性来源」逐条列 来源名 · 属性 +N。
          授予 / 禁用天赋、装配 / 拆下技能、装备 / 卸下物品后面板会发 `changed` → 这里重新拉取。
        -->
        <div class="effective-block" data-testid="npc-effective-attrs">
          <CharacterEffectiveAttrs ref="effectiveAttrsRef" :character-id="characterId" />
        </div>

        <el-alert
          type="info"
          :closable="false"
          class="alert"
          title="数值只在建卡时写入（上限与资源点当前值由服务端按属性推导）；改卡表单不收数值字段，所以上面这些值本页不可编辑。显示「—」= 后端返回 null（建卡没填数值，或这是玩家卡）。"
        />
        <el-alert
          v-if="defsErrorText"
          type="warning"
          :closable="false"
          class="alert"
          :title="defsErrorText"
          data-testid="npc-detail-defs-error"
        />

        <el-form label-width="96px" class="form">
          <el-form-item label="角色名" required>
            <el-input v-model="form.characterName" maxlength="200" show-word-limit />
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
          <!--
            种族 / 职业：**启用项下拉**（批次 20 · §27.6：选项显示名称、值用 ID）。
            改卡「只提交改动过的字段」的口径不变：清空仍不给保存（后端没有"清空"口径）。
            定义列表加载失败时降级为手填 ID，不挡改卡。
          -->
          <el-form-item label="种族">
            <el-select
              v-if="!raceDefsError"
              v-model="form.raceId"
              clearable
              filterable
              :loading="defsLoading"
              placeholder="选启用中的种族（可清空）"
              class="w240"
              data-testid="npc-detail-race-select"
            >
              <el-option v-for="r in raceDefs" :key="r.raceId" :label="raceLabel(r)" :value="r.raceId" />
            </el-select>
            <el-input
              v-else
              v-model="form.raceId"
              maxlength="32"
              placeholder="种族列表没读到：可手填种族ID（须真实存在，否则 40400）"
              data-testid="npc-detail-race-id"
            />
          </el-form-item>
          <el-form-item label="职业">
            <el-select
              v-if="!professionDefsError"
              v-model="form.professionId"
              clearable
              filterable
              :loading="defsLoading"
              placeholder="选启用中的职业（可清空）"
              class="w240"
              data-testid="npc-detail-profession-select"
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
              placeholder="职业列表没读到：可手填职业ID（须真实存在，否则 40400）"
              data-testid="npc-detail-profession-id"
            />
          </el-form-item>
          <el-form-item label="立绘地址">
            <el-input v-model="form.portraitUrl" maxlength="500" />
          </el-form-item>
          <el-form-item label="角色介绍">
            <el-input v-model="form.background" type="textarea" :rows="4" maxlength="2000" show-word-limit />
          </el-form-item>
          <el-form-item>
            <el-button type="primary" :loading="saving" @click="save">保存身份类字段</el-button>
            <el-text size="small" type="info" class="tip">只提交改动过的字段（后端「只改非空项」）</el-text>
          </el-form-item>
        </el-form>

        <el-divider />

        <div class="actions">
          <el-button v-if="isActive" :loading="acting" @click="setStatus('disable')">停用</el-button>
          <el-button v-else type="success" :loading="acting" @click="setStatus('enable')">启用</el-button>

          <div class="transfer">
            <el-input v-model="toUserId" placeholder="接收方 userId（必须是店家账号）" class="w300" />
            <el-button type="warning" :loading="acting" @click="transfer">转让</el-button>
          </div>
        </div>
      </template>
    </el-card>

    <!--
      物品与装备面板（批次 18 · 契约 §26.3 / §26.5）：**卡主 = 店家**才用得上，
      所以只挂在 NPC 详情页。`character-kind="NPC"`（批次 24 · §31.5）：NPC 卡保留「加物品」入口、
      卸下回背包、移除 = 丢弃——玩家卡那一套（只能从仓库取出 / 回仓库）不适用于这里。
    -->
    <CharacterItemsPanel
      v-if="detail"
      :character-id="characterId"
      character-kind="NPC"
      :character-name="detail.characterName ?? ''"
      @changed="reloadEffectiveAttrs"
    />

    <!--
      天赋 / 技能面板（批次 30 · §37.3 / §37.6）：与玩家侧「我的角色卡」共用 CharacterAbilitiesPanel。
      `v-if="abilitiesVisible"` 是行为要求：关闭即卸载，再打开重新拉取（不展示陈旧行）。
    -->
    <el-dialog
      v-model="abilitiesVisible"
      :title="`天赋 / 技能：${detail?.characterName ?? ''}`"
      width="1080px"
      top="6vh"
      destroy-on-close
      data-testid="npc-abilities-dialog"
      @closed="reloadEffectiveAttrs"
    >
      <!-- 面板成功后发 `changed` → 本页重拉有效属性（§40.6：授予 / 禁用 / 装配 / 拆下后即更新） -->
      <CharacterAbilitiesPanel
        v-if="abilitiesVisible"
        :character-id="characterId"
        :character-name="detail?.characterName ?? ''"
        @changed="reloadEffectiveAttrs"
      />
    </el-dialog>

    <!-- 站位面板（批次 26 · §33.4 / D16）：放位 / 移动 / 离场；画布只读、点格选位 -->
    <PositionDialog
      v-model="positionVisible"
      :character-id="characterId"
      :character-name="detail?.characterName ?? ''"
    />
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
.alert {
  margin-bottom: 12px;
}
.meta {
  margin-bottom: 16px;
}
.effective-block {
  margin-bottom: 16px;
}
.form {
  max-width: 720px;
}
.actions {
  display: flex;
  align-items: center;
  gap: 16px;
  flex-wrap: wrap;
}
.transfer {
  display: flex;
  align-items: center;
  gap: 8px;
}
.w240 {
  width: 240px;
}
.w300 {
  width: 300px;
}
.tip {
  margin-left: 12px;
}
</style>
