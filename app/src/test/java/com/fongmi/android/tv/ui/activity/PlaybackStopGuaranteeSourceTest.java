package com.fongmi.android.tv.ui.activity;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 退出播放必须真的停播，不能把声音留在后台。
 *
 * <p>旧实现有两个互相独立的漏点：
 *
 * <ol>
 * <li>{@code PlaybackService#running} 是 static 标志，被同时用来表达「服务实例还活着」和
 * 「播放会话已经关闭」。{@code shutdown()} 会把它清零，但 {@code stopSelf()} 只是请求销毁服务，
 * 只要还有绑定方（迷你播放器、外部浏览器）实例就继续活着，于是实例变成「活着但标志为 false」的
 * 僵尸状态：第二次 {@code shutdown()} 命中 {@code if (!running) return} 整段跳过，播放器留在后台
 * 继续出声；{@code isPlayerAvailable()} 也跟着判假，通知栏停止键与 {@code dispatchStop()} 全成空操作。</li>
 * <li>{@code PlaybackActivity#releaseService} 的 {@code DETACH} 分支（非归属方且没有别的消费方）
 * 什么都不做。可 DETACH 的前提正是「没人接手」，活动销毁后播放器就留在后台继续出声。</li>
 * </ol>
 */
public class PlaybackStopGuaranteeSourceTest {

    private static final String SERVICE = "app/src/main/java/com/fongmi/android/tv/service/PlaybackService.java";

    private static final String PLAYBACK = "app/src/main/java/com/fongmi/android/tv/ui/activity/PlaybackActivity.java";

    @Test
    public void shuttingDownTheServiceAlwaysStopsThePlayer() throws Exception {
        String source = read(SERVICE);

        String body = body(source, "public void shutdown() {", "\n    }");
        assertTrue("shutdown must exist", body != null);

        assertFalse("the static running flag must not short-circuit the shutdown",
                body.contains("if (!running) return;"));
        assertFalse("shutdown must not clear the instance-liveness flag",
                body.contains("running = false;"));
        assertTrue("shutdown must always reach the stop path",
                body.contains("stopAndClear();"));
        assertTrue("shutdown must guard the released engine",
                body.contains("player != null && !player.isReleased()"));
    }

    @Test
    public void theServiceLivenessFlagFollowsTheInstanceNotTheSession() throws Exception {
        String source = read(SERVICE);

        assertTrue("the running flag must document that it tracks the service instance",
                source.contains("播放服务实例是否存活"));
        assertTrue("the running flag must be created with the instance",
                source.contains("running = true;"));
        assertTrue("only the current instance may clear the liveness flag",
                source.contains("if (Server.get().getService() == this) running = false;"));
    }

    @Test
    public void clearingTheMediaItemsIsSafeOnAnAlreadyReleasedEngine() throws Exception {
        String source = read(SERVICE);

        String body = body(source, "private void stopAndClear() {", "\n    }");
        assertTrue("stopAndClear must exist", body != null);
        assertTrue("stopAndClear must not touch a released engine",
                body.contains("if (player == null || player.isReleased()) return;"));
        assertTrue("stopAndClear must stop the engine",
                body.contains("player.stop();"));
        assertTrue("stopAndClear must drop the media items",
                body.contains("player.clearMediaItems();"));
    }

    @Test
    public void exitingThePlayerPageReachesTheServiceEvenWithoutABinding() throws Exception {
        String source = read(PLAYBACK);

        String body = body(source, "protected void stopPlayback() {", "\n    }");
        assertTrue("stopPlayback must exist", body != null);
        assertTrue("a page without its own binding must fall back to the single service instance",
                body.contains("Server.get().getService()"));
        assertTrue("the fallback must still stop through the service",
                body.contains("service.shutdown();") && body.contains("service.suspend();"));
        assertTrue("the controller may only remain as the no-service fallback",
                body.indexOf("mController.stop();") > body.indexOf("if (service == null)"));
    }

    @Test
    public void aDetachedPageStillStopsThePlaybackItLeftBehind() throws Exception {
        String source = read(PLAYBACK);

        int decide = source.indexOf("PlaybackServiceReleasePolicy.decide(");
        assertTrue("the release policy must be consulted", decide > 0);
        int end = source.indexOf("\n    }", decide);
        String body = source.substring(decide, end);

        int detach = body.indexOf("case DETACH ->");
        assertTrue("the DETACH branch must exist", detach > 0);
        String detachBody = body.substring(detach);
        assertTrue("DETACH means nobody takes over, so the service must stop the playback",
                detachBody.contains("mService.suspend();"));
    }

    private static String body(String source, String header, String terminator) {
        int start = source.indexOf(header);
        if (start < 0) return null;
        int end = source.indexOf(terminator, start);
        if (end < 0) return null;
        return source.substring(start, end);
    }

    private static String read(String path) throws Exception {
        Path direct = Path.of(path);
        if (Files.exists(direct)) return Files.readString(direct, StandardCharsets.UTF_8);
        return Files.readString(Path.of(path.substring("app/".length())), StandardCharsets.UTF_8);
    }
}
