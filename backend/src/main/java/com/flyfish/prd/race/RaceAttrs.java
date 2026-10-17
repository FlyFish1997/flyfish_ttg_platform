package com.flyfish.prd.race;

/**
 * 种族值的**读口径**：五项已经折成 0 的整数。
 *
 * 契约 §25.1 / §4.5 第 1 条：「行不存在或列为 NULL 一律按 0 读」。
 * 折 0 只发生在**读**这一侧（这里），存储仍是可空列——否则「没填过」与「填了 0」
 * 在库里就分不开了，而维护接口的「缺省 = NULL」要求它们可区分。
 *
 * 建卡校验（契约 §25.2 第 4、5 条）与派生值计算都吃这个对象，于是「按 0 读」只有一份实现。
 */
public record RaceAttrs(int strength, int constitution, int spirit, int agility, int charm) {

    /** 没有种族、或这个种族没有数值行 —— 五项全 0。 */
    public static final RaceAttrs ZERO = new RaceAttrs(0, 0, 0, 0, 0);

    static RaceAttrs of(RaceAttrEntity entity) {
        return new RaceAttrs(
                zeroIfNull(entity.getStrength()),
                zeroIfNull(entity.getConstitution()),
                zeroIfNull(entity.getSpirit()),
                zeroIfNull(entity.getAgility()),
                zeroIfNull(entity.getCharm()));
    }

    private static int zeroIfNull(Integer value) {
        return value == null ? 0 : value;
    }
}
