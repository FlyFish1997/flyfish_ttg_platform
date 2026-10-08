package com.flyfish.prd.shelf;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 上架与授权的传输对象。
 *
 * 与内容的 DTO 同一条纪律：**入参里没有 `shopId`、没有 `status`、没有 `fromUserId`**——
 * 归属与状态由服务端决定。
 */
public final class ShelfDtos {

    private ShelfDtos() {
    }

    // ---------- 书架 ----------

    public record CreateBookshelfRequest(
            @jakarta.validation.constraints.NotBlank
            @jakarta.validation.constraints.Size(max = 200) String bookshelfName) {
    }

    public record UpdateBookshelfRequest(
            @jakarta.validation.constraints.NotBlank
            @jakarta.validation.constraints.Size(max = 200) String bookshelfName) {
    }

    public record BookshelfView(
            String bookshelfId,
            String shopId,
            String bookshelfName,
            String status,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {

        public static BookshelfView of(BookshelfEntity entity) {
            return new BookshelfView(entity.getBookshelfId(), entity.getShopId(), entity.getBookshelfName(),
                    entity.getStatus(), entity.getCreatedAt(), entity.getUpdatedAt());
        }
    }

    /** 书架详情：书架本身 + 它上面的条目。 */
    public record BookshelfDetailView(BookshelfView bookshelf, List<ShelfItemView> items) {
    }

    // ---------- 上架 ----------

    public record ShelveRequest(
            @jakarta.validation.constraints.NotBlank String scenarioId) {
    }

    /** 书架上的一个条目。带上剧本名，免得前端为了显示一行名字再发 N 个请求。 */
    public record ShelfItemView(
            String bookshelfScenarioId,
            String bookshelfId,
            String scenarioId,
            String scenarioName,
            String status,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {

        public static ShelfItemView of(BookshelfScenarioEntity entity, String scenarioName) {
            return new ShelfItemView(entity.getBookshelfScenarioId(), entity.getBookshelfId(),
                    entity.getScenarioId(), scenarioName, entity.getStatus(),
                    entity.getCreatedAt(), entity.getUpdatedAt());
        }
    }

    // ---------- 可上架的剧本（应用层校验第 3 条的可见形态）----------

    /**
     * @param source {@code OWN} = 自己创作的；{@code SHARED} = 别人分享给他的。
     *               这个字段就是校验第 3 条「自己创作的 ∪ 别人分享给他的」的直接体现。
     */
    public record ShelvableScenarioView(
            String scenarioId,
            String scenarioName,
            String creatorId,
            String source) {
    }

    // ---------- 分享 ----------

    public record ShareRequest(
            @jakarta.validation.constraints.NotBlank String toUserId) {
    }

    public record ShareView(
            String shareId,
            String scenarioId,
            String fromUserId,
            String toUserId,
            String status,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {

        public static ShareView of(ScenarioShareEntity entity) {
            return new ShareView(entity.getShareId(), entity.getScenarioId(), entity.getFromUserId(),
                    entity.getToUserId(), entity.getStatus(), entity.getCreatedAt(), entity.getUpdatedAt());
        }
    }

    /** 「别人分享给我的」列表里的一项：分享记录 + 那个剧本。 */
    public record SharedToMeView(
            String shareId,
            String scenarioId,
            String scenarioName,
            String fromUserId,
            String status) {
    }
}
