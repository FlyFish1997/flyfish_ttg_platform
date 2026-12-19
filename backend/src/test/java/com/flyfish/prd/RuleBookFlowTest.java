package com.flyfish.prd;

import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 业务规则书：目录 → 章节正文 → 模糊查询（只读，内置正文启动时入库）。
 *
 * 判据全部从目录动态取样本，不依赖某一章的具体措辞（正文会随规则整理更新），
 * 但会校验「书是真实成册的」：至少 8 卷、每卷有章、每章正文非空。
 */
class RuleBookFlowTest extends AbstractApiTest {

    @Test
    void tocIsBookShapedAndCarriesNoChapterContent() {
        String token = createShopAndLogin("rb-toc-" + suffix);
        ResponseEntity<Map> resp = get("/api/rule-book/toc", token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> toc = data(resp);
        assertThat(toc.get("ruleBookId")).isEqualTo("RB-0001");
        assertThat(toc.get("bookName")).isEqualTo("业务规则书");
        assertThat((String) toc.get("bookDesc")).isNotBlank();
        assertThat((String) toc.get("edition")).isNotBlank();
        List<Map<String, Object>> volumes = list(toc.get("volumes"));
        assertThat(volumes).as("规则手册至少 8 卷").hasSizeGreaterThanOrEqualTo(8);

        int counted = 0;
        int firstVolume = 0;
        for (Map<String, Object> volume : volumes) {
            assertThat((String) volume.get("ruleChapterId")).isNotBlank();
            assertThat((String) volume.get("chapterNo")).isNotBlank();
            assertThat((String) volume.get("title")).isNotBlank();
            assertThat(volume).as("目录行不带正文").doesNotContainKeys("content", "chapterContent");
            List<Map<String, Object>> chapters = list(volume.get("chapters"));
            assertThat(chapters).as("每一卷必须有章").isNotEmpty();
            for (Map<String, Object> chapter : chapters) {
                assertThat((String) chapter.get("ruleChapterId")).isNotBlank();
                assertThat((String) chapter.get("chapterNo")).isNotBlank();
                assertThat((String) chapter.get("title")).isNotBlank();
                assertThat(chapter).as("目录里的章不带正文").doesNotContainKeys("content", "chapterContent");
                counted++;
            }
            firstVolume++;
        }
        assertThat(firstVolume).isGreaterThanOrEqualTo(8);
        assertThat(((Number) toc.get("chapterCount")).intValue()).as("chapterCount 等于目录章数").isEqualTo(counted);
        assertThat(counted).as("章数应当成册").isGreaterThanOrEqualTo(25);

        // 第一章就是「名词解释」（用户要求规则书包含名词解释章节）
        Map<String, Object> volume1 = volumes.get(0);
        assertThat((String) volume1.get("title")).isEqualTo("总则");
        Map<String, Object> chapter1 = list(volume1.get("chapters")).get(0);
        assertThat((String) chapter1.get("title")).isEqualTo("名词解释");
    }

    @Test
    void chapterDetailReturnsContentAndUnknownOrVolumeIdIs40434() {
        String token = createShopAndLogin("rb-read-" + suffix);
        Map<String, Object> toc = data(get("/api/rule-book/toc", token));
        Map<String, Object> volume = list(toc.get("volumes")).get(0);
        Map<String, Object> chapterToc = list(volume.get("chapters")).get(0);
        String chapterId = (String) chapterToc.get("ruleChapterId");
        String volumeId = (String) volume.get("ruleChapterId");

        ResponseEntity<Map> resp = get("/api/rule-book/chapters/" + chapterId, token);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> chapter = data(resp);
        assertThat(chapter.get("ruleChapterId")).isEqualTo(chapterId);
        assertThat(chapter.get("ruleBookId")).isEqualTo("RB-0001");
        assertThat(chapter.get("title")).isEqualTo("名词解释");
        assertThat(chapter.get("chapterNo")).isEqualTo(chapterToc.get("chapterNo"));
        assertThat(chapter.get("volumeId")).isEqualTo(volumeId);
        assertThat(chapter.get("volumeTitle")).isEqualTo("总则");
        assertThat((String) chapter.get("content")).as("名词解释正文必须已入库").contains("剧本");

        ResponseEntity<Map> asVolume = get("/api/rule-book/chapters/" + volumeId, token);
        assertThat(asVolume.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(asVolume.getBody().get("code")).isEqualTo(40434);

        ResponseEntity<Map> missing = get("/api/rule-book/chapters/RB-NO-SUCH", token);
        assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(missing.getBody().get("code")).isEqualTo(40434);
    }

    @Test
    void fuzzySearchFindsTitleSubstringAndContentSubstringAndMultiTermsAreAnd() {
        String token = createShopAndLogin("rb-search-" + suffix);
        List<String[]> chapters = allChaptersWithContent(token);
        assertThat(chapters).isNotEmpty();

        // 1) 标题的任意子串（模糊，不要求全词相等）
        String[] first = chapters.get(0);
        String title = first[2];
        String titleTerm = title.substring(0, Math.min(2, title.length()));
        Map<String, Object> titleHitResult = search(token, titleTerm);
        List<Map<String, Object>> titleHits = list(titleHitResult.get("hits"));
        assertThat(titleHitResult.get("keyword")).isEqualTo(titleTerm);
        assertThat(strings(titleHitResult.get("terms"))).containsExactly(titleTerm);
        assertThat(titleHits).anyMatch(h -> first[0].equals(h.get("ruleChapterId"))
                && Boolean.TRUE.equals(h.get("matchedInTitle"))
                && ((String) h.get("snippet")).length() > 0
                && "总则".equals(h.get("volumeTitle")));

        // 2) 正文中的子串命中（取正文里真实出现的一段，不靠猜关键词）
        String body = first[3];
        String contentTerm = findCjkPairOrAsciiWord(body);
        assertThat(contentTerm).as("章节正文里应能取到可检索的词").isNotNull();
        Map<String, Object> contentHitResult = search(token, contentTerm);
        assertThat(list(contentHitResult.get("hits"))).anyMatch(h -> first[0].equals(h.get("ruleChapterId")));
        assertThat((String) contentHitResult.get("keyword")).isEqualTo(contentTerm);

        // 3) 多个关键词是 AND：标题词 + 正文词；再加一个不存在的词就查不到
        Map<String, Object> andResult = search(token, titleTerm + " " + contentTerm);
        assertThat(strings(andResult.get("terms"))).containsExactly(titleTerm, contentTerm);
        assertThat(list(andResult.get("hits"))).anyMatch(h -> first[0].equals(h.get("ruleChapterId")));
        Map<String, Object> noneResult = search(token, titleTerm + " " + contentTerm + " zzq不存在的词");
        assertThat(((Number) noneResult.get("total")).intValue()).isZero();
        assertThat(list(noneResult.get("hits"))).isEmpty();

        // 4) 大小写不敏感：正文里真实出现的英文词用小写查也能命中
        String[] asciiOwner = null;
        String asciiWord = null;
        for (String[] c : chapters) {
            Matcher m = Pattern.compile("[A-Za-z]{2,}").matcher(c[3] + " " + c[2]);
            if (m.find()) {
                asciiOwner = c;
                asciiWord = m.group();
                break;
            }
        }
        assertThat(asciiWord).as("手册正文包含英文术语（如 AI）").isNotNull();
        final String expectedId = asciiOwner[0];
        final String asciiTerm = asciiWord;
        Map<String, Object> lowerResult = search(token, asciiTerm.toLowerCase());
        assertThat(list(lowerResult.get("hits"))).anyMatch(h -> expectedId.equals(h.get("ruleChapterId")));
    }

    @Test
    void searchBlankIsEmptyAndOverlongKeywordIsRejected() {
        String token = createShopAndLogin("rb-search-edge-" + suffix);

        ResponseEntity<Map> noParam = get("/api/rule-book/search", token);
        assertThat(noParam.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(((Number) data(noParam).get("total")).intValue()).isZero();
        assertThat(list(data(noParam).get("hits"))).isEmpty();

        ResponseEntity<Map> blank = get("/api/rule-book/search?q=" + enc("   "), token);
        assertThat(blank.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(((Number) data(blank).get("total")).intValue()).isZero();

        ResponseEntity<Map> tooLong = get("/api/rule-book/search?q=" + enc("a".repeat(101)), token);
        assertThat(tooLong.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(tooLong.getBody().get("code")).isEqualTo(40000);
    }

    @Test
    void playerCannotReadRuleBook() {
        String playerToken = createUserAndLogin("rb-player-" + suffix, Roles.PLAYER);

        ResponseEntity<Map> toc = get("/api/rule-book/toc", playerToken);
        assertThat(toc.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(toc.getBody().get("code")).isEqualTo(40300);

        ResponseEntity<Map> search = get("/api/rule-book/search?q=" + enc("名词"), playerToken);
        assertThat(search.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(search.getBody().get("code")).isEqualTo(40300);

        ResponseEntity<Map> chapter = get("/api/rule-book/chapters/RB-01-01", playerToken);
        assertThat(chapter.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(chapter.getBody().get("code")).isEqualTo(40300);
    }

    // ---------- helpers ----------

    private Map<String, Object> search(String token, String q) {
        // RestClient 的 uri(String) 会自己编码非 ASCII 字符与空格；这里传原文，不能再预先百分号编码（会被二次编码）。
        ResponseEntity<Map> resp = get("/api/rule-book/search?q=" + q, token);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    /** 遍历目录取回每章的正文，返回 [id, title, content]（按目录顺序）；章节多时只取前 12 章找样本。 */
    private List<String[]> allChaptersWithContent(String token) {
        Map<String, Object> toc = data(get("/api/rule-book/toc", token));
        List<String[]> out = new ArrayList<>();
        int fetched = 0;
        for (Map<String, Object> volume : list(toc.get("volumes"))) {
            for (Map<String, Object> c : list(volume.get("chapters"))) {
                if (fetched >= 12) {
                    return out;
                }
                String id = (String) c.get("ruleChapterId");
                Map<String, Object> detail = data(get("/api/rule-book/chapters/" + id, token));
                String content = (String) detail.get("content");
                assertThat(content).as("章「%s」正文非空", c.get("title")).isNotBlank();
                assertThat(content.length()).as("章正文不超过列宽").isLessThanOrEqualTo(20000);
                out.add(new String[] {id, (String) detail.get("chapterNo"), (String) detail.get("title"), content});
                fetched++;
            }
        }
        return out;
    }

    private static String findCjkPairOrAsciiWord(String content) {
        Matcher cjk = Pattern.compile("[\\u4e00-\\u9fff]{2,}").matcher(content);
        if (cjk.find()) {
            return cjk.group();
        }
        Matcher ascii = Pattern.compile("[A-Za-z]{2,}").matcher(content);
        return ascii.find() ? ascii.group() : null;
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Object o) {
        return o == null ? List.of() : (List<Map<String, Object>>) o;
    }

    @SuppressWarnings("unchecked")
    private static List<String> strings(Object o) {
        return o == null ? List.of() : (List<String>) o;
    }
}
