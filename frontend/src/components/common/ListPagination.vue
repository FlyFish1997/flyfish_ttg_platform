<script setup lang="ts">
const props = defineProps<{
  total: number
  /** 每个列表页独立的定位标识，供浏览器验收使用。 */
  testid: string
}>()

const currentPage = defineModel<number>('currentPage', { required: true })
const pageSize = defineModel<number>('pageSize', { required: true })
const emit = defineEmits<{
  'size-change': [size: number]
}>()
</script>

<template>
  <el-pagination
    v-model:current-page="currentPage"
    v-model:page-size="pageSize"
    :total="props.total"
    :page-sizes="[10, 20, 50, 100]"
    layout="total, sizes, prev, pager, next, jumper"
    :data-testid="props.testid"
    class="list-pagination"
    @size-change="emit('size-change', $event)"
  />
</template>

<style scoped>
.list-pagination {
  display: flex;
  justify-content: flex-end;
  flex-wrap: wrap;
  margin-top: 12px;
}
</style>
