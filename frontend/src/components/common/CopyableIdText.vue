<script setup lang="ts">
import { ElMessage } from 'element-plus'

/**
 * 一个**可点击复制的 32 位主键**（批次 21 · 契约 §28.4 / §28.5：`user_id` 与剧本 ID）。
 *
 * 三条口径：
 * 1. **灰色小字**：放在昵称 / 名称下方，不抢主信息；样式让它在表格里也不撑高行；
 * 2. **点击即复制**：`navigator.clipboard.writeText`。它要求**安全上下文**（本机 `http://127.0.0.1`
 *    算安全上下文），失败时（浏览器不支持 / 未授权 / 无剪贴板）**静默降级、不报错**——
 *    复制只是便利功能，不该因为剪贴板不可用就抛异常、更不该打扰用户；
 * 3. **判据取响应里的主键**：组件只负责显示传进来的值，不做任何"拿登录名 / 昵称顶上"的兜底
 *    （§28.4 明确：展示文本必须等于响应里的 `userId`，不是昵称 / 登录名）。
 */
const props = withDefaults(
  defineProps<{
    /** 要显示 / 复制的主键（32 位）。`null` / 空串显示「—」且不可复制。 */
    value: string | null | undefined
    /** 冒烟定位用（同一页可能有多行，调用方把定位范围收窄到行内）。 */
    testid?: string
    /** 复制成功提示里的名字（如「用户ID」「剧本ID」）。 */
    name?: string
  }>(),
  { testid: 'copyable-id', name: 'ID' }
)

async function copy(): Promise<void> {
  const text = (props.value ?? '').trim()
  if (!text) {
    return
  }
  try {
    if (!navigator.clipboard?.writeText) {
      return
    }
    await navigator.clipboard.writeText(text)
    ElMessage.success(`已复制${props.name}`)
  } catch {
    // 契约 §28.4：复制失败**降级为不报错**（不弹错误、不进控制台报错判据）
  }
}
</script>

<template>
  <span
    class="copyable-id"
    :data-testid="testid"
    :title="value ? `点击复制${name}：${value}` : ''"
    @click.stop="copy"
  >
    {{ value || '—' }}
  </span>
</template>

<style scoped>
.copyable-id {
  display: inline-block;
  max-width: 100%;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, 'Liberation Mono', monospace;
  font-size: 12px;
  line-height: 1.4;
  color: var(--el-text-color-secondary);
  word-break: break-all;
  cursor: copy;
  user-select: all;
}

.copyable-id:hover {
  color: var(--el-color-primary);
}
</style>
