package com.fongmi.android.tv.ui.dialog;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertTrue;

/**
 * 局域网控制授权弹窗：点击「生成配对码」必须有反应，遥控上下键必须能走。
 *
 * <p>旧实现把生成按钮随接收开关一起禁用（接收默认关闭 → 按钮 disabled →
 * 点击与遥控确认键完全无回调），焦点链也按 isEnabled 手工拼接，
 * 一旦有按钮被禁用链就断掉，遥控上下键没有落点。</p>
 */
public class LanPairingDialogTest {

    @Test
    public void generateButtonStaysClickableEvenWhenReceptionIsOff() throws Exception {
        String source = read(source("main", "java", "com", "fongmi", "android", "tv", "ui", "dialog", "LanPairingDialog.java"));
        assertTrue(source.contains("generate.setEnabled(true);"));
        assertTrue(!source.contains("generate.setEnabled(snapshot.enabled);"));
        // 点击后自动开启接收并拉起安全通道，等就绪再出码
        assertTrue(source.contains("if (!controller.isEnabled()) controller.setEnabled(true);"));
        assertTrue(source.contains("Server.get().start();"));
        assertTrue(source.contains("controller.issuePairingCode()"));
        // 就绪时主线程直接出码并渲染，避免后台线程/回调链在电视端失效
        assertTrue(source.contains("if (controller.isEnabled() && !ready.isEmpty() && manager.showCode(controller.issuePairingCode()))"));
        assertTrue(source.contains("scroll.fullScroll(View.FOCUS_DOWN);"));
    }

    @Test
    public void manageAndRevokeButtonsAreNeverClippedOnTv() throws Exception {
        String layout = read(source("main", "res", "layout", "dialog_lan_pairing.xml"));
        assertTrue(layout.contains("android:id=\"@+id/devices\""));
        assertTrue(layout.contains("android:id=\"@+id/revokeAll\""));
        assertTrue(!layout.contains("app:maxHeight=\"240dp\""));
        String source = read(source("main", "java", "com", "fongmi", "android", "tv", "ui", "dialog", "LanPairingDialog.java"));
        assertTrue(source.contains("safeHeight * 0.75f"));
        // TV 与手机共用同一宽度比例和充裕高度，避免 TV 端两个按钮被裁到可视区外
        assertTrue(source.contains("DialogSafeArea.width(activity, window) * 0.92f"));
        assertTrue(source.contains("safeHeight - ResUtil.dp2px(12) - chrome"));
        assertTrue(source.contains("devices.setEnabled(true);"));
        assertTrue(source.contains("revokeAll.setEnabled(true);"));
    }

    @Test
    public void tvFocusChainIsWiredFromVisibleAndEnabledControls() throws Exception {
        String source = read(source("main", "java", "com", "fongmi", "android", "tv", "ui", "dialog", "LanPairingDialog.java"));
        assertTrue(source.contains("wireTvFocusChain(scroll, enabled, writes, generate, devices, revokeAll);"));
        assertTrue(source.contains("private static void wireTvFocusChain(CustomNestedScrollView scroll, View... controls)"));
        assertTrue(source.contains("scrollControlIntoView(scroll, view)"));
        // 滚动容器不参与焦点，否则方向键被 ScrollView 吃掉
        assertTrue(source.contains("scroll.setFocusable(false);"));
        // 方向键不再被弹窗吞掉
        assertTrue(!source.contains("private static boolean dpadScroll("));
    }

    private static String read(Path path) throws Exception {
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
    }

    private static Path source(String... parts) {
        Path path = Path.of("src");
        for (String part : parts) path = path.resolve(part);
        if (Files.exists(path)) return path;
        path = Path.of("app", "src");
        for (String part : parts) path = path.resolve(part);
        return path;
    }
}
