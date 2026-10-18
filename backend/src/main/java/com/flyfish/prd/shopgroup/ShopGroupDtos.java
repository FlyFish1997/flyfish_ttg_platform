package com.flyfish.prd.shopgroup;

import java.time.LocalDateTime;

/**
 * 店家分组接口的传输对象（批次 22，契约 §29.3）。
 *
 * 两条与其它模块一致的纪律：
 *
 * 1. **入参里没有 `groupId` / `status`**：主键由服务端生成（`UserService.newId()`，表设计约定 1）；
 *    新建恒启用，启停是独立的 `enable` / `disable` 端点（契约 §29.3 的 7 个端点里没有「改状态」的 PUT）。
 * 2. **不挂 Bean Validation**：字段错误统一报 `40000`，而「名称必填 → 名称长度」是契约 §29.3 的顺序；
 *    交给 `@NotBlank` / `@Size` 会把顺序与文案交给框架（与 {@code RaceDtos} / {@code CharacterDtos} 同一条理由）。
 */
public final class ShopGroupDtos {

    private ShopGroupDtos() {
    }

    /**
     * 建 / 改名分组（POST 与 PUT 同一套字段）。
     *
     * PUT 只改名字，不碰状态——启停走独立端点，所以这里没有 `status`。
     */
    public record SaveShopGroupRequest(String groupName) {
    }

    /**
     * **匿名**注册页下拉用的一行：契约 §29.3 明说只返回 `{groupId, groupName}`。
     *
     * 刻意不带 `status` / 审计时间：这是给未登录调用方的公开面，多一个字段就多一份暴露面
     * （与 {@code UserDtos.PlayerBriefView} 同一条理由）。
     */
    public record ShopGroupPublicView(String groupId, String groupName) {

        static ShopGroupPublicView of(ShopGroupEntity group) {
            return new ShopGroupPublicView(group.getGroupId(), group.getGroupName());
        }
    }

    /** 管理员列表 / 写接口的响应：含状态与审计时间。 */
    public record ShopGroupView(
            String groupId,
            String groupName,
            String status,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {

        static ShopGroupView of(ShopGroupEntity group) {
            return new ShopGroupView(
                    group.getGroupId(), group.getGroupName(), group.getStatus(),
                    group.getCreatedAt(), group.getUpdatedAt());
        }
    }
}
