<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { npcApi } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { dict } from '../../stores/dict'
import type { NpcCharacterView } from '../../api/types'

/**
 * NPC 角色卡详情（契约 §5）：改身份类字段 / 启用停用 / 转让。
 *
 * 三条口径直接体现在实现里：
 * 1. **只改非空项**：`PUT` 里没传的字段保持原样，所以这里**只提交真正改动过的字段**；
 *    清空一个原来有值的字段在后端没有口径（传空串会被当成值写进去），所以本页给出明确提示而不是静默失败。
 * 2. **数值列不存在**：等级 / 属性 / 资源点既没有出参也没有入参，本页不提供输入框。
 * 3. **转让后就不是我的卡了**：读接口对非卡主返回 40406，所以转让成功后回列表页。
 */
const props = defineProps<{ characterId: string }>()

const router = useRouter()

const detail = ref<NpcCharacterView | null>(null)
const loading = ref(false)
const saving = ref(false)
const acting = ref(false)
const errorText = ref('')
const toUserId = ref('')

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

/** 字典色值 → 标签内联样式；字典没给颜色就用 Element Plus 默认样式。 */
function dictTagStyle(dictType: string, code: string | null | undefined): Record<string, string> {
  const color = dict.color(dictType, code)
  return color ? { backgroundColor: color, borderColor: color, color: '#fff' } : {}
}

onMounted(load)
</script>

<template>
  <div class="page">
    <el-card>
      <template #header>
        <div class="head">
          <span>NPC 角色卡详情</span>
          <div>
            <el-button @click="router.push('/npc-characters')">返回列表</el-button>
            <el-button :loading="loading" @click="load">刷新</el-button>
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
          <el-descriptions-item label="创建时间">{{ fmt(detail?.createdAt ?? null) }}</el-descriptions-item>
          <el-descriptions-item label="更新时间">{{ fmt(detail?.updatedAt ?? null) }}</el-descriptions-item>
        </el-descriptions>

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
          <el-form-item label="种族ID">
            <el-input v-model="form.raceId" maxlength="32" placeholder="须真实存在，否则 40400" />
          </el-form-item>
          <el-form-item label="职业ID">
            <el-input v-model="form.professionId" maxlength="32" placeholder="须真实存在，否则 40400" />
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
