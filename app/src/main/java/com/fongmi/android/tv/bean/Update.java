package com.fongmi.android.tv.bean;

import android.text.TextUtils;

import com.fongmi.android.tv.BuildConfig;
import com.fongmi.android.tv.update.OciArtifact;
import com.fongmi.android.tv.utils.AppVersion;

public class Update {

    public static final String CHANNEL_STABLE = "stable";
    public static final String CHANNEL_BETA = "beta";

    public String channel;
    public String name;
    public String versionName;
    public String desc;
    public String notes;
    public String apk;
    public String apkUrl;
    public String githubUrl;
    public String error;
    public String sha256;
    public OciArtifact oci;
    public int code;
    public long size;

    public static Update empty(String channel) {
        Update update = new Update();
        update.channel = channel;
        return update;
    }

    public boolean isBeta() {
        return CHANNEL_BETA.equals(channel);
    }

    public boolean hasManifest() {
        return !TextUtils.isEmpty(name)
                && !TextUtils.isEmpty(versionName)
                && code > 0
                && (!TextUtils.isEmpty(githubUrl) || oci != null && oci.isValid());
    }

    /**
     * Only a strictly newer build counts as an update.
     *
     * <p>The previous "anything different" test made an older channel manifest look installable over
     * a newer install. Because the stable and beta manifests of one release line share a
     * {@code versionCode}, a beta install was offered the older stable package and vice versa, so
     * the two channels kept overwriting each other. Those packages also disagree about the database
     * schema, so the loop destroyed the user's data and could leave a database the app refused to
     * open.
     */
    public boolean hasUpdate() {
        if (!hasManifest()) return false;
        if (code != BuildConfig.VERSION_CODE) return code > BuildConfig.VERSION_CODE;
        // 版本号相同：只有清单与当前安装包都带构建戳、且清单更晚时才认为是一次新构建。
        // 正式版清单里的 name 是 v5.6.64 这种不带戳的标签，此前会落到 isNewer 的
        // 「缺戳即视为更新」分支，导致已装同版本仍被反复提示升级。
        String currentStamp = AppVersion.buildStamp(AppVersion.stripPrefix(AppVersion.fullName()));
        String targetStamp = AppVersion.buildStamp(AppVersion.stripPrefix(name));
        if (currentStamp.isEmpty() || targetStamp.isEmpty()) return false;
        return AppVersion.isNewer(name);
    }

    public String getText() {
        if (!TextUtils.isEmpty(notes)) return notes;
        if (!TextUtils.isEmpty(desc)) return desc;
        return "";
    }
}
