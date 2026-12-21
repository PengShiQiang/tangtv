package com.fongmi.android.tv.ui.dialog;

import android.text.TextUtils;
import android.view.View;
import android.widget.Toast;

import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.DialogProxySettingBinding;
import com.fongmi.android.tv.setting.ProxySetting;
import com.fongmi.android.tv.setting.Setting;
import com.fongmi.android.tv.service.ProxyVpnService;
import com.fongmi.android.tv.utils.Task;
import com.github.catvod.bean.Proxy;
import com.github.catvod.net.OkHttp;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.net.URI;
import java.util.List;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

public class ProxySettingDialog extends BaseAlertDialog {

    private static final String TAG = "app";
    private static final String[] TEST_URLS = {
            "https://www.gstatic.com/generate_204",
            "https://cp.cloudflare.com/generate_204"
    };

    private DialogProxySettingBinding binding;
    private Runnable callback;
    private boolean testing;

    public static void show(Fragment fragment, Runnable callback) {
        ProxySettingDialog dialog = new ProxySettingDialog();
        dialog.callback = callback;
        dialog.show(fragment.getChildFragmentManager(), null);
    }

    public static void show(FragmentActivity activity, Runnable callback) {
        ProxySettingDialog dialog = new ProxySettingDialog();
        dialog.callback = callback;
        dialog.show(activity.getSupportFragmentManager(), null);
    }

    @Override
    protected ViewBinding getBinding() {
        return binding = DialogProxySettingBinding.inflate(getLayoutInflater());
    }

    @Override
    protected MaterialAlertDialogBuilder getBuilder() {
        return new MaterialAlertDialogBuilder(requireActivity(), R.style.ThemeOverlay_WebHTV_LightDialog)
                .setView(getBinding().getRoot())
                .setNegativeButton(R.string.dialog_negative, null)
                .setPositiveButton(R.string.dialog_positive, (dialogInterface, which) -> onSave());
    }

    @Override
    protected void initView() {
        boolean enabled = Setting.isShellProxy();
        binding.proxySwitch.setChecked(enabled);
        String url = Setting.getShellProxyUrl();
        if (!TextUtils.isEmpty(url)) binding.address.setText(url);
        setAddressEnabled(enabled);
    }

    @Override
    protected void initEvent() {
        binding.proxySwitch.setOnCheckedChangeListener((view, checked) -> setAddressEnabled(checked));
        binding.testButton.setOnClickListener(v -> testProxy());
    }

    private void setAddressEnabled(boolean enabled) {
        binding.addressLayout.setEnabled(enabled);
        binding.address.setEnabled(enabled);
        binding.testButton.setEnabled(enabled && !testing);
    }

    private void testProxy() {
        if (testing) return;
        String raw = binding.address.getText() == null ? "" : binding.address.getText().toString().trim();
        String url = ProxySetting.cleanUrl(raw);
        if (!ProxySetting.isValid(url)) {
            showResult(ResUtilHolder.getString(R.string.proxy_invalid), false);
            return;
        }
        List<Proxy> rules = ProxySetting.getRules("* " + url, url);
        if (rules.isEmpty()) {
            showResult(ResUtilHolder.getString(R.string.proxy_invalid), false);
            return;
        }
        testing = true;
        binding.testButton.setEnabled(false);
        binding.testButton.setText(R.string.proxy_test_running);
        showResult(ResUtilHolder.getString(R.string.proxy_test_running), null);
        Task.execute(() -> {
            TestResult result;
            try {
                result = runProxyTest(rules);
            } catch (Throwable e) {
                result = new TestResult(false, error(e));
            }
            TestResult output = result;
            App.post(() -> {
                testing = false;
                if (binding == null) return;
                binding.testButton.setText(R.string.proxy_test);
                binding.testButton.setEnabled(binding.proxySwitch.isChecked());
                String message = ResUtilHolder.getString(output.success ? R.string.proxy_test_success : R.string.proxy_test_failed, output.message);
                showResult(message, output.success);
            });
        });
    }

    private TestResult runProxyTest(List<Proxy> rules) {
        OkHttp.selector().remove(TAG);
        OkHttp.selector().addAll(rules);
        try {
            if (!isRouted(TEST_URLS[0]) && !isRouted(TEST_URLS[1])) {
                return new TestResult(false, ResUtilHolder.getString(R.string.proxy_test_no_route));
            }
            OkHttpClient client = OkHttp.client(7000);
            Exception last = null;
            for (String url : TEST_URLS) {
                long start = System.currentTimeMillis();
                try (Response response = client.newCall(new Request.Builder().url(url).build()).execute()) {
                    int code = response.code();
                    if (code >= 200 && code < 400) {
                        String host = host(url);
                        return new TestResult(true, host + " " + code + " · " + (System.currentTimeMillis() - start) + "ms");
                    }
                    last = new IllegalStateException("HTTP " + code);
                } catch (Exception e) {
                    last = e;
                }
            }
            return new TestResult(false, error(last));
        } finally {
            ProxySetting.apply();
        }
    }

    private boolean isRouted(String url) {
        try {
            for (java.net.Proxy proxy : OkHttp.selector().select(URI.create(url))) {
                if (proxy.type() != java.net.Proxy.Type.DIRECT) return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    private String host(String url) {
        try {
            return URI.create(url).getHost();
        } catch (Exception e) {
            return url;
        }
    }

    private String error(Throwable error) {
        if (error == null) return ResUtilHolder.getString(R.string.proxy_test_no_route);
        String message = error.getMessage();
        if (TextUtils.isEmpty(message)) message = error.getClass().getSimpleName();
        return message;
    }

    private void showResult(String message, Boolean success) {
        if (binding == null) return;
        binding.testResult.setVisibility(View.VISIBLE);
        binding.testResult.setText(message);
        int color = success == null ? R.color.lm_text_secondary : (success ? R.color.lm_accent : R.color.lm_error);
        binding.testResult.setTextColor(ContextCompat.getColor(App.get(), color));
    }

    private void onSave() {
        boolean enabled = binding.proxySwitch.isChecked();
        String url = binding.address.getText() == null ? "" : binding.address.getText().toString().trim();
        if (enabled) {
            if (!ProxySetting.isValid(url)) {
                toast(R.string.proxy_invalid);
                return;
            }
            Setting.putShellProxyUrl(url);
            Setting.putShellProxyHosts("*");
            Setting.putShellProxyRules("");
            Setting.putShellProxy(true);
        } else {
            Setting.putShellProxy(false);
        }
        ProxySetting.apply();
        if (enabled) ProxyVpnService.requestStart(requireActivity());
        else ProxyVpnService.stop(requireActivity());
        if (callback != null) callback.run();
        toast(enabled ? R.string.proxy_on : R.string.proxy_off);
        dismissAllowingStateLoss();
    }

    private void toast(int res) {
        Toast.makeText(requireContext(), res, Toast.LENGTH_SHORT).show();
    }

    private static final class TestResult {
        final boolean success;
        final String message;

        TestResult(boolean success, String message) {
            this.success = success;
            this.message = message;
        }
    }

    private static final class ResUtilHolder {
        static String getString(int resId) {
            return App.get().getString(resId);
        }

        static String getString(int resId, Object... args) {
            return App.get().getString(resId, args);
        }
    }
}