package com.flyfish.prd.battle;

/**
 * 参战状态码值，对应字典 {@code BATTLE_PARTICIPANT_STATUS}（批次 31 / D42，契约 §38.2）。
 *
 * 落在 {@code T_BATTLE_PARTICIPANT.participant_status} 上：
 *
 * - {@link #ACTIVE} 在战：参与胜负判定与经验结算、可行动、可作目标、可挂增益；
 * - {@link #LEFT} 已退出：**不参与胜负判定 / 不结算经验 / 不能行动 / 不能作目标 / 不能挂增益**，
 *   但**行与行动记录都保留**（约定 2）。
 *
 * 历史行（批次 31 之前创建的参战者）该列为 `NULL`——读侧一律按 {@link #ACTIVE} 处理，
 * 所以本类额外提供 {@link #isActive(String)} 作为唯一判据。
 */
public final class BattleParticipantStatuses {

    public static final String ACTIVE = "ACTIVE";
    public static final String LEFT = "LEFT";

    /** 是否在战：{@code LEFT} 以外（含历史 `NULL`）都算在战。 */
    public static boolean isActive(String status) {
        return !LEFT.equals(status);
    }

    private BattleParticipantStatuses() {
    }
}
