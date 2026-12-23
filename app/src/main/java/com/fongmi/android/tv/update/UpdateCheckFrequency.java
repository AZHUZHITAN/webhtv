package com.fongmi.android.tv.update;

import android.content.Context;

import com.fongmi.android.tv.R;

import java.util.Calendar;
import java.util.Locale;

/**
 * 自动检测更新的频率策略。
 *
 * <p>业界常见做法是「每次启动 / 每天 N 次 / 仅手动」三档：太频繁会打扰用户，太稀疏又会让
 * 用户错过版本。这里把频率做成纯逻辑，便于单测直接验证判定边界。
 */
public enum UpdateCheckFrequency {

    /** 每次启动应用都检测一次（同一进程内只自动检测一次）。 */
    EVERY_LAUNCH(0, Integer.MAX_VALUE),
    /** 每天检测一次。 */
    DAILY_ONCE(1, 1),
    /** 每天检测两次。 */
    DAILY_TWICE(2, 2),
    /** 每天检测三次。 */
    DAILY_THREE(3, 3),
    /** 仅手动点击「检查更新」时检测。 */
    MANUAL(4, 0);

    private final int value;
    private final int maxPerDay;

    UpdateCheckFrequency(int value, int maxPerDay) {
        this.value = value;
        this.maxPerDay = maxPerDay;
    }

    public int getValue() {
        return value;
    }

    public int getMaxPerDay() {
        return maxPerDay;
    }

    public static UpdateCheckFrequency fromValue(int value) {
        for (UpdateCheckFrequency item : values()) if (item.value == value) return item;
        return EVERY_LAUNCH;
    }

    /** 当天的序号（本地时区），跨天即视为新的一天。 */
    public static int currentDay(long now) {
        Calendar calendar = Calendar.getInstance();
        calendar.setTimeInMillis(now);
        return calendar.get(Calendar.YEAR) * 1000 + calendar.get(Calendar.DAY_OF_YEAR);
    }

    /**
     * 是否应该现在执行一次自动检测。
     *
     * @param frequency 当前频率
     * @param day       上一次检测所在的「天」
     * @param count     这一天已经检测过的次数
     */
    public boolean shouldCheck(long now, int day, int count) {
        if (this == MANUAL) return false;
        if (this == EVERY_LAUNCH) return true;
        if (day != currentDay(now)) return true;
        return count < maxPerDay;
    }

    /**
     * 显示名。走字符串资源以便跟随应用语言（英文 / 简中 / 繁中）切换。
     *
     * @param context 用于取资源的上下文
     */
    public String label(Context context) {
        switch (this) {
            case EVERY_LAUNCH: return context.getString(R.string.about_update_frequency_every_launch);
            case DAILY_ONCE: return context.getString(R.string.about_update_frequency_daily_once);
            case DAILY_TWICE: return context.getString(R.string.about_update_frequency_daily_twice);
            case DAILY_THREE: return context.getString(R.string.about_update_frequency_daily_three);
            default: return context.getString(R.string.about_update_frequency_manual);
        }
    }

    @Override
    public String toString() {
        return name();
    }

    static String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }
}
