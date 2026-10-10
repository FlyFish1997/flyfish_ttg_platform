package com.flyfish.prd.dict;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 字典查询（只读）。
 *
 * 两条已冻结的读口径：
 *
 * 1. **只出启用项**（`status = 1`）——停用项不出接口，前端不需要自己筛；
 * 2. **顺序是契约的一部分**：先按 `dictType` 分组，组内按 `sortNo` 升序、
 *    同一 `sortNo` 时按 `itemCode`。排序在 SQL 里做（见 {@link DictItemRepository}），
 *    这里只负责"同类型归到一起且保持已有顺序"。
 *
 * 访问控制：**任何登录用户都能读**（下拉框人人都要），所以不挂 `@PreAuthorize`；
 * 但**不放 permitAll**——匿名仍然拿 401，见 SecurityConfig 的 `anyRequest().authenticated()`。
 *
 * 未来字典的维护（增删改）不在本期：这里**没有任何写接口**。
 */
@Service
public class DictService {

    private final DictItemRepository repository;

    public DictService(DictItemRepository repository) {
        this.repository = repository;
    }

    /**
     * 全量，按 `dictType` 分组。
     *
     * 为什么外层顺序也就是 `dictType` 升序：查询已经按它排好序，`LinkedHashMap` 保持插入顺序，
     * 于是"分组"这一步不会打乱它。**顺序确定**很要紧——否则前端每次刷新拿到的组序都可能不同。
     */
    @Transactional(readOnly = true)
    public List<DictDtos.DictGroupView> listGrouped() {
        List<DictItemEntity> enabled = repository
                .findByStatusOrderByDictTypeAscSortNoAscItemCodeAsc(DictItemEntity.STATUS_ENABLED);

        Map<String, List<DictDtos.DictItemView>> grouped = new LinkedHashMap<>();
        for (DictItemEntity item : enabled) {
            grouped.computeIfAbsent(item.getDictType(), key -> new ArrayList<>())
                    .add(DictDtos.DictItemView.of(item));
        }

        return grouped.entrySet().stream()
                .map(entry -> new DictDtos.DictGroupView(entry.getKey(), List.copyOf(entry.getValue())))
                .toList();
    }

    /**
     * 单个字典类型。
     *
     * **类型不存在（或它的项全被停用）时返回空数组，不是 404**：字典类型是"取值集合"，
     * 前端会拿它去渲染一个空下拉框，404 会逼前端把"没配字典"当成错误处理。
     */
    @Transactional(readOnly = true)
    public List<DictDtos.DictItemView> listByType(String dictType) {
        return repository
                .findByDictTypeAndStatusOrderBySortNoAscItemCodeAsc(dictType, DictItemEntity.STATUS_ENABLED)
                .stream()
                .map(DictDtos.DictItemView::of)
                .toList();
    }
}
