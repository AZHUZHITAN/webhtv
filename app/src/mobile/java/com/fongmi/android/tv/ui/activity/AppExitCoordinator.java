package com.fongmi.android.tv.ui.activity;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.server.Server;
import com.fongmi.android.tv.service.ManageService;
import com.fongmi.android.tv.service.PlaybackService;
import com.fongmi.android.tv.ui.audio.AudioMiniPlayer;
import com.github.catvod.crawler.SpiderDebug;

/**
 * 手机端的完全退出。
 *
 * <p>旧实现只把任务挪到后台（{@code Util.moveToBackground}），播放服务继续在后台出声，
 * 用户看到的就是「已经退出应用了却还有声音、通知栏还显示播放中」。这里与 TV 端
 * （{@code leanback} 下的同名类）保持一致：先把播放会话彻底停掉，再结束整个任务。
 *
 * <p>停播由 {@link PlaybackService#shutdown(android.content.Context)} 负责：它会让服务
 * 真正执行一次停播（{@code stopAndClear}）并撤掉前台通知，而不是只发一个停止服务请求。
 */
final class AppExitCoordinator {

    private AppExitCoordinator() {
    }

    static void exit(HomeActivity activity) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        SpiderDebug.log("app-exit", "full exit requested playback=%s", PlaybackService.isRunning());
        PlaybackService service = Server.get().getService();
        // 迷你播放器会置 keepAlive，服务因此拒绝关闭；退出前必须先解除。
        AudioMiniPlayer.deactivateForFull(service);
        // DLNARendererService 只存在于 leanback variant，手机端没有投屏渲染服务。
        App.stopBackgroundServices();
        ManageService.stop(activity);
        PlaybackService.shutdown(activity);
        Server.get().shutdown();
        activity.finishAffinity();
    }
}
