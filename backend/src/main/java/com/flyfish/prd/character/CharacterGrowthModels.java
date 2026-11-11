package com.flyfish.prd.character;

/**
 * 角色成长（批次 84，契约 §81 / 业务规则 §37）的**中立数据形状**：升级 / 加点请求的增量、
 * 一张生效卡面的成长相关字段快照、以及一次操作的前后状态。
 *
 * <p>为什么要这一层而不是各自传实体：升级 / 加点有**两份落地实现**——实际卡走
 * {@link CharacterProgressService}，NPC 走 {@code CampaignSnapshotManager} 的副本行（写入真源沿用
 * 战役镜像，应用层校验第 87 条）。两份实现在**不同的包、不同的实体**上操作，但对外必须给出
 * **同一个** {@code CharacterGrowthView}（契约 §81.3）。把「前 / 后状态」收成中立 record，
 * 回执装配就只写一次，不会出现两条路各算一份前后值。
 *
 * <p>另一条纪律：**这里不放任何规则**。门槛、上限、错误码全在各自的实现里（实际卡正本在
 * {@link CharacterProgressService}，副本侧逐行镜像同一套口径）；本类只承载形状，避免第三份规则。
 */
public final class CharacterGrowthModels {

    private CharacterGrowthModels() {
    }

    /**
     * 加点请求的五项增量：每项**可空**（没给 = 0），给了必须是 **≥ 1 的整数**（契约 §81.1）。
     *
     * <p>「至少给一项」与「给了必须是 ≥ 1 的整数」由调用方（{@code CharacterGrowthService}）
     * 在读请求体时校验并落 {@code 40000}；本 record 不做校验，它同时被内部路径复用。
     */
    public record AttributeDeltas(Integer strength, Integer constitution, Integer spirit,
                                  Integer agility, Integer charm) {

        /** 五项都没给（空 body / `{}`）：按「至少给一项」的口径 → `40000`。 */
        public boolean isEmpty() {
            return strength == null && constitution == null && spirit == null
                    && agility == null && charm == null;
        }

        /** 增量合计（用 {@code long} 防溢出：五项都是 {@code int} 时可超 {@code Integer.MAX_VALUE}）。 */
        public long total() {
            return sum(strength) + sum(constitution) + sum(spirit) + sum(agility) + sum(charm);
        }

        private static long sum(Integer value) {
            return value == null ? 0L : value;
        }
    }

    /**
     * 一张**生效卡面**的成长相关字段（玩家卡 = 实际卡；NPC = 战役副本行）。
     *
     * <p>`level` 恒为**生效值**（NULL 按 **0** 读——批次 95 / 契约 §88.2 第 3 条，原按 1）；
     * `professionLevel` 在**无职业时是 `null`**、有职业时 NULL 同样按 0 读——回执「无职业三项 null」
     * 靠这个区分，不能把无职业写成 0。
     *
     * <p>`exp` / `professionExp` / 五项属性 / 三项上限保留 `Integer`（可空）：历史行这几列允许
     * `null`，「未初始化」与「填了 0」是两回事；`attrPoint` 是**生效值**（NULL 按 0 读），因为
     * 它只作为「还能分配多少点」参与计算，回执里的前后值也必须能直接相减。
     */
    public record State(
            int level,
            Integer professionLevel,
            Integer exp,
            Integer professionExp,
            int attrPoint,
            Integer strength,
            Integer constitution,
            Integer spirit,
            Integer agility,
            Integer charm,
            Integer maxHealthPoint,
            Integer maxSpiritPoint,
            Integer maxStaminaPoint) {
    }

    /** 一次升级 / 加点的前后状态（对外回执与操作日志都从这里取前后值）。 */
    public record Change(State before, State after) {

        /** 角色轨本次升了几级（一次点击最多 +1；两点端点各 0 或 1）。 */
        public int levelsGained() {
            return after.level() - before.level();
        }

        /** 职业轨本次升了几级；**无职业三项 null**（契约 §81.1）。 */
        public Integer professionLevelsGained() {
            if (before.professionLevel() == null || after.professionLevel() == null) {
                return null;
            }
            return after.professionLevel() - before.professionLevel();
        }
    }
}
