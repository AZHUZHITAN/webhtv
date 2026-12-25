package com.fongmi.android.tv.ui.dialog;

import androidx.fragment.app.FragmentActivity;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.bean.BackupScope;

/**
 * 备份范围选择。
 *
 * <p>「全局备份」备份当前版本的全部数据；「仅备份收藏、播放记录进度和软件参数设置」
 * 只导出收藏、观看进度与 APP_PREFS 白名单内的软件参数设置，
 * 便于在多设备之间同步这部分数据，又不会把设备相关的接口配置与登录态一起带走。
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
            if (callback != null) callback.onScope(which == 1 ? BackupScope.KEEP_AND_PROGRESS : BackupScope.FULL);
        });
    }
}
