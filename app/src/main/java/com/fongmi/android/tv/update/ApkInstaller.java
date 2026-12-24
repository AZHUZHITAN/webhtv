package com.fongmi.android.tv.update;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInfo;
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
            FileUtil.openFile(file);
            return;
        }
        try {
            installSession(context, file);
        } catch (Exception e) {
            // 会话安装不可用（权限被撤销、存储异常等）时退回 ACTION_VIEW 兼容路径。
            FileUtil.openFile(file);
        }
    }

    private static void installSession(Context context, File file) throws Exception {
        PackageManager pm = context.getPackageManager();
        PackageInstaller installer = pm.getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setSize(file.length());
        long expectedCode = archiveVersionCode(pm, file);

        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context ctx, Intent intent) {
                handleStatus(ctx, intent, this, expectedCode);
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

    private static long archiveVersionCode(PackageManager pm, File file) {
        try {
            PackageInfo archive = pm.getPackageArchiveInfo(file.getAbsolutePath(), 0);
            if (archive == null) return 0;
            return Build.VERSION.SDK_INT >= Build.VERSION_CODES.P ? archive.getLongVersionCode() : archive.versionCode;
        } catch (Exception e) {
            return 0;
        }
    }

    private static void write(PackageInstaller.Session session, File file) throws IOException {
        try (InputStream input = new FileInputStream(file); OutputStream output = session.openWrite("update.apk", 0, file.length())) {
            byte[] buffer = new byte[16384];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            session.fsync(output);
        }
    }

    private static void handleStatus(Context context, Intent intent, BroadcastReceiver receiver, long expectedCode) {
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
                    FileUtil.openFile(PathCache.updateApk());
                }
            }
            return;
        }
        unregister(context, receiver);
        if (status == PackageInstaller.STATUS_SUCCESS) {
            // 会话回报成功但已安装版本未提升（例如装进了其他用户/空间或旧包被系统保留），
            // 明确提示并回退到系统安装界面，避免「点安装后依旧旧版本」静默发生。
            if (expectedCode > 0 && installedVersionCode(context) < expectedCode) {
                Notify.show(R.string.update_install_version_mismatch);
                FileUtil.openFile(PathCache.updateApk());
            }
            return;
        }
        if (status == PackageInstaller.STATUS_FAILURE_ABORTED) {
            Notify.show(R.string.update_install_canceled);
            return;
        }
        String detail = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        if (detail == null || detail.isEmpty()) detail = context.getString(R.string.update_install_blocked);
        Notify.show(context.getString(R.string.update_install_failed, detail));
    }

    private static long installedVersionCode(Context context) {
        try {
            PackageInfo installed = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            return Build.VERSION.SDK_INT >= Build.VERSION_CODES.P ? installed.getLongVersionCode() : installed.versionCode;
        } catch (Exception e) {
            return 0;
        }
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
