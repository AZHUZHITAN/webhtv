package com.fongmi.android.tv.update;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;

import com.github.catvod.utils.Prefers;

/**
 * 更新安装状态跟踪。
 *
 * <p>电视端走 ACTION_VIEW 拉起系统安装器（与上游 Silent1566/webhtv 一致），
 * 这条路径拿不到「安装完成」的回调：安装器 Activity 结束后系统会把被替换的
 * 应用进程杀掉（或重建），再把原任务栈拉回来，于是用户看到的是「点确定回到软件主页」。
 *
 * <p>这里在拉起安装器前记下当前版本号；应用因此被系统重启后，若已安装版本号变大，
 * 说明更新真的装上了，此时把应用退回后台，让用户停在电视桌面而不是软件主页。
 * 安装过程本身不额外弹提示，保持系统安装器原本的安静体验。</p>
 */
public final class UpdateState {

    private static final String KEY_PENDING_VERSION = "update_pending_version";
    private static final String KEY_PENDING_TIME = "update_pending_time";

    /** 拉起安装器后多久之内算「本次更新」；超出窗口就当普通启动，不再退出到桌面。 */
    private static final long PENDING_WINDOW_MS = 30 * 60 * 1000L;

    private UpdateState() {
    }

    /** 拉起系统安装器前调用：记录当前版本号，作为更新前后的比较基准。 */
    public static void markPending(Context context) {
        long version = installedVersion(context);
        if (version <= 0) return;
        Prefers.put(KEY_PENDING_VERSION, version);
        Prefers.put(KEY_PENDING_TIME, System.currentTimeMillis());
    }

    /**
     * 应用回到前台时调用：装完新版本后退出到桌面。
     *
     * <p>与上游 Silent1566/webhtv 一致：安装完成、退出安装界面后停在桌面，
     * 而不是回到应用主页。电视端走 ACTION_VIEW 装不了回调，只能靠版本号比对
     * 判断「更新是否真的装上了」。</p>
     */
    public static void onAppForeground(Context context, Activity activity) {
        if (!isPendingFresh()) return;
        if (!consumeIfUpdated(context)) return;
        exitToDesktop(activity);
    }

    /** 检测到版本已升级则清掉标记并返回 true。 */
    public static boolean consumeIfUpdated(Context context) {
        long pending = Prefers.getLong(KEY_PENDING_VERSION, -1L);
        if (pending < 0) return false;
        long current = installedVersion(context);
        if (current <= pending) return false;
        Prefers.remove(KEY_PENDING_VERSION);
        Prefers.remove(KEY_PENDING_TIME);
        return true;
    }

    /** 本次更新是否仍在有效窗口内（安装器返回后应用很快就会回到前台）。 */
    public static boolean isPendingFresh() {
        long time = Prefers.getLong(KEY_PENDING_TIME, 0L);
        return time > 0 && System.currentTimeMillis() - time <= PENDING_WINDOW_MS;
    }

    /** 清掉未完成的更新标记（安装失败、用户主动放弃时用）。 */
    public static void clearPending() {
        Prefers.remove(KEY_PENDING_VERSION);
        Prefers.remove(KEY_PENDING_TIME);
    }

    private static long installedVersion(Context context) {
        if (context == null) return -1L;
        try {
            PackageManager manager = context.getPackageManager();
            PackageInfo info = manager.getPackageInfo(context.getPackageName(), 0);
            return Build.VERSION.SDK_INT >= Build.VERSION_CODES.P ? info.getLongVersionCode() : info.versionCode;
        } catch (Exception e) {
            return -1L;
        }
    }

    /** 回到电视桌面：优先把当前任务移到后台，失败则直接拉起 HOME。 */
    public static void exitToDesktop(Activity activity) {
        if (activity == null) return;
        try {
            activity.moveTaskToBack(true);
            return;
        } catch (Exception ignored) {
        }
        try {
            activity.startActivity(new Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_HOME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception ignored) {
        }
    }
}
