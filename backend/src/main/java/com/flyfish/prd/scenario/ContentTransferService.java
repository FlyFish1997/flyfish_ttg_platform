package com.flyfish.prd.scenario;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.shelf.ScenarioShareService;
import com.flyfish.prd.shelf.ShelfEntryCleanupService;
import com.flyfish.prd.user.UserService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 内容转让（Q-51 / Q-54）。
 *
 * 明确口径：
 * - **只有「已发布」的内容能转让**——草稿与已归档都不行；
 * - **即刻生效**，不需要接收方接受（与「剧本分享」同一套风格）；
 * - **任何状态都不可复制**——所以这里只有 transfer，没有 copy；
 * - 接收方**必须是店家账号**；
 * - **转让剧本时，它的章节一并跟随**——章节是剧本的一部分，「谁能改这份内容」的权威在剧本上。
 *
 * 为什么单独一个类：这是**跨两个聚合**的操作（改剧本的归属，同时改它所有章节的归属）。
 * 塞进 {@link ScenarioService} 会让它去依赖章节的持久化；塞进 {@link ChapterService} 更别扭。
 * 放在这里，两边的服务各自保持单一职责。
 */
@Service
public class ContentTransferService {

    private final ChapterRepository chapterRepository;
    private final UserService userService;
    private final ScenarioService scenarioService;
    private final ScenarioShareService shareService;
    private final ShelfEntryCleanupService shelfEntryCleanupService;

    public ContentTransferService(ChapterRepository chapterRepository,
                                  UserService userService,
                                  ScenarioService scenarioService,
                                  ScenarioShareService shareService,
                                  ShelfEntryCleanupService shelfEntryCleanupService) {
        this.chapterRepository = chapterRepository;
        this.userService = userService;
        this.scenarioService = scenarioService;
        this.shareService = shareService;
        this.shelfEntryCleanupService = shelfEntryCleanupService;
    }

    @Transactional
    public ScenarioEntity transferScenario(String scenarioId, String fromUserId, String toUserId) {
        // 只有当前拥有者能发起
        ScenarioEntity scenario = scenarioService.requireOwnedBy(scenarioId, fromUserId);

        if (!ContentStatuses.SCENARIO_PUBLISHED.equals(scenario.getStatus())) {
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED,
                    "只有已发布的剧本才能转让，当前状态是 " + scenario.getStatus());
        }
        assertTransferTargetIsShop(toUserId);

        scenario.setCreatorId(toUserId);
        scenario.setUpdatedAt(LocalDateTime.now());

        // 章节一并跟随：连同它们的 creatorId 一起改，
        // 免得出现「剧本归新店、章节还记着老店」这种数据上的自相矛盾。
        //
        // 注意这段**不是**权限所必需的：章节的权限判定本来就看剧本的创建者（见 ChapterService.ownerOf），
        // 所以就算不改这里，新拥有者照样能改章节。它保的是**数据自洽**，
        // 因此必须用「查库断言」来验，靠权限测试是照不到它的。
        List<ChapterEntity> chapters = chapterRepository.findByScenarioIdOrderByChapterNoAsc(scenarioId);
        for (ChapterEntity chapter : chapters) {
            chapter.setCreatorId(toUserId);
            chapter.setUpdatedAt(LocalDateTime.now());
        }

        // 旧作者给出的分享一并作废：授权是作者给的，作者换人了，旧授权不再代表新作者的意愿。
        //
        // ⚠️ 同样是**数据卫生、不是拦截**——真正的拦截在 ScenarioShareService.effectiveShareTo 的
        // 读取时判定里（它要求 fromUserId == 剧本当前作者）。所以**删掉这一行，权限测试照样全绿**，
        // 只有查库断言能验到它。
        shareService.revokeAllForScenario(scenarioId);

        // 批次 27（契约 §34.2 第 4 行 / D43-④）：与上面「旧分享作废」同一事务，
        // 把**除新作者外**所有书架上该剧本的已上架条目自动下架。
        // 新作者名下的条目保留——转让之后这就是他的内容，不该被误伤。
        // 只碰 SHELVED 行；重新授权后上架仍复用同一行（upsert）。
        shelfEntryCleanupService.unshelveOutsideShop(scenarioId, toUserId);

        return scenario;
    }

    private void assertTransferTargetIsShop(String toUserId) {
        // 引用存在性（校验第 8 条）+ 「管理员算店家」（决策 24）都在这个方法里，只此一处
        userService.requireShopAccount(toUserId);
    }
}
