package com.flyfish.prd.campaignsnapshot;

import com.flyfish.prd.campaign.CampaignCharacterRepository;
import com.flyfish.prd.character.CharacterEntity;
import com.flyfish.prd.character.CharacterRepository;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * 镜像模块对「实际卡」的访问适配（包外只读 / 受限写）。
 *
 * 为什么不直接注入 {@code CharacterRepository}：镜像的纪律是「实际卡只做两件事——
 * **建镜像时读一次**、**玩家卡数值写**」；收在一个适配器里，包内其它类就没有顺手
 * 「再多读一点实际卡」的口子（依赖最小化，与 {@code MapCellBuffManager} 只依赖仓储同一条纪律）。
 * {@code findByCampaignCharacterId} 走 {@code CampaignCharacterRepository} 的既有查询
 * （campaign_character_id → character_id），不在本包复制 SQL。
 */
@Component
public class CharacterSnapshotLookup {

    private final CharacterRepository characterRepository;
    private final CampaignCharacterRepository campaignCharacterRepository;
    private final CampaignCharacterSnapshotRepository snapshotRepository;

    public CharacterSnapshotLookup(CharacterRepository characterRepository,
                                   CampaignCharacterRepository campaignCharacterRepository,
                                   CampaignCharacterSnapshotRepository snapshotRepository) {
        this.characterRepository = characterRepository;
        this.campaignCharacterRepository = campaignCharacterRepository;
        this.snapshotRepository = snapshotRepository;
    }

    /** 实际卡读取（建镜像的源头）。 */
    public Optional<CharacterEntity> findById(String characterId) {
        return characterRepository.findById(characterId);
    }

    /** 战役角色 → 实际卡（玩家卡路径的「生效卡面」）。 */
    public Optional<CharacterEntity> findByCampaignCharacterId(String campaignCharacterId) {
        return campaignCharacterRepository.findById(campaignCharacterId)
                .flatMap(row -> characterRepository.findById(row.getCharacterId()));
    }

    /** 玩家卡数值写（只被 {@link CampaignSnapshotManager} 的分流写方法调用）。 */
    public void saveActual(CharacterEntity actual) {
        characterRepository.save(actual);
    }

    /**
     * （D95）镜像行数值落库（增减益即时结算等本包外写路径共用这一个口；
     * 直接 {@code save} 实体会绕开 Manager 的写纪律，所以收敛在这里）。
     */
    public void saveMirror(CampaignCharacterSnapshotEntity mirror) {
        snapshotRepository.save(mirror);
    }
}
