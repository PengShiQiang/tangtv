package com.fongmi.android.tv.service;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

import com.github.catvod.crawler.SpiderDebug;

/**
 * Transparent helper activity that asks for Android VPN consent and starts ProxyVpnService.
 */
public class VpnConsentActivity extends Activity {

    private static final int REQUEST_VPN = 3107;
    private boolean launched;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null) return;
        try {
            Intent consent = android.net.VpnService.prepare(this);
            if (consent == null) {
                ProxyVpnService.appendLog(this, "consent already granted");
                ProxyVpnService.startService(this);
                finish();
            } else {
                ProxyVpnService.appendLog(this, "launch vpn consent dialog");
                launched = true;
                startActivityForResult(consent, REQUEST_VPN);
            }
        } catch (Throwable e) {
            SpiderDebug.log("vpn", "consent prepare failed error=%s", e.toString());
            ProxyVpnService.appendLog(this, "consent prepare failed: " + e);
            ProxyVpnService.toast(this, "VPN授权失败: " + e);
            finish();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_VPN) return;
        ProxyVpnService.appendLog(this, "vpn consent result=" + resultCode);
        if (resultCode == RESULT_OK) {
            ProxyVpnService.startService(this);
        } else {
            SpiderDebug.log("vpn", "vpn consent denied result=%s", resultCode);
            ProxyVpnService.toast(this, "未允许VPN授权，全局代理未启用");
        }
        finish();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
    }
}