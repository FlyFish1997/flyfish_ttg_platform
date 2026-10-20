package com.flyfish.prd.shelf;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * 授权失效后的**自动下架**（批次 27，契约 §34.2 第 3/4 行 / D43-④）。
 *
 * 为什么单独一个类：撤回分享在 {@link ScenarioShareService}、转让在
 * {@code com.flyfish.prd.scenario.ContentTransferService}，两边都要做同一件事——
 * 「把某个剧本在若干书架上的已上架条目改成已下架」。
 * 如果把它塞进 {@link BookshelfService}，就会形成 BookshelfService → ScenarioShareService（校验第 3 条）
 * 与 ScenarioShareService → BookshelfService 的**循环依赖**，Spring 起不来。
 * 本类**只注入仓储、不注入任何服务**，两个调用方都能安全依赖它。
 *
 * 口径（契约 §34.2 的判序约定与 §34.7 效力边界）：
 * - **只碰 `SHELVED` 行**，已经是 `UNSHELVED` 的不再动（不刷新它的 `updated_at`）；
 * - **同一事务**：本类方法用默认传播（`REQUIRED`）加入调用方事务，授权状态与书架条目一起提交 / 一起回滚；
 * - 上架是 upsert（唯一约束 `(bookshelf_id, scenario_id)`），所以重新授权后再上架**复用同一行**，
 *   本类不需要删任何数据。
 */
@Service
public class ShelfEntryCleanupService {

    private final BookshelfRepository bookshelfRepository;
    private final BookshelfScenarioRepository shelfScenarioRepository;

    public ShelfEntryCleanupService(BookshelfRepository bookshelfRepository,
                                    BookshelfScenarioRepository shelfScenarioRepository) {
        this.bookshelfRepository = bookshelfRepository;
        this.shelfScenarioRepository = shelfScenarioRepository;
    }

    /**
     * **撤回分享**（契约 §34.2 第 3 行）：接收方 `shopId` **所有书架**上该剧本的 `SHELVED` → `UNSHELVED`。
     *
     * 只清接收方的书架——分享是「作者授权给这一家」，撤回也只收回这一家的上架资格；
     * 作者自己书架上的同一条目（如果有）不受影响。
     *
     * @return 实际被下架的条目数（已 `UNSHELVED` 的不计）
     */
    @Transactional
    public int unshelveOnAllShelvesOf(String scenarioId, String shopId) {
        Set<String> shelfIds = bookshelfRepository.findByShopIdOrderByCreatedAtAsc(shopId).stream()
                .map(BookshelfEntity::getBookshelfId)
                .collect(Collectors.toSet());
        if (shelfIds.isEmpty()) {
            return 0;
        }
        return unshelveMatching(scenarioId, entry -> shelfIds.contains(entry.getBookshelfId()));
    }

    /**
     * **转让剧本**（契约 §34.2 第 4 行）：**除新作者 `keepShopId` 外**，所有书架上该剧本的
     * `SHELVED` → `UNSHELVED`。
     *
     * 新作者名下的条目**保留上架有效**：转让之后那本来就是他的内容。
     * 旧作者与其他接收方的条目一起下架——旧分享已在同一事务里被置 `REVOKED`，
     * 留着「已上架」就成了「没有授权却还挂在店里卖」。
     *
     * @return 实际被下架的条目数（新作者名下与已 `UNSHELVED` 的都不计）
     */
    @Transactional
    public int unshelveOutsideShop(String scenarioId, String keepShopId) {
        List<BookshelfScenarioEntity> entries = shelfScenarioRepository.findByScenarioId(scenarioId);
        if (entries.isEmpty()) {
            return 0;
        }
        Set<String> keepShelfIds = bookshelfRepository.findByShopIdOrderByCreatedAtAsc(keepShopId).stream()
                .map(BookshelfEntity::getBookshelfId)
                .collect(Collectors.toSet());
        return unshelveEntries(entries, entry -> !keepShelfIds.contains(entry.getBookshelfId()));
    }

    // ---------- 内部 ----------

    private int unshelveMatching(String scenarioId, Predicate<BookshelfScenarioEntity> which) {
        return unshelveEntries(shelfScenarioRepository.findByScenarioId(scenarioId), which);
    }

    /**
     * 把 `which` 选中、且当前是 `SHELVED` 的条目改成 `UNSHELVED`。
     *
     * 实体在事务内是**受管**的，改字段即可，不显式 save（与既有服务改状态的做法一致）；
     * 事务提交时统一 flush。
     */
    private int unshelveEntries(List<BookshelfScenarioEntity> entries,
                                Predicate<BookshelfScenarioEntity> which) {
        int unshelved = 0;
        LocalDateTime now = LocalDateTime.now();
        for (BookshelfScenarioEntity entry : entries) {
            if (!which.test(entry) || !ShelfStatuses.SHELF_SHELVED.equals(entry.getStatus())) {
                continue;
            }
            entry.setStatus(ShelfStatuses.SHELF_UNSHELVED);
            entry.setUpdatedAt(now);
            unshelved++;
        }
        return unshelved;
    }
}
