package com.fongmi.android.tv.event;

import org.greenrobot.eventbus.EventBus;

/**
 * 局域网/网页端触发的设备事件。
 *
 * <p>{@code DETAIL}：让设备打开某个站源条目的详情页（{@code text}=站源 key、
 * {@code name}=vod id、{@code extra}=片名）；与 App 内点击搜索结果进入详情页保持一致。
 */
public record ServerEvent(Type type, String text, String name, String extra) {

    public static void search(String text) {
        EventBus.getDefault().post(new ServerEvent(Type.SEARCH, text, "", ""));
    }

    public static void push(String text) {
        EventBus.getDefault().post(new ServerEvent(Type.PUSH, text, "", ""));
    }

    public static void detail(String siteKey, String vodId, String name) {
        EventBus.getDefault().post(new ServerEvent(Type.DETAIL,
                siteKey == null ? "" : siteKey,
                vodId == null ? "" : vodId,
                name == null ? "" : name));
    }

    public static void setting(String text) {
        EventBus.getDefault().post(new ServerEvent(Type.SETTING, text, "", ""));
    }

    public static void setting(String text, String name) {
        EventBus.getDefault().post(new ServerEvent(Type.SETTING, text, name, ""));
    }

    public enum Type {
        SEARCH, PUSH, SETTING, DETAIL
    }
}
