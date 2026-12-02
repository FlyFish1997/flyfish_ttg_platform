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

    /**
     * 「我名下的**这类**卡」：类别是**一组**码值（D164 / 契约 §134）。
     *
     * <p>NPC 这条线现在有两种卡（`NPC` 与 `FIXED_BUILDING`），而它们在界面上是同一页的同一张表，
     * 所以列表要一次取全；过滤仍放在查询里，调用方没有"忘了过滤"的机会。
     */
    List<CharacterEntity> findByUserIdAndCharacterKindInOrderByCreatedAtDesc(String userId,
                                                                            List<String> characterKinds);

    /**
     * 同上，但**排除「固定物建筑实例」**（D164 追加 / 契约 §137）。
     *
     * <p>列表 / 卡池 / 下拉只列**模板**：实例是引入战役或在地图上放置时复制出来的场景物件，
     * 不该再出现在「我的角色卡」与「卡池」里被重复挑选。
     */
    List<CharacterEntity> findByUserIdAndCharacterKindInAndSourceCharacterIdIsNullOrderByCreatedAtDesc(
            String userId, List<String> characterKinds);

    /** 同上，单个类别（卡池 = 固定物建筑模板）。 */
    List<CharacterEntity> findByUserIdAndCharacterKindAndSourceCharacterIdIsNullOrderByCreatedAtDesc(
            String userId, String characterKind);
}
