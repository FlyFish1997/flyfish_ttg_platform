<script setup lang="ts">
import { computed, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { ApiError, uploadImage } from '../../api/client'

/**
 * 图片上传控件：剧本封面 / 世界观封面 / 角色立绘 / 技能图标**共用一个**。
 *
 * 规则正本：`docs/业务规则契约.md` **§25 默认素材的通用规则**
 * （R3 默认值不落库、只在读侧解析；R4 是否默认必须可区分；R5 由界面保证「上传或默认」）。
 * 接口落点：`docs/接口契约.md` §63（三类封面 / 立绘）与 §66（技能图标）。
 *
 * ## 为什么做成一个组件而不是在每个弹窗里再写一遍
 *
 * 「上传 + 预览 + 恢复默认」这三件事里有三处容易写错、且一错就三处都错的地方：
 * 1. `multipart` 的 `Content-Type` 不能让前端手写（见 `api/client.ts` 的 `upload`）；
 * 2. **默认图不是「没有值」，而是「值为空」**——服务端 `DefaultAssets` 的口径是
 *    「自定义 URL 非空白就用它，否则服务端补默认图」（§25 R3）。所以本组件**只维护自定义 URL**，
 *    缩略图显示 `customValue || defaultUrl`，绝不把默认图地址写进 `customValue`；
 *    否则用户一旦「保存」，默认图就被固化成自定义值，以后换默认图历史数据不会跟着变；
 * 3. 客户端要先拦一道（2MB / 三种类型，与后端接口契约 §63.3 的校验次序同源），
 *    这样用户不用等一次往返才知道文件太大。
 *
 * ## 为什么缩略图用原生 `<img>` 而不是 `el-image`
 *
 * 这里要断言的是 **`src` 到底是什么**（自定义图还是默认图）。原生 `<img>` 的 `src` 是一个
 * 可以直接读的属性，`el-image` 会再包一层再挂内部 `<img>`，判据得往下钻一层。
 * 展示类页面（列表 / 详情的大图）才用 `el-image` + 预览。
 *
 * ## `customValue` 的三种取值（调用方必须分清楚）
 *
 * - `''`（空串）= **用默认图**（「使用默认图」按钮发出去的就是它）；
 * - 非空 = 自定义图地址（上传成功后 `emit` 出来的 `/api/assets/uploads/<32hex>`）；
 * - **请求体里传「空串」与「不传 / `null`」不是一回事**：按接口契约 §63.4 的 PUT 纪律，
 *   `null` = 不改该项，空串 = 清空回到默认图。所以页面在「用户点了使用默认图」时必须
 *   **显式传空串**，不能省略字段。
 *   ⚠️ 唯一的例外是**技能定义的 PUT 是整体替换**（接口契约 §66.3）：那边不传 `iconUrl` 就等于
 *   「改回默认图标」，与封面相反。调用点必须按各自端点的 PUT 纪律传值。
 */
const props = withDefaults(
  defineProps<{
    /** **自定义**图片 URL；空串 = 用默认图（默认图地址不写进这里，见组件头注释第 2 条）。 */
    customValue: string
    /** 默认图地址（服务端 `DefaultAssets` 给的那张）；`customValue` 为空时显示它。 */
    defaultUrl: string
    /** 字段标签（如「封面」「立绘」）。 */
    label: string
    /** 显示比例：`cover` = 3:2（封面），`portrait` = 1:1（立绘）。 */
    aspect?: 'cover' | 'portrait'
    /** 只读态（请求进行中等）：禁用上传与恢复默认。 */
    disabled?: boolean
    /**
     * **定位用作用域名**（写进 `data-scope`，不写进 `data-testid`）。
     *
     * 为什么 `data-testid` 固定是那四个名字：接口契约 §63.6 把 `image-upload-input` /
     * `-trigger` / `-reset` / `-preview` 写成了**判据名**，冒烟要按这四个字定位。
     * 所以它们必须恒定，**不能**按调用点加前缀——否则照契约写的判据一条都定位不到。
     *
     * 同一页面上可能同时有两个控件（如剧本列表的「新建」与「改名」两个弹窗），
     * 那时 `image-upload-trigger` 会出现两次。这与本仓库既有惯例一致
     * （`wv-view` 在世界观页也出现多次），冒烟用 `.el-dialog` 过滤把范围收窄即可；
     * 这个 `data-scope` 只是给"确实需要按用途区分"的场景一个额外钩子。
     */
    scope?: string
  }>(),
  { aspect: 'cover', disabled: false, scope: '' }
)

const emit = defineEmits<{
  /** 自定义 URL 变了（上传成功 = 新地址；「使用默认图」= 空串）。 */
  'update:customValue': [value: string]
}>()

/** 与后端接口契约 §63.3 完全一致的三种类型（顺序无关，只是集合相同）。 */
const ACCEPTED_TYPES = ['image/png', 'image/jpeg', 'image/webp'] as const
/** 与后端 `2 * 1024 * 1024` 同值。 */
const MAX_SIZE_BYTES = 2 * 1024 * 1024

const fileInput = ref<HTMLInputElement | null>(null)
const uploading = ref(false)

/**
 * 四个判据名**恒定**（接口契约 §63.6 逐字规定）——不要在调用点加前缀改它们。
 * 这里集中写成常量而不是模板里各写一遍字符串：改名时只有一个地方要改，
 * 也顺便让"这四个是冻结契约的一部分"这件事在代码里看得见。
 */
const TESTID_INPUT = 'image-upload-input'
const TESTID_TRIGGER = 'image-upload-trigger'
const TESTID_RESET = 'image-upload-reset'
const TESTID_PREVIEW = 'image-upload-preview'

/** 缩略图显示谁：有自定义图就显示它，否则显示默认图。 */
const previewUrl = computed(() => (props.customValue.trim() ? props.customValue.trim() : props.defaultUrl))
/** 有没有自定义图（决定「使用默认图」按钮出不出来）。 */
const hasCustom = computed(() => props.customValue.trim().length > 0)
/** 比例：封面 3:2（与生成的 768×512 默认封面一致），立绘 1:1（512×512 透明底）。 */
const aspectStyle = computed(() => (props.aspect === 'portrait' ? '1 / 1' : '3 / 2'))

function openPicker(): void {
  if (props.disabled || uploading.value) {
    return
  }
  fileInput.value?.click()
}

/**
 * 客户端预检：**完全照后端 §1.2 的次序**（先体积、后类型），
 * 这样前端拦下的原因与服务端会回的那句 `40000` 是同一个理由，不会出现
 * 「前端说太小、后端说类型不对」这种自相矛盾的提示。
 *
 * 拦下就**不发请求**（省一次往返，也不让用户看到闪烁的 loading）。
 */
function precheck(file: File): string | null {
  if (!file || file.size === 0) {
    return '文件是空的，请换一张图片'
  }
  if (file.size > MAX_SIZE_BYTES) {
    const mb = (file.size / 1024 / 1024).toFixed(2)
    return `图片不能超过 2 MB（这张 ${mb} MB）`
  }
  if (!ACCEPTED_TYPES.includes(file.type as (typeof ACCEPTED_TYPES)[number])) {
    return '只支持 PNG / JPEG / WebP 三种格式'
  }
  return null
}

async function onFileChange(event: Event): Promise<void> {
  const input = event.target as HTMLInputElement | null
  const file = input?.files?.[0]
  // 选完就把 input 清空：否则再选**同一个文件**不会触发 change，用户会以为上传没反应
  if (input) {
    input.value = ''
  }
  if (!file) {
    return
  }

  const problem = precheck(file)
  if (problem) {
    ElMessage.error(problem)
    return
  }

  uploading.value = true
  try {
    const result = await uploadImage(file)
    const url = result?.url ?? ''
    if (!url) {
      // 后端契约里 `url` 必有值；万一没有就按失败处理，不把空串当成"上传成功"
      ElMessage.error('上传失败：服务端没有返回图片地址')
      return
    }
    emit('update:customValue', url)
    ElMessage.success('图片已上传')
  } catch (e) {
    // 后端的 `message` 已经是人话（40000 带具体原因），直接显示它；
    // 只有拿不到 ApiError 时才退回到通用文案。
    ElMessage.error(e instanceof ApiError ? e.message : '上传失败，请稍后再试')
  } finally {
    uploading.value = false
  }
}

/** 「使用默认图」：只清自定义值，**不删任何已上传文件**（服务端没有删除接口，也不需要）。 */
function useDefault(): void {
  if (props.disabled || uploading.value) {
    return
  }
  emit('update:customValue', '')
}
</script>

<template>
  <div class="image-field" :data-disabled="disabled || uploading ? '1' : '0'" :data-scope="scope || null">
    <!-- 缩略图：显示 customValue || defaultUrl（默认图不会写进 customValue） -->
    <div class="thumb" :style="{ aspectRatio: aspectStyle }">
      <img
        :data-testid="TESTID_PREVIEW"
        :src="previewUrl"
        :alt="label"
        :data-is-default="hasCustom ? '0' : '1'"
        loading="lazy"
      />
    </div>

    <div class="side">
      <div class="side-head">
        <span class="side-label">{{ label }}</span>
        <!-- 有自定义图才给「使用默认图」；没有自定义图时这个按钮点了等于什么都没做 -->
        <el-tag v-if="!hasCustom" size="small" type="info" effect="plain">默认图</el-tag>
        <el-tag v-else size="small" type="success" effect="plain">自定义</el-tag>
      </div>

      <div class="side-actions">
        <el-button
          size="small"
          type="primary"
          plain
          :loading="uploading"
          :disabled="disabled"
          :data-testid="TESTID_TRIGGER"
          @click="openPicker"
        >
          {{ uploading ? '上传中…' : '上传图片' }}
        </el-button>
        <el-button
          v-if="hasCustom"
          size="small"
          :disabled="disabled || uploading"
          :data-testid="TESTID_RESET"
          @click="useDefault"
        >
          使用默认图
        </el-button>
        <!-- 隐藏的文件选择框：`accept` 与后端白名单一致；`display:none` 仍可被 click() 触发 -->
        <input
          ref="fileInput"
          type="file"
          class="file-input"
          accept="image/png,image/jpeg,image/webp"
          :disabled="disabled || uploading"
          :data-testid="TESTID_INPUT"
          @change="onFileChange"
        />
      </div>

      <el-text size="small" type="info" class="side-hint">
        PNG / JPEG / WebP，≤ 2 MB；不传就用默认图（默认图不会被固化成自定义值）
      </el-text>
    </div>
  </div>
</template>

<style scoped>
.image-field {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  width: 100%;
}
.thumb {
  flex: none;
  width: 132px;
  overflow: hidden;
  background: var(--el-fill-color-light);
  border: 1px solid var(--el-border-color-light);
  border-radius: 4px;
}
.thumb img {
  display: block;
  width: 100%;
  height: 100%;
  object-fit: cover;
}
.side {
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-width: 0;
}
.side-head {
  display: flex;
  align-items: center;
  gap: 8px;
}
.side-label {
  font-size: 13px;
  color: var(--el-text-color-regular);
}
.side-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
/* 隐藏但**不**用 `display:none` 之外的手段：`click()` 对 display:none 的 input 依然有效，
   而 `visibility:hidden` / `tabindex=-1` 反而会挡掉部分浏览器的选择框唤起 */
.file-input {
  display: none;
}
.side-hint {
  line-height: 1.4;
}
</style>
