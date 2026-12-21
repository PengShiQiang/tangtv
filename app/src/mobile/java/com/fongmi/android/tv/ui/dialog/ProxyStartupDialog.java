package com.fongmi.android.tv.ui.dialog;

import android.app.Activity;
import android.text.TextUtils;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.event.ConfigEvent;
import com.fongmi.android.tv.setting.ProxySetting;
import com.fongmi.android.tv.setting.Setting;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

public final class ProxyStartupDialog {

    private static boolean shown;

    private ProxyStartupDialog() {
    }

    public static void showIfEnabled(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed() || shown) return;
        if (!Setting.isShellProxy() || ProxySetting.count() <= 0) return;
        shown = true;
        String url = Setting.getShellProxyUrl();
        String message = activity.getString(R.string.proxy_startup_message, TextUtils.isEmpty(url) ? activity.getString(R.string.proxy_startup_unknown) : url.trim());
        new MaterialAlertDialogBuilder(activity, R.style.Theme_WebHTV_LightDialog)
                .setTitle(R.string.proxy_startup_title)
                .setMessage(message)
                .setPositiveButton(R.string.proxy_startup_turn_off, (dialog, which) -> turnOff())
                .setNegativeButton(R.string.proxy_startup_keep, null)
                .setCancelable(true)
                .show();
    }

    public static void turnOff() {
        Setting.putShellProxy(false);
        ProxySetting.apply();
        ConfigEvent.common();
    }
}