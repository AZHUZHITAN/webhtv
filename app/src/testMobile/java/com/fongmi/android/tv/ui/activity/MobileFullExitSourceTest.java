package com.fongmi.android.tv.ui.activity;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 手机端的全局退出必须真的结束播放。
 *
 * <p>旧实现只把任务挪到后台（{@code Util.moveToBackground}），播放服务继续在后台出声，
 * 用户看到的是「已经退出应用了却还有声音、通知栏还显示播放中」。这里与 TV 端
 * （{@code leanback} 下的 {@code AppExitCoordinator}）保持一致：先停掉播放会话再结束任务。
 */
public class MobileFullExitSourceTest {

    @Test
    public void homeExitGoesThroughTheFullExitCoordinator() throws Exception {
        String home = read("mobile", "java", "com", "fongmi", "android", "tv", "ui", "activity", "HomeActivity.java");

        int exitHome = home.indexOf("private void exitHome()");
        assertTrue("exitHome must exist", exitHome > 0);
        int end = home.indexOf("\n    }", exitHome);
        String body = home.substring(exitHome, end);

        assertTrue("the home exit must run the full exit coordinator",
                body.contains("AppExitCoordinator.exit(this)"));
        assertFalse("the home exit must not merely move the task to the background",
                body.contains("Util.moveToBackground(this)"));
    }

    @Test
    public void theFullExitStopsThePlaybackBeforeFinishingTheTask() throws Exception {
        String coordinator = read("mobile", "java", "com", "fongmi", "android", "tv", "ui", "activity", "AppExitCoordinator.java");

        assertTrue("the mini player must release the keep-alive hold first",
                coordinator.contains("AudioMiniPlayer.deactivateForFull(service)"));
        assertTrue("the playback session must be stopped",
                coordinator.contains("PlaybackService.shutdown(activity)"));
        assertTrue("the local server must be shut down",
                coordinator.contains("Server.get().shutdown()"));
        assertTrue("the whole task must be finished",
                coordinator.contains("activity.finishAffinity()"));
    }

    private static String read(String... parts) throws Exception {
        Path path = Path.of("src");
        for (String part : parts) path = path.resolve(part);
        if (!Files.exists(path)) {
            path = Path.of("app", "src");
            for (String part : parts) path = path.resolve(part);
        }
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8).replace("\r\n", "\n");
    }
}
