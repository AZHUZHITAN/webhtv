package com.fongmi.android.tv.ui.dialog;

import androidx.fragment.app.FragmentActivity;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.bean.BackupScope;

/**
 * 备份范围选择。
 *
 * <p>「全局备份」备份当前版本的全部数据；「轻量备份」在全局备份基础上去掉
 * 线路配置缓存、线路本地包、共享缓存、缓存类偏好、外观与语言设置及应用文件，
 * 保留用户数据、其余设置和登录态。
 */
public final class BackupScopeDialog {

    public interface OnScope {

        void onScope(BackupScope scope);
    }

    private BackupScopeDialog() {
    }

    public static void show(FragmentActivity activity, OnScope callback) {
        if (activity == null || callback == null) return;
        CharSequence[] items = new CharSequence[]{
                activity.getString(R.string.backup_scope_full),
                activity.getString(R.string.backup_scope_keep)
        };
        ChoiceDialog.showSingle(activity, R.string.backup_scope_title, items, 0, which -> {
            if (callback != null) callback.onScope(which == 1 ? BackupScope.LIGHT : BackupScope.FULL);
        });
    }
}
