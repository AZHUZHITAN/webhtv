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
        // 滚动容器本身不参与焦点：否则遥控上下键会被 ScrollView 吃掉，
        // 焦点永远停在容器上，按钮拿不到焦点（与上游 LanMeshDialog 的做法一致）。
        scroll.setFocusable(false);
        scroll.setFocusableInTouchMode(false);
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
            int pending;

            void run(Operation operation) {
                if (pending > 0) return;
                execute(operation);
            }

            /**
             * 强制执行一次操作，不受 busy 限制。
             *
             * <p>生成配对码必须走这里：打开弹窗时的初始读取还在后台跑，
             * 若按 busy 直接忽略，用户点「生成配对码」会毫无反应。</p>
             */
            void runNow(Operation operation) {
                execute(operation);
            }

            /** 签发成功后立刻渲染配对码与指纹，不依赖后台任务与主线程回调链；返回是否成功显示。 */
            boolean showCode(String issued) {
                if (issued == null || !dialog.isShowing() || !LanRemotePairDialog.visible(activity)) return false;
                String ready = fingerprint();
                if (ready.isEmpty()) return false;
                code.setText(context.getString(R.string.lan_pairing_code, issued));
                digest.setText(context.getString(R.string.lan_pairing_fingerprint, LanRemotePairDialog.grouped(ready)));
                code.setVisibility(View.VISIBLE);
                digest.setVisibility(View.VISIBLE);
                // 配对码/指纹不在焦点链上：出现后主动滚到底部并请求可见矩形，
                // 保证 TV 端即使对话框高度受限也不会出现「点了生成却看不见配对码」。
                scroll.post(() -> {
                    scroll.fullScroll(View.FOCUS_DOWN);
                    scrollControlIntoView(scroll, digest);
                });
                return true;
            }

            private void execute(Operation operation) {
                pending++;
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
                        pending = Math.max(0, pending - 1);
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
                        if (outcome.code != null && current.enabled) showCode(outcome.code);
                        else if (outcome.preparing) status.setText(R.string.lan_pairing_preparing);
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
                // 生成配对码永远可点：接收开关关闭时点击会自动开启接收并拉起安全通道，
                // 旧实现把按钮随 enabled 一起禁用，用户按遥控确认键毫无反应（上游可正常出码）。
                generate.setEnabled(true);
                devices.setText(context.getString(R.string.lan_pairing_manage, snapshot.ids.size()));
                // 与手机端一致：两个按钮始终显示且可聚焦，0 台时点击提示「暂无已配对设备」。
                // 若随配对数禁用，TV 焦点链会断在「生成配对码」，遥控无法向下滚动看到它们。
                devices.setEnabled(true);
                revokeAll.setEnabled(true);
                wireTvFocusChain(scroll, enabled, writes, generate, devices, revokeAll);
                if (leanback && dialog.isShowing()) {
                    View current = dialog.getCurrentFocus();
                    View target = focusedBeforeRun != null && focusedBeforeRun.isEnabled() ? focusedBeforeRun
                            : (focusPending || current == null || !current.isEnabled() ? enabled : null);
                    if (target != null) target.post(target::requestFocus);
                    focusPending = false;
                }
                devices.setOnClickListener(view -> {
                    if (snapshot.ids.isEmpty()) {
                        Notify.show(R.string.lan_pairing_manage_empty);
                        return;
                    }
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
        // 生成配对码：接收开关关闭时先自动开启并拉起安全通道，
        // 再等安全通道就绪后出码。整个过程在后台线程完成，
        // 遥控确认键一次必出结果，杜绝任何“按了没反应”。
        generate.setOnClickListener(view -> {
            LanPairingController controller = LanPeers.get();
            String ready = fingerprint();
            // 快速路径：接收与安全通道已就绪时，签发配对码是纯内存操作，
            // 直接在主线程出码并渲染，避免后台线程或主线程回调链在电视端偶发失效导致「按了没反应」。
            if (controller.isEnabled() && !ready.isEmpty() && manager.showCode(controller.issuePairingCode())) {
                return;
            }
            manager.runNow(() -> {
                if (!controller.isEnabled()) controller.setEnabled(true);
                Server.get().start();
                String channel = "";
                long deadline = System.currentTimeMillis() + 15000L;
                while (System.currentTimeMillis() < deadline) {
                    channel = fingerprint();
                    if (!channel.isEmpty()) break;
                    try {
                        Thread.sleep(200L);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
                if (channel.isEmpty()) return new Result(null, true, 0);
                return new Result(controller.issuePairingCode(), false, 0);
            });
        });
        View.OnKeyListener confirm = (v, keyCode, event) -> confirmClick(v, keyCode, event);
        generate.setOnKeyListener(confirm);
        devices.setOnKeyListener(confirm);
        revokeAll.setOnKeyListener(confirm);
        revokeAll.setOnClickListener(view -> {
            if (read().ids.isEmpty()) Notify.show(R.string.lan_pairing_manage_empty);
            else manager.confirm(context.getString(R.string.lan_pairing_revoke_all_confirm), null);
        });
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
        // TV 与手机采用同一套宽度比例与上限：原先 TV 用 0.62f/600dp 把说明文字挤成多行，
        // 叠加偏紧的高度上限后，「管理已配对设备」「撤销全部已配对设备」被裁到滚动区外。
        int width = Math.max(ResUtil.dp2px(280), Math.min(ResUtil.dp2px(720),
                (int) (DialogSafeArea.width(activity, window) * 0.92f)));
        WindowManager.LayoutParams params = window.getAttributes();
        params.width = width;
        params.height = WindowManager.LayoutParams.WRAP_CONTENT;
        window.setAttributes(params);
        window.setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT);
        View panel = dialog.findViewById(com.google.android.material.R.id.parentPanel);
        ViewGroup.LayoutParams lp = scroll.getLayoutParams();
        if (panel == null || lp == null) {
            scroll.setMaxHeight(Math.max(ResUtil.dp2px(280), (int) (safeHeight * 0.75f)));
            return;
        }
        int original = lp.height;
        scroll.setMaxHeight(0);
        lp.height = 1;
        panel.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int chrome = Math.max(0, panel.getMeasuredHeight() - 1);
        lp.height = original;
        // 给足滚动区可用高度（只留 12dp 边距），保证 TV 与手机都能完整显示五个控件；
        // 配对码/指纹出现后若仍超出一屏，可沿完整焦点链继续滚动。
        scroll.setMaxHeight(Math.max(ResUtil.dp2px(120), safeHeight - ResUtil.dp2px(12) - chrome));
        scroll.requestLayout();
    }

    /**
     * 遥控确认键兜底：个别 ROM 上弹窗内按键焦点在位但确认键不触发 performClick，
     * 这里对按钮类焦点直接派发点击并消费事件（监听器先于框架默认处理，不会双触发）。
     *
     * <p>方向键一律不拦截：上下键交给系统的 nextFocus 链处理，
     * 弹窗自己吞掉方向键会让焦点停在原地（用户看到的「遥控上下键没反应」）。</p>
     */
    private static boolean confirmClick(View focused, int keyCode, KeyEvent event) {
        if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
        if (keyCode != KeyEvent.KEYCODE_DPAD_CENTER && keyCode != KeyEvent.KEYCODE_ENTER) return false;
        if (!(focused instanceof MaterialButton)) return false;
        focused.performClick();
        return true;
    }

    /**
     * 遥控方向键焦点链：按上游 Silent1566/webhtv 的 lanmesh 弹窗做法，
     * 只把「可见且可用」的控件串成链，并在获得焦点时把控件滚进可视区。
     *
     * <p>旧实现用 isEnabled() 判断后手工拼 nextFocus，遇到被禁用的按钮就会断链；
     * 断链后遥控上下键没有落点，用户看到的就是「按上下键没反应」。</p>
     */
    private static void wireTvFocusChain(CustomNestedScrollView scroll, View... controls) {
        List<View> chain = new ArrayList<>();
        for (View control : controls) {
            if (control == null || control.getVisibility() != View.VISIBLE || !control.isEnabled()) continue;
            chain.add(control);
        }
        for (int i = 0; i < chain.size(); i++) {
            View current = chain.get(i);
            View previous = i > 0 ? chain.get(i - 1) : null;
            View next = i + 1 < chain.size() ? chain.get(i + 1) : null;
            current.setNextFocusUpId(previous != null ? previous.getId() : current.getId());
            current.setNextFocusDownId(next != null ? next.getId() : current.getId());
            current.setOnFocusChangeListener((view, hasFocus) -> {
                if (hasFocus) scrollControlIntoView(scroll, view);
            });
        }
    }

    /** 焦点落到控件上时把它滚进可视区，否则遥控翻到屏幕外就看不到高亮。 */
    private static void scrollControlIntoView(CustomNestedScrollView scroll, View target) {
        if (scroll == null || target == null) return;
        scroll.post(() -> {
            if (target.getWidth() <= 0 || target.getHeight() <= 0) return;
            android.graphics.Rect rect = new android.graphics.Rect(0, 0, target.getWidth(), target.getHeight());
            target.requestRectangleOnScreen(rect, false);
        });
    }

    private interface Operation {
        Result run();
    }

    private record Snapshot(boolean enabled, boolean localWrite, String fingerprint, List<String> ids) {
    }

    private record Result(String code, boolean preparing, int revoked) {
    }
}
