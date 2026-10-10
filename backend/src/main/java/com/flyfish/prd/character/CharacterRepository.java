package com.flyfish.prd.character;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface CharacterRepository extends JpaRepository<CharacterEntity, String> {

    /**
     * 「我的 NPC」：**卡主是我 且 类别是 NPC** 两条一起过滤。
     *
     * `character_kind` 是硬条件而不是可选项——同一张表里还有玩家角色卡（本期不开放接口），
     * 它们绝不能混进这个列表。过滤放在查询里，调用方就没有"忘了过滤"的机会。
     */
    List<CharacterEntity> findByUserIdAndCharacterKindOrderByCreatedAtDesc(String userId, String characterKind);
}
