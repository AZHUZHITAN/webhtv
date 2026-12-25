package com.fongmi.android.tv.ui.dialog;

import android.content.Context;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.SwitchCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.lifecycle.LifecycleOwner;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.bean.Device;
import com.fongmi.android.tv.databinding.DialogLanPairingBinding;
import com.fongmi.android.tv.server.LanPairingController;
import com.fongmi.android.tv.server.LanPeerStore;
import com.fongmi.android.tv.server.LanPeers;
import com.fongmi.android.tv.server.Server;
import com.fongmi.android.tv.theme.WebHtvAlertDialogBuilder;
import com.fongmi.android.tv.ui.custom.CustomNestedScrollView;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.ResUtil;
import com.fongmi.android.tv.utils.Task;
import com.fongmi.android.tv.utils.Util;
import com.google.android.material.button.MaterialButton;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class LanPairingDialog {

    private LanPairingDialog() {
    }

    public static void show(Fragment fragment) {
        show(fragment, () -> {});
    }

    public static void show(Fragment fragment, Runnable refresh) {
        if (fragment.getView() != null && fragment.getActivity() != null) show(fragment.getActivity(), fragment.getViewLifecycleOwner(), refresh);
    }

    public static void show(FragmentActivity activity, Runnable refresh) {
        show(activity, activity, refresh);
    }

    public static void updateSummary(TextView summary) {
        Task.loaderExecutor().execute(() -> {
            String value;
            try {
                value = state(summary.getContext(), read());
            } catch (RuntimeException e) {
                value = summary.getContext().getString(R.string.lan_pairing_storage_error);
            }
            String text = value;
            App.post(() -> {
                if (summary.isAttachedToWindow()) summary.setText(text);
            });
        });
    }

    private static Snapshot read() {
        LanPairingController controller = LanPeers.get();
        boolean enabled = controller.isEnabled();
        List<String> ids = new ArrayList<>(controller.partners().keySet());
        Collections.sort(ids);
        return new Snapshot(enabled, LanPeerStore.isLocalWriteEnabled(), fingerprint(), ids);
    }

    private static String fingerprint() {
        Server server = Server.get();
        return server.getLanPort() == 0 ? "" : server.getLanFingerprint();
    }

    private static String state(Context context, Snapshot snapshot) {
        if (!snapshot.enabled) return context.getString(R.string.lan_pairing_disabled);
        return context.getString(snapshot.fingerprint.isEmpty() ? R.string.lan_pairing_not_ready : R.string.lan_pairing_enabled, snapshot.ids.size());
    }

    private static void show(FragmentActivity activity, LifecycleOwner owner, Runnable refresh) {
        if (!LanRemotePairDialog.visible(activity)) return;
        WebHtvAlertDialogBuilder builder = builder(activity);
        Context context = builder.getContext();
        DialogLanPairingBinding binding = DialogLanPairingBinding.inflate(LayoutInflater.from(context));
        TextView status = binding.status;
        TextView policy = binding.policy;
        policy.setText(R.string.lan_pairing_policy);
        SwitchCompat enabled = binding.enabled;
        SwitchCompat writes = binding.writes;
        MaterialButton generate = binding.generate;
        TextView code = binding.code;
        TextView digest = binding.digest;
        MaterialButton devices = binding.devices;
        MaterialButton revokeAll = binding.revokeAll;
        AlertDialog dialog = builder.setTitle(R.string.lan_pairing_entry).setView(binding.getRoot())
                .setNegativeButton(android.R.string.cancel, null).create();
        CustomNestedScrollView scroll = (CustomNestedScrollView) binding.getRoot();
        View.OnKeyListener dpadScroll = (v, keyCode, event) -> dpadScroll(scroll, v, keyCode, event);
        enabled.setOnKeyListener(dpadScroll);
        writes.setOnKeyListener(dpadScroll);
        generate.setOnKeyListener(dpadScroll);
        devices.setOnKeyListener(dpadScroll);
        revokeAll.setOnKeyListener(dpadScroll);
        boolean leanback = Util.isLeanback();
        dialog.setOnShowListener(ignored -> {
            // 等 DecorView 完成首次布局后再量外层 chrome，避免用未初始化的标题/按钮高度限高
            scroll.post(() -> constrainHeight(activity, dialog, scroll));
            if (!leanback) return;
            View target = enabled.isEnabled() ? enabled : generate;
            binding.getRoot().post(target::requestFocus);
        });
        if (!LanRemotePairDialog.open(owner, dialog, refresh)) return;

        class Manager {
            boolean focusPending = leanback;
            boolean busy;

            void run(Operation operation) {
                if (busy) return;
                busy = true;
                View focusedBeforeRun = dialog.getCurrentFocus();
                // 期间不批量禁用控件：后台读取一旦中断或回调异常，弹窗会停留在“全部禁用”
                // 状态——生成配对码按不动、遥控上下键找不到任何焦点目标（全死）。
                // 改为仅提示加载中，重复触发直接忽略；控件始终可聚焦、可滚动。
                code.setVisibility(View.GONE);
                digest.setVisibility(View.GONE);
                status.setText(R.string.lan_pairing_loading);
                Task.largeExecutor().execute(() -> {
                    Result result = null;
                    boolean failed = false;
                    try {
                        result = operation.run();
                    } catch (Throwable e) {
                        failed = true;
                    }
                    Snapshot snapshot;
                    try {
                        snapshot = read();
                    } catch (RuntimeException e) {
                        snapshot = null;
                    }
                    boolean error = failed;
                    Snapshot current = snapshot;
                    Result outcome = result;
                    App.post(() -> {
                        busy = false;
                        // 先渲染弹窗自身，再刷新入口摘要；入口摘要刷新失败不能拖死弹窗渲染。
                        if (dialog.isShowing() && LanRemotePairDialog.visible(activity) && current != null) {
                            render(current, focusedBeforeRun);
                        }
                        try {
                            refresh.run();
                        } catch (RuntimeException ignored) {
                        }
                        if (!dialog.isShowing() || !LanRemotePairDialog.visible(activity)) return;
                        if (current == null || error) Notify.show(R.string.lan_pairing_storage_error);
                        if (current == null) {
                            status.setText(R.string.lan_pairing_storage_error);
                            return;
                        }
                        if (error) status.setText(R.string.lan_pairing_storage_error);
                        if (outcome == null) return;
                        if (outcome.code != null && current.enabled && !current.fingerprint.isEmpty()) {
                            code.setText(context.getString(R.string.lan_pairing_code, outcome.code));
                            digest.setText(context.getString(R.string.lan_pairing_fingerprint, LanRemotePairDialog.grouped(current.fingerprint)));
                            code.setVisibility(View.VISIBLE);
                            digest.setVisibility(View.VISIBLE);
                            // 配对码/指纹不在焦点链上：出现后滚到指纹底部进入可视区，避免被弹窗裁切。
                            scroll.post(() -> scroll.smoothScrollTo(0,
                                    Math.max(0, digest.getBottom() + ResUtil.dp2px(12) - scroll.getHeight())));
                        } else if (outcome.preparing) status.setText(R.string.lan_pairing_preparing);
                        if (outcome.revoked > 0) Notify.show(context.getString(R.string.lan_pairing_revoked, outcome.revoked));
                    });
                });
            }

            void render(Snapshot snapshot, View focusedBeforeRun) {
                status.setText(state(context, snapshot));
                enabled.setOnCheckedChangeListener(null);
                writes.setOnCheckedChangeListener(null);
                enabled.setChecked(snapshot.enabled);
                writes.setChecked(snapshot.localWrite);
                enabled.setOnCheckedChangeListener((view, checked) -> run(() -> {
                    LanPeers.get().setEnabled(checked);
                    if (checked) Server.get().start();
                    return null;
                }));
                writes.setOnCheckedChangeListener((view, checked) -> run(() -> {
                    LanPeerStore.setLocalWriteEnabled(checked);
                    return null;
                }));
                enabled.setEnabled(true);
                writes.setEnabled(true);
                generate.setEnabled(snapshot.enabled);
                devices.setText(context.getString(R.string.lan_pairing_manage, snapshot.ids.size()));
                devices.setEnabled(!snapshot.ids.isEmpty());
                revokeAll.setEnabled(!snapshot.ids.isEmpty());
                updateFocusLinks(enabled, writes, generate, devices, revokeAll);
                if (leanback && dialog.isShowing()) {
                    View current = dialog.getCurrentFocus();
                    View target = focusedBeforeRun != null && focusedBeforeRun.isEnabled() ? focusedBeforeRun
                            : (focusPending || current == null || !current.isEnabled() ? enabled : null);
                    if (target != null) target.post(target::requestFocus);
                    focusPending = false;
                }
                devices.setOnClickListener(view -> {
                    String[] ids = snapshot.ids.toArray(new String[0]);
                    Task.execute(() -> {
                        String[] labels = deviceLabels(ids);
                        App.post(() -> {
                            if (!dialog.isShowing()) return;
                            AlertDialog list = builder(activity).setTitle(R.string.lan_pairing_entry)
                                    .setItems(labels, (popup, which) -> confirm(context.getString(R.string.lan_pairing_revoke_one, labels[which]), ids[which]))
                                    .setNegativeButton(android.R.string.cancel, null).create();
                            LanRemotePairDialog.open(owner, list, null);
                        });
                    });
                });
            }

            void confirm(String message, String id) {
                AlertDialog confirmation = builder(activity).setTitle(R.string.lan_pairing_revoke_confirm).setMessage(message)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.lan_pairing_revoke_confirm, (popup, which) -> run(() -> {
                            LanPairingController controller = LanPeers.get();
                            int count = 0;
                            if (id == null) {
                                for (String target : controller.partners().keySet()) if (controller.revoke(target)) count++;
                            } else if (controller.revoke(id)) count++;
                            return new Result(null, false, count);
                        })).create();
                LanRemotePairDialog.open(owner, confirmation, null);
            }
        }
        Manager manager = new Manager();
        // 生成配对码是纯内存操作（不落盘、不访问网络），同步执行：
        // 不经过后台线程与主线程回调链，遥控 OK 一次必出结果，杜绝任何“按了没反应”。
        generate.setOnClickListener(view -> {
            if (fingerprint().isEmpty()) {
                Server.get().start();
                status.setText(R.string.lan_pairing_preparing);
                return;
            }
            String issued = LanPeers.get().issuePairingCode();
            if (issued == null) {
                status.setText(R.string.lan_pairing_preparing);
                return;
            }
            code.setText(context.getString(R.string.lan_pairing_code, issued));
            digest.setText(context.getString(R.string.lan_pairing_fingerprint, LanRemotePairDialog.grouped(fingerprint())));
            code.setVisibility(View.VISIBLE);
            digest.setVisibility(View.VISIBLE);
            // 配对码/指纹不在焦点链上：出现后滚到指纹底部进入可视区，避免被弹窗裁切。
            scroll.post(() -> scroll.smoothScrollTo(0,
                    Math.max(0, digest.getBottom() + ResUtil.dp2px(12) - scroll.getHeight())));
        });
        revokeAll.setOnClickListener(view -> manager.confirm(context.getString(R.string.lan_pairing_revoke_all_confirm), null));
        manager.run(() -> null);
    }

    private static String[] deviceLabels(String[] ids) {
        Map<String, String> knownNames = new HashMap<>();
        try {
            for (Device device : Device.getAll()) if (!device.getName().isEmpty()) knownNames.put(device.getUuid(), device.getName());
        } catch (RuntimeException ignored) {
            // The registry is authoritative; local discovery names are optional.
        }
        String[] labels = ids.clone();
        for (int i = 0; i < ids.length; i++) {
            String name = knownNames.get(ids[i]);
            if (name != null) labels[i] = name + " · " + ids[i];
        }
        return labels;
    }

    private static WebHtvAlertDialogBuilder builder(Context context) {
        return new WebHtvAlertDialogBuilder(context, R.style.ThemeOverlay_WebHTV_Dialog);
    }

    /**
     * 弹窗高度随安全区收敛，保证内容超出一屏时由滚动区内部滚动而不是被窗口裁切。
     *
     * <p>AlertDialog 的自定义视图外层（标题栏、按钮栏、面板边距）是 wrap_content：
     * 若根滚动视图也 wrap_content 且不设上限，窗口会按内容完整高度测量，超出屏幕的部分
     * 直接被裁掉，ScrollView 自身始终没有可滚动空间（滑动条不动、遥控上下也滚不动）。
     * 这里先按实际宽度量出除外层 chrome 外的高度，再把剩余的可用高度作为滚动区上限。</p>
     */
    private static void constrainHeight(FragmentActivity activity, AlertDialog dialog, CustomNestedScrollView scroll) {
        Window window = dialog.getWindow();
        if (window == null) return;
        int safeHeight = DialogSafeArea.height(activity, window);
        int width = Math.max(ResUtil.dp2px(280), Math.min(ResUtil.dp2px(600),
                (int) (DialogSafeArea.width(activity, window) * (Util.isLeanback() ? 0.62f : 0.92f))));
        WindowManager.LayoutParams params = window.getAttributes();
        params.width = width;
        params.height = WindowManager.LayoutParams.WRAP_CONTENT;
        window.setAttributes(params);
        window.setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT);
        View panel = dialog.findViewById(com.google.android.material.R.id.parentPanel);
        ViewGroup.LayoutParams lp = scroll.getLayoutParams();
        if (panel == null || lp == null) {
            scroll.setMaxHeight(Math.max(ResUtil.dp2px(160), (int) (safeHeight * 0.6f)));
            return;
        }
        int original = lp.height;
        scroll.setMaxHeight(0);
        lp.height = 1;
        panel.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int chrome = Math.max(0, panel.getMeasuredHeight() - 1);
        lp.height = original;
        scroll.setMaxHeight(Math.max(ResUtil.dp2px(120), safeHeight - ResUtil.dp2px(24) - chrome));
        scroll.requestLayout();
    }

    /**
     * 遥控上下键：目标控件已在可视区内才交给系统焦点导航；否则滚动滚动区。
     * 配对码/指纹文本不可聚焦，弹窗内容超出一屏时若不做该拦截，遥控永远滚不到它们。
     */
    private static boolean dpadScroll(CustomNestedScrollView scroll, View focused, int keyCode, KeyEvent event) {
        if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
        // 保险：个别 ROM 上弹窗内按键焦点在位但确认键不触发 performClick，这里对按钮类
        // 焦点直接派发点击并消费事件（监听器先于框架默认处理，不会双触发）。
        if ((keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER)
                && focused instanceof MaterialButton) {
            focused.performClick();
            return true;
        }
        int direction = keyCode == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : keyCode == KeyEvent.KEYCODE_DPAD_UP ? -1 : 0;
        if (direction == 0) return false;
        int nextId = direction > 0 ? focused.getNextFocusDownId() : focused.getNextFocusUpId();
        View next = nextId != View.NO_ID && nextId != focused.getId() ? scroll.findViewById(nextId) : null;
        if (next != null && visibleInViewport(scroll, next)) return false;
        if (!scroll.canScrollVertically(direction)) return false;
        scroll.smoothScrollBy(0, direction * ResUtil.dp2px(90));
        return true;
    }

    /**
     * 用窗口绝对坐标判断目标是否完整落在滚动区可视范围内。
     *
     * <p>不再使用 offsetDescendantRectToMyCoords：它在 ScrollView 上存在滚动偏移语义差异，
     * 一旦滚动就会把目标判成“不可见”，导致上下键一直被滚动拦截、焦点永远无法落到目标控件。
     * getLocationInWindow 返回实际屏幕位置，与 scrollY 无关，滚动前后判定始终一致。</p>
     */
    private static boolean visibleInViewport(CustomNestedScrollView scroll, View view) {
        int[] scrollPos = new int[2];
        int[] viewPos = new int[2];
        scroll.getLocationInWindow(scrollPos);
        view.getLocationInWindow(viewPos);
        return viewPos[1] >= scrollPos[1] && viewPos[1] + view.getHeight() <= scrollPos[1] + scroll.getHeight();
    }

    /**
     * 遥控方向键焦点链：跳过已禁用的操作按钮，避免显式 nextFocus 指向不可聚焦视图
     * 导致焦点停在原地或跳到弹窗外部按钮。
     */
    private static void updateFocusLinks(View enabled, View writes, View generate, View devices, View revokeAll) {
        boolean gen = generate.isEnabled();
        boolean dev = devices.isEnabled();
        boolean rev = revokeAll.isEnabled();
        enabled.setNextFocusUpId(rev ? revokeAll.getId() : (dev ? devices.getId() : (gen ? generate.getId() : writes.getId())));
        enabled.setNextFocusDownId(writes.getId());
        writes.setNextFocusUpId(enabled.getId());
        writes.setNextFocusDownId(gen ? generate.getId() : (dev ? devices.getId() : enabled.getId()));
        generate.setNextFocusUpId(writes.getId());
        generate.setNextFocusDownId(dev ? devices.getId() : (rev ? revokeAll.getId() : enabled.getId()));
        devices.setNextFocusUpId(gen ? generate.getId() : writes.getId());
        devices.setNextFocusDownId(rev ? revokeAll.getId() : enabled.getId());
        revokeAll.setNextFocusUpId(dev ? devices.getId() : (gen ? generate.getId() : writes.getId()));
        revokeAll.setNextFocusDownId(enabled.getId());
    }

    private interface Operation {
        Result run();
    }

    private record Snapshot(boolean enabled, boolean localWrite, String fingerprint, List<String> ids) {
    }

    private record Result(String code, boolean preparing, int revoked) {
    }
}
