package com.flyfish.prd.battle;

import java.util.List;

/**
 * 战斗结果码值，对应字典 {@code BATTLE_RESULT}（批次 31 / D42，契约 §38.2）。
 *
 * 写入 {@code T_BATTLE.result}：**进行中留空**；自动判定与店家手动 `finish` 共用这一列。
 * 一方 = 参战者角色卡的 {@code CHARACTER_KIND}（{@code NPC} 一方 / {@code PLAYER} 一方）。
 */
public final class BattleResults {

    /** NPC 方胜。 */
    public static final String NPC_WIN = "NPC_WIN";
    /** 玩家方胜。 */
    public static final String PLAYER_WIN = "PLAYER_WIN";
    /** 平。 */
    public static final String DRAW = "DRAW";
    /** 中止：`finish` 不带 `result` / 空串时的默认值；**不结算经验**。 */
    public static final String ABORTED = "ABORTED";

    /** 契约 §38.3 `finish` 的合法取值（字典四值）。 */
    public static final List<String> ALL = List.of(NPC_WIN, PLAYER_WIN, DRAW, ABORTED);

    private BattleResults() {
    }
}
