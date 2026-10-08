package com.flyfish.prd.shelf;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.scenario.ContentStatuses;
import com.flyfish.prd.scenario.ScenarioEntity;
import com.flyfish.prd.scenario.ScenarioRepository;
import com.flyfish.prd.scenario.ScenarioService;
import com.flyfish.prd.user.UserService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 书架与上架。
 *
 * 本类是三条应用层校验的落点：
 * - **第 15 条**：剧本必须**「已发布」才能上架**（下架/改名等不受此限）；
 * - **第 3 条**：能上架的剧本 = **自己创作的 ∪ 别人分享给他的**（判定在 {@link ScenarioShareService#canShelve}）；
 * - **第 2 条**（战役的剧本必须在本店书架上）：**本模块落不了**——它要等战役表与开团流程，
 *   通道已经就绪（书架与剧本的关联就在这里）。
 *
 * 另外，`T_BOOKSHELF_SCENARIO` 上有唯一约束 `(bookshelf_id, scenario_id)`，
 * 所以**下架后再上架不能插新行**，只能把旧行改回「上架」。上架是 upsert，不是 insert。
 */
@Service
public class BookshelfService {

    private final BookshelfRepository bookshelfRepository;
    private final BookshelfScenarioRepository shelfScenarioRepository;
    private final ScenarioRepository scenarioRepository;
    private final ScenarioService scenarioService;
    private final ScenarioShareService shareService;
    private final UserService userService;

    public BookshelfService(BookshelfRepository bookshelfRepository,
                            BookshelfScenarioRepository shelfScenarioRepository,
                            ScenarioRepository scenarioRepository,
                            ScenarioService scenarioService,
                            ScenarioShareService shareService,
                            UserService userService) {
        this.bookshelfRepository = bookshelfRepository;
        this.shelfScenarioRepository = shelfScenarioRepository;
        this.scenarioRepository = scenarioRepository;
        this.scenarioService = scenarioService;
        this.shareService = shareService;
        this.userService = userService;
    }

    // ---------- 书架 ----------

    @Transactional
    public BookshelfEntity create(String userId, String name) {
        // 引用存在性（应用层校验第 8 条）
        userService.requireById(userId);

        BookshelfEntity shelf = new BookshelfEntity();
        shelf.setBookshelfId(UserService.newId());
        shelf.setShopId(userId);
        shelf.setBookshelfName(name);
        shelf.setStatus(ShelfStatuses.BOOKSHELF_ENABLED);
        LocalDateTime now = LocalDateTime.now();
        shelf.setCreatedAt(now);
        shelf.setUpdatedAt(now);
        return bookshelfRepository.save(shelf);
    }

    @Transactional(readOnly = true)
    public BookshelfEntity requireOwned(String bookshelfId, String userId) {
        BookshelfEntity shelf = bookshelfRepository.findById(bookshelfId)
                .orElseThrow(() -> new BizException(ErrorCode.BOOKSHELF_NOT_FOUND));
        if (!shelf.getShopId().equals(userId)) {
            throw new BizException(ErrorCode.NOT_OWNER);
        }
        return shelf;
    }

    @Transactional(readOnly = true)
    public List<BookshelfEntity> listMine(String userId) {
        return bookshelfRepository.findByShopIdOrderByCreatedAtAsc(userId);
    }

    @Transactional
    public BookshelfEntity rename(String bookshelfId, String userId, String name) {
        BookshelfEntity shelf = requireOwned(bookshelfId, userId);
        shelf.setBookshelfName(name);
        shelf.setUpdatedAt(LocalDateTime.now());
        return shelf;
    }

    /**
     * 启用 / 停用。
     *
     * ❓ **「停用」到底挡住什么，还没有口径** → **Q-58**（例如：停用的书架上还能不能上架？
     * 对玩家或别的店家还看不看得见？）。现在它**只是一个状态字段**，不产生任何副作用——
     * 刻意不发明规则。
     */
    @Transactional
    public BookshelfEntity setStatus(String bookshelfId, String userId, String status) {
        BookshelfEntity shelf = requireOwned(bookshelfId, userId);
        shelf.setStatus(status);
        shelf.setUpdatedAt(LocalDateTime.now());
        return shelf;
    }

    // ---------- 书架上的剧本 ----------

    /** 书架上的条目。剧本名一次批量取回，避免逐个查（N+1）。 */
    @Transactional(readOnly = true)
    public List<ShelfDtos.ShelfItemView> items(String bookshelfId, String userId) {
        requireOwned(bookshelfId, userId);
        List<BookshelfScenarioEntity> entries =
                shelfScenarioRepository.findByBookshelfIdOrderByCreatedAtAsc(bookshelfId);

        Map<String, String> names = scenarioRepository
                .findAllById(entries.stream().map(BookshelfScenarioEntity::getScenarioId).toList())
                .stream()
                .collect(Collectors.toMap(ScenarioEntity::getScenarioId, ScenarioEntity::getScenarioName));

        return entries.stream()
                .map(entry -> ShelfDtos.ShelfItemView.of(entry, names.get(entry.getScenarioId())))
                .toList();
    }

    @Transactional
    public ShelfDtos.ShelfItemView shelve(String bookshelfId, String userId, String scenarioId) {
        requireOwned(bookshelfId, userId);
        ScenarioEntity scenario = scenarioService.requireById(scenarioId);

        // ---- 应用层校验第 15 条：必须先「已发布」 ----
        if (!ContentStatuses.SCENARIO_PUBLISHED.equals(scenario.getStatus())) {
            throw new BizException(ErrorCode.SCENARIO_NOT_PUBLISHED);
        }
        // ---- 应用层校验第 3 条：自己创作的 ∪ 别人分享给他的 ----
        if (!shareService.canShelve(userId, scenario)) {
            throw new BizException(ErrorCode.SCENARIO_NOT_SHELVABLE);
        }

        LocalDateTime now = LocalDateTime.now();
        // upsert：唯一约束 (bookshelf_id, scenario_id) 决定了不能插新行
        BookshelfScenarioEntity entry = shelfScenarioRepository
                .findByBookshelfIdAndScenarioId(bookshelfId, scenarioId)
                .orElseGet(() -> {
                    BookshelfScenarioEntity created = new BookshelfScenarioEntity();
                    created.setBookshelfScenarioId(UserService.newId());
                    created.setBookshelfId(bookshelfId);
                    created.setScenarioId(scenarioId);
                    created.setCreatedAt(now);
                    return created;
                });
        entry.setStatus(ShelfStatuses.SHELF_SHELVED);
        entry.setUpdatedAt(now);

        return ShelfDtos.ShelfItemView.of(shelfScenarioRepository.save(entry), scenario.getScenarioName());
    }

    @Transactional
    public ShelfDtos.ShelfItemView delist(String bookshelfId, String userId, String scenarioId) {
        requireOwned(bookshelfId, userId);
        BookshelfScenarioEntity entry = shelfScenarioRepository
                .findByBookshelfIdAndScenarioId(bookshelfId, scenarioId)
                .orElseThrow(() -> new BizException(ErrorCode.SHELF_ENTRY_NOT_FOUND));

        entry.setStatus(ShelfStatuses.SHELF_UNSHELVED);
        entry.setUpdatedAt(LocalDateTime.now());

        return ShelfDtos.ShelfItemView.of(entry, scenarioService.requireById(scenarioId).getScenarioName());
    }

    // ---------- 可上架的剧本（校验第 3 条的可见形态）----------

    /**
     * 列出这个店家**可以上架**的剧本：自己创作的 ∪ 有效分享给他的。
     *
     * 这里顺带按**校验第 15 条**过滤掉了没发布的——列表里只给真能上架的东西，
     * 免得用户点一下才发现不行。（真正的拦截仍在 {@link #shelve}。）
     */
    @Transactional(readOnly = true)
    public List<ShelfDtos.ShelvableScenarioView> listShelvable(String shopId) {
        List<ShelfDtos.ShelvableScenarioView> result = new ArrayList<>();

        scenarioRepository.findByCreatorIdOrderByCreatedAtDesc(shopId).stream()
                .filter(s -> ContentStatuses.SCENARIO_PUBLISHED.equals(s.getStatus()))
                .forEach(s -> result.add(new ShelfDtos.ShelvableScenarioView(
                        s.getScenarioId(), s.getScenarioName(), s.getCreatorId(), "OWN")));

        for (ScenarioShareEntity share : shareService.listEffectiveSharedToMe(shopId)) {
            scenarioRepository.findById(share.getScenarioId())
                    .filter(s -> ContentStatuses.SCENARIO_PUBLISHED.equals(s.getStatus()))
                    .ifPresent(s -> result.add(new ShelfDtos.ShelvableScenarioView(
                            s.getScenarioId(), s.getScenarioName(), s.getCreatorId(), "SHARED")));
        }
        return result;
    }
}
