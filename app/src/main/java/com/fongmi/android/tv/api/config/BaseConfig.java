package com.fongmi.android.tv.api.config;

import android.text.TextUtils;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.SourceCache;
import com.fongmi.android.tv.api.loader.BaseLoader;
import com.fongmi.android.tv.bean.Config;
import com.fongmi.android.tv.event.ConfigEvent;
import com.fongmi.android.tv.impl.Callback;
import com.fongmi.android.tv.server.Server;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.Task;
import com.fongmi.android.tv.utils.UrlUtil;
import com.github.catvod.bean.Header;
import com.github.catvod.bean.Proxy;
import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.Json;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.InterruptedIOException;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

abstract class BaseConfig {

    public static final int VOD = 0;
    public static final int LIVE = 1;
    public static final int WALL = 2;

    private final AtomicInteger taskId = new AtomicInteger(0);
    private final ThreadLocal<String> appliedCache = new ThreadLocal<>();

    protected boolean sync;
    protected volatile Config config;
    private volatile Future<?> future;

    protected abstract String getTag();

    protected abstract Config defaultConfig();

    protected abstract void load(Config config) throws Throwable;

    protected abstract void applyCache(Config config, String data) throws Throwable;

    protected abstract boolean isLoaded();

    protected boolean isCacheUsable() {
        return isLoaded();
    }

    protected void beforeLoad() {
    }

    protected void onLoadSuccess() {
    }

    protected String cacheKey(Config config) {
        return "config|" + getTag() + "|" + config.getUrl();
    }

    protected boolean isAppliedCache(String data) {
        String cached = appliedCache.get();
        return cached != null && cached.equals(data);
    }

    private String applyLocalCache(Config config) {
        if (config == null || config.isEmpty()) return null;
        String key = cacheKey(config);
        String data = SourceCache.read(key);
        if (TextUtils.isEmpty(data)) return null;
        try {
            applyCache(config, data);
            if (isCacheUsable()) return data;
        } catch (Throwable e) {
            e.printStackTrace();
        }
        SourceCache.delete(key);
        return null;
    }

    public void ensureLoaded() {
        try {
            if (isLoaded()) return;
            BaseLoader.get().awaitClear();
            synchronized (this) {
                if (isLoaded()) return;
                beforeLoad();
                if (config == null) config = defaultConfig();
                Server.get().start();
                if (applyLocalCache(config) != null) {
                    onLoadSuccess();
                    return;
                }
                load(config);
                onLoadSuccess();
            }
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    protected void postEvent() {
        ConfigEvent.common();
    }

    public boolean needSync(String url) {
        return sync || config == null || TextUtils.isEmpty(config.getUrl()) || url.equals(config.getUrl());
    }

    public Config getConfig() {
        return config == null ? defaultConfig() : config;
    }

    protected void setHeaders(List<Header> headers) {
        OkHttp.responseInterceptor().addAll(headers);
    }

    protected void setProxy(List<Proxy> proxy) {
        OkHttp.selector().addAll(proxy);
    }

    protected void setHosts(List<String> hosts) {
        OkHttp.dns().addAll(hosts);
    }

    public void load(Callback callback) {
        beforeLoad();
        int id = taskId.incrementAndGet();
        if (future != null && !future.isDone()) future.cancel(true);
        future = Task.submit(() -> loadConfig(id, config, callback));
        callback.start();
    }

    protected void loadConfig(int id, Config config, Callback callback) {
        boolean post = true;
        String cached = null;
        try {
            BaseLoader.get().awaitClear();
            if (taskId.get() != id) return;
            Server.get().start();
            OkHttp.cancel(getTag());
            cached = applyLocalCache(config);
            if (cached != null) {
                if (taskId.get() != id) return;
                appliedCache.set(cached);
                onLoadSuccess();
                postEvent();
                App.post(() -> Notify.show(config.getNotice()));
                App.post(callback::success);
            }
            load(config);
            if (taskId.get() != id) return;
            if (config.equals(this.config)) config.update();
            boolean unchanged = cached != null && cached.equals(SourceCache.read(cacheKey(config)));
            if (unchanged) {
                post = false;
            } else {
                onLoadSuccess();
                App.post(() -> Notify.show(config.getNotice()));
                App.post(callback::success);
            }
        } catch (Throwable e) {
            e.printStackTrace();
            if (isCanceled(e)) {
                if (cached != null) post = false;
                return;
            }
            if (taskId.get() != id) return;
            if (cached != null) {
                // 已有本地缓存可用，后台刷新失败时静默保留缓存内容
                post = false;
                return;
            }
            if (TextUtils.isEmpty(config.getUrl())) App.post(() -> callback.error(""));
            else App.post(() -> callback.error(Notify.getError(R.string.error_config_get, e)));
        } finally {
            appliedCache.remove();
            if (taskId.get() == id && post) postEvent();
        }
    }

    protected boolean isCanceled(Throwable e) {
        if ("Canceled".equals(e.getMessage())) return true;
        if (e instanceof InterruptedException) return true;
        if (e instanceof InterruptedIOException) return true;
        return e.getCause() instanceof InterruptedIOException;
    }

    protected JsonArray fetchArray(JsonObject object, String key) {
        if (!object.has(key)) return new JsonArray();
        JsonElement element = object.get(key);
        if (element.isJsonObject()) return new JsonArray();
        if (element.isJsonPrimitive()) element = fetch(element.getAsString());
        JsonArray result = new JsonArray();
        for (JsonElement item : element.getAsJsonArray()) {
            if (item.isJsonPrimitive()) result.addAll(fetch(item.getAsString()));
            else if (item.isJsonObject()) result.add(item);
        }
        return result;
    }

    private JsonArray fetch(String url) {
        try {
            JsonElement parsed = Json.parse(OkHttp.string(UrlUtil.convert(url)));
            return parsed.isJsonArray() ? parsed.getAsJsonArray() : new JsonArray();
        } catch (Exception e) {
            return new JsonArray();
        }
    }
}
