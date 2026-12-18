package com.flyfish.prd;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 地图格类型默认底图（D158 / 批次 134）的端到端判据。
 *
 * 保护三件事，缺一条前端就会看到碎图或错图：
 *
 * 1. **码值集合与顺序 = 字典 `MAP_CELL_TYPE`**：响应 `data` 的键按字典 `sortNo` 升序，
 *    九个码值与种子逐字一致（含 2026-12-18 追加的 SNOW 雪地）。这条防的是「Java 常量表与字典种子各改一半」——那种漂移下
 *    接口照常 200、图片照常 404，页面上只是少一格或错一格。
 * 2. **九个 URL 都能匿名读出真图**：连着白名单（`DefaultAssets.DEFAULT_FILE_NAMES`）与
 *    打包资源一起钉住。失败形态与其它默认图完全一样——`iconUrl` 对、库对、响应对，就是碎图。
 * 3. **端点匿名**：`<img src>` 带不上 `Authorization` 头（默认素材通用规则 §25 R6）。
 *
 * 为什么值只断言「非空白且以 `/api/assets/defaults/` 开头」而不是逐个写死 URL：
 * 文件名属于素材（换图不该让判据红），而「码值有没有漏、顺序对不对」由第 1 条盯住。
 */
class CellTypeImageFlowTest extends AbstractApiTest {

    /** 九个码值，顺序 = 字典 `MAP_CELL_TYPE` 的 sortNo 1..9（废止 FLOOR / WALL；第 9 个 SNOW 雪地）。 */
    private static final List<String> CELL_TYPES = List.of(
            "GRASS", "SOIL", "STONE", "WOOD", "SWAMP", "WATER", "RUINS", "OBSTACLE", "SNOW");

    /** 九张默认底图的文件名（白名单 + 打包资源是否齐全的兜底判据）。 */
    private static final List<String> CELL_TYPE_FILES = List.of(
            "cell-grass.png", "cell-soil.png", "cell-stone.png", "cell-wood.png",
            "cell-swamp.png", "cell-water.png", "cell-ruins.png", "cell-obstacle.png", "cell-snow.png");

    /**
     * 匿名 `GET /api/assets/defaults/cell-types` → 九个码值到 URL 的映射，顺序 = 字典 sortNo。
     *
     * 顺序用 `containsExactly` 的键序列断言，而不是「大小是 8」：前端要靠这个顺序渲染
     * 字典页与调色板，顺序漂了界面就跟着漂，而集合相同会让「大小是 8」蒙混过关。
     */
    @Test
    @SuppressWarnings("unchecked")
    void cellTypesMapIsAnonymousAndOrderedLikeTheDictionary() {
        ResponseEntity<Map> resp = get("/api/assets/defaults/cell-types", null);

        assertThat(resp.getStatusCode()).as("格类型底图清单必须匿名可读（%s）", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        // 刻意**不**走基座的 data()：它把 data 复制进 HashMap，键序会丢；
        // 这里要断言的恰恰是「顺序 = 字典 sortNo」，所以直接读响应体里那份 Jackson 的 LinkedHashMap。
        Map<String, Object> body = (Map<String, Object>) resp.getBody().get("data");
        assertThat(body).as("响应里应当有 data 映射").isNotNull();

        assertThat(body.keySet()).as("顺序 = 字典 MAP_CELL_TYPE 的 sortNo 升序")
                .containsExactlyElementsOf(CELL_TYPES);

        // 与**库里的字典**逐项对齐（唯一真源是 seeds/dict.json → schema.sql → T_DICT_ITEM）
        assertThat(jdbc.queryForList(
                "select item_code from public.t_dict_item "
                        + "where dict_type = 'MAP_CELL_TYPE' order by sort_no",
                String.class))
                .as("Java 常量表的码值与字典种子漂移了")
                .containsExactlyElementsOf(CELL_TYPES);

        for (Map.Entry<String, Object> entry : body.entrySet()) {
            String url = String.valueOf(entry.getValue());
            assertThat(url).as("%s 的默认底图 URL", entry.getKey())
                    .isNotBlank()
                    .startsWith("/api/assets/defaults/cell-")
                    .endsWith(".png");
        }
    }

    /**
     * 九张底图**匿名**可读、`image/png`、body 是真图。
     *
     * 走真实读路径而不是直接调 `DefaultAssets`：要证明的是「声明的 URL 真的能取到」，
     * 白名单漏加或资源没打包都只有这条路能抓到（`404`）。
     */
    @Test
    void allEightCellTypeImagesAreReadableAnonymouslyAsPng() {
        for (String fileName : CELL_TYPE_FILES) {
            ResponseEntity<byte[]> resp = getBinary("/api/assets/defaults/" + fileName, null);

            assertThat(resp.getStatusCode())
                    .as("格类型底图 %s 必须匿名可读（<img> 带不上 Authorization 头；"
                            + "404 = 白名单漏加或资源没打包）", fileName)
                    .isEqualTo(HttpStatus.OK);
            assertThat(resp.getHeaders().getContentType()).as("%s 必须是 PNG", fileName)
                    .isEqualTo(MediaType.IMAGE_PNG);
            assertThat(resp.getBody()).as("%s 的 body 必须是二进制字节", fileName).isNotNull();
            assertThat(resp.getBody().length).as("%s 返回了一张真正的图，不是占位空 body", fileName)
                    .isGreaterThan(1000);
        }
    }

    /**
     * 匿名读一个**二进制**端点。
     *
     * 不能复用基座的 `get`：它固定 `Accept: application/json`，拿图片会先撞
     * `HttpMediaTypeNotAcceptableException` → `406`（照 `DefaultIconFlowTest#getBinary` 的同一口径）。
     */
    private ResponseEntity<byte[]> getBinary(String url, String token) {
        RestClient.RequestHeadersSpec<?> spec = client.get().uri(url).accept(MediaType.ALL);
        if (token != null && !token.isBlank()) {
            spec.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        return spec.retrieve()
                .onStatus(status -> true, (request, response) -> {
                    // 与基座同口径：4xx/5xx 也要原样拿回来做断言
                })
                .toEntity(byte[].class);
    }
}
