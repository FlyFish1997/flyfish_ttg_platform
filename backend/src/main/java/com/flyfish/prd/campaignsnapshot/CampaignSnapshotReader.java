package com.flyfish.prd.campaignsnapshot;

import com.flyfish.prd.character.CharacterEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 战役镜像的**唯一读口**（契约 §72 / 业务规则 §29 R3，D95）：按 {@code campaignCharacterId}
 * 取「生效卡面」的数值——NPC → 副本行 {@code T_CAMPAIGN_CHARACTER_SNAPSHOT}；
 * 玩家卡 → 实际卡 {@code T_CHARACTER}。
 *
 * 谁在用：{@code CampaignBoardService}（/board 出参）、{@code BattleService}（命中 / 伤害公式
 * 的 stats 读取）、{@code CharacterStaminaStore}（体力读）。**读侧不许再有人直接读
 * {@code T_CHARACTER} 的数值列拼战役出参**——那等于第二份双轨实现。
 *
 * 只读：本类没有任何写方法；写走 {@link CampaignSnapshotManager}。
 */
@Service
public class CampaignSnapshotReader {

    private final CampaignCharacterSnapshotRepository snapshotRepository;
    private final CharacterSnapshotLookup characterLookup;

    public CampaignSnapshotReader(CampaignCharacterSnapshotRepository snapshotRepository,
                                  CharacterSnapshotLookup characterLookup) {
        this.snapshotRepository = snapshotRepository;
        this.characterLookup = characterLookup;
    }

