package com.flyfish.prd.shelf;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.security.CurrentUser;
import com.flyfish.prd.security.Roles;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 书架与上架。
 *
 * 写接口一律要求**店家或管理员**（书架是店家的东西）。
 * 归属判定在服务层：不是自己的书架一律 40302，与「不是店家」40300 分开。
 *
 * **书架的可见性目前是「只有店主自己」**——它还没有对外可见的口径（见 Q-58）。
 */
@RestController
@RequestMapping("/api")
public class BookshelfController {

    private final BookshelfService bookshelfService;

    public BookshelfController(BookshelfService bookshelfService) {
        this.bookshelfService = bookshelfService;
    }

    // ---------- 书架 ----------

    @PostMapping("/bookshelves")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<ShelfDtos.BookshelfView> create(
            @Valid @RequestBody ShelfDtos.CreateBookshelfRequest request) {
        return ApiResponse.ok(ShelfDtos.BookshelfView.of(
                bookshelfService.create(CurrentUser.id(), request.bookshelfName())));
    }

    @GetMapping("/bookshelves/mine")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<List<ShelfDtos.BookshelfView>> mine() {
        return ApiResponse.ok(bookshelfService.listMine(CurrentUser.id()).stream()
                .map(ShelfDtos.BookshelfView::of)
                .toList());
    }

    @GetMapping("/bookshelves/{bookshelfId}")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<ShelfDtos.BookshelfDetailView> detail(@PathVariable String bookshelfId) {
        return ApiResponse.ok(new ShelfDtos.BookshelfDetailView(
                ShelfDtos.BookshelfView.of(bookshelfService.requireOwned(bookshelfId, CurrentUser.id())),
                bookshelfService.items(bookshelfId, CurrentUser.id())));
    }

    @PutMapping("/bookshelves/{bookshelfId}")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<ShelfDtos.BookshelfView> rename(
            @PathVariable String bookshelfId,
            @Valid @RequestBody ShelfDtos.UpdateBookshelfRequest request) {
        return ApiResponse.ok(ShelfDtos.BookshelfView.of(
                bookshelfService.rename(bookshelfId, CurrentUser.id(), request.bookshelfName())));
    }

    @PostMapping("/bookshelves/{bookshelfId}/enable")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<ShelfDtos.BookshelfView> enable(@PathVariable String bookshelfId) {
        return ApiResponse.ok(ShelfDtos.BookshelfView.of(bookshelfService.setStatus(
                bookshelfId, CurrentUser.id(), ShelfStatuses.BOOKSHELF_ENABLED)));
    }

    @PostMapping("/bookshelves/{bookshelfId}/disable")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<ShelfDtos.BookshelfView> disable(@PathVariable String bookshelfId) {
        return ApiResponse.ok(ShelfDtos.BookshelfView.of(bookshelfService.setStatus(
                bookshelfId, CurrentUser.id(), ShelfStatuses.BOOKSHELF_DISABLED)));
    }

    // ---------- 上架 / 下架 ----------

    /** 上架。要求：剧本**已发布**（校验 15）+ 属于「自己创作的 ∪ 别人分享给他的」（校验 3）。 */
    @PostMapping("/bookshelves/{bookshelfId}/scenarios")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<ShelfDtos.ShelfItemView> shelve(
            @PathVariable String bookshelfId,
            @Valid @RequestBody ShelfDtos.ShelveRequest request) {
        return ApiResponse.ok(bookshelfService.shelve(bookshelfId, CurrentUser.id(), request.scenarioId()));
    }

    @PostMapping("/bookshelves/{bookshelfId}/scenarios/{scenarioId}/delist")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<ShelfDtos.ShelfItemView> delist(@PathVariable String bookshelfId,
                                                       @PathVariable String scenarioId) {
        return ApiResponse.ok(bookshelfService.delist(bookshelfId, CurrentUser.id(), scenarioId));
    }

    // ---------- 可上架的剧本 ----------

    /**
     * 我能上架的剧本：**自己创作的 ∪ 别人分享给我的**（应用层校验第 3 条）。
     *
     * 挂在 `/api/shelvable-scenarios` 而不是 `/api/bookshelves/...`：它回答的是
     * 「我能上架什么」，与某个具体书架无关。
     */
    @GetMapping("/shelvable-scenarios")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<List<ShelfDtos.ShelvableScenarioView>> shelvable() {
        return ApiResponse.ok(bookshelfService.listShelvable(CurrentUser.id()));
    }
}
