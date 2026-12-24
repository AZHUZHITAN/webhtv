package com.fongmi.android.tv.server;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * 局域网页面（首页「推送」入口 {@code /} 与增强功能管理页 {@code /m}）搜索链路契约。
 *
 * <p>两页原先都把搜索发往 {@code /action} 与 {@code /manage/action}，明文 HTTP 下会被
 * {@link LanTlsPolicy#rejectPlaintext(String)} 拒绝，表现为「点了没反应」。
 * 现在统一走只读的 {@code /api/search}，输入回车与点击按钮都必须能触发并展示结果，
 * 点击结果条目经受限的 {@code /api/detail} 在设备上打开详情页（与 App 内点击搜索结果一致）。
 */
public class WebSearchWiringTest {

    @Test
    public void homePageSearchTriggersOnClickAndEnter() throws Exception {
        String html = read("main", "assets", "index.html");
        assertTrue(html.contains("onclick=\"search()\""));
        assertTrue(html.contains("id=\"keyword\""));
        assertTrue(html.contains("id=\"searchHint\""));
        assertTrue(html.contains("id=\"searchResult\""));

        String js = read("main", "assets", "js", "script.js");
        assertTrue(js.contains("function search()"));
        assertTrue(js.contains("url: '/api/search', type: 'post', data: { word }"));
        assertTrue(js.contains("$('#keyword').on('keydown', function (e) { if (e.key === 'Enter') { this.blur(); search(); } });"));
        // jQuery 对象没有 classList，误用会在发出请求前抛 TypeError，页面永远停在「搜尋中…」。
        assertFalse(js.contains("$('#searchHint').classList.toggle"));
        assertTrue(js.contains("$('#searchHint').text(text).toggleClass('loading', !!loading);"));
    }

    @Test
    public void managePageSearchTriggersOnClickAndEnter() throws Exception {
        String html = read("main", "assets", "manage.html");
        assertTrue(html.contains("id=\"remoteKeyword\""));
        assertTrue(html.contains("onclick=\"remoteSearch()\""));
        assertTrue(html.contains("id=\"searchHint\""));
        assertTrue(html.contains("id=\"searchResult\""));

        String js = read("main", "assets", "js", "manage.js");
        assertTrue(js.contains("function remoteSearch()"));
        assertTrue(js.contains("searchLocal(word);"));
        assertTrue(js.contains("url: '/api/search', type: 'post', data: { word }"));
        assertTrue(js.contains("$('#remoteKeyword').on('keydown', function (e) { if (e.key === 'Enter') { this.blur(); remoteSearch(); } });"));
        assertFalse(js.contains("classList.toggle"));
    }

    @Test
    public void bothPagesOpenDetailOnResultClick() throws Exception {
        for (String js : new String[]{
                read("main", "assets", "js", "script.js"),
                read("main", "assets", "js", "manage.js")}) {
            assertTrue(js.contains("function openSearchResult(el)"));
            assertTrue(js.contains("url: '/api/detail'"));
            assertTrue(js.contains("onclick=\"openSearchResult(this)\""));
            assertTrue(js.contains("data-token=\"${escHtml(item.token || '')}\""));
            assertTrue(js.contains("data-name=\"${escHtml(item.vod_name || '')}\""));
            assertFalse(js.contains("/api/play"));
        }
    }

    @Test
    public void plaintextGatewayRoutesSearchAndSignedDetail() throws Exception {
        String nano = read("main", "java", "com", "fongmi", "android", "tv", "server", "Nano.java");
        assertTrue(nano.contains("process.add(new WebSearch());"));
        assertTrue(nano.contains("if (session.getMethod() == Method.POST && shouldParseBody(url)) parse(session, files);"));

        String policy = read("main", "java", "com", "fongmi", "android", "tv", "server", "LanTlsPolicy.java");
        assertTrue(policy.contains("rejectPlaintext(String path)"));
        assertFalse(policy.contains("\"/api/search\""));
        assertFalse(policy.contains("\"/api/detail\""));

        String search = read("main", "java", "com", "fongmi", "android", "tv", "server", "process", "WebSearch.java");
        assertTrue(search.contains("PATH = \"/api/search\""));
        assertTrue(search.contains("DETAIL_PATH = \"/api/detail\""));
        assertTrue(search.contains("get(\"word\")"));
        assertTrue(search.contains("out.add(\"list\", list)"));
        assertTrue(search.contains("item.addProperty(\"vod_id\", id)"));
        assertTrue(search.contains("item.addProperty(\"site_key\", siteKey)"));
        assertTrue(search.contains("item.addProperty(\"token\", signToken(id, siteKey))"));
        assertTrue(search.contains("if (id.isEmpty() || siteKey.isEmpty() || !verifyToken(id, siteKey, token))"));
        assertTrue(search.contains("ServerEvent.detail(siteKey, id, name)"));
        assertFalse(search.contains("ServerEvent.push"));
        assertFalse(search.contains("/api/play"));
    }

    @Test
    public void searchCoversAllSitesLikeTheInAppSearch() throws Exception {
        String search = read("main", "java", "com", "fongmi", "android", "tv", "server", "process", "WebSearch.java");
        // 旧实现只取前 8 个站源、最多 60 条结果、4 线程、15 秒总超时，网页结果明显少于 App 内。
        assertFalse(search.contains("MAX_SITES"));
        assertFalse(search.contains("MAX_RESULTS"));
        assertTrue(search.contains("for (Site site : VodConfig.get().getSites())"));
        assertTrue(search.contains("Task.newSearchExecutor(Setting.getSearchThread())"));
        assertTrue(search.contains("Trans.t2s(word)"));
        assertTrue(search.contains("Constant.TIMEOUT_SEARCH"));
        assertTrue(search.contains("ExecutorCompletionService"));

        for (String js : new String[]{
                read("main", "assets", "js", "script.js"),
                read("main", "assets", "js", "manage.js")}) {
            assertTrue(js.contains("url: '/api/search', type: 'post', data: { word }, timeout: 45000, cache: false"));
        }
    }

    @Test
    public void detailEventOpensPlayerDetailOnBothFlavors() throws Exception {
        String event = read("main", "java", "com", "fongmi", "android", "tv", "event", "ServerEvent.java");
        assertTrue(event.contains("DETAIL"));
        assertTrue(event.contains("public static void detail(String siteKey, String vodId, String name)"));

        for (String path : new String[]{
                "leanback/java/com/fongmi/android/tv/ui/activity/HomeActivity.java",
                "mobile/java/com/fongmi/android/tv/ui/activity/HomeActivity.java"}) {
            String home = read(path.split("/"));
            assertTrue(home.contains("ServerEvent.Type.DETAIL") || home.contains("case DETAIL:"));
            assertTrue(home.contains("VideoActivity.start(this, event.text(), event.name(), event.extra())"));
        }
    }

    @Test
    public void searchStreamsResultsAsEachSiteCompletes() throws Exception {
        String search = read("main", "java", "com", "fongmi", "android", "tv", "server", "process", "WebSearch.java");
        assertTrue(search.contains("\"1\".equals(params.get(\"stream\"))"));
        assertTrue(search.contains("newChunkedResponse(Response.Status.OK, \"application/x-ndjson; charset=utf-8\", input)"));
        assertTrue(search.contains("event.addProperty(\"type\", \"batch\")"));
        assertTrue(search.contains("done.addProperty(\"type\", \"done\")"));

        for (String js : new String[]{
                read("main", "assets", "js", "script.js"),
                read("main", "assets", "js", "manage.js")}) {
            assertTrue(js.contains("function streamSearch(word, onBatch, onDone, onFail)"));
            assertTrue(js.contains("new URLSearchParams({ word: word, stream: '1' })"));
            assertTrue(js.contains("resp.body.getReader()"));
            assertTrue(js.contains("function appendSearchItems(list)"));
        }
    }

    @Test
    public void homeSettingSupportsLocalLineFileAndSearchSpinner() throws Exception {
        String html = read("main", "assets", "index.html");
        assertTrue(html.contains("data-i18n=\"本地文件\""));
        assertTrue(html.contains("chooseSettingLocalFile()"));
        assertTrue(html.contains("id=\"deviceFilePicker\""));
        assertTrue(html.contains("id=\"loadingToast\""));
        assertTrue(html.contains("js/i18n.js"));

        String js = read("main", "assets", "js", "script.js");
        assertTrue(js.contains("function chooseSettingLocalFile()"));
        assertTrue(js.contains("function listPickerFiles(path)"));
        assertTrue(js.contains("function confirmDeviceFilePicker()"));
        assertTrue(js.contains("$('#setting_text').val('file://' + path)"));
        assertTrue(js.contains("$('#loadingToast').show();"));

        String css = read("main", "assets", "css", "ui.css");
        assertTrue(css.contains(".picker-dialog"));
        assertTrue(css.contains(".search-hint.loading::after"));

        String i18n = read("main", "assets", "js", "i18n.js");
        assertTrue(i18n.contains("'zh-Hans':"));
        assertTrue(i18n.contains("'zh-Hant':"));
        assertTrue(i18n.contains("'en':"));
    }

    private static String read(String... parts) throws Exception {
        Path path = Path.of("src");
        for (String part : parts) path = path.resolve(part);
        if (Files.exists(path)) return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
        path = Path.of("app", "src");
        for (String part : parts) path = path.resolve(part);
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
    }
}
