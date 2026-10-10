<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { npcApi } from '../../api/endpoints'
import { ApiError } from '../../api/client'
import { dict } from '../../stores/dict'
import type { NpcCharacterView } from '../../api/types'

/**
 * NPC 角色卡列表 + 新建（契约 §5）。
 *
 * **本页只有身份类字段**：数值列（等级 / 经验 / 五项属性 / 四种资源点）后端
 * 既不返回也没有写入口（数值规则未定，Q-04/05/06/08），所以这里**一个数值输入框都没有**——
 * 不是"忘了加"，是加了就是错的。
 */
const router = useRouter()

const list = ref<NpcCharacterView[]>([])
const loading = ref(false)
const errorText = ref('')

const dialogVisible = ref(false)
const saving = ref(false)

const form = reactive({
  characterName: '',
  gender: '',
  raceId: '',
  professionId: '',
  portraitUrl: '',
  background: ''
})

const genderItems = computed(() => dict.items('GENDER'))

function openCreate(): void {
  form.characterName = ''
  form.gender = ''
  form.raceId = ''
  form.professionId = ''
  form.portraitUrl = ''
  form.background = ''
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

async function submit(): Promise<void> {
  if (!form.characterName.trim()) {
    ElMessage.warning('角色名必填')
    return
  }
  saving.value = true
  try {
    // 空串一律不传：后端把「不传」当"不引用"，把空串当字段值，两者不是一回事
    await npcApi.create({
      characterName: form.characterName.trim(),
      gender: form.gender || undefined,
      raceId: form.raceId.trim() || undefined,
      professionId: form.professionId.trim() || undefined,
      portraitUrl: form.portraitUrl.trim() || undefined,
      background: form.background.trim() || undefined
    })
    ElMessage.success('NPC 已创建（初始状态为「草稿」，可在详情页启用）')
    dialogVisible.value = false
    await load()
  } catch (e) {
    ElMessage.error(e instanceof ApiError ? e.message : '创建失败，请稍后再试')
  } finally {
    saving.value = false
  }
}

function fmt(t: string | null): string {
  return t ? t.replace('T', ' ').slice(0, 19) : '—'
}

/** 字典色值 → 标签内联样式；字典没给颜色就返回空对象，用 Element Plus 默认样式。 */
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
          <span>NPC 角色卡</span>
          <el-button type="primary" @click="openCreate">新建 NPC</el-button>
        </div>
      </template>

      <el-text size="small" type="info" class="hint">
        本期只落身份类字段（姓名 / 性别 / 种族 / 职业 / 立绘 / 介绍）。等级、经验、属性、资源点等数值列
        <b>后端不返回、也没有写入口</b>——数值规则未定，所以本页不提供任何数值输入框。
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

    <el-dialog v-model="dialogVisible" title="新建 NPC 角色卡" width="620px">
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
          <el-input v-model="form.raceId" maxlength="32" placeholder="种族ID（须在种族表中真实存在，否则 40400）" />
        </el-form-item>
        <el-form-item label="职业ID">
          <el-input v-model="form.professionId" maxlength="32" placeholder="职业ID（须在职业表中真实存在，否则 40400）" />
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
        type="info"
        :closable="false"
        title="卡主由服务端按当前登录账号填写，请求体里没有这一项；新卡初始状态是「草稿」。"
      />

      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submit">创建</el-button>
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
</style>
