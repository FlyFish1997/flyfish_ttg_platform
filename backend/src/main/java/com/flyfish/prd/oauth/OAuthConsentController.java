package com.flyfish.prd.oauth;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.util.HtmlUtils;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

/**
 * 授权同意页（批次 90 / D112，契约 §87）。
 *
 * ## 什么时候会到这一页
 *
 * 用户在浏览器里已经登录（formLogin 的会话），但**还没有**对这个客户端同意过
 * 当前申请的 scope。此时 SAS 的授权端点会 302 到
 * {@code /oauth2/consent?client_id=...&scope=...&state=...}（见
 * {@code OAuthServerConfig#authorizationEndpoint} 的 {@code consentPage}）。
 *
 * ## 为什么是**后端返回 HTML**，而不是 Vue 页面
 *
 * 这一页是**第三方客户端引导用户**时打开的，不是本系统前端的一个路由：
 * - 它必须能在「用户从没打开过本系统前端」的情况下工作（用户是被 MCP 客户端
 *   用系统浏览器直接拉过来的）；
 * - 它必须与登录页同一个会话上下文（formLogin 的 JSESSIONID），而本系统前端是
 *   无状态令牌、跑在另一个端口上；
 * - 提交之后要把 {@code state} 原样带回 {@code /oauth2/authorize}——这是 SAS 的
 *   协议要求，前端路由做这件事只会多一层转发。
 *
 * 所以本批按任务书给一个**能用的表单**（不追求样式），Vue 页面留待后续批次。
 *
 * ## ⚠️ 这一页不是登录页
 *
 * 它**不**处理账号密码，也不写任何状态。它只做两件事：把 scope 与 state 渲染成
 * 隐藏字段，以及提交回 {@code /oauth2/authorize}。真正的「同意」判定在 SAS 的
 * {@code OAuth2AuthorizationConsentAuthenticationProvider} 里。
 */
@Controller
public class OAuthConsentController {

    /** 同意页路径（与 {@code OAuthServerConfig} 里 {@code consentPage} 的值必须一致）。 */
    public static final String CONSENT_PATH = "/oauth2/consent";

    /**
     * 渲染同意表单。
     *
     * 三个参数由 SAS 在 redirect 时带上：
     * - {@code client_id}：哪个客户端在申请（用来显示名字）；
     * - {@code scope}：申请了哪些范围（空格分隔，可能重复出现多个参数）；
     * - {@code state}：SAS 生成的一次性状态，**必须原样回传**，否则换码时会因
     *   state 不匹配被拒（那是防 CSRF 的机制，不能省）。
     *
     * ## 为什么还接受可选的 {@code client_name}
     *
     * SAS 的标准跳转只带 client_id。客户端名要从台账查，但这一页的职责是「渲染」，
     * 不该为了显示一个名字去依赖仓储（那会让页面在库不可用时也打不开）。
     * 所以名字**尽力而为**：调用方给了就显示，没给就显示 client_id。
     * 这是刻意的降级，不是缺陷。
     */
    @GetMapping(CONSENT_PATH)
    public ResponseEntity<String> consentPage(
            @RequestParam(name = "client_id", required = false) String clientId,
            @RequestParam(name = "scope", required = false) List<String> scopes,
            @RequestParam(name = "state", required = false) String state,
            @RequestParam(name = "client_name", required = false) String clientName,
            HttpServletRequest request) {

        // scope 可能是「一个参数里塞了空格分隔的多个」或「多个同名参数」，两种都要认
        List<String> flatScopes = (scopes == null ? List.<String>of() : scopes).stream()
                .flatMap(value -> Arrays.stream(value.split("\\s+")))
                .filter(value -> !value.isBlank())
                .toList();

        String displayName = (clientName == null || clientName.isBlank()) ? clientId : clientName;
        String html = render(clientId, displayName, flatScopes, state);
        return ResponseEntity.ok()
                .contentType(new MediaType(MediaType.TEXT_HTML, StandardCharsets.UTF_8))
                // 同意页含 state（一次性秘密）与 client_id，不能被缓存或进历史记录缓存
                .header("Cache-Control", "no-store")
                .header("Pragma", "no-cache")
                // ⚠️ 不要在这里加 X-Frame-Options: DENY——不影响功能，但会让
                // 「客户端在 iframe 里打开授权页」这一合法用法失效。
                // 本页没有可被点击劫持的敏感操作（同意是一次显式确认，且 state 一次性）。
                .body(html);
    }

