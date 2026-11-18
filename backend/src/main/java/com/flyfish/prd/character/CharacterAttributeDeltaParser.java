package com.flyfish.prd.character;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;

/**
 * 五项属性增量的**唯一解析实现**（契约 §81.2 / §98.1，批次 84 起）。
 *
 * <p>两个入口共用这一段：战役内加点（{@code campaign.CharacterGrowthService}）与
 * **玩家卡战役外加点**（{@link PlayerCharacterProgressService}，批次 106 / 契约 §98.1）。
 * 口径逐字相同——**每项可空**（没给 = 0）、给了必须是 **≥ 1 的整数**、**至少给一项**；
 * 任一不满足 → {@link ErrorCode#PARAM_INVALID}（`40000`）。
 *
 * <p>为什么抽出来而不是各写一份：这段解析的判据是「非法类型必须落 `40000`，而不是在反序列化阶段
 * 被兜底成 `50000`」。两份实现只要有一处漏判（例如 `1.5` / `"abc"` / 超 {@code int} 范围的
 * {@code Long}），同一个请求体在两个端点上就会给出不同的错误码——那是契约分裂，不是小 bug。
 *
 * <p>两个请求 DTO 里五项都声明成 {@link Object}（{@code CampaignCharacterDtos.AttributeAllocationRequest}
 * 与 {@code CharacterProgressDtos.AttributeAllocationRequest}），所以本类只认 {@link Object}，
 * 不认任何一方的 DTO 类型：它同时被两个包调用，**不引入包间依赖**。
 *
 * <p>未知字段由 Jackson 默认忽略（「未知字段不处理」），本类不管。
 */
public final class CharacterAttributeDeltaParser {

    private CharacterAttributeDeltaParser() {
    }

    /**
     * 解析五项增量：每项可空、给了必须 ≥ 1 的整数、至少一项。
     *
     * @throws BizException {@link ErrorCode#PARAM_INVALID}（`40000`）：任一项类型不对 / 小于 1，或五项全空
     */
    public static CharacterGrowthModels.AttributeDeltas parse(Object strength, Object constitution,
                                                              Object spirit, Object agility, Object charm) {
        CharacterGrowthModels.AttributeDeltas deltas = new CharacterGrowthModels.AttributeDeltas(
                requireDelta(strength, "strength"),
                requireDelta(constitution, "constitution"),
                requireDelta(spirit, "spirit"),
                requireDelta(agility, "agility"),
                requireDelta(charm, "charm"));
        if (deltas.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "至少要给一项属性增量");
        }
        return deltas;
    }

    /**
     * 单项增量：**缺省（`null`）原样返回 `null`**（= 没给，不是 0——「至少一项」的判据依赖这个区分）；
     * 给了必须是 **≥ 1 的整数**，否则 `40000`。
     *
     * <p>为什么认 {@code Integer} / {@code Long} / {@code Short} / {@code Byte} 四种：
     * Jackson 按 JSON 数值的大小挑最小的承载类型，`1` 可能到 {@code Integer}、也可能到 {@code Long}；
     * 只认 {@code Integer} 会把合法的 `1` 误判成非整数。
     */
    public static Integer requireDelta(Object raw, String field) {
        if (raw == null) {
            return null;
        }
        int value;
        if (raw instanceof Integer number) {
            value = number;
        } else if (raw instanceof Long number) {
            if (number < Integer.MIN_VALUE || number > Integer.MAX_VALUE) {
                throw new BizException(ErrorCode.PARAM_INVALID, field + " 超出整型范围");
            }
            value = number.intValue();
        } else if (raw instanceof Short number) {
            value = number.intValue();
        } else if (raw instanceof Byte number) {
            value = number.intValue();
        } else {
            throw new BizException(ErrorCode.PARAM_INVALID, field + " 必须是 ≥ 1 的整数");
        }
        if (value < 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, field + " 必须是 ≥ 1 的整数");
        }
        return value;
    }
}
