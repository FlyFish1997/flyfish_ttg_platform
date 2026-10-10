package com.flyfish.prd.dict;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/**
 * 字典项只读查询。
 *
 * **两个方法都显式带 `status` 条件**，不是"查出来再过滤"：停用项绝不能从这两个入口漏出去，
 * 放在方法名里就没有"调用方忘了过滤"的机会。
 *
 * 排序也写死在方法名里，理由一样——前端下拉框的顺序是接口契约的一部分
 * （`sortNo` 升序，同一 `sortNo` 时按 `itemCode`），散在各处 try 迟早漂移。
 */
public interface DictItemRepository extends JpaRepository<DictItemEntity, String> {

    /** 全量启用项。先按 `dictType` 升序，组内再按 `sortNo`、`itemCode`——分组时只需顺序扫一遍。 */
    List<DictItemEntity> findByStatusOrderByDictTypeAscSortNoAscItemCodeAsc(Integer status);

    /** 单个字典类型的启用项。 */
    List<DictItemEntity> findByDictTypeAndStatusOrderBySortNoAscItemCodeAsc(String dictType, Integer status);
}
