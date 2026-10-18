package com.flyfish.prd.user;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.CurrentUser;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 选人接口（契约 §14.5）：按关键字搜**玩家**账号，给"转让玩家卡"和"店家拉人"共用。
 *
 * 为什么需要它：能查账号的原来只有 `GET /api/admin/users`，那是**管理员专属**——
 * 玩家要转让自己的卡、店家要拉人，两边都用不了。所以这里开一个最小口子。
 *
 * ## 两条限制是**有意**的（不是随手加的）
 *
 * 1. **`keyword` 必填且长度 ≥ 2**；
 * 2. **最多返回 20 条**。
 *
 * 不加这两条，它就等于给全站开了"**一键拉全部玩家名单**"的口子：任何登录用户传一个
 * 空关键字或一个字母，就能把平台上的玩家全捞出来（隐私面）。所以这里既不做空关键字
 * 的全量回退，也不做分页——**要么给出具体线索，要么什么都别拿**。
 *
 * ## 权限：**登录即可，刻意不挂 `SHOP_OR_ADMIN`**
 *
 * 玩家转让自己的卡也要选人。挂上角色注解就会把玩家锁在外面，而"一个口子服务两侧"
 * 是 §14.5 明文裁定的（§14.6 同条）。
 *
 * 出参只有 `{ userId, loginName, nickname }` 三个字段（见 {@link UserDtos.PlayerBriefView}）：
 * **不返回手机号、状态、注册时间**等——选人只需要认出是谁。
 *
 * ## 批次 22：按调用方分组过滤（契约 §29.3 / 应用层校验第 43 条的前半）
 *
 * SHOP / PLAYER **只看到本组玩家**（拉人 / 转卡都要求同组）；ADMIN 看到全部；
 * 调用方自身 group 为 NULL 时不过滤（仅兼容历史 / 测试数据，代码见
 * {@link UserService#listPlayersForDirectory}）。返回形状不变。
 *
 * ⚠️ 匹配规则**复用** {@link UserService#listShopAndPlayerAccounts}（大小写不敏感，
 * 登录名**或**昵称包含关键字）：关键字怎么算"命中"只有那一处定义，这里不另写一套。
 * 该方法是给管理员列表用的，返回的是**全部**命中项（可能很多）——本接口取**前 20 条**
 * （该方法的顺序是"创建时间倒序"，所以"最新的 20 个"是确定的）。
 */
@RestController
@RequestMapping("/api/players")
public class PlayerDirectoryController {

    /** 关键字最短 2 字：1 个字几乎必然命中一大片，等于变相的全量列表。 */
    private static final int MIN_KEYWORD_LENGTH = 2;

    /** 一次最多给 20 条：够下拉框用，又不至于把玩家名单整份端走。 */
    private static final int MAX_RESULTS = 20;

    private final UserService userService;

    public PlayerDirectoryController(UserService userService) {
        this.userService = userService;
    }

    /**
     * 关键字必填：**空 / 只有 1 个字都算参数不合法（40000）**，不给"不传就返回全部"的后路。
     *
     * 三个分支（缺参数 / 空串 / 不足 2 字）走同一个出口、同一句给人看的文案；
     * 也免得为了它给控制器加 `@Validated` 与参数注解——这条规则只在这里一处。
     *
     * 批次 22 起结果再按**调用方分组**过滤（见类注释）；分组过滤在取前 20 条之前完成，
     * 否则会出现「本组玩家被别组玩家挤出前 20」的假空列表。
     */
    @GetMapping
    public ApiResponse<List<UserDtos.PlayerBriefView>> search(
            @RequestParam(name = "keyword", required = false) String keyword) {
        if (keyword == null || keyword.trim().length() < MIN_KEYWORD_LENGTH) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "keyword 必填且至少 " + MIN_KEYWORD_LENGTH + " 个字");
        }

        // 只搜玩家 + 按调用方组过滤（两条规则都在 UserService，这里不重写）
        return ApiResponse.ok(userService.listPlayersForDirectory(CurrentUser.id(), keyword).stream()
                .limit(MAX_RESULTS)
                .map(UserDtos.PlayerBriefView::of)
                .toList());
    }
}
