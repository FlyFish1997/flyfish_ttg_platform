package com.flyfish.prd.character;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.common.ReferenceValidator;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.user.UserEntity;
import com.flyfish.prd.user.UserService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 角色卡（`T_CHARACTER`）。**NPC 与玩家卡共用一张表，也共用这一套规则。**
 *
 * 两个入口前缀的分工（契约 §5 / §14.2）：
 *
 * | 前缀 | 类别 | 谁 |
 * |---|---|---|
 * | `/api/npc-characters` | 恒 {@link CharacterKinds#NPC} | 店家（含管理员） |
 * | `/api/characters` | 恒 {@link CharacterKinds#PLAYER} | **玩家与店家都能建自己的卡** |
 *
 * 两类卡真正的差别只有 **`character_kind` 这一个字面量**，外加"转让接收方要什么类型的账号"；
 * 其余规则**只有一份**：本类把每种操作都收敛到一个按 `kind` 参数化的方法上，于是公开入口只有三种形态：
 *
 * | 形态 | 谁用 | 类别怎么判 |
 * |---|---|---|
 * | 不带 `kind`（`create` / `requireVisibleTo(id, viewer)` …）| NPC 控制器（签名冻结）| 恒 `NPC` |
 * | 带 `kind`（`requireVisibleTo(id, viewer, kind)` …）| 两个控制器各传自己那一种 | 必须等于 `kind` |
 * | `*AnyKind`（`requireVisibleToAnyKind` …）| 位置模块（§15.1）| **白名单**：`NPC` / `PLAYER`，其它一律 40406 |
 *
 * 这样"玩家卡另起一套"在结构上就写不出来——也正因如此，位置模块**不需要**自己去读卡判类别。
 *
 * 落地的应用层校验：
 * - **第 8 条**：`user_id` / `race_id` / `profession_id` 必须真实存在——`user_id` 由服务端按
 *   当前登录者填（不从请求体收），种族与职业走 {@link ReferenceValidator}；
 * - **第 13 条**：角色卡**只能被卡主修改**——写接口不是卡主 → {@code 40302}；
 *   读接口不是卡主 → {@code 40406}（不可见即 404，不承认"这东西存在"）；
 * - **第 20 条**：**复制一律没有落点**——NPC 复制要授权表 + Q-46 未定，玩家卡**明确不可复制**；
 *   所以本类与两个控制器里**没有任何复制方法**（不是忘了，是校验第 20 条的另一半）。
 *
 * ⚠️ **数值列一个都不写**：本服务从不给等级 / 经验 / 属性 / 资源点赋值
 * （`CharacterEntity` 上根本没有那些字段），数值规则未定（Q-04/05/06/08）。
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

    /**
     * 建 NPC 卡（§5）。
     *
     * ⚠️ **签名一个字都不能动**：`NpcCharacterController` 同一批里由另一位成员在改（加读权限注解）。
     */
    @Transactional
    public CharacterEntity create(String ownerId,
                                 String characterName,
                                 String gender,
                                 String raceId,
                                 String professionId,
                                 String portraitUrl,
                                 String background) {
        return createOfKind(CharacterKinds.NPC, ownerId,
                characterName, gender, raceId, professionId, portraitUrl, background);
    }

    /** 建玩家卡（§14.2）：类别强制 {@code PLAYER}，其余与 NPC **走同一条路径**。 */
    @Transactional
    public CharacterEntity createPlayer(String ownerId,
                                        String characterName,
                                        String gender,
                                        String raceId,
                                        String professionId,
                                        String portraitUrl,
                                        String background) {
        return createOfKind(CharacterKinds.PLAYER, ownerId,
                characterName, gender, raceId, professionId, portraitUrl, background);
    }

    /**
     * 建卡的**唯一实现**。两类卡只差一个 `kind` 字面量：
     * 卡主由服务端按当前登录者填、引用的种族/职业照第 8 条校验、状态从草稿起步、
     * **数值列一个都不碰**——这些都不该有两份。
     */
    private CharacterEntity createOfKind(String kind,
                                         String ownerId,
                                         String characterName,
                                         String gender,
                                         String raceId,
                                         String professionId,
                                         String portraitUrl,
                                         String background) {
        // 校验第 8 条：卡主必须真实存在（由服务端按当前登录者填，请求体里没有这一项）
        userService.requireById(ownerId);
        // 校验第 8 条：引用的种族 / 职业必须真实存在（传空 = 不引用，直接放行）
        referenceValidator.requireRace(raceId);
        referenceValidator.requireProfession(professionId);

        CharacterEntity character = new CharacterEntity();
        character.setCharacterId(UserService.newId());
        character.setUserId(ownerId);
        // 类别由**调用方的方法**决定（create / createPlayer），请求体里没有这一项
        character.setCharacterKind(kind);
        character.setCharacterName(characterName);
        character.setGender(gender);
        character.setRaceId(raceId);
        character.setProfessionId(professionId);
        character.setPortraitUrl(portraitUrl);
        character.setBackground(background);
        // 新卡从「草稿」起步，由卡主调 /enable 启用。沿用批次 1 已批准的口径
        // （「草稿态什么时候用」是 Q-14，契约 §5/§14.2 都没规定初始状态）——两类卡一致。
        character.setStatus(CharacterStatuses.CHARACTER_DRAFT);
        LocalDateTime now = LocalDateTime.now();
        character.setCreatedAt(now);
        character.setUpdatedAt(now);
        return repository.save(character);
    }

    // ---------- 取卡：读与写两个入口，错误码不同 ----------

    /** NPC 读入口（§5）。 */
    @Transactional(readOnly = true)
    public CharacterEntity requireVisibleTo(String characterId, String viewerId) {
        return requireVisibleTo(characterId, viewerId, CharacterKinds.NPC);
    }

    /**
     * **读接口的入口**（按类别）：卡不存在、**类别不符**、或不是我的——**一律 40406**。
     *
     * 三条合成一个错误码是有意的（契约 §5.3 / §14.2）：对调用方来说这三件事是同一件事——
     * 「这个 ID 下没有一张属于我的这类角色卡」。分开就等于提供了"某张卡是否存在"的探测接口。
     */
    @Transactional(readOnly = true)
    public CharacterEntity requireVisibleTo(String characterId, String viewerId, String kind) {
        CharacterEntity character = requireOfKind(characterId, kind);
        if (!character.getUserId().equals(viewerId)) {
            throw new BizException(ErrorCode.CHARACTER_NOT_FOUND);
        }
        return character;
    }

    /** NPC 写入口（§5）。 */
    @Transactional(readOnly = true)
    public CharacterEntity requireOwnedBy(String characterId, String userId) {
        return requireOwnedBy(characterId, userId, CharacterKinds.NPC);
    }

    /**
     * **写接口的入口**（按类别）：不是卡主 → {@code 40302}「只能修改自己创建的内容」。
     *
     * 与读入口的 404 不同，这是契约明确区分开的一对判法：
     * **不可见 → 404，可见但无写权 → 40302**（§14.1 末条）。
     */
    @Transactional(readOnly = true)
    public CharacterEntity requireOwnedBy(String characterId, String userId, String kind) {
        CharacterEntity character = requireOfKind(characterId, kind);
        if (!character.getUserId().equals(userId)) {
            throw new BizException(ErrorCode.NOT_OWNER);
        }
        return character;
    }

    // ---------- "任意已知类别"入口（契约 §15.1，位置模块使用）----------

    /**
     * **读入口**：卡存在、**类别是已知的那两种之一**、且卡主是调用者 → 返回；否则一律 `40406`。
     *
     * ⚠️ 这**不是**"不看类别"：白名单是 {@link CharacterKinds#NPC} 与 {@link CharacterKinds#PLAYER}，
     * 其它任何值（含 `null`）都按"不存在"处理。**将来新增类别时，必须在这里显式决定它能不能用位置**
     * （§15.1 的原话：位置不把类别当门槛，但不等于可以不看类别）。
     */
    @Transactional(readOnly = true)
    public CharacterEntity requireVisibleToAnyKind(String characterId, String viewerId) {
        CharacterEntity character = requireKnownKind(characterId);
        if (!character.getUserId().equals(viewerId)) {
            throw new BizException(ErrorCode.CHARACTER_NOT_FOUND);
        }
        return character;
    }

    /** **写入口**：卡不存在 / 类别不是已知的两种 → `40406`；卡存在但不是调用者的 → `40302`。 */
    @Transactional(readOnly = true)
    public CharacterEntity requireOwnedByAnyKind(String characterId, String userId) {
        CharacterEntity character = requireKnownKind(characterId);
        if (!character.getUserId().equals(userId)) {
            throw new BizException(ErrorCode.NOT_OWNER);
        }
        return character;
    }

    /**
     * 取出来并断言它的类别是**已知的两种之一**（见 {@link #requireVisibleToAnyKind}）。
     *
     * 用 `equals` 逐个比而**不是** `List.contains`：`contains(null)` 在不可变列表上会抛 NPE，
     * 那就把"数据里类别为空"报成了 `50000`——它是数据问题，不该表现为"服务器坏了"。
     */
    private CharacterEntity requireKnownKind(String characterId) {
        CharacterEntity character = repository.findById(characterId)
                .orElseThrow(() -> new BizException(ErrorCode.CHARACTER_NOT_FOUND));
        String kind = character.getCharacterKind();
        if (!CharacterKinds.NPC.equals(kind) && !CharacterKinds.PLAYER.equals(kind)) {
            throw new BizException(ErrorCode.CHARACTER_NOT_FOUND);
        }
        return character;
    }

    /**
     * 取出来并断言它的**类别**。
     *
     * 两个前缀各自只服务一种类别，所以"类别不符"与"不存在"同样处理（都是 40406）：
     * 玩家卡走 `/api/npc-characters` 看不到，NPC 卡走 `/api/characters` 也看不到。
     * 列表查询里同样的过滤条件写在 {@link CharacterRepository} 的方法名里。
     */
    private CharacterEntity requireOfKind(String characterId, String kind) {
        CharacterEntity character = repository.findById(characterId)
                .orElseThrow(() -> new BizException(ErrorCode.CHARACTER_NOT_FOUND));
        if (!kind.equals(character.getCharacterKind())) {
            throw new BizException(ErrorCode.CHARACTER_NOT_FOUND);
        }
        return character;
    }

    /** 「我的 NPC」（§5.1）。 */
    @Transactional(readOnly = true)
    public List<CharacterEntity> listMine(String userId) {
        return listMine(userId, CharacterKinds.NPC);
    }

    /** 「我名下的某类卡」：**卡主=我 且 类别匹配**，两条一起过滤（过滤在查询里，不靠调用方记得）。 */
    @Transactional(readOnly = true)
    public List<CharacterEntity> listMine(String userId, String kind) {
        return repository.findByUserIdAndCharacterKindOrderByCreatedAtDesc(userId, kind);
    }

    // ---------- 改卡 ----------

    /** 改 NPC 卡（§5.1）。签名冻结，理由同 {@link #create}。 */
    @Transactional
    public CharacterEntity update(String characterId,
                                 String userId,
                                 String characterName,
                                 String gender,
                                 String raceId,
                                 String professionId,
                                 String portraitUrl,
                                 String background) {
        return updateOfKind(CharacterKinds.NPC, characterId, userId,
                characterName, gender, raceId, professionId, portraitUrl, background);
    }

    /** 改身份类字段的**唯一实现**：**只改非空项**（契约 §5.1），两类卡共用。 */
    @Transactional
    public CharacterEntity updateOfKind(String kind,
                                        String characterId,
                                        String userId,
                                        String characterName,
                                        String gender,
                                        String raceId,
                                        String professionId,
                                        String portraitUrl,
                                        String background) {
        CharacterEntity character = requireOwnedBy(characterId, userId, kind);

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

    /** 启停 NPC 卡（§5.1）。签名冻结，理由同 {@link #create}。 */
    @Transactional
    public CharacterEntity setStatus(String characterId, String userId, String status) {
        return setStatusOfKind(CharacterKinds.NPC, characterId, userId, status);
    }

    /**
     * 启用 / 停用（两类卡共用）。
     *
     * ❓ **「停用」到底挡住什么，还没有口径** → 与书架同源的那条未决（Q-58 一类的对外语义）。
     * 这里**刻意不发明规则**：它只是一个状态字段，不产生任何副作用，也没有状态机前置检查
     * （契约里没有给角色卡的 40902），所以重复启用 / 重复停用都是幂等的。
     */
    @Transactional
    public CharacterEntity setStatusOfKind(String kind, String characterId, String userId, String status) {
        CharacterEntity character = requireOwnedBy(characterId, userId, kind);
        character.setStatus(status);
        character.setUpdatedAt(LocalDateTime.now());
        return character;
    }

    // ---------- 转让 ----------

    /**
     * 转让 **NPC** 卡（Q-45）：接收方必须是**店家**账号（复用 {@code UserService.requireShopAccount}）。
     *
     * 顺序是有意的：**先判卡主**（40302）再校验接收方——否则别人可以拿我的卡去试
     * "这个用户ID存不存在 / 是不是玩家"，等于开了一个探测接口。
     */
    @Transactional
    public CharacterEntity transfer(String characterId, String fromUserId, String toUserId) {
        CharacterEntity character = requireOwnedBy(characterId, fromUserId, CharacterKinds.NPC);
        // 接收方不存在 → 40400；存在但不是店家 → 40000（都是 requireShopAccount 抛的）
        userService.requireShopAccount(toUserId);
        character.setUserId(toUserId);
        character.setUpdatedAt(LocalDateTime.now());
        return character;
    }

    /**
     * 转让**玩家卡**（§14.2）：接收方必须是**玩家**账号；**转给自己 → 40000**。
     *
     * 判卡主仍在最前（40302），理由同上——不能让非卡主拿别人的卡去探测账号类型。
     * 自转要挡是因为它没有任何意义（卡还是你的），而契约 §14.2 明确要求 40000。
     */
    @Transactional
    public CharacterEntity transferToPlayer(String characterId, String fromUserId, String toUserId) {
        CharacterEntity character = requireOwnedBy(characterId, fromUserId, CharacterKinds.PLAYER);
        if (toUserId.equals(fromUserId)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "不能把角色卡转让给自己");
        }
        requirePlayerAccount(toUserId);
        character.setUserId(toUserId);
        character.setUpdatedAt(LocalDateTime.now());
        return character;
    }

    /**
     * 目标账号必须是**玩家**（§14.2：玩家卡只能转给玩家）。
     *
     * 为什么就地判、而不是调 `UserService`：`user/` 不在本任务 write scope，而
     * `UserService` 目前只有 `requireShopAccount`（**没有 `requirePlayerAccount`**）。
     * 所以这里判一次，**替换点只此一处**——等 `UserService` 长出 `requirePlayerAccount`
     * （开团"拉人只能店家拉、目标必须是玩家"也要用同一个判定），把这两行换成一行调用即可，
     * 不会出现两处各写一份类型判定。
     *
     * 错误码与 `requireShopAccount` 对齐：账号不存在 → 40400；存在但类型不对 → 40000。
     */
    private UserEntity requirePlayerAccount(String userId) {
        UserEntity user = userService.requireById(userId);
        if (!Roles.PLAYER.equals(user.getUserType())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "目标账号必须是玩家");
        }
        return user;
    }
}
