package com.fongmi.android.tv.bean;

/**
 * 备份范围。
 *
 * <p>「全局备份」备份当前版本的全部数据（接口配置、收藏、播放记录、设置等）；
 * 「仅备份收藏、播放记录进度和软件参数设置」导出收藏、观看进度与 APP_PREFS 白名单内的
 * 软件参数设置，便于在多设备之间同步这部分数据，又不会把设备相关的接口配置与登录态一起带走。
 *
 * <p>保持为纯逻辑枚举（不依赖 Android 资源），便于单元测试直接验证判定边界；
 * 显示文案由调用方按 {@link #ordinal()} 映射到字符串资源。
 */
public enum BackupScope {

    /** 全局备份：当前版本的完整数据。 */
    FULL("full"),
    /** 仅备份收藏、播放记录进度和软件参数设置。 */
    KEEP_AND_PROGRESS("keep_progress");

    private final String key;

    BackupScope(String key) {
        this.key = key;
    }

    public String getKey() {
        return key;
    }

    public boolean isFull() {
        return this == FULL;
    }

    /**
     * 从备份清单里的 scope 字段解析。
     *
     * <p>旧备份没有这个字段，一律按 {@link #FULL} 处理，避免老文件被当成局部备份
     * 而只恢复一半数据。
     */
    public static BackupScope fromKey(String key) {
        if (key == null || key.isEmpty()) return FULL;
        for (BackupScope scope : values()) if (scope.key.equalsIgnoreCase(key)) return scope;
        return FULL;
    }
}
