package com.flyfish.prd.character;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.common.ReferenceValidator;
import com.flyfish.prd.user.UserService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * NPC 角色卡（契约 §5，批次 1）。
 *
 * 本期**只做 NPC**（`character_kind = NPC`）。本类落地的应用层校验：
 *
 * - **第 8 条**：`user_id` / `race_id` / `profession_id` 必须真实存在——
 *   `user_id` **由服务端按当前登录用户填**（不从请求体收），种族与职业走
 *   {@link ReferenceValidator#requireRace} / {@link ReferenceValidator#requireProfession}；
 * - **第 13 条**：角色卡**只能被卡主修改**——写接口统一走 {@link #requireOwnedBy}，
 *   不是卡主 → {@code 40302}（与「不是店家」40300 分开）；
 * - **第 20 条**（复制 NPC 必须经拥有者允许）：**本模块没有落点**——`T_CHARACTER` 没有授权表，
 *   且「允许是一次性还是持久」是 Q-46 未定，所以**不实现复制**（契约 §5 / §10）。
 *
 * 可见性口径（契约 §5.1）：别人的卡对调用方**不可见**，读接口返回 **404 而不是 403**——
 * 403 等于承认"这东西存在"。
 *
 * ⚠️ **数值列一个都不写**：本服务从不给等级 / 经验 / 属性 / 资源点赋值
 * （实体上根本没有那些字段），数值规则未定（Q-04/05/06/08）。
 */
@Service
public class CharacterService {

    private final CharacterRepository repository;
    private final UserService userService;
    private final ReferenceValidator referenceValidator;

    public CharacterService(CharacterRepository repository,
                            UserService userService,
                            ReferenceValidator referenceValidator) {
        this.repository = repository;
        this.userService = userService;
        this.referenceValidator = referenceValidator;
    }

    // ---------- 建卡 ----------

    @Transactional
    public CharacterEntity create(String ownerId,
                                 String characterName,
                                 String gender,
                                 String raceId,
                                 String professionId,
                                 String portraitUrl,
                                 String background) {
        // 校验第 8 条：卡主必须真实存在（由服务端按当前登录用户填，请求体里没有这一项）
        userService.requireById(ownerId);
        // 校验第 8 条：引用的种族 / 职业必须真实存在（传空 = 不引用，直接放行）
        referenceValidator.requireRace(raceId);
        referenceValidator.requireProfession(professionId);

        CharacterEntity character = new CharacterEntity();
        character.setCharacterId(UserService.newId());
        character.setUserId(ownerId);
        // 本期只做 NPC：类别写死，调用方无从声明
        character.setCharacterKind(CharacterKinds.NPC);
        character.setCharacterName(characterName);
        character.setGender(gender);
        character.setRaceId(raceId);
        character.setProfessionId(professionId);
        character.setPortraitUrl(portraitUrl);
        character.setBackground(background);
        // 新卡从「草稿」起步，由卡主调 /enable 启用。见类注释上方 ⚠️ 与汇报里的存疑点：
        // 「草稿态什么时候用」是 Q-14（未答），契约 §5 没有规定新建的初始状态。
        character.setStatus(CharacterStatuses.CHARACTER_DRAFT);
        LocalDateTime now = LocalDateTime.now();
        character.setCreatedAt(now);
        character.setUpdatedAt(now);
        return repository.save(character);
    }

    // ---------- 取卡：读与写两个入口，错误码不同 ----------

    /**
     * **读接口的入口**：卡不存在、不是 NPC、或不是我的——**一律 40406**。
     *
     * 三条合成一个错误码是有意的（契约 §5.3）：对调用方来说这三件事是同一件事——
     * 「这个 ID 下没有一张属于我的 NPC 角色卡」。分开就等于提供了"某张卡是否存在"的探测接口。
     */
    @Transactional(readOnly = true)
    public CharacterEntity requireVisibleTo(String characterId, String viewerId) {
        CharacterEntity character = requireNpc(characterId);
        if (!character.getUserId().equals(viewerId)) {
            throw new BizException(ErrorCode.CHARACTER_NOT_FOUND);
        }
        return character;
    }

    /**
     * **写接口的入口**：不是卡主 → {@code 40302}「只能修改自己创建的内容」。
     *
     * 与读接口的 404 不同，这是契约 §5.3 明确区分开的一条：
     * 店家改**别人的**卡是 40302，玩家调写接口是 40300（在 Controller 上被
     * {@code Roles.SHOP_OR_ADMIN} 拦下），前端据此才能给不同提示。
     */
    @Transactional(readOnly = true)
    public CharacterEntity requireOwnedBy(String characterId, String userId) {
        CharacterEntity character = requireNpc(characterId);
        if (!character.getUserId().equals(userId)) {
            throw new BizException(ErrorCode.NOT_OWNER);
        }
        return character;
    }

    /**
     * 取出来并断言它是 **NPC**。
     *
     * 本期这个模块只服务 `kind=NPC`，所以玩家角色卡在这里与"不存在"同样处理——
     * 玩家角色卡的接口要等数值规则定稿（Q-04/05/06/08）。
     * 列表查询里同样的过滤条件也写在 {@link CharacterRepository} 的方法名里。
     */
    private CharacterEntity requireNpc(String characterId) {
        CharacterEntity character = repository.findById(characterId)
                .orElseThrow(() -> new BizException(ErrorCode.CHARACTER_NOT_FOUND));
        if (!CharacterKinds.NPC.equals(character.getCharacterKind())) {
            throw new BizException(ErrorCode.CHARACTER_NOT_FOUND);
        }
        return character;
    }

    @Transactional(readOnly = true)
    public List<CharacterEntity> listMine(String userId) {
        return repository.findByUserIdAndCharacterKindOrderByCreatedAtDesc(userId, CharacterKinds.NPC);
    }

    // ---------- 改卡 ----------

    /** 改身份类字段，**只改非空项**（契约 §5.1）——没传的字段保持原样。 */
    @Transactional
    public CharacterEntity update(String characterId,
                                 String userId,
                                 String characterName,
                                 String gender,
                                 String raceId,
                                 String professionId,
                                 String portraitUrl,
                                 String background) {
        CharacterEntity character = requireOwnedBy(characterId, userId);

        // 「改」也是写引用：新的 raceId / professionId 同样要真实存在（校验第 8 条）
        referenceValidator.requireRace(raceId);
        referenceValidator.requireProfession(professionId);

        if (characterName != null && !characterName.isBlank()) {
            character.setCharacterName(characterName);
        }
        if (gender != null) {
            character.setGender(gender);
        }
        if (raceId != null) {
            character.setRaceId(raceId);
        }
        if (professionId != null) {
            character.setProfessionId(professionId);
        }
        if (portraitUrl != null) {
            character.setPortraitUrl(portraitUrl);
        }
        if (background != null) {
            character.setBackground(background);
        }
        character.setUpdatedAt(LocalDateTime.now());
        return character;
    }

    /**
     * 启用 / 停用。
     *
     * ❓ **「停用」到底挡住什么，还没有口径** → 与书架同源的那条未决（Q-58 一类的对外语义）。
     * 这里**刻意不发明规则**：它只是一个状态字段，不产生任何副作用，也没有状态机前置检查
     * （契约 §5.3 里没有 40902 这类码），所以重复启用 / 重复停用都是幂等的。
     */
    @Transactional
    public CharacterEntity setStatus(String characterId, String userId, String status) {
        CharacterEntity character = requireOwnedBy(characterId, userId);
        character.setStatus(status);
        character.setUpdatedAt(LocalDateTime.now());
        return character;
    }

    // ---------- 转让 ----------

    /**
     * 转让（Q-45）：NPC 可以转让，**接收方必须是店家账号**（复用 {@code UserService.requireShopAccount}）。
     *
     * 顺序是有意的：**先判卡主**（40302）再校验接收方——否则别人可以拿我的卡去试
     * "这个用户ID存不存在 / 是不是玩家"，等于开了一个探测接口。
     */
    @Transactional
    public CharacterEntity transfer(String characterId, String fromUserId, String toUserId) {
        CharacterEntity character = requireOwnedBy(characterId, fromUserId);
        // 接收方不存在 → 40400；存在但不是店家 → 40000（都是 requireShopAccount 抛的）
        userService.requireShopAccount(toUserId);
        character.setUserId(toUserId);
        character.setUpdatedAt(LocalDateTime.now());
        return character;
    }
}
