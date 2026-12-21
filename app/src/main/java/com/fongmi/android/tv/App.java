package com.fongmi.android.tv;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.os.HandlerCompat;

import com.fongmi.android.tv.server.Server;
import com.fongmi.android.tv.server.proxy.MultiThreadProxy;
import com.fongmi.android.tv.playback.PlaybackRemoteSyncer;
import com.fongmi.android.tv.player.PlaybackMemoryMonitor;
import com.fongmi.android.tv.player.PlaybackSystemConditionMonitor;
import com.fongmi.android.tv.remote.RemoteAgent;
import com.fongmi.android.tv.setting.ProxySetting;
import com.fongmi.android.tv.setting.Setting;
import com.fongmi.android.tv.service.ProxyVpnService;
import com.fongmi.android.tv.utils.CompatPackageManager;
import com.fongmi.android.tv.utils.CompatScope;
import com.fongmi.android.tv.utils.CrashGuard;
import com.fongmi.android.tv.utils.CrashReportUploader;
import com.fongmi.android.tv.utils.DanmakuSearchListFocusFixer;
import com.fongmi.android.tv.utils.NsdDeviceDiscovery;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.PreviousProcessExitLogger;
import com.fongmi.android.tv.utils.WebViewDataDirectoryGuard;
import com.fongmi.hook.Hook;
import com.github.catvod.crawler.DebugLogStore;
import com.github.catvod.crawler.SpiderDebug;
import com.github.catvod.Init;
import com.google.gson.Gson;

public class App extends Application implements Application.ActivityLifecycleCallbacks {

    private static volatile App instance;
    private static volatile boolean searchPageActive;

    public static boolean isSearchPageActive() {
        return searchPageActive;
    }

    public static void setSearchPageActive(boolean active) {
        searchPageActive = active;
    }

    private final Handler handler;
    private final Gson gson;
    private final long time;

    private final Runnable backgroundServicesStarter = this::startBackgroundServicesNow;

    private Activity activity;
    private Hook hook;
    private String realPackageName;
    private CompatPackageManager compatPackageManager;

    private Resources resources;
    private int resourcesLanguage = Integer.MIN_VALUE;

    public App() {
        instance = this;
        gson = new Gson();
        time = System.currentTimeMillis();
        handler = HandlerCompat.createAsync(Looper.getMainLooper());
    }

    public static App get() {
        return instance;
    }

    public static Gson gson() {
        return get().gson;
    }

    public static long time() {
        return get().time;
    }

    public static Activity activity() {
        return get().activity;
    }

    public static void post(Runnable runnable) {
        get().handler.post(runnable);
    }

    public static void post(Runnable runnable, long delayMillis) {
        get().handler.removeCallbacks(runnable);
        if (delayMillis >= 0) get().handler.postDelayed(runnable, delayMillis);
    }

    public static void removeCallbacks(Runnable runnable) {
        get().handler.removeCallbacks(runnable);
    }

    public static void removeCallbacks(Runnable... runnable) {
        for (Runnable r : runnable) get().handler.removeCallbacks(r);
    }

