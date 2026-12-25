package com.fongmi.android.tv.update;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.os.Build;

import androidx.core.content.ContextCompat;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.utils.FileUtil;
import com.fongmi.android.tv.utils.Notify;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * 更新包安装器：优先走 {@link PackageInstaller} 会话安装并监听系统状态回调，
 * 兼容路径回退到 {@link FileUtil#openFile}（ACTION_VIEW）。
 *
 * <p>为什么不能只靠 ACTION_VIEW：部分 ROM（MIUI/HyperOS 等）的纯净模式会拦截
 * 隐式安装意图且不给应用任何反馈，用户看到的现象就是「点了安装，应用还是旧版」。
 * PackageInstaller 会话会把每一步（等待用户确认 / 成功 / 被取消 / 失败原因）通过
 * 广播明确回传，应用可以把真实结果告知用户，而不是静默失败。
 */
public final class ApkInstaller {

    private static final String ACTION_INSTALL_STATUS = "com.fongmi.android.tv.plus.INSTALL_STATUS";
    private static final int TIMEOUT_MS = 15 * 60 * 1000;

    private ApkInstaller() {
    }

    public static void install(File file) {
        Context context = App.get();
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N || file == null || !file.exists()) {
            openCompat(file);
            return;
        }
        // 电视 / 盒子端：部分 ROM 的 PackageInstaller 会话确认页点击“确定”后直接返回、
        // 安装从未执行（表现为升级后仍是旧版）。上游 Silent1566/webhtv 的方式是
        // ACTION_VIEW 直接拉起系统安装器，TV 端优先走该路径；无处理器时再回退会话安装。
        // 手机端保持会话优先：MIUI 纯净模式拦截 ACTION_VIEW 且无任何回执，需要会话状态回传。
        UpdateState.markPending(context);
        if (com.fongmi.android.tv.utils.Util.isLeanback()) {
            try {
                FileUtil.openFile(file);
                // 装完点确定后，系统安装器关闭时会回到发起方的任务栈，
                // 用户看到的便是「返回软件主页」。上游的期望是装完退出安装界面、停在桌面，
                // 所以这里在安装器起来之后立刻把本应用退到后台。
                App.post(() -> UpdateState.exitToDesktop(App.activity()), 800L);
                return;
            } catch (Exception ignored) {
            }
        }
        try {
            installSession(context, file);
        } catch (Exception e) {
            // 会话安装不可用（权限被撤销、存储异常等）时退回 ACTION_VIEW 兼容路径。
            openCompat(file);
        }
    }

    private static void openCompat(File file) {
        try {
            FileUtil.openFile(file);
        } catch (Exception e) {
            // 电视端无 ACTION_VIEW 安装界面时只提示，不让更新流程崩溃。
            Notify.show(R.string.update_install_blocked);
        }
    }

    private static void installSession(Context context, File file) throws Exception {
        PackageManager pm = context.getPackageManager();
        PackageInstaller installer = pm.getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setSize(file.length());

        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context ctx, Intent intent) {
                handleStatus(ctx, intent, this);
            }
        };
        IntentFilter filter = new IntentFilter(ACTION_INSTALL_STATUS);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // 状态广播由系统经我们创建的 PendingIntent 发出，目标仅限本应用；
            // 33+ 注册需要显式声明 exported 标记。
            context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED);
        }

        int sessionId;
        try {
            sessionId = installer.createSession(params);
        } catch (Exception e) {
            unregister(context, receiver);
            throw e;
        }
        PackageInstaller.Session session = null;
        try {
            session = installer.openSession(sessionId);
            write(session, file);
            Intent status = new Intent(ACTION_INSTALL_STATUS).setPackage(context.getPackageName());
            PendingIntent pending = PendingIntent.getBroadcast(context, sessionId, status,
                    PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            session.commit(pending.getIntentSender());
        } catch (Exception e) {
            try {
                if (session != null) session.abandon();
            } catch (Exception ignored) {
            }
            unregister(context, receiver);
            throw e;
        } finally {
            try {
                if (session != null) session.close();
            } catch (Exception ignored) {
            }
        }
        Notify.show(R.string.update_install_submitted);
        // 兜底：系统长时间不回状态（极端 ROM）时注销接收器，避免泄漏。
        App.post(() -> unregister(context, receiver), TIMEOUT_MS);
    }

    private static void write(PackageInstaller.Session session, File file) throws IOException {
        try (InputStream input = new FileInputStream(file); OutputStream output = session.openWrite("update.apk", 0, file.length())) {
            byte[] buffer = new byte[16384];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            session.fsync(output);
        }
    }

    private static void handleStatus(Context context, Intent intent, BroadcastReceiver receiver) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            // 系统要求用户确认（含「安装未知应用」授权页），必须显式拉起该确认界面。
            Intent confirm = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                    ? intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class)
                    : intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try {
                    context.startActivity(confirm);
                } catch (Exception e) {
                    // 电视端可能没有处理 ACTION_VIEW APK 的安装界面，回退失败不得导致应用闪退。
                    try {
                        FileUtil.openFile(PathCache.updateApk());
                    } catch (Exception ignored) {
                        Notify.show(R.string.update_install_blocked);
                    }
                }
            }
            return;
        }
        unregister(context, receiver);
        if (status == PackageInstaller.STATUS_SUCCESS) {
            // 安装成功：系统替换包后会杀掉本进程并把任务栈拉回来，用户看到的是
            // 「点确定回到软件主页」。这里把应用退回后台，让用户停在电视桌面。
            UpdateState.exitToDesktop(App.activity());
            return;
        }
        if (status == PackageInstaller.STATUS_FAILURE_ABORTED) {
            UpdateState.clearPending();
            Notify.show(R.string.update_install_canceled);
            return;
        }
        String detail = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        if (detail == null || detail.isEmpty()) detail = context.getString(R.string.update_install_blocked);
        UpdateState.clearPending();
        Notify.show(context.getString(R.string.update_install_failed, detail));
    }

    private static void unregister(Context context, BroadcastReceiver receiver) {
        try {
            context.unregisterReceiver(receiver);
        } catch (Exception ignored) {
        }
    }

    /** 仅用于兼容路径回退时定位缓存安装包，避免引入对 Updater 私有状态的依赖。 */
    private static final class PathCache {
        static File updateApk() {
            return com.github.catvod.utils.Path.cache("update.apk");
        }
    }
}