    /**
     * 一份「生效卡面数值」（形状与 {@code /board} 的 {@code CharacterView} 数值段对齐）。
     *
     * <p>**数值空值一律按 0**（批次 95 / 契约 §88.2 第 3 条）：等级 / 职业等级 / 经验 / 职业经验 /
     * 五项属性 / 生命 / 精神 / 体力 / 心灵点 / 职业点 / 行动点（上限同）读出 NULL 都返回 **0**，
     * 「未初始化」与「显式 0」不再区分——唯一例外是 {@link #actionPoint()}（NULL 保留原值，
     * 消费方按上限读，§88.2 第 1 条）。
     *
     * @param source   {@code SNAPSHOT}（NPC 副本）/ {@code ACTUAL}（玩家实际卡）
     * @param mirror   NPC 时的镜像行；玩家恒 {@code null}
     * @param actual   玩家时的实际卡实体；NPC 恒 {@code null}（副本不回查实际卡）
     */
    public record EffectiveStats(Source source, CampaignCharacterSnapshotEntity mirror,
                                 CharacterEntity actual) {

        public enum Source { SNAPSHOT, ACTUAL }

        /** 数值列读出空值按 0（批次 95 / 契约 §88.2；唯一例外是 actionPoint）。 */
        private static Integer zero(Integer value) {
            return value == null ? 0 : value;
        }

        public Integer healthPoint() {
            return zero(source == Source.SNAPSHOT ? mirror.getHealth() : actual.getHealthPoint());
        }

        public Integer maxHealthPoint() {
            return zero(source == Source.SNAPSHOT ? mirror.getMaxHealth() : actual.getMaxHealthPoint());
        }

        public Integer spiritPoint() {
            return zero(source == Source.SNAPSHOT ? mirror.getSpirit() : actual.getSpiritPoint());
        }

        public Integer maxSpiritPoint() {
            return zero(source == Source.SNAPSHOT ? mirror.getMaxSpirit() : actual.getMaxSpiritPoint());
        }

        /**
         * 当前体力点（批次 77 补）：即时结算的「体力」一项也按生效卡面读——
         * NPC 读副本 `stamina`、玩家卡读实际卡 `stamina_point`。结算写回时走
         * {@code CampaignSnapshotManager#writeInstantPoints} 的同一分流，读写两表一致。
         * 空值按 0（批次 95 / 契约 §88.2）。
         */
        public Integer staminaPoint() {
            return zero(source == Source.SNAPSHOT ? mirror.getStamina() : actual.getStaminaPoint());
        }

        /** 体力上限（批次 77 补；NPC 读副本 `max_stamina`，玩家卡读实际卡 `max_stamina_point`；空按 0）。 */
        public Integer maxStaminaPoint() {
            return zero(source == Source.SNAPSHOT ? mirror.getMaxStamina() : actual.getMaxStaminaPoint());
        }

        public Integer mindPoint() {
            return zero(source == Source.SNAPSHOT ? mirror.getMind() : actual.getMindPoint());
        }

        public Integer professionPoint() {
            return zero(source == Source.SNAPSHOT ? mirror.getProfessionPoint() : actual.getProfessionPoint());
        }

        public Integer exp() {
            return zero(source == Source.SNAPSHOT ? mirror.getExp() : actual.getExp());
        }

        public Integer professionExp() {
            return zero(source == Source.SNAPSHOT ? mirror.getProfessionExp() : actual.getProfessionExp());
        }

        public Integer level() {
            return zero(source == Source.SNAPSHOT ? mirror.getLevel() : actual.getLevel());
        }

        /** 生效等级（空按 0 读）——批次 84 起 `/board` 的属性上限 / 升级判定都以它为基数。 */
        public int levelOrZero() {
            return level();
        }

        public Integer professionLevel() {
            return zero(source == Source.SNAPSHOT ? mirror.getProfessionLevel() : actual.getProfessionLevel());
        }

        // ----- （批次 84，契约 §81.4）：五项基础属性 + 未分配属性点，让 /board 的成长字段与数值段同源 -----

        /**
         * 五项**基础**属性（战役生效值：NPC 读副本、玩家卡读实际卡）。空值按 0（批次 95 / 契约 §88.2）。
         */
        public Integer strength() {
            return zero(source == Source.SNAPSHOT ? mirror.getStrength() : actual.getStrength());
        }

        public Integer constitution() {
            return zero(source == Source.SNAPSHOT ? mirror.getConstitution() : actual.getConstitution());
        }

        public Integer spirit() {
            return zero(source == Source.SNAPSHOT ? mirror.getSpiritAttr() : actual.getSpirit());
        }

        public Integer agility() {
            return zero(source == Source.SNAPSHOT ? mirror.getAgility() : actual.getAgility());
        }

        public Integer charm() {
            return zero(source == Source.SNAPSHOT ? mirror.getCharm() : actual.getCharm());
        }

        /** 未分配属性点（战役生效值；空按 0，批次 95 / 契约 §88.2）。 */
        public Integer attrPoint() {
            return zero(source == Source.SNAPSHOT ? mirror.getAttrPoint() : actual.getAttrPoint());
        }

        /**
         * 当前行动点（批次 86，契约 §83.2；**NULL = 未初始化 → 消费方按上限读**）：
         * NPC 读副本 `action_point`、玩家卡读实际卡 `action_point`。
         *
         * <p>**唯一例外**（契约 §88.2 第 1 条）：这一项**不**把空值折成 0，原值返回——
         * 它是「满值」语义（界面从不出「—」），不是空值展示。上限不在这里：它是推导值，
         * 唯一实现在 {@code CharacterProgressService#actionPointCapOf}，由消费方用下面的
         * {@link #level()} / {@link #professionId()} / {@link #professionLevel()} 算。
         */
        public Integer actionPoint() {
            return source == Source.SNAPSHOT ? mirror.getActionPoint() : actual.getActionPoint();
        }

        /** 职业 ID（批次 86 补：判断「无职业 → 行动点职业项按 0」要用它；未选职业 → `null`）。 */
        public String professionId() {
            return source == Source.SNAPSHOT ? mirror.getProfessionId() : actual.getProfessionId();
        }

        public String characterName() {
            return source == Source.SNAPSHOT ? mirror.getCharacterName() : actual.getCharacterName();
        }
    }

    /**
     * 取生效卡面数值；玩家卡（无副本行）回实际卡。找不到任何一侧 → {@code null}
     * （读口**不抛 40956**：桌面 / 花名册的脏数据行按「读不出」降级处理，要不要报错由调用方定）。
     */
    @Transactional(readOnly = true)
    public EffectiveStats statsOf(String campaignCharacterId) {
        if (campaignCharacterId == null) {
            return null;
        }
        CampaignCharacterSnapshotEntity mirror =
                snapshotRepository.findByCampaignCharacterId(campaignCharacterId).orElse(null);
        if (mirror != null && "ENABLED".equals(mirror.getStatus())) {
            return new EffectiveStats(EffectiveStats.Source.SNAPSHOT, mirror, null);
        }
        CharacterEntity actual = characterLookup.findByCampaignCharacterId(campaignCharacterId).orElse(null);
        return actual == null ? null : new EffectiveStats(EffectiveStats.Source.ACTUAL, null, actual);
    }
}
