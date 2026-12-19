import { computed, ref, toValue, watch, type MaybeRefOrGetter } from 'vue'

/** 列表页默认每页条数。 */
export const DEFAULT_LIST_PAGE_SIZE = 20

/**
 * 客户端分页：数据源仍是完整列表，这里只负责当前页切片。
 * 总数或每页条数变化后，若当前页超界会自动夹回合法范围；筛选变化由页面调用 resetPage() 回第一页。
 */
export function useClientPagination<T>(
  source: MaybeRefOrGetter<readonly T[] | null | undefined>,
  options: { defaultPageSize?: number; defaultPage?: number } = {}
) {
  const currentPage = ref(options.defaultPage ?? 1)
  const pageSize = ref(options.defaultPageSize ?? DEFAULT_LIST_PAGE_SIZE)
  const total = computed(() => toValue(source)?.length ?? 0)
  const pageCount = computed(() => Math.max(1, Math.ceil(total.value / Math.max(1, pageSize.value))))
  const resolvedPage = computed(() => {
    const page = Number.isFinite(currentPage.value) ? Math.trunc(currentPage.value) : 1
    return Math.min(Math.max(1, page), pageCount.value)
  })
  const pagedRows = computed<T[]>(() => {
    const rows = toValue(source) ?? []
    const start = (resolvedPage.value - 1) * pageSize.value
    return rows.slice(start, start + pageSize.value)
  })

  function clampPage(): void {
    if (currentPage.value !== resolvedPage.value) {
      currentPage.value = resolvedPage.value
    }
  }

  function resetPage(): void {
    currentPage.value = 1
  }

  // 刷新、重新加载或启停后总数变少：当前页超界时回退到最后一个合法页。
  watch([total, pageSize, currentPage], clampPage, { immediate: true })

  return { currentPage, pageSize, total, pagedRows, clampPage, resetPage }
}
