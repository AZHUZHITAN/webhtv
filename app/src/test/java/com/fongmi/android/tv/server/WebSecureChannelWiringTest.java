package com.fongmi.android.tv.server;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.Assert.*;

/**
 * 网页端「确定」、APK 推送与同步的受保护通道契约。
 *
 * <p>明文 9978 上的 /action、/manage/action、/manage/sync/start 必须继续被拒绝；
 * 两页改走 port+1000 的 HTTPS 通道，经 8 位配对码获得凭据后携带官方请求头调用。
 */
public class WebSecureChannelWiringTest {

    @Test
    public void plaintextWritesStayBlocked() {
        for (String path : List.of("/action", "/manage/action", "/manage/sync/start", "/lan/pair")) {
            assertTrue(path, LanTlsPolicy.rejectPlaintext(path));
        }
        assertFalse(LanTlsPolicy.rejectPlaintext("/api/search"));
        assertFalse(LanTlsPolicy.rejectPlaintext("/device"));
    }

    @Test
    public void corsOnlyAllowsTheDevicesOwnHttpOrigin() {
        assertEquals("http://192.168.0.135:9978",
                LanTlsPolicy.webOrigin(10978, "192.168.0.135:10978", "http://192.168.0.135:9978"));
        assertNull(LanTlsPolicy.webOrigin(10978, "192.168.0.135:10978", "http://192.168.0.135:9979"));
        assertNull(LanTlsPolicy.webOrigin(10978, "192.168.0.135:10978", "http://evil.local:9978"));
        assertNull(LanTlsPolicy.webOrigin(10978, "192.168.0.135:10978", "https://192.168.0.135:9978"));
        assertNull(LanTlsPolicy.webOrigin(10978, "192.168.0.135:10978", "*"));
        assertEquals("192.168.0.135", LanTlsPolicy.hostOf("192.168.0.135:10978"));
        assertEquals("[::1]", LanTlsPolicy.hostOf("[::1]:10978"));
    }

    @Test
    public void tlsServerServesWebUiAndSecureSync() throws Exception {
        String tls = read("main", "java", "com", "fongmi", "android", "tv", "server", "LanTlsServer.java");
        assertTrue(tls.contains("LanTlsPolicy.MANAGE_SYNC_PATH.equals(path)"));
        assertTrue(tls.contains("LanTlsPolicy.FINGERPRINT_PATH.equals(path)"));
        assertTrue(tls.contains("Nano.getAssets(asset)"));
        assertTrue(tls.contains("LanTlsPolicy.webOrigin(getListeningPort()"));
        assertTrue(tls.contains("Access-Control-Allow-Origin"));
        assertTrue(tls.contains("Method.OPTIONS"));
        assertTrue(tls.contains("action.authorize(session, \"sync\")"));
        assertTrue(tls.contains("manage.syncStart(session.getParms())"));
    }

    @Test
    public void bothFrontendsUseSecurePairingChannel() throws Exception {
        for (String html : new String[]{
                read("main", "assets", "index.html"),
                read("main", "assets", "manage.html")}) {
            assertTrue(html.contains("js/lanSecure.js"));
        }
        String secure = read("main", "assets", "js", "lanSecure.js");
        assertTrue(secure.contains("x-webhtv-credential"));
        assertTrue(secure.contains("'/lan/pair'"));
        assertTrue(secure.contains("'/lan/info'"));
        assertTrue(secure.contains("'/lan/fingerprint'"));
        assertTrue(secure.contains("PORT_OFFSET = 1000"));
        assertTrue(secure.contains("isHttpsApkUrl"));
        assertTrue(secure.contains("do: 'apk_url'"));
        assertFalse(secure.contains("http://"));

        String home = read("main", "assets", "js", "script.js");
        assertTrue(home.contains("LanSecure.request('/action'"));
        assertTrue(home.contains("LanSecure.isHttpsApkUrl(url)"));
        assertTrue(home.contains("LanSecure.pushApkUrl("));

        String manage = read("main", "assets", "js", "manage.js");
        assertTrue(manage.contains("LanSecure.request('/action'"));
        assertTrue(manage.contains("LanSecure.request('/manage/sync/start'"));
        assertTrue(manage.contains("uuid: targetUuid()"));
        assertTrue(manage.contains("LanSecure.isHttpsApkUrl(url)"));
    }

    @Test
    public void homeSettingAppliesConfigLikeManagePage() throws Exception {
        String action = read("main", "java", "com", "fongmi", "android", "tv", "server", "process", "Action.java");
        assertTrue(action.contains("ServerEvent.setting(url, label)"));
        assertTrue(action.contains("Config.find(url, label, 0).save()"));
        assertTrue(action.contains("VodConfig.load(config, new Callback())"));
    }

    @Test
    public void manageSyncUsesReciprocalPairedTlsTransport() throws Exception {
        String manage = read("main", "java", "com", "fongmi", "android", "tv", "server", "process", "Manage.java");
        assertTrue(manage.contains("public Response syncStart(Map<String, String> params)"));
        assertTrue(manage.contains("LanClient.paired(targetUuid)"));
        assertTrue(manage.contains("LanClient.newCall("));
        assertFalse(manage.contains("OkHttp.client(Constant.TIMEOUT_SYNC_TRANSFER).newCall("));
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
