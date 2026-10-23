package com.flyfish.prd.character;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * NPC 复制授权查询（批次 36 / D61，契约 §43.3）。
 *
 * 三条用途分开写，别混：
 * - 「授权给我的」列表：按被授权者取（含已使用 / 已撤回，调用方再按有效授权口径过滤）；
 * - 某张卡的授权列表（仅卡主可看）：按卡取；
 * - 判重 / upsert：唯一约束 `(character_id, to_user_id)` 对应的那一行。
 */
public interface CharacterShareRepository extends JpaRepository<CharacterShareEntity, String> {

    /** 授权给我的（含已使用 / 已撤回）。 */
    List<CharacterShareEntity> findByToUserIdOrderByCreatedAtDesc(String toUserId);

    /** 某张卡的授权行（含已使用 / 已撤回），按创建时间升序。 */
    List<CharacterShareEntity> findByCharacterIdOrderByCreatedAtAsc(String characterId);

    /** 唯一约束 `(character_id, to_user_id)` 对应的单行——重复授权时复用这一行。 */
    Optional<CharacterShareEntity> findByCharacterIdAndToUserId(String characterId, String toUserId);
}
