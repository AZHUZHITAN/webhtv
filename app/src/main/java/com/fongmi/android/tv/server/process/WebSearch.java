package com.fongmi.android.tv.server.process;

import android.text.TextUtils;

import com.fongmi.android.tv.Constant;
import com.fongmi.android.tv.api.SiteApi;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.event.ServerEvent;
import com.fongmi.android.tv.server.impl.Process;
import com.fongmi.android.tv.setting.Setting;
import com.fongmi.android.tv.utils.Task;
import com.github.catvod.crawler.SpiderDebug;
import com.github.catvod.utils.Trans;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import fi.iki.elonen.NanoHTTPD;
import fi.iki.elonen.NanoHTTPD.IHTTPSession;
import fi.iki.elonen.NanoHTTPD.Response;

/**
 * 局域网页面的只读搜索网关（{@code /api/search}）与详情页入口（{@code /api/detail}）。
 *
 * <p>首页「推送」入口打开的页面（{@code /}）与管理页（{@code /m}）都带搜索框，但它们原先
 * 把搜索请求发给 {@code /action} 与 {@code /manage/action}——这两个路径在明文 HTTP 下被
 * {@code LanTlsPolicy.rejectPlaintext} 直接拒绝，页面表现为「点了没反应」。
 *
 * <p>{@link #PATH} 是一条**只读**通道：只接受关键词，只跑站源搜索并回结果，不触发播放、
 * 不写配置、不落盘、不改设备状态，暴露面与既有的明文只读网关 {@code /vod/api} 同级。
 *
 * <p>搜索结果点击走 {@link #DETAIL_PATH}：只接受 {@link #PATH} 当场签发、10 分钟内有效的
 * 条目令牌（绑定 vod id 与站源 key），然后像 App 内点击搜索结果一样在设备上打开详情页，
 * 不直接推送播放地址——选集与线路仍由用户在设备上决定。
 */
public class WebSearch implements Process {

    static final String PATH = "/api/search";
    /** 搜索结果点击打开详情：只接受 {@link #PATH} 签出过的 token 与对应条目。 */
    static final String DETAIL_PATH = "/api/detail";
    /** 与 App 内搜索一致：全部可搜索站源、同样的并发度与单次搜索超时，不再截断站点与条数。 */
    private static final long TIMEOUT_MS = Constant.TIMEOUT_SEARCH;
    private static final long TOKEN_TTL_MS = TimeUnit.MINUTES.toMillis(10);
    private static final int MAX_NAME_LENGTH = 120;
    private static final byte[] SIGN_KEY = new byte[32];

    static {
        new SecureRandom().nextBytes(SIGN_KEY);
    }

    @Override
    public boolean isRequest(IHTTPSession session, String url) {
        return PATH.equals(url) || DETAIL_PATH.equals(url);
    }

    @Override
    public Response doResponse(IHTTPSession session, String url, java.util.Map<String, String> files) {
        if (DETAIL_PATH.equals(url)) return openDetail(session);
        String word = session.getParms() == null ? "" : session.getParms().get("word");
        if (TextUtils.isEmpty(word)) word = session.getParms() == null ? "" : session.getParms().get("wd");
        word = word == null ? "" : word.trim();
        if (word.isEmpty()) return json(error("请输入搜索关键词"));
        try {
            return json(search(word));
        } catch (Exception e) {
            SpiderDebug.log("web-search", "failed error=%s", e.getMessage());
            return json(error("搜索失败：" + e.getMessage()));
        }
    }

    /**
     * 在设备上打开某条搜索结果的详情页。
     *
     * <p>明文 HTTP 下 {@code /action} 与 {@code /manage/action} 受 {@code LanTlsPolicy} 保护，
     * 页面无法直接调受控动作；这里只放行由本服务 {@link #PATH} 签发、10 分钟内有效的条目令牌，
     * 且只带站源与条目 id，不开放任意 URL 推送，暴露面限于刚才搜索出来的条目。
     */
    private Response openDetail(IHTTPSession session) {
        Map<String, String> params = session.getParms() == null ? Map.of() : session.getParms();
        String id = value(params.get("vod_id"));
        String siteKey = value(params.get("site_key"));
        String token = value(params.get("token"));
        if (id.isEmpty() || siteKey.isEmpty() || !verifyToken(id, siteKey, token)) {
            return json(error("搜索结果已失效，请重新搜索"));
        }
        String name = value(params.get("vod_name"));
        if (name.length() > MAX_NAME_LENGTH) name = name.substring(0, MAX_NAME_LENGTH);
        ServerEvent.detail(siteKey, id, name);
        SpiderDebug.log("web-detail", "open site=%s id=%s name=%s", siteKey, id, name);
        return json(ok("已在设备上打开详情"));
    }

