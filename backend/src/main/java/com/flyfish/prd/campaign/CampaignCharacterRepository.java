package com.flyfish.prd.campaign;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 战役角色卡仓储。
 *
 * 两条查询口径值得写下来：
 *
 * 1. **列表不靠数据库排序**。§18.2 冻结的是「`created_at` 升序，同值按 `campaign_character_id` 升序」，
 *    而 `created_at` 在表里可空——SQL 里 `null` 排前还是排后是数据库方言说了算，测试会飘。
 *    所以这里只按 `campaign_id` 取，排序在服务层显式做一次（见
 *    {@link CampaignCharacterService}），口径只有一处。
 * 2. **"有没有在用行"类查询不给 `exists` 捷径**：校验 14 / 19 都要**再按角色卡过滤**
 *    （卡主、类别在 {@code T_CHARACTER} 上），只回一个布尔反而要在调用方拼两次查询。
 */
public interface CampaignCharacterRepository extends JpaRepository<CampaignCharacterEntity, String> {

    /** 某战役的**全部**行（含已停用，§18.1）。排序由服务层做，见类注释。 */
    List<CampaignCharacterEntity> findByCampaignId(String campaignId);

    List<CampaignCharacterEntity> findByCampaignIdAndStatus(String campaignId, String status);

    /** 同一张卡在同一战役里只有一行（`uq_t_campaign_character`）——重复登记的判据。 */
    boolean existsByCampaignIdAndCharacterId(String campaignId, String characterId);

    /**
     * 这张卡在**所有战役**里的行。
     *
     * 校验 14（§18.3 R7）要的是"**这张卡**在其它未结束战役里有没有在用行"——
     * 卡是跨战役的（`T_CAMPAIGN_CHARACTER` 每战役一行），所以入口必须按 `character_id` 取，
     * 再看 `campaign_id` 是不是别的战役。
     */
    List<CampaignCharacterEntity> findByCharacterIdAndStatus(String characterId, String status);

    /**
     * **§18.3 R10**：退团时把该成员在这**一个**战役里的**玩家卡**全部置停用。
     *
     * 为什么是一条批量 update、而不是"查出来逐行改"：终态的成员名单可能挂着很多张卡，
     * 逐行读改写会把它变成 N 次往返；而这段逻辑只关心"这些行必须不在用"，
     * 没有中间结果要看。`updated_at` 一并写（§18.3 R10 明写）。
     *
     * 过滤条件里带 `character_kind`：R10 只说**玩家卡**——店家的 NPC 卡不随某个玩家的去留而停用。
     * ⚠️ 本方法只被 {@link CampaignService#removeMember} 调用，用来避免
     * 「新服务依赖 CampaignService、CampaignService 又依赖新服务」的循环依赖。
     */
    @Modifying
    @Query("update CampaignCharacterEntity cc set cc.status = :status, cc.updatedAt = :updatedAt "
            + "where cc.campaignId = :campaignId and cc.characterId in "
            + "(select ch.characterId from CharacterEntity ch "
            + "where ch.userId = :userId and ch.characterKind = :kind)")
    int deactivatePlayerCardsOf(@Param("campaignId") String campaignId,
                                @Param("userId") String userId,
                                @Param("kind") String kind,
                                @Param("status") String status,
                                @Param("updatedAt") LocalDateTime updatedAt);

    /** 取一行并断言它属于这个战役——不属于就当"不存在"（§18.3 R9 的第 ②步 → 40414）。 */
    default Optional<CampaignCharacterEntity> findInCampaign(String campaignId, String campaignCharacterId) {
        return findById(campaignCharacterId)
                .filter(row -> campaignId.equals(row.getCampaignId()));
    }
}
