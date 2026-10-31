package com.flyfish.prd.dict;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/**
 * 字典项查询。读写两侧共用：
 *
 * - **公开读**（{@link DictService}）的两个方法**显式带 `status` 条件**，不是"查出来再过滤"：
 *   停用项绝不能从这两个入口漏出去，放在方法名里就没有"调用方忘了过滤"的机会。
 * - **管理员维护**（{@link DictAdminService}）另有三条：全量含停用（带排序）、类型存在性、
 *   同类型码值判重。判重**刻意不带 `status`**：唯一索引 `uq_t_dict_item_type_code` 不看状态，
 *   停用项也占名（契约 §35.3），加了 `status = 1` 会让"停用后再建同码"漏到数据库唯一索引上。
 *
 * 排序也写死在方法名里，理由一样——前端下拉框 / 维护列表的顺序是接口契约的一部分
 * （`sortNo` 升序，同一 `sortNo` 时按 `itemCode`），散在各处 try 迟早漂移。
 */
public interface DictItemRepository extends JpaRepository<DictItemEntity, String> {

    /** 全量启用项。先按 `dictType` 升序，组内再按 `sortNo`、`itemCode`——分组时只需顺序扫一遍。 */
    List<DictItemEntity> findByStatusOrderByDictTypeAscSortNoAscItemCodeAsc(Integer status);

    /** 单个字典类型的启用项。 */
    List<DictItemEntity> findByDictTypeAndStatusOrderBySortNoAscItemCodeAsc(String dictType, Integer status);

    /**
     * 单个字典类型的**全部**项（含停用），批次 61 / 契约 §62 新增。
     *
     * 为什么需要第三个读口径：「格类型体力」要列出**全部** `MAP_CELL_TYPE` 码值（含停用，
     * 各带 `cellTypeLabel` / `status`），而公开读只出启用项、管理员全量又只有按类型分组的那一版。
     * 排序与公开读一致：`sortNo` 升序、同值时 `itemCode` 升序——前端列表顺序是接口契约的一部分。
     */
    List<DictItemEntity> findByDictTypeOrderBySortNoAscItemCodeAsc(String dictType);

    /**
     * 全量（**含停用**），供 `GET /api/admin/dicts` 用（契约 §35.2）。
     *
     * 排序与公开读同一条口径：`dictType` 升序、组内 `sortNo` 升序再 `itemCode` 升序。
     */
    List<DictItemEntity> findAllByOrderByDictTypeAscSortNoAscItemCodeAsc();

    /** 字典类型是否已存在（**任意状态**都算存在）——`POST /api/dicts/{dictType}` 的前置校验。 */
    boolean existsByDictType(String dictType);

    /** 同类型下码值是否已被占用（**停用项也算**，与唯一索引 `uq_t_dict_item_type_code` 对齐）。 */
    boolean existsByDictTypeAndItemCode(String dictType, String itemCode);
}
