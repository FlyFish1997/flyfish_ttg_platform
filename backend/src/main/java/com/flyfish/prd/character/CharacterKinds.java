package com.flyfish.prd.character;

/**
 * 角色类别码值，对应字典 {@code CHARACTER_KIND}。
 *
 * 玩家角色与 NPC 共用 {@code T_CHARACTER} 一张表，靠这个码值区分。
 * **本期模块只产生 {@link #NPC}**：玩家角色卡的接口要等数值规则（Q-04 / Q-05 / Q-06 / Q-08）。
 */
public final class CharacterKinds {

    public static final String PLAYER = "PLAYER";
    public static final String NPC = "NPC";

    /**
     * 固定物建筑（D162，契约 §132）：NPC 角色卡的一种特殊类别，在战役里当作场景物件。
     *
     * 与 {@link #NPC} 的差别（全部在战役语义里，不在卡本身）：不参与行动顺序结算、
     * 不写回合动作记录、不可被对话、不可被复活；所在格不受地图通行属性影响，
     * 死亡后其它角色可以通行它所在格。增减益是否对它生效由
     * {@code T_BUFF.affect_building} 决定。
     */
    public static final String FIXED_BUILDING = "FIXED_BUILDING";

    private CharacterKinds() {
    }
}