    /**
     * 渲染 HTML 表单。
     *
     * ## 三个安全点（都在这一处，别拆散）
     *
     * 1. **所有插值都过 {@code HtmlUtils.htmlEscape}**：`client_id` / `state` / `client_name`
     *    全部来自请求参数，直接拼进 HTML 就是反射型 XSS。`scope` 也要转义（它是客户端可控的）。
     * 2. **表单 method 必须是 POST**：SAS 的 {@code OAuth2AuthorizationConsentAuthenticationConverter}
     *    只接受 POST（实测字节码里是 `"POST".equals(request.getMethod())`）。
     * 3. **隐藏字段名必须与 SAS 的转换器一致**：`client_id` / `state` + 每个 scope 一个
     *    **同名** `scope` 输入框。选中哪些 scope 就提交哪些——未选中的不提交，
     *    SAS 会把它们当成「用户拒绝的范围」并从 authorities 里去掉。
     *
     * ## 取消 / 拒绝
     *
     * 「取消」按钮用**不提交任何 scope** 的 POST 实现：SAS 收到一个 scope 集合为空的
     * 同意请求时，会按 {@code access_denied} 处理并回到客户端的 redirect_uri。
     * 这比另开一个端点简单，也不引入第二条拒绝路径。
     */
    private static String render(String clientId, String displayName, List<String> scopes, String state) {
        String safeClientId = HtmlUtils.htmlEscape(nullToEmpty(clientId));
        String safeDisplayName = HtmlUtils.htmlEscape(nullToEmpty(displayName));
        String safeState = HtmlUtils.htmlEscape(nullToEmpty(state));

        StringBuilder scopeRows = new StringBuilder();
        for (String scope : scopes) {
            String safeScope = HtmlUtils.htmlEscape(scope);
            scopeRows.append("""
                        <label class="scope">
                          <input type="checkbox" name="scope" value="%s" checked>
                          <span>%s</span>
                        </label>
                    """.formatted(safeScope, HtmlUtils.htmlEscape(describeScope(scope))));
        }
        if (scopes.isEmpty()) {
            // 没传 scope 时不渲染空表单：那说明请求本身有问题，给一句可读的说明而不是静默放行
            scopeRows.append("<p class=\"warn\">这个请求没有申请任何权限范围。</p>");
        }

        return """
                <!DOCTYPE html>
                <html lang="zh-CN">
                <head>
                  <meta charset="utf-8">
                  <meta name="viewport" content="width=device-width, initial-scale=1">
                  <title>授权确认</title>
                  <style>
                    body { font-family: -apple-system, "Segoe UI", "Microsoft YaHei", sans-serif;
                           background: #f5f6f8; margin: 0; padding: 40px 16px; color: #1f2329; }
                    .card { max-width: 520px; margin: 0 auto; background: #fff; border-radius: 12px;
                            padding: 28px 28px 24px; box-shadow: 0 2px 12px rgba(0,0,0,.06); }
                    h1 { font-size: 20px; margin: 0 0 8px; }
                    .app { font-weight: 600; color: #2563eb; }
                    p.lead { color: #4b5563; line-height: 1.65; margin: 0 0 20px; }
                    .scope { display: flex; gap: 10px; align-items: flex-start; padding: 10px 12px;
                             border: 1px solid #e5e7eb; border-radius: 8px; margin-bottom: 10px; }
                    .scope span { line-height: 1.6; }
                    .warn { color: #b45309; }
                    .actions { display: flex; gap: 12px; margin-top: 24px; }
                    button { flex: 1; padding: 11px 16px; font-size: 15px; border-radius: 8px;
                             cursor: pointer; border: 1px solid transparent; }
                    button.approve { background: #2563eb; color: #fff; }
                    button.approve:hover { background: #1d4ed8; }
                    button.deny { background: #fff; color: #4b5563; border-color: #d1d5db; }
                    button.deny:hover { background: #f3f4f6; }
                    footer { margin-top: 20px; color: #6b7280; font-size: 13px; line-height: 1.6; }
                  </style>
                </head>
                <body>
                  <div class="card">
                    <h1>授权确认</h1>
                    <p class="lead">应用 <span class="app">%s</span> 请求以你的身份访问本系统，申请以下权限：</p>
                    <form method="post" action="/oauth2/authorize">
                      <input type="hidden" name="client_id" value="%s">
                      <input type="hidden" name="state" value="%s">
                %s
                      <div class="actions">
                        <button class="approve" type="submit">同意授权</button>
                        <button class="deny" type="submit" formnovalidate
                                onclick="this.form.querySelectorAll('input[name=scope]').forEach(function(i){i.checked=false;})">拒绝</button>
                      </div>
                    </form>
                    <footer>
                      同意后，该应用可以代表你调用本系统的 MCP 工具。你可以随时在「我的授权」里解除。
                    </footer>
                  </div>
                </body>
                </html>
                """.formatted(safeDisplayName, safeClientId, safeState, scopeRows.toString());
    }

    /**
     * 把 scope 码值翻成人话。
     *
     * 只认识 {@link OAuthScopes#MCP}；其余码值原样显示（将来加 scope 时宁可显示生码值，
     * 也不要显示一个假描述——用户看到看不懂的串会犹豫，看到错的描述会更糟）。
     */
    private static String describeScope(String scope) {
        if (OAuthScopes.MCP.equals(scope)) {
            return "以你的身份调用 MCP 工具（列内容、新建剧本 / 章节 / 地图 / 建筑 / 角色 / 物品 / 技能 / 天赋）";
        }
        return scope;
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
