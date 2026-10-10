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

    private CharacterKinds() {
    }
}
