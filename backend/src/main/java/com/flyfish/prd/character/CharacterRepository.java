package com.flyfish.prd.character;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface CharacterRepository extends JpaRepository<CharacterEntity, String> {

    /**
     * 「我名下的某类角色卡」：**卡主是我 且 类别匹配** 两条一起过滤。
     *
     * `character_kind` 是硬条件而不是可选项——同一张表里 NPC 与玩家卡混放，两个入口前缀
     * （`/api/npc-characters` 与 `/api/characters`）各自只看自己那一类。过滤放在查询里，
     * 调用方就没有"忘了过滤"的机会；两类卡共用这一个方法，只是传入不同的 `kind`。
     */
    List<CharacterEntity> findByUserIdAndCharacterKindOrderByCreatedAtDesc(String userId, String characterKind);
}
