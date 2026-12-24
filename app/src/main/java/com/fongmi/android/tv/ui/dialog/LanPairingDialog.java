package com.fongmi.android.tv.ui.dialog;

import android.content.Context;
import android.graphics.Rect;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ScrollView;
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
        ScrollView scroll = (ScrollView) binding.getRoot();
        View.OnKeyListener dpadScroll = (v, keyCode, event) -> dpadScroll(scroll, v, keyCode, event);
        enabled.setOnKeyListener(dpadScroll);
        writes.setOnKeyListener(dpadScroll);
        generate.setOnKeyListener(dpadScroll);
        devices.setOnKeyListener(dpadScroll);
        revokeAll.setOnKeyListener(dpadScroll);
        boolean leanback = Util.isLeanback();
        dialog.setOnShowListener(ignored -> {
            if (!leanback) return;
            View target = enabled.isEnabled() ? enabled : generate;
            binding.getRoot().post(target::requestFocus);
        });
        if (!LanRemotePairDialog.open(owner, dialog, refresh)) return;

        class Manager {
            boolean focusPending = leanback;

            void run(Operation operation) {
                View focusedBeforeRun = dialog.getCurrentFocus();
                enabled.setEnabled(false);
                writes.setEnabled(false);
                generate.setEnabled(false);
                devices.setEnabled(false);
                revokeAll.setEnabled(false);
                code.setVisibility(View.GONE);
                digest.setVisibility(View.GONE);
                status.setText(R.string.lan_pairing_loading);
                Task.execute(() -> {
                    Result result = null;
                    boolean failed = false;
                    try {
                        result = operation.run();
                    } catch (RuntimeException e) {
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
                        refresh.run();
                        if (!dialog.isShowing() || !LanRemotePairDialog.visible(activity)) return;
                        if (current == null || error) Notify.show(R.string.lan_pairing_storage_error);
                        if (current == null) {
                            status.setText(R.string.lan_pairing_storage_error);
                            return;
                        }
                        render(current, focusedBeforeRun);
                        if (outcome == null) return;
                        if (outcome.code != null && current.enabled && !current.fingerprint.isEmpty()) {
                            code.setText(context.getString(R.string.lan_pairing_code, outcome.code));
                            digest.setText(context.getString(R.string.lan_pairing_fingerprint, LanRemotePairDialog.grouped(current.fingerprint)));
                            code.setVisibility(View.VISIBLE);
                            digest.setVisibility(View.VISIBLE);
                            // 配对码/指纹不在焦点链上：出现后主动滚到可见区，避免被弹窗裁切。
                            scroll.post(() -> scroll.smoothScrollBy(0, ResUtil.dp2px(140)));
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
        generate.setOnClickListener(view -> manager.run(() -> {
            if (fingerprint().isEmpty()) {
                Server.get().start();
                return new Result(null, true, 0);
            }
            return new Result(LanPeers.get().issuePairingCode(), false, 0);
        }));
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
     * 遥控上下键：目标控件已在可视区内才交给系统焦点导航；否则滚动 ScrollView。
     * 配对码/指纹文本不可聚焦，弹窗内容超出一屏时若不做该拦截，遥控永远滚不到它们。
     */
    private static boolean dpadScroll(ScrollView scroll, View focused, int keyCode, KeyEvent event) {
        if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
        int direction = keyCode == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : keyCode == KeyEvent.KEYCODE_DPAD_UP ? -1 : 0;
        if (direction == 0) return false;
        int nextId = direction > 0 ? focused.getNextFocusDownId() : focused.getNextFocusUpId();
        View next = nextId != View.NO_ID && nextId != focused.getId() ? scroll.findViewById(nextId) : null;
        if (next != null && visibleInViewport(scroll, next)) return false;
        if (!scroll.canScrollVertically(direction)) return false;
        scroll.smoothScrollBy(0, direction * ResUtil.dp2px(90));
        return true;
    }

    private static boolean visibleInViewport(ScrollView scroll, View view) {
        Rect rect = new Rect();
        view.getDrawingRect(rect);
        scroll.offsetDescendantRectToMyCoords(view, rect);
        return rect.top >= 0 && rect.bottom <= scroll.getHeight();
    }

    /**
     * 遥控方向键焦点链：跳过已禁用的操作按钮，避免显式 nextFocus 指向不可聚焦视图
     * 导致焦点停在原地或跳到弹窗外部按钮。
     */
    private static void updateFocusLinks(View enabled, View writes, View generate, View devices, View revokeAll) {
        boolean gen = generate.isEnabled();
        boolean dev = devices.isEnabled();
        boolean rev = revokeAll.isEnabled();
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
