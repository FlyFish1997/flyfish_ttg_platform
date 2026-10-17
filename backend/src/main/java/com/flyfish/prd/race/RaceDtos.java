package com.flyfish.prd.race;

import java.time.LocalDateTime;

/**
 * 种族定义接口的传输对象（契约 §27.2 / §27.3，批次 20）。
 *
 * 两个与其它模块一致的纪律：
 *
 * 1. **入参里没有 `status`**：新建恒启用，启停是独立的 `enable` / `disable` 端点
 *    （§27.3：「状态只能通过 enable / disable 改；PUT 不收 status」）。
 *    入参里也没有 `raceId`：主键由服务端生成（§27.3 末段，沿用 {@code UserService.newId()}）。
 * 2. **不挂 Bean Validation**：字段错误统一报 `40000`，而「名称必填 → 名称长度 → 说明长度」
 *    是契约 §27.3 的顺序；交给 {@code @NotBlank} / {@code @Size} 会把顺序交给框架
 *    （与 {@code ItemDtos} / {@code CharacterDtos} 同一条理由）。
 */
public final class RaceDtos {

    private RaceDtos() {
    }

    /**
     * 建 / 改种族定义（**POST 与 PUT 同一套字段**）。
     *
     * 因此 PUT 是**整体替换**：名称必填、说明不传就是「没有说明」（清空），不是「这一项不改」。
     * 这与物品定义 §26.2 的同名口径一致（PUT 不碰 status，但会碰名称与说明）。
     */
    public record SaveRaceRequest(String raceName, String raceDesc) {
    }

    /** 种族定义视图：字段顺序与契约 §27.3 的响应列表一致。 */
    public record RaceView(
            String raceId,
            String raceName,
            String raceDesc,
            String status,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {

        static RaceView of(RaceEntity race) {
            return new RaceView(
                    race.getRaceId(), race.getRaceName(), race.getRaceDesc(),
                    race.getStatus(), race.getCreatedAt(), race.getUpdatedAt());
        }
    }
}