    public void setHook(Hook hook) {
        this.hook = hook;
    }

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        realPackageName = base.getPackageName();
        WebViewDataDirectoryGuard.clearStaleLock(base);
        Init.set(base);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        CrashGuard.install(this);
        com.fongmi.android.tv.utils.StartupTrace.begin(this);
        com.fongmi.android.tv.utils.StartupTrace.mark("App.onCreate after CrashGuard");
        PlaybackMemoryMonitor.process().initialize(this);
        PlaybackSystemConditionMonitor.process().initialize(this);
        Setting.applyLanguage();
        Setting.applyThemeMode();
        DebugLogStore.restoreEnabled();
        if (DebugLogStore.isEnabled()) {
            Setting.logDebugEnvironment("restore");
            PreviousProcessExitLogger.log(this);
        }
        com.fongmi.android.tv.utils.StartupTrace.mark("App.onCreate before Notify/channel");
        Notify.createChannel();
        Setting.putShellProxy(false);
        ProxySetting.apply();
        registerActivityLifecycleCallbacks(this);
        registerContentHandlers();
        com.fongmi.android.tv.utils.StartupTrace.mark("App.onCreate before resumeBackgroundServices");
        resumeBackgroundServices();
        com.fongmi.android.tv.utils.StartupTrace.mark("App.onCreate end");
    }

    private void registerContentHandlers() {
        com.fongmi.android.tv.content.ContentDispatcher.registerHandler(new com.fongmi.android.tv.content.AudioContentHandler());
        com.fongmi.android.tv.content.ContentDispatcher.registerHandler(new com.fongmi.android.tv.content.ReaderContentHandler());
        registerReaderFallback();
    }

    private void registerReaderFallback() {
        Product.registerReaderFallback();
    }

    @Override
    public void onTrimMemory(int level) {
        PlaybackMemoryMonitor.process().onTrimMemory(level);
        super.onTrimMemory(level);
    }

    @Override
    public void onLowMemory() {
        PlaybackMemoryMonitor.process().onLowMemory();
        super.onLowMemory();
    }

    private void startBackgroundServicesNow() {
        SpiderDebug.log("startup", "background services start cost=%sms", System.currentTimeMillis() - time);
        com.fongmi.android.tv.utils.StartupTrace.mark("bg.start");
        Server.get().start();
        com.fongmi.android.tv.utils.StartupTrace.mark("bg.serverStarted");
        startMultiThreadProxy();
        com.fongmi.android.tv.utils.StartupTrace.mark("bg.multiThreadProxy");
        PlaybackRemoteSyncer.start();
        com.fongmi.android.tv.utils.StartupTrace.mark("bg.playbackSyncer");
        RemoteAgent.get().start();
        com.fongmi.android.tv.utils.StartupTrace.mark("bg.remoteAgent");
        NsdDeviceDiscovery.register();
        com.fongmi.android.tv.utils.StartupTrace.mark("bg.nsd");
        com.fongmi.android.tv.lab.LabAutoStart.start(this);
        com.fongmi.android.tv.utils.StartupTrace.mark("bg.labAutoStart");
        SpiderDebug.log("startup", "background services ready cost=%sms", System.currentTimeMillis() - time);
    }

    private void startMultiThreadProxy() {
        try {
            var snapshot = MultiThreadProxy.applyStored();
            SpiderDebug.log("proxy",
                    "multi-thread proxy enabled=%s ready=%s port=%s revision=%s",
                    snapshot.config().enabled(),
                    snapshot.ready(),
                    snapshot.actualPort(),
                    snapshot.configRevision());
        } catch (Exception e) {
            SpiderDebug.log("proxy", "multi-thread proxy start failed error=%s", e.getMessage());
        }
    }

    public static void resumeBackgroundServices() {
        removeCallbacks(get().backgroundServicesStarter);
        DanmakuSearchListFocusFixer.start();
        post(get().backgroundServicesStarter, 1200);
        com.fongmi.android.tv.utils.StartupTrace.mark("scheduled bg services +1200ms");
    }

    public static void stopBackgroundServices() {
        removeCallbacks(get().backgroundServicesStarter);
        DanmakuSearchListFocusFixer.stop();
        MultiThreadProxy.stop();
        PlaybackRemoteSyncer.stop();
        RemoteAgent.get().stop();
        NsdDeviceDiscovery.unregister();
    }

    @Override
    public PackageManager getPackageManager() {
        if (hook != null) return hook;
        if (CompatScope.isActive()) {
            if (compatPackageManager == null) compatPackageManager = new CompatPackageManager(getBaseContext().getPackageManager());
            return compatPackageManager;
        }
        return getBaseContext().getPackageManager();
    }

    @Override
    public String getPackageName() {
        if (hook != null) return hook.getPackageName();
        if (CompatScope.isActive()) return CompatPackageManager.SPOOF_PACKAGE;
        return getBaseContext().getPackageName();
    }

    @Override
    public ApplicationInfo getApplicationInfo() {
        if (hook == null && CompatScope.isActive()) {
            try {
                return getPackageManager().getApplicationInfo(CompatPackageManager.SPOOF_PACKAGE, 0);
            } catch (Throwable ignored) {
            }
        }
        return super.getApplicationInfo();
    }

    public static String realPackageName() {
        App app = instance;
        if (app != null) {
            if (app.realPackageName != null) return app.realPackageName;
            try {
                return app.getBaseContext().getPackageName();
            } catch (Throwable ignored) {
            }
        }
        return "com.silent.android.tangtv";
    }

    public static String realPackageName(Context context) {
        if (context == null || context instanceof App) return realPackageName();
        return context.getPackageName();
    }

    @Override
    @SuppressWarnings("deprecation")
    public Resources getResources() {
        int language = Setting.getLanguage();
        if (resources == null || resourcesLanguage != language) {
            Resources resources = super.getResources();
            Configuration configuration = Setting.wrapLanguage(getBaseContext()).getResources().getConfiguration();
            // WebView adds its resource package to the framework-owned AssetManager on Android 9.
            resources.updateConfiguration(configuration, resources.getDisplayMetrics());
            this.resources = resources;
            resourcesLanguage = language;
        }
        return resources;
    }

    public void invalidateResources() {
        resources = null;
        resourcesLanguage = Integer.MIN_VALUE;
    }

    @Override
    public void onActivityResumed(@NonNull Activity activity) {
        if (activity != activity()) this.activity = activity;
    }

    @Override
    public void onActivityPaused(@NonNull Activity activity) {
        if (activity == activity()) this.activity = null;
    }

    @Override
    public void onActivityCreated(@NonNull Activity activity, @Nullable Bundle savedInstanceState) {
    }

    @Override
    public void onActivityDestroyed(@NonNull Activity activity) {
    }

    @Override
    public void onActivitySaveInstanceState(@NonNull Activity activity, @NonNull Bundle outState) {
    }

    @Override
    public void onActivityStarted(@NonNull Activity activity) {
    }

    @Override
    public void onActivityStopped(@NonNull Activity activity) {
    }
}
