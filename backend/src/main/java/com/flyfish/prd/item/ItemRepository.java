package com.flyfish.prd.item;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/**
 * 物品定义查询。
 *
 * **过滤写在方法名里**，不靠调用方查出来再筛（与 {@code DictItemRepository} 同一条纪律）：
 * 「列表默认只出启用项」是契约 §26.2 的对外行为，放在方法名里就没有"调用方忘了过滤"的机会。
 *
 * 排序：`created_at` 降序（新建的在前）、同一时刻按主键升序兜底——排序是接口契约的一部分，
 * 散在调用处 try 迟早漂移。
 */
public interface ItemRepository extends JpaRepository<ItemEntity, String> {

    /** 某状态的物品定义（默认查启用；管理员可查停用）。 */
    List<ItemEntity> findByStatusOrderByCreatedAtDescItemIdAsc(String status);

    /** 某状态 + 某类型的物品定义（`itemType` 过滤）。 */
    List<ItemEntity> findByItemTypeAndStatusOrderByCreatedAtDescItemIdAsc(String itemType, String status);

    /**
     * 演示数据用：按物品名判断是否已存在。
     *
     * 为什么按**名字**而不是按 ID：演示数据的 ID 每次随机生成，只有名字是稳定标识；
     * 而 `T_ITEM` 没有唯一约束（物品可以重名，口径未定），所以这里只做"存在就不插"。
     */
    boolean existsByItemName(String itemName);
}