    private static String value(String text) {
        return text == null ? "" : text.trim();
    }

    private static String signToken(String id, String siteKey) {
        long expiry = System.currentTimeMillis() + TOKEN_TTL_MS;
        String payload = expiry + "|" + id + "|" + siteKey;
        return expiry + "." + hmac(payload);
    }

    private static boolean verifyToken(String id, String siteKey, String token) {
        int dot = token == null ? -1 : token.indexOf('.');
        if (dot <= 0) return false;
        try {
            long expiry = Long.parseLong(token.substring(0, dot));
            long now = System.currentTimeMillis();
            if (expiry < now || expiry > now + TOKEN_TTL_MS) return false;
            String payload = expiry + "|" + id + "|" + siteKey;
            return MessageDigest.isEqual(hmac(payload).getBytes(StandardCharsets.UTF_8),
                    token.substring(dot + 1).getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            return false;
        }
    }

    private static String hmac(String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(SIGN_KEY, "HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return "";
        }
    }

    JsonObject search(String word) {
        List<Site> sites = new ArrayList<>();
        for (Site site : VodConfig.get().getSites()) {
            if (site == null || site.isEmpty() || !site.isSearchable()) continue;
            sites.add(site);
        }
        JsonObject out = new JsonObject();
        out.addProperty("code", 0);
        out.addProperty("word", word);
        out.addProperty("sites", sites.size());
        JsonArray list = new JsonArray();
        if (sites.isEmpty()) {
            out.addProperty("total", 0);
            out.add("list", list);
            out.addProperty("msg", "当前没有可搜索的站源");
            return out;
        }
        // 与 App 内搜索（SearchTask + SiteViewModel.searchContent）保持一致：
        // 关键词走繁转简、全部可搜索站源并发、并发数取设置里的搜索线程数（默认 20），
        // 结果不再按站数或条数截断，避免网页结果明显少于软件内。
        String keyword = Trans.t2s(word);
        List<Vod> merged = new ArrayList<>();
        ExecutorService pool = Task.newSearchExecutor(Setting.getSearchThread());
        CompletionService<Result> completion = new ExecutorCompletionService<>(pool);
        try {
            int submitted = 0;
            for (Site site : sites) {
                completion.submit(() -> {
                    try {
                        return SiteApi.searchContent(site, keyword, false, "1");
                    } catch (Exception e) {
                        return Result.empty();
                    }
                });
                submitted++;
            }
            long deadline = System.currentTimeMillis() + TIMEOUT_MS;
            for (int i = 0; i < submitted; i++) {
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0) break;
                Future<Result> future = completion.poll(remaining, TimeUnit.MILLISECONDS);
                if (future == null) break;
                try {
                    Result result = future.get();
                    if (result == null) continue;
                    for (Vod vod : result.getList()) {
                        if (vod != null) merged.add(vod);
                    }
                } catch (Exception ignored) {
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            pool.shutdownNow();
        }
        for (Vod vod : merged) list.add(vodJson(vod));
        out.addProperty("total", merged.size());
        out.add("list", list);
        if (merged.isEmpty()) out.addProperty("msg", "没有搜索到结果");
        return out;
    }

    private JsonObject vodJson(Vod vod) {
        String id = vod.getId() == null ? "" : vod.getId();
        Site site = vod.getSite();
        String siteKey = site == null || site.getKey() == null ? "" : site.getKey();
        JsonObject item = new JsonObject();
        item.addProperty("vod_id", id);
        item.addProperty("site_key", siteKey);
        item.addProperty("token", signToken(id, siteKey));
        item.addProperty("vod_name", vod.getName() == null ? "" : vod.getName());
        item.addProperty("vod_pic", vod.getPic() == null ? "" : vod.getPic());
        item.addProperty("vod_remarks", vod.getRemarks() == null ? "" : vod.getRemarks());
        item.addProperty("site", site == null || site.getName() == null ? "" : site.getName());
        return item;
    }

    private JsonObject ok(String msg) {
        JsonObject out = new JsonObject();
        out.addProperty("code", 0);
        out.addProperty("msg", msg);
        return out;
    }

    private JsonObject error(String msg) {
        JsonObject out = new JsonObject();
        out.addProperty("code", -1);
        out.addProperty("msg", msg);
        out.addProperty("total", 0);
        out.add("list", new JsonArray());
        return out;
    }

    private Response json(JsonObject object) {
        return NanoHTTPD.newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", object.toString());
    }
}
