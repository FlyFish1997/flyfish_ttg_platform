package com.flyfish.prd.race;

/**
 * 种族数值接口的传输对象（契约 §25.5）。
 *
 * 入参 {@link ReplaceRaceAttrRequest}：五项**整体替换**，缺省 = NULL。
 * 刻意**不挂** Bean Validation 的 `@Min(0)`：负数要报 {@code 40000}，而「哪一项为负」
 * 的判定顺序由服务层统一给出（和建卡那边同一个错误码），不在两个地方各写一套。
 *
 * 出参 {@link RaceAttrView}：五项在**没有行或列为 NULL** 时返回 `null`（不是 0）——
 * 契约 §25.5 的原话是「无行或 NULL → null」。前端据此显示「未配置」，而不是假的 0。
 */
public final class RaceAttrDtos {

    private RaceAttrDtos() {
    }

    public record ReplaceRaceAttrRequest(
            Integer strength,
            Integer constitution,
            Integer spirit,
            Integer agility,
            Integer charm) {
    }

    public record RaceAttrView(
            String raceId,
            String raceName,
            Integer strength,
            Integer constitution,
            Integer spirit,
            Integer agility,
            Integer charm) {

        static RaceAttrView of(String raceId, String raceName, RaceAttrEntity attr) {
            if (attr == null) {
                return new RaceAttrView(raceId, raceName, null, null, null, null, null);
            }
            return new RaceAttrView(raceId, raceName,
                    attr.getStrength(), attr.getConstitution(), attr.getSpirit(),
                    attr.getAgility(), attr.getCharm());
        }
    }
}
