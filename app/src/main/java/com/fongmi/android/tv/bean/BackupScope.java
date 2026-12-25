package com.fongmi.android.tv.bean;

/**
 * 备份范围。
 *
 * <p>「全局备份」备份当前版本的全部数据（接口配置、收藏、播放记录、设置、共享文件、
 * 登录态与应用文件）；「轻量备份」在全局备份基础上去掉线路配置缓存、线路本地包、
 * 缓存类偏好、外观与语言设置与应用文件，只保留用户数据、其余设置与登录态。
 * {@link #KEEP_AND_PROGRESS} 仅用于兼容读取旧版局部备份档案。
 *
 * <p>保持为纯逻辑枚举（不依赖 Android 资源），便于单元测试直接验证判定边界；
 * 显示文案由调用方按 {@link #ordinal()} 映射到字符串资源。
 */
public enum BackupScope {

    /** 全局备份：当前版本的完整数据。 */
    FULL("full"),
    /** 轻量备份：官方全局备份去掉线路缓存、本地包、缓存文件与外观语言设置。 */
    LIGHT("light"),
    /** 旧版局部备份（收藏、播放进度与设置参数），仅用于兼容恢复旧档案。 */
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

    public boolean isLight() {
        return this == LIGHT;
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
