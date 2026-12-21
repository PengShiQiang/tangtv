package com.fongmi.android.tv.download;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.util.Log;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.SiteApi;
import com.fongmi.android.tv.bean.Episode;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.impl.ParseCallback;
import com.fongmi.android.tv.player.ParseJob;
import com.fongmi.android.tv.player.PlayerHelper;
import com.fongmi.android.tv.service.DownloadService;
import com.fongmi.android.tv.setting.Setting;
import com.github.catvod.net.OkHttp;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.CipherInputStream;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

public class DownloadManager {

    private static final String TAG = "DownloadManager";
    private static final int MAX_CONCURRENT_TASKS = 2;
    private static final int MAX_RETRY = 3;
    private static final String PART = ".part";

    public static final int STORAGE_APP = 0;
    public static final int STORAGE_PUBLIC = 1;

    private static volatile DownloadManager instance;

    public interface Listener {
        void onDownloadsChanged();
    }

    public interface ImportCallback {
        void onImported(int added, int failed);
    }

    public static class EnqueueResult {
        public int added;
        public int skipped;
    }

    private static final class Resolved {
        final String url;
        final Map<String, String> headers;

        Resolved(String url, Map<String, String> headers) {
            this.url = url;
            this.headers = headers == null ? new HashMap<>() : headers;
        }
    }

    private static final class PausedException extends RuntimeException {
    }

    private final Object lock = new Object();
    private final Context context;
    private final List<DownloadTask> tasks = new ArrayList<>();
    private final Map<String, ActiveDownload> active = new LinkedHashMap<>();
    private final Set<String> closing = new HashSet<>();
    private final CopyOnWriteArraySet<Listener> listeners = new CopyOnWriteArraySet<>();
    private final ExecutorService resolver = Executors.newSingleThreadExecutor(r -> new Thread(r, "download-resolver"));
    private final ExecutorService taskExecutor = Executors.newCachedThreadPool(r -> new Thread(r, "download-task"));
    private final DownloadStore store;
    private final OkHttpClient client;
    private final AtomicBoolean notifyPending = new AtomicBoolean();
    private final java.util.Deque<String> logs = new java.util.ArrayDeque<>();
    private final Map<String, Long> watchBytes = new HashMap<>();
    private final Map<String, Long> watchTime = new HashMap<>();
    private final ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "download-watchdog"));
    private volatile File downloadDir;
    private boolean serviceStarted;

    private DownloadManager() {
        this.context = App.get();
        this.store = new DownloadStore(context.getFilesDir());
        this.client = OkHttp.client().newBuilder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .writeTimeout(20, TimeUnit.SECONDS)
                .build();
        this.downloadDir = resolveDownloadDir();
        loadTasks();
        watchdog.scheduleWithFixedDelay(this::checkStalls, 20, 20, TimeUnit.SECONDS);
    }

    public void log(String message) {
        String line = new java.text.SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new java.util.Date()) + "  " + message;
        synchronized (logs) {
            logs.addLast(line);
            while (logs.size() > 400) logs.removeFirst();
        }
        Log.i(TAG, message);
    }

    public String getLogText() {
        synchronized (logs) {
            StringBuilder builder = new StringBuilder();
            for (String line : logs) builder.append(line).append('\n');
            return builder.toString();
        }
    }

    private void checkStalls() {
        try {
            List<DownloadTask> snapshot = getTasks();
            long now = SystemClock.elapsedRealtime();
            for (DownloadTask task : snapshot) {
                if (task.status != DownloadTask.STATUS_RUNNING) {
                    watchBytes.remove(task.id);
                    watchTime.remove(task.id);
                    continue;
                }
                long bytes = task.downloadedBytes;
                Long seen = watchBytes.get(task.id);
                Long since = watchTime.get(task.id);
                if (seen == null || bytes > seen) {
                    watchBytes.put(task.id, bytes);
                    watchTime.put(task.id, now);
                    continue;
                }
                long idle = now - (since == null ? now : since);
                boolean resolving = TextUtils.isEmpty(task.resolvedUrl);
                long limit = resolving ? 120000L : 60000L;
                if (bytes <= 0 && idle >= limit) {
                    String reason = resolving ? "解析超过 2 分钟没有结果" : "开始下载后 60 秒没有任何数据";
                    log("看门狗：[" + task.displayTitle() + "] " + reason + "，已停止");
                    ActiveDownload download;
                    synchronized (lock) {
                        download = active.get(task.id);
                        if (download != null) download.abortReason = reason;
                    }
                    if (download != null) {
                        download.aborted = true;
                        download.cancelCalls();
                    }
                }
            }
        } catch (Throwable e) {
            Log.w(TAG, "watchdog failed", e);
        }
    }

    public static DownloadManager get() {
        if (instance == null) {
            synchronized (DownloadManager.class) {
                if (instance == null) instance = new DownloadManager();
            }
        }
        return instance;
    }

    private void loadTasks() {
        List<DownloadTask> loaded = store.load();
        synchronized (lock) {
            tasks.clear();
            long now = System.currentTimeMillis();
            for (DownloadTask task : loaded) {
                if (task.headers == null) task.headers = new LinkedHashMap<>();
                if (task.status == DownloadTask.STATUS_RUNNING || task.status == DownloadTask.STATUS_QUEUED) {
                    task.status = DownloadTask.STATUS_PAUSED;
                    task.error = null;
                    task.speed = 0;
                    task.updatedAt = now;
                }
                if (task.status == DownloadTask.STATUS_DONE) {
                    if (TextUtils.isEmpty(task.filePath) || !new File(task.filePath).exists()) {
                        task.status = DownloadTask.STATUS_ERROR;
                        task.error = "文件已不存在";
                        task.updatedAt = now;
                    }
                }
                tasks.add(task);
            }
            Collections.sort(tasks, (a, b) -> Long.compare(b.createdAt, a.createdAt));
        }
    }

    public void addListener(Listener listener) {
        if (listener != null) listeners.add(listener);
    }

    public void removeListener(Listener listener) {
        if (listener != null) listeners.remove(listener);
    }

    public List<DownloadTask> getTasks() {
        synchronized (lock) {
            return new ArrayList<>(tasks);
        }
    }

    public boolean hasWork() {
        synchronized (lock) {
            for (DownloadTask task : tasks) {
                if (task.status == DownloadTask.STATUS_QUEUED || task.status == DownloadTask.STATUS_RUNNING) return true;
            }
            return false;
        }
    }

    public String getDownloadDirPath() {
        return downloadDir.getAbsolutePath();
    }

    private File resolveDownloadDir() {
        if (Setting.getDownloadStorage() == STORAGE_PUBLIC) {
            File target = publicDir();
            if (target != null && (target.exists() || target.mkdirs())) return target;
        }
        File external = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        return new File(external == null ? context.getFilesDir() : external, "ChengyingTV");
    }

    private static File publicDir() {
        File base = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        return base == null ? null : new File(base, "ChengyingTV");
    }

    public static boolean canUsePublicDir() {
        File dir = publicDir();
        if (dir == null) return false;
        try {
            if (!dir.exists() && !dir.mkdirs()) return false;
            File probe = new File(dir, ".probe");
            boolean ok = probe.createNewFile() || probe.exists();
            if (ok) probe.delete();
            return ok;
        } catch (Throwable e) {
            return false;
        }
    }

    public int getStorageMode() {
        return Setting.getDownloadStorage();
    }

    public void setStorageMode(int mode) {
        Setting.putDownloadStorage(mode);
        synchronized (lock) {
            downloadDir = resolveDownloadDir();
        }
        notifyListeners();
    }

    private String localGroupName() {
        return context.getString(R.string.download_local_group);
    }

    public File getLocalDir() {
        return new File(downloadDir, localGroupName());
    }

    public EnqueueResult enqueue(String key, String flag, String title, List<Episode> episodes, int threads) {
        return enqueue(key, flag, title, null, episodes, threads);
    }

    public EnqueueResult enqueue(String key, String flag, String title, String poster, List<Episode> episodes, int threads) {
        EnqueueResult result = new EnqueueResult();
        if (episodes == null || episodes.isEmpty()) return result;
        String vodTitle = TextUtils.isEmpty(title) ? "视频" : title.trim();
        int threadCount = clampThreads(threads);
        boolean created = false;
        synchronized (lock) {
            for (Episode episode : episodes) {
                if (episode == null) continue;
                String episodeUrl = episode.getUrl();
                if (TextUtils.isEmpty(episodeUrl)) continue;
                DownloadTask existing = findDuplicateLocked(key, flag, episodeUrl);
                if (existing != null) {
                    boolean staleDone = existing.status == DownloadTask.STATUS_DONE
                            && (TextUtils.isEmpty(existing.filePath) || !new File(existing.filePath).exists());
                    if (!staleDone && existing.status != DownloadTask.STATUS_ERROR) {
                        result.skipped++;
                        continue;
                    }
                    tasks.remove(existing);
                    deleteTaskFiles(existing);
                }
                DownloadTask task = new DownloadTask();
                task.id = UUID.randomUUID().toString();
                task.sourceKey = TextUtils.isEmpty(key) ? "" : key;
                task.sourceFlag = TextUtils.isEmpty(flag) ? "" : flag;
                task.sourceEpisodeUrl = episodeUrl;
                task.title = vodTitle;
                task.episodeName = episodeTitle(episode);
                task.poster = poster == null ? "" : poster.trim();
                task.threadCount = threadCount;
                task.status = DownloadTask.STATUS_QUEUED;
                task.createdAt = task.updatedAt = System.currentTimeMillis();
                task.error = null;
                tasks.add(0, task);
                result.added++;
                created = true;
            }
            if (created) persistLocked();
        }
        if (created) {
            notifyListeners();
            dispatchNext();
        }
        return result;
    }

    private DownloadTask findDuplicateLocked(String key, String flag, String episodeUrl) {
        for (DownloadTask task : tasks) {
            if (TextUtils.equals(task.sourceKey, key)
                    && TextUtils.equals(task.sourceFlag, flag)
                    && TextUtils.equals(task.sourceEpisodeUrl, episodeUrl)) {
                return task;
            }
        }
        return null;
    }

    private String episodeTitle(Episode episode) {
        String display = episode.getDisplayName();
        if (!TextUtils.isEmpty(display)) return display;
        return episode.getName();
    }

    public void importLocalVideos(List<Uri> uris, ImportCallback callback) {
        if (uris == null || uris.isEmpty()) {
            if (callback != null) App.post(() -> callback.onImported(0, 0));
            return;
        }
        taskExecutor.execute(() -> {
            int added = 0;
            int failed = 0;
            for (Uri uri : uris) {
                try {
                    if (importLocalVideo(uri)) added++;
                    else failed++;
                } catch (Throwable e) {
                    Log.w(TAG, "import local video failed", e);
                    failed++;
                }
            }
            final int done = added;
            final int error = failed;
            if (callback != null) App.post(() -> callback.onImported(done, error));
            notifyListeners();
        });
    }

    private boolean importLocalVideo(Uri uri) throws Exception {
        String display = queryDisplayName(context.getContentResolver(), uri);
        if (TextUtils.isEmpty(display)) display = "video_" + System.currentTimeMillis();
        File target = copyInto(getLocalDir(), uri, display);
        return addLocalTask(target, null, display) != null;
    }

    public void importLocalFolder(Uri treeUri, ImportCallback callback) {
        if (treeUri == null) {
            if (callback != null) App.post(() -> callback.onImported(0, 0));
            return;
        }
        taskExecutor.execute(() -> {
            int added = 0;
            int failed = 0;
            try {
                String folder = queryTreeName(treeUri);
                if (TextUtils.isEmpty(folder)) folder = localGroupName();
                Map<String, List<DocumentEntry>> seriesMap = new LinkedHashMap<>();
                String rootId = DocumentsContract.getTreeDocumentId(treeUri);
                collectFolderVideos(treeUri, rootId, folder, seriesMap, 0);
                for (Map.Entry<String, List<DocumentEntry>> item : seriesMap.entrySet()) {
                    String series = item.getKey();
                    List<DocumentEntry> entries = item.getValue();
                    if (entries == null || entries.isEmpty()) continue;
                    Collections.sort(entries, (a, b) -> naturalCompare(a.name, b.name));
                    File dir = new File(getLocalDir(), sanitizeFileName(series));
                    if (!dir.exists() && !dir.mkdirs()) throw new IOException("无法创建目录");
                    List<DownloadTask> created = new ArrayList<>();
                    for (DocumentEntry entry : entries) {
                        try {
                            if (hasLocalEpisode(series, stripExtension(entry.name))) {
                                failed++;
                                continue;
                            }
                            File target = copyInto(dir, entry.uri, entry.name);
                            DownloadTask task = addLocalTask(target, series, stripExtension(entry.name));
                            if (task != null) {
                                created.add(task);
                                added++;
                            } else {
                                failed++;
                            }
                        } catch (Throwable e) {
                            Log.w(TAG, "import folder item failed: " + entry.name, e);
                            failed++;
                        }
                    }
                    applyOrder(created);
                }
            } catch (Throwable e) {
                Log.w(TAG, "import folder failed", e);
                failed++;
            }
            final int done = added;
            final int error = failed;
            if (callback != null) App.post(() -> callback.onImported(done, error));
            notifyListeners();
        });
    }

    private static final class DocumentEntry {
        final Uri uri;
        final String name;

        DocumentEntry(Uri uri, String name) {
            this.uri = uri;
            this.name = name;
        }
    }

    private String queryTreeName(Uri treeUri) {
        try {
            String docId = DocumentsContract.getTreeDocumentId(treeUri);
            Uri docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
            String name = queryDisplayName(context.getContentResolver(), docUri);
            if (!TextUtils.isEmpty(name)) return name;
        } catch (Throwable e) {
            Log.w(TAG, "query tree name failed", e);
        }
        try {
            String docId = DocumentsContract.getTreeDocumentId(treeUri);
            if (!TextUtils.isEmpty(docId)) {
                int slash = docId.lastIndexOf('/');
                int colon = docId.lastIndexOf(':');
                int start = Math.max(slash, colon);
                String name = start >= 0 && start < docId.length() - 1 ? docId.substring(start + 1) : docId;
                if (!TextUtils.isEmpty(name)) return name;
            }
        } catch (Throwable e) {
            Log.w(TAG, "query tree name fallback failed", e);
        }
        return "";
    }

    private void collectFolderVideos(Uri treeUri, String docId, String folderName,
                                     Map<String, List<DocumentEntry>> out, int depth) {
        if (depth > 6 || TextUtils.isEmpty(docId)) return;
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId);
        String[] projection = {
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE};
        List<String[]> subDirs = new ArrayList<>();
        List<DocumentEntry> videos = null;
        try (Cursor cursor = context.getContentResolver().query(children, projection, null, null, null)) {
            if (cursor != null) {
                while (cursor.moveToNext()) {
                    String id = cursor.getString(0);
                    String name = cursor.getString(1);
                    String mime = cursor.getString(2);
                    if (TextUtils.isEmpty(id) || TextUtils.isEmpty(name)) continue;
                    if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                        if (!name.startsWith(".")) subDirs.add(new String[]{id, name});
                        continue;
                    }
                    boolean video = isMediaName(name) || (mime != null && (mime.startsWith("video/") || mime.startsWith("audio/")));
                    if (!video) continue;
                    if (videos == null) videos = new ArrayList<>();
                    videos.add(new DocumentEntry(DocumentsContract.buildDocumentUriUsingTree(treeUri, id), name));
                }
            }
        } catch (Throwable e) {
            Log.w(TAG, "list folder failed", e);
        }
        if (videos != null && !videos.isEmpty()) {
            String series = TextUtils.isEmpty(folderName) ? localGroupName() : folderName;
            List<DocumentEntry> existing = out.get(series);
            if (existing == null) {
                existing = new ArrayList<>();
                out.put(series, existing);
            }
            existing.addAll(videos);
        }
        for (String[] sub : subDirs) collectFolderVideos(treeUri, sub[0], sub[1], out, depth + 1);
    }

    private boolean hasLocalEpisode(String series, String episodeName) {
        String title = TextUtils.isEmpty(series) ? localGroupName() : series;
        String episode = stripExtension(episodeName == null ? "" : episodeName);
        synchronized (lock) {
            for (DownloadTask task : tasks) {
                if (!task.local) continue;
                if (!title.equals(task.title)) continue;
                if (!episode.equals(task.episodeName)) continue;
                if (!TextUtils.isEmpty(task.filePath) && new File(task.filePath).exists()) return true;
            }
        }
        return false;
    }

    private boolean isMediaName(String name) {
        if (name == null) return false;
        return name.toLowerCase(Locale.ROOT)
                .matches(".*\\.(mp4|mkv|webm|flv|mov|avi|ts|m4v|mp3|m4a|aac|ogg|wav|rmvb|3gp)$");
    }

    private File copyInto(File dir, Uri uri, String display) throws Exception {
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("无法创建目录");
        String base = stripExtension(display == null ? "" : display);
        String ext = extensionOf(display);
        String name = sanitizeFileName(base);
        if (name.isEmpty()) name = "video_" + System.currentTimeMillis();
        File target = new File(dir, name + ext);
        int index = 1;
        while (target.exists()) {
            target = new File(dir, name + " (" + index + ")" + ext);
            index++;
        }
        try (InputStream in = context.getContentResolver().openInputStream(uri);
             OutputStream out = new BufferedOutputStream(new FileOutputStream(target))) {
            if (in == null) throw new IOException("无法读取视频");
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) > 0) out.write(buffer, 0, read);
        } catch (Throwable e) {
            target.delete();
            throw e;
        }
        return target;
    }

    private static int naturalCompare(String a, String b) {
        if (a == null) return b == null ? 0 : -1;
        if (b == null) return 1;
        int i = 0;
        int j = 0;
        while (i < a.length() && j < b.length()) {
            char ca = a.charAt(i);
            char cb = b.charAt(j);
            if (Character.isDigit(ca) && Character.isDigit(cb)) {
                int si = i;
                int sj = j;
                while (i < a.length() && Character.isDigit(a.charAt(i))) i++;
                while (j < b.length() && Character.isDigit(b.charAt(j))) j++;
                String na = a.substring(si, i).replaceFirst("^0+(?!$)", "");
                String nb = b.substring(sj, j).replaceFirst("^0+(?!$)", "");
                if (na.length() != nb.length()) return na.length() - nb.length();
                int cmp = na.compareTo(nb);
                if (cmp != 0) return cmp;
            } else {
                char la = Character.toLowerCase(ca);
                char lb = Character.toLowerCase(cb);
                if (la != lb) return la - lb;
                i++;
                j++;
            }
        }
        return (a.length() - i) - (b.length() - j);
    }

    private void applyOrder(List<DownloadTask> ordered) {
        if (ordered == null || ordered.isEmpty()) return;
        long base = System.currentTimeMillis();
        synchronized (lock) {
            for (int i = 0; i < ordered.size(); i++) {
                DownloadTask task = ordered.get(i);
                if (task == null || !tasks.contains(task)) continue;
                task.createdAt = base + i * 10L;
                task.updatedAt = Math.max(task.updatedAt, task.createdAt);
            }
            persistLocked();
        }
        notifyListeners();
    }

    public void reorder(List<DownloadTask> ordered) {
        applyOrder(ordered == null ? null : new ArrayList<>(ordered));
    }

    private String queryDisplayName(ContentResolver resolver, Uri uri) {
        try (Cursor cursor = resolver.query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0) {
                    String name = cursor.getString(index);
                    if (!TextUtils.isEmpty(name)) return name;
                }
            }
        } catch (Throwable e) {
            Log.w(TAG, "query display name failed", e);
        }
        String path = uri.getLastPathSegment();
        return TextUtils.isEmpty(path) ? "" : path;
    }

    private String stripExtension(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private String extensionOf(String name) {
        if (name == null) return ".mp4";
        int dot = name.lastIndexOf('.');
        if (dot <= 0 || dot == name.length() - 1) return ".mp4";
        String ext = name.substring(dot).toLowerCase(Locale.ROOT);
        if (ext.matches("\\.(mp4|mkv|webm|flv|mov|avi|ts|m4v|mp3|m4a|aac|ogg|wav|rmvb|3gp)")) return ext;
        return ".mp4";
    }

    public int scanLocalDir() {
        File dir = getLocalDir();
        if (!dir.exists()) return 0;
        int added = 0;
        added += scanLocalFiles(dir, null);
        File[] children = dir.listFiles();
        if (children != null) {
            for (File child : children) {
                if (child == null || !child.isDirectory()) continue;
                added += scanLocalFiles(child, child.getName());
            }
        }
        if (added > 0) notifyListeners();
        return added;
    }

    private int scanLocalFiles(File dir, String series) {
        if (dir == null || !dir.isDirectory()) return 0;
        File[] files = dir.listFiles();
        if (files == null) return 0;
        int added = 0;
        for (File file : files) {
            if (file == null || !file.isFile()) continue;
            if (!isMediaName(file.getName())) continue;
            if (addLocalTask(file, series, stripExtension(file.getName())) != null) added++;
        }
        return added;
    }

    private DownloadTask addLocalTask(File file, String series, String displayName) {
        synchronized (lock) {
            String path = file.getAbsolutePath();
            for (DownloadTask task : tasks) {
                if (path.equals(task.filePath)) return null;
            }
            DownloadTask task = new DownloadTask();
            task.id = UUID.randomUUID().toString();
            task.local = true;
            task.sourceKey = "local";
            task.sourceFlag = "";
            task.title = TextUtils.isEmpty(series) ? localGroupName() : series;
            task.episodeName = TextUtils.isEmpty(displayName) ? file.getName() : stripExtension(displayName);
            task.filePath = path;
            task.fileName = file.getName();
            task.totalBytes = task.downloadedBytes = file.length();
            task.status = DownloadTask.STATUS_DONE;
            task.createdAt = task.updatedAt = System.currentTimeMillis();
            tasks.add(0, task);
            persistLocked();
            return task;
        }
    }

    public void pause(String id) {
        ActiveDownload download = null;
        synchronized (lock) {
            DownloadTask task = findTaskLocked(id);
            if (task == null) return;
            download = active.remove(id);
            if (task.status == DownloadTask.STATUS_RUNNING || task.status == DownloadTask.STATUS_QUEUED) {
                task.status = DownloadTask.STATUS_PAUSED;
                task.speed = 0;
                task.updatedAt = System.currentTimeMillis();
                if (download != null) {
                    download.stop();
                    closing.add(id);
                }
                persistLocked();
            }
            updateServiceStateLocked();
        }
        if (download != null) {
            final ActiveDownload stopping = download;
            final String taskId = id;
            taskExecutor.execute(() -> {
                stopping.awaitStop(1500);
                synchronized (lock) {
                    closing.remove(taskId);
                }
                dispatchNext();
            });
        }
        notifyListeners();
        dispatchNext();
    }

    public void resume(String id) {
        synchronized (lock) {
            DownloadTask task = findTaskLocked(id);
            if (task == null) return;
            if (task.status == DownloadTask.STATUS_PAUSED) {
                task.status = DownloadTask.STATUS_QUEUED;
                task.error = null;
                task.updatedAt = System.currentTimeMillis();
                persistLocked();
            }
        }
        notifyListeners();
        dispatchNext();
    }

    public void retry(String id) {
        synchronized (lock) {
            DownloadTask task = findTaskLocked(id);
            if (task == null || task.status != DownloadTask.STATUS_ERROR) return;
            deleteTempFiles(task);
            task.status = DownloadTask.STATUS_QUEUED;
            task.error = null;
            task.resolvedUrl = null;
            task.hls = false;
            task.rangeSupported = false;
            task.totalSegments = 0;
            task.doneSegments = 0;
            task.totalBytes = 0;
            task.downloadedBytes = 0;
            task.speed = 0;
            task.updatedAt = System.currentTimeMillis();
            persistLocked();
        }
        notifyListeners();
        dispatchNext();
    }

    public void pauseAll() {
        List<String> ids = new ArrayList<>();
        synchronized (lock) {
            for (DownloadTask task : tasks) {
                if (task.isActive()) ids.add(task.id);
            }
        }
        for (String id : ids) pause(id);
    }

    public void resumeAll() {
        List<String> ids = new ArrayList<>();
        synchronized (lock) {
            for (DownloadTask task : tasks) {
                if (task.isPaused()) ids.add(task.id);
            }
        }
        for (String id : ids) resume(id);
    }

    public void delete(String id) {
        DownloadTask task;
        ActiveDownload download = null;
        synchronized (lock) {
            task = findTaskLocked(id);
            if (task == null) return;
            download = active.remove(id);
            tasks.remove(task);
            if (download != null) {
                download.stop();
                closing.add(id);
            }
            persistLocked();
            updateServiceStateLocked();
        }
        if (download != null) {
            final DownloadTask deleting = task;
            final ActiveDownload stopping = download;
            final String taskId = id;
            taskExecutor.execute(() -> {
                stopping.awaitStop(1500);
                deleteTaskFiles(deleting);
                synchronized (lock) {
                    closing.remove(taskId);
                }
                dispatchNext();
            });
        } else {
            deleteTaskFiles(task);
        }
        notifyListeners();
        dispatchNext();
    }

    private DownloadTask findTaskLocked(String id) {
        for (DownloadTask task : tasks) {
            if (TextUtils.equals(task.id, id)) return task;
        }
        return null;
    }

    private void dispatchNext() {
        synchronized (lock) {
            dispatchLocked();
            updateServiceStateLocked();
            persistLocked();
        }
    }

    private void dispatchLocked() {
        boolean changed = false;
        while (active.size() < MAX_CONCURRENT_TASKS) {
            DownloadTask next = null;
            for (DownloadTask task : tasks) {
                if (task.status == DownloadTask.STATUS_QUEUED && !closing.contains(task.id)) {
                    next = task;
                    break;
                }
            }
            if (next == null) break;
            next.status = DownloadTask.STATUS_RUNNING;
            next.error = null;
            next.speed = 0;
            next.updatedAt = System.currentTimeMillis();
            ActiveDownload download = new ActiveDownload(next);
            active.put(next.id, download);
            taskExecutor.execute(() -> runTask(download));
            changed = true;
        }
        if (changed) notifyListeners();
    }

    private void updateServiceStateLocked() {
        boolean work = false;
        for (DownloadTask task : tasks) {
            if (task.status == DownloadTask.STATUS_QUEUED || task.status == DownloadTask.STATUS_RUNNING) {
                work = true;
                break;
            }
        }
        if (work && !serviceStarted) {
            serviceStarted = true;
            DownloadService.start(context);
        } else if (!work && serviceStarted) {
            serviceStarted = false;
            DownloadService.stop(context);
        }
    }

    private void runTask(ActiveDownload download) {
        DownloadTask task = download.task;
        try {
            prepare(download);
            if (download.isStoppedOrAborted()) throw new PausedException();
            if (task.hls) downloadHls(download);
            else downloadHttp(download);
            if (download.isStoppedOrAborted()) throw new PausedException();
            validateDownloadedFile(download);
            synchronized (lock) {
                if (download.stopped || !tasks.contains(task)) return;
                task.status = DownloadTask.STATUS_DONE;
                task.error = null;
                task.speed = 0;
                task.updatedAt = System.currentTimeMillis();
                if (task.hls) task.doneSegments = task.totalSegments;
                else if (task.totalBytes > 0) task.downloadedBytes = task.totalBytes;
                task.downloadedBytes = task.totalBytes > 0 ? task.totalBytes : Math.max(task.downloadedBytes, 0);
                active.remove(task.id, download);
                persistLocked();
                updateServiceStateLocked();
            }
            notifyListeners();
            dispatchNext();
        } catch (PausedException e) {
            boolean failed = download.aborted && !download.stopped;
            synchronized (lock) {
                active.remove(task.id, download);
                if (failed && tasks.contains(task) && task.status == DownloadTask.STATUS_RUNNING) {
                    task.status = DownloadTask.STATUS_ERROR;
                    task.error = TextUtils.isEmpty(download.abortReason) ? "下载失败" : download.abortReason;
                    task.speed = 0;
                    task.updatedAt = System.currentTimeMillis();
                    persistLocked();
                } else if (!download.stopped && tasks.contains(task) && task.status == DownloadTask.STATUS_RUNNING) {
                    task.status = DownloadTask.STATUS_ERROR;
                    task.error = "下载已中止";
                    task.speed = 0;
                    task.updatedAt = System.currentTimeMillis();
                    persistLocked();
                }
                updateServiceStateLocked();
            }
            if (failed) log("任务失败：[" + task.displayTitle() + "] " + DownloadTask.safe(task.error));
            notifyListeners();
            dispatchNext();
        } catch (Throwable e) {
            boolean stopped = download.stopped;
            synchronized (lock) {
                active.remove(task.id, download);
                if (!stopped && tasks.contains(task)) {
                    task.status = DownloadTask.STATUS_ERROR;
                    task.error = TextUtils.isEmpty(download.abortReason) ? friendlyMessage(e) : download.abortReason;
                    task.speed = 0;
                    task.updatedAt = System.currentTimeMillis();
                    persistLocked();
                } else if (!tasks.contains(task)) {
                    // task deleted
                } else if (task.status == DownloadTask.STATUS_RUNNING) {
                    task.status = DownloadTask.STATUS_PAUSED;
                    task.speed = 0;
                    task.updatedAt = System.currentTimeMillis();
                    persistLocked();
                }
                updateServiceStateLocked();
            }
            Log.w(TAG, "task failed: " + task.displayTitle(), e);
            log("任务异常：[" + task.displayTitle() + "] " + task.error);
            notifyListeners();
            dispatchNext();
        }
    }

    private void prepare(ActiveDownload download) throws Exception {
        DownloadTask task = download.task;
        if (TextUtils.isEmpty(task.resolvedUrl)) {
            Resolved resolved = resolveSource(task);
            download.checkActive();
            synchronized (lock) {
                task.resolvedUrl = resolved.url;
                task.headers = new LinkedHashMap<>(resolved.headers);
                task.hls = looksLikeM3u8(resolved.url);
                task.updatedAt = System.currentTimeMillis();
                persistLocked();
            }
        }
        download.checkActive();
        if (!looksLikeM3u8(task.resolvedUrl) && !task.hls) {
            probe(download);
        } else {
            synchronized (lock) {
                task.hls = true;
            }
        }
    }

    private Resolved resolveSource(DownloadTask task) throws Exception {
        final String key = task.sourceKey;
        final String flag = task.sourceFlag;
        final String episodeUrl = task.sourceEpisodeUrl;
        Result result;
        long started = SystemClock.elapsedRealtime();
        log("解析开始：[" + task.displayTitle() + "] key=" + key);
        try {
            result = resolver.submit((Callable<Result>) () -> SiteApi.playerContentIsolated(key, flag, episodeUrl)).get(70, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            log("解析超时：70 秒无结果");
            throw new IOException("解析播放地址超时");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            log("解析异常：" + (cause == null ? "未知" : cause.getClass().getSimpleName() + " " + cause.getMessage()));
            if (cause instanceof Exception) throw (Exception) cause;
            throw new IOException(cause == null ? "解析播放地址失败" : cause.getMessage(), cause);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("已取消");
        }
        if (result == null) throw new IOException("解析播放地址失败");
        String webUrl = result.getUrl().v();
        String realUrl = result.getRealUrl();
        if (TextUtils.isEmpty(realUrl)) realUrl = webUrl;
        String direct = realUrl;
        boolean needsParse = result.needParse() || result.shouldUseParse();
        boolean playUrlPrefixed = result.getPlayUrl().startsWith("parse:") || result.getPlayUrl().startsWith("json:");
        Map<String, String> headers = new HashMap<>();
        if (result.getHeader() != null) headers.putAll(result.getHeader());
        log("解析返回：" + hostOf(direct) + " needParse=" + (needsParse ? 1 : 0)
                + " parse=" + (result.shouldUseParse() ? 1 : 0)
                + " parseFlag=" + result.getParse()
                + " 耗时 " + (SystemClock.elapsedRealtime() - started) + "ms"
                + (headers.isEmpty() ? "" : " 头=" + headers.size()));
        boolean realIsHttp = realUrl != null && realUrl.startsWith("http");
        if (!needsParse && realIsHttp) {
            return new Resolved(realUrl, headers);
        }
        if (!playUrlPrefixed && realIsHttp && looksLikeDirectMedia(realUrl)) {
            return new Resolved(realUrl, headers);
        }
        boolean webIsHttp = webUrl != null && webUrl.startsWith("http");
        if (needsParse || (webIsHttp && !realIsHttp)) {
            return parseOrSniff(result, webUrl, webIsHttp, headers);
        }
        if (webIsHttp) {
            return parseOrSniff(result, webUrl, true, headers);
        }
        if (!webIsHttp && !TextUtils.isEmpty(webUrl)) {
            return parseWithWebView(result, headers);
        }
        if (result.hasMsg()) throw new IOException(result.getMsg());
        if (TextUtils.isEmpty(direct)) throw new IOException("解析播放地址失败");
        return new Resolved(direct, headers);
    }

    private Resolved parseOrSniff(Result result, String webUrl, boolean webIsHttp, Map<String, String> headers) throws Exception {
        if (webIsHttp) {
            try {
                return parseWithWebView(result, headers);
            } catch (Exception e) {
                log("WebView 解析失败，尝试页面嗅探：" + friendlyMessage(e));
                String sniffed = sniffMediaUrl(webUrl, headers);
                if (!TextUtils.isEmpty(sniffed)) {
                    log("页面嗅探命中：" + hostOf(sniffed));
                    return new Resolved(sniffed, headers);
                }
                throw e;
            }
        }
        return parseWithWebView(result, headers);
    }

    private Resolved parseWithWebView(Result result, Map<String, String> baseHeaders) throws Exception {
        final AtomicReference<Map<String, String>> parsedHeaders = new AtomicReference<>();
        final AtomicReference<String> parsedUrl = new AtomicReference<>();
        final AtomicBoolean success = new AtomicBoolean(false);
        final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        ParseJob job = ParseJob.create(new ParseCallback() {
            @Override
            public void onParseSuccess(Map<String, String> headers, String url, String from) {
                parsedHeaders.set(headers);
                parsedUrl.set(url);
                success.set(true);
                latch.countDown();
            }

            @Override
            public void onParseError() {
                latch.countDown();
            }
        });
        job.start(result, result.shouldUseParse());
        log("进入 WebView 解析");
        boolean done = latch.await(45, TimeUnit.SECONDS);
        if (!done) {
            App.post(job::stop);
            log("WebView 解析超时（45 秒）");
            throw new IOException("解析播放地址超时");
        }
        if (!success.get() || TextUtils.isEmpty(parsedUrl.get())) {
            log("WebView 解析失败");
            if (result.hasMsg()) throw new IOException(result.getMsg());
            throw new IOException("解析播放地址失败");
        }
        log("WebView 解析成功：" + hostOf(parsedUrl.get()));
        Map<String, String> headers = new HashMap<>(baseHeaders);
        if (parsedHeaders.get() != null) headers.putAll(parsedHeaders.get());
        return new Resolved(parsedUrl.get(), headers);
    }

    private void probe(ActiveDownload download) throws Exception {
        DownloadTask task = download.task;
        String url;
        Map<String, String> headers;
        synchronized (lock) {
            url = task.resolvedUrl;
            headers = new LinkedHashMap<>(task.headers == null ? Collections.emptyMap() : task.headers);
        }
        Request request = requestBuilder(url, headers).header("Range", "bytes=0-0").build();
        Call call = client.newCall(request);
        download.register(call);
        try (Response response = call.execute()) {
            if (response.code() == 416) throw new IOException("文件不可下载 (HTTP 416)");
            if (!response.isSuccessful()) {
                log("探测失败：HTTP " + response.code() + " " + hostOf(response.request().url().toString()));
                throw new IOException("HTTP " + response.code());
            }
            String finalUrl = response.request().url().toString();
            String contentType = response.header("Content-Type");
            if (looksLikeM3u8(finalUrl) || isM3u8ContentType(contentType)) {
                log("探测结果：HLS 播放列表 " + hostOf(finalUrl));
                synchronized (lock) {
                    task.hls = true;
                    task.resolvedUrl = finalUrl;
                    task.updatedAt = System.currentTimeMillis();
                    persistLocked();
                }
                return;
            }
            if (contentType != null && contentType.toLowerCase(Locale.ROOT).contains("text/html")) {
                log("探测结果：返回网页而非视频 " + hostOf(finalUrl));
                throw new IOException("解析结果是网页，不是视频");
            }
            long total = 0;
            boolean range = false;
            if (response.code() == 206) {
                total = parseTotalFromContentRange(response.header("Content-Range"));
                range = total > 0;
            } else if (response.code() == 200) {
                total = response.body() == null ? 0 : response.body().contentLength();
                if (total < 0) total = 0;
                range = false;
            }
            log("探测结果：HTTP " + response.code() + " 大小=" + DownloadTask.formatBytes(total)
                    + " 分段=" + (range ? "支持" : "不支持") + " 类型=" + (contentType == null ? "未知" : contentType));
            synchronized (lock) {
                task.resolvedUrl = finalUrl;
                task.totalBytes = total;
                task.rangeSupported = range;
                task.hls = false;
                ensureFilePathLocked(task, guessExtension(finalUrl, contentType));
                task.updatedAt = System.currentTimeMillis();
                persistLocked();
            }
        } finally {
            download.unregister(call);
        }
    }

    private long parseTotalFromContentRange(String value) {
        if (TextUtils.isEmpty(value)) return 0;
        try {
            int slash = value.lastIndexOf('/');
            if (slash < 0) return 0;
            String total = value.substring(slash + 1).trim();
            if ("*".equals(total)) return 0;
            return Long.parseLong(total);
        } catch (Throwable e) {
            return 0;
        }
    }

    private void ensureFilePathLocked(DownloadTask task, String extension) {
        if (!TextUtils.isEmpty(task.filePath)) {
            if (task.fileName == null) task.fileName = new File(task.filePath).getName();
            return;
        }
        File dir = downloadDir;
        String show = sanitizeFileName(DownloadTask.safe(task.title));
        if (!show.isEmpty()) {
            dir = new File(downloadDir, show);
            if (!dir.exists()) dir.mkdirs();
        }
        if (!dir.exists()) {
            dir = downloadDir;
            if (!dir.exists()) dir.mkdirs();
        }
        String base = sanitizeFileName(DownloadTask.safe(task.title) + (TextUtils.isEmpty(task.episodeName) ? "" : " - " + DownloadTask.safe(task.episodeName)));
        if (base.isEmpty()) base = "video_" + System.currentTimeMillis();
        if (base.length() > 80) base = base.substring(0, 80);
        String ext = TextUtils.isEmpty(extension) ? ".mp4" : extension;
        File target = new File(dir, base + ext);
        int index = 1;
        while (filePathUsedLocked(task, target) || target.exists()) {
            target = new File(dir, base + " (" + index + ")" + ext);
            index++;
        }
        task.filePath = target.getAbsolutePath();
        task.fileName = target.getName();
    }

    private boolean filePathUsedLocked(DownloadTask self, File file) {
        String path = file.getAbsolutePath();
        for (DownloadTask task : tasks) {
            if (task != self && path.equals(task.filePath)) return true;
        }
        return false;
    }

    private String sanitizeFileName(String name) {
        String value = name == null ? "" : name.trim();
        value = value.replaceAll("[\\\\/:*?\"<>|\\r\\n\\t]", "_");
        value = value.replaceAll("\\s+", " ");
        return value.trim();
    }

    private String guessExtension(String url, String contentType) {
        String path = url == null ? "" : url.toLowerCase(Locale.ROOT);
        int query = path.indexOf('?');
        if (query >= 0) path = path.substring(0, query);
        int fragment = path.indexOf('#');
        if (fragment >= 0) path = path.substring(0, fragment);
        int dot = path.lastIndexOf('.');
        if (dot >= 0) {
            String ext = path.substring(dot);
            if (ext.matches("\\.(mp4|mkv|webm|flv|mov|avi|ts|m4v|mp3|m4a|aac|ogg|wav)")) return ext;
        }
        String ct = contentType == null ? "" : contentType.toLowerCase(Locale.ROOT);
        if (ct.contains("flv")) return ".flv";
        if (ct.contains("webm")) return ".webm";
        if (ct.contains("matroska")) return ".mkv";
        if (ct.contains("quicktime")) return ".mov";
        if (ct.contains("mp2t")) return ".ts";
        if (ct.contains("mpeg") && ct.contains("audio")) return ".mp3";
        if (ct.contains("audio/mp4") || ct.contains("audio/x-m4a")) return ".m4a";
        if (ct.contains("audio/")) return ".mp3";
        return ".mp4";
    }

    private void downloadHttp(ActiveDownload download) throws Exception {
        DownloadTask task = download.task;
        long total;
        boolean range;
        int threads;
        synchronized (lock) {
            total = task.totalBytes;
            range = task.rangeSupported;
            threads = clampThreads(task.threadCount);
            if (TextUtils.isEmpty(task.filePath)) ensureFilePathLocked(task, ".mp4");
        }
        if (range && total > 0) {
            int parts = computeParts(total, threads);
            if (parts > 1) {
                log("HTTP 分段下载：总大小 " + DownloadTask.formatBytes(total) + " 分 " + parts + " 段");
                downloadSegments(download, parts);
                return;
            }
        }
        log("HTTP 单线程下载：总大小 " + DownloadTask.formatBytes(total) + " 续传=" + (range && total > 0));
        downloadSingle(download, range && total > 0);
    }

    private int computeParts(long total, int threads) {
        if (total <= 0) return 1;
        long chunk = 512 * 1024L;
        int bySize = (int) Math.max(1, total / chunk);
        return Math.max(1, Math.min(threads, bySize));
    }

    private void downloadSegments(ActiveDownload download, int parts) throws Exception {
        DownloadTask task = download.task;
        String filePath;
        long total;
        String url;
        Map<String, String> headers;
        synchronized (lock) {
            filePath = task.filePath;
            total = task.totalBytes;
            url = task.resolvedUrl;
            headers = new LinkedHashMap<>(task.headers == null ? Collections.emptyMap() : task.headers);
        }
        long baseSize = total / parts;
        long existing = 0;
        for (int i = 0; i < parts; i++) {
            long start = i * baseSize;
            long end = i == parts - 1 ? total - 1 : (i + 1) * baseSize - 1;
            long len = end - start + 1;
            File part = new File(filePath + PART + i);
            if (part.exists()) {
                if (part.length() > len) part.delete();
                else existing += part.length();
            }
        }
        synchronized (lock) {
            download.baseBytes = existing;
            download.progressBytes.set(0);
            task.downloadedBytes = existing;
            task.speed = 0;
            task.rangeSupported = true;
            task.updatedAt = System.currentTimeMillis();
        }
        download.report(task, true);
        ExecutorService pool = Executors.newFixedThreadPool(parts, r -> new Thread(r, "download-seg"));
        download.pool = pool;
        List<Future<?>> futures = new ArrayList<>();
        AtomicInteger retries = new AtomicInteger();
        for (int i = 0; i < parts; i++) {
            final int index = i;
            long start = i * baseSize;
            long end = i == parts - 1 ? total - 1 : (i + 1) * baseSize - 1;
            long len = end - start + 1;
            File part = new File(filePath + PART + i);
            if (part.exists() && part.length() >= len) continue;
            futures.add(pool.submit(() -> {
                try {
                    downloadSegmentPart(download, index, start, end, url, headers, part);
                    return null;
                } catch (Throwable e) {
                    download.aborted = true;
                    download.cancelCalls();
                    if (e instanceof Exception) throw (Exception) e;
                    throw new IOException(e == null ? "下载失败" : e.getMessage(), e);
                }
            }));
        }
        try {
            for (Future<?> future : futures) {
                try {
                    future.get();
                } catch (ExecutionException e) {
                    download.aborted = true;
                    download.cancelCalls();
                    pool.shutdownNow();
                    Throwable cause = e.getCause();
                    if (download.stopped) throw new PausedException();
                    if (cause instanceof PausedException) throw new IOException("下载失败");
                    if (cause instanceof Exception) throw (Exception) cause;
                    throw new IOException(cause == null ? "下载失败" : cause.getMessage(), cause);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    download.aborted = true;
                    download.cancelCalls();
                    pool.shutdownNow();
                    throw new PausedException();
                }
            }
        } finally {
            if (download.stopped) pool.shutdownNow();
        }
        if (download.isStoppedOrAborted()) throw new PausedException();
        pool.shutdownNow();
        download.checkActive();
        mergeSegments(download, parts, filePath, total);
    }

    private void downloadSegmentPart(ActiveDownload download, int index, long start, long end, String url, Map<String, String> headers, File part) throws Exception {
        DownloadTask task = download.task;
        long expected = end - start + 1;
        int attempt = 0;
        while (true) {
            download.checkActive();
            long have = part.exists() ? part.length() : 0;
            if (have >= expected) return;
            long from = start + have;
            Request request = requestBuilder(url, headers).header("Range", "bytes=" + from + "-" + end).build();
            Call call = client.newCall(request);
            download.register(call);
            boolean madeProgress = false;
            try (Response response = call.execute()) {
                if (response.code() != 206) throw new IOException("服务器不支持分段下载 (HTTP " + response.code() + ")");
                if (response.body() == null) throw new IOException("下载内容为空");
                try (InputStream in = response.body().byteStream(); FileOutputStream out = new FileOutputStream(part, true)) {
                    byte[] buffer = new byte[65536];
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        download.checkActive();
                        out.write(buffer, 0, read);
                        download.noteBytes(task, read);
                        madeProgress = true;
                    }
                    out.flush();
                }
                if (part.length() >= expected) return;
                throw new IOException("分段下载不完整");
            } catch (PausedException e) {
                throw e;
            } catch (Throwable e) {
                if (download.stopped || download.aborted) throw new PausedException();
                if (madeProgress) attempt = 0;
                attempt++;
                if (attempt >= MAX_RETRY) {
                    if (e instanceof Exception) throw (Exception) e;
                    throw new IOException(e.getMessage(), e);
                }
                sleepQuietly(400L * attempt);
            } finally {
                download.unregister(call);
            }
        }
    }

    private void mergeSegments(ActiveDownload download, int parts, String filePath, long total) throws Exception {
        File tmp = new File(filePath + ".tmp");
        long sum = 0;
        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(tmp))) {
            byte[] buffer = new byte[1024 * 1024];
            for (int i = 0; i < parts; i++) {
                download.checkActive();
                File part = new File(filePath + PART + i);
                if (!part.exists()) throw new IOException("分段文件缺失: " + i);
                sum += part.length();
                try (InputStream in = new BufferedInputStream(new FileInputStream(part))) {
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        download.checkActive();
                        out.write(buffer, 0, read);
                    }
                }
            }
        } catch (Throwable e) {
            tmp.delete();
            throw e;
        }
        if (sum != total) {
            tmp.delete();
            throw new IOException("分段合并长度不一致");
        }
        File target = new File(filePath);
        if (target.exists()) target.delete();
        if (!tmp.renameTo(target)) {
            copyFileToFile(tmp, target, download);
            tmp.delete();
        }
        for (int i = 0; i < parts; i++) new File(filePath + PART + i).delete();
        synchronized (lock) {
            download.task.totalBytes = total;
            download.task.downloadedBytes = total;
            download.task.updatedAt = System.currentTimeMillis();
        }
    }

    private void downloadSingle(ActiveDownload download, boolean rangeResume) throws Exception {
        DownloadTask task = download.task;
        String filePath;
        String url;
        Map<String, String> headers;
        synchronized (lock) {
            filePath = task.filePath;
            url = task.resolvedUrl;
            headers = new LinkedHashMap<>(task.headers == null ? Collections.emptyMap() : task.headers);
            if (TextUtils.isEmpty(filePath)) {
                ensureFilePathLocked(task, ".mp4");
                filePath = task.filePath;
            }
            task.rangeSupported = rangeResume;
        }
        File temp = new File(filePath + PART);
        if (!rangeResume && temp.exists()) temp.delete();
        long existing = rangeResume && temp.exists() ? temp.length() : 0;
        synchronized (lock) {
            download.baseBytes = existing;
            download.progressBytes.set(0);
            task.downloadedBytes = existing;
            task.speed = 0;
        }
        download.report(task, true);
        int attempt = 0;
        while (true) {
            download.checkActive();
            existing = rangeResume && temp.exists() ? temp.length() : 0;
            synchronized (lock) {
                download.baseBytes = existing;
                download.progressBytes.set(0);
                task.downloadedBytes = existing;
            }
            Request.Builder builder = requestBuilder(url, headers);
            if (rangeResume && existing > 0) builder.header("Range", "bytes=" + existing + "-");
            Request request = builder.build();
            Call call = client.newCall(request);
            download.register(call);
            boolean madeProgress = false;
            try (Response response = call.execute()) {
                if (!response.isSuccessful() || response.body() == null) throw new IOException("HTTP " + response.code());
                boolean append = rangeResume && existing > 0 && response.code() == 206;
                if (!append) {
                    existing = 0;
                    if (temp.exists()) temp.delete();
                    synchronized (lock) {
                        download.baseBytes = 0;
                        download.progressBytes.set(0);
                        task.downloadedBytes = 0;
                    }
                }
                long bodyLength = response.body().contentLength();
                synchronized (lock) {
                    if (bodyLength >= 0 && (!append || task.totalBytes <= 0)) {
                        task.totalBytes = append ? existing + bodyLength : bodyLength;
                    }
                    if (response.code() == 206) task.rangeSupported = true;
                }
                try (InputStream in = response.body().byteStream(); FileOutputStream out = new FileOutputStream(temp, append)) {
                    byte[] buffer = new byte[65536];
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        download.checkActive();
                        out.write(buffer, 0, read);
                        download.noteBytes(task, read);
                        madeProgress = true;
                    }
                    out.flush();
                }
                long got;
                long expected;
                synchronized (lock) {
                    got = download.baseBytes + download.progressBytes.get();
                    expected = task.totalBytes;
                    if (expected <= 0) {
                        task.totalBytes = got;
                        expected = got;
                    }
                    task.downloadedBytes = got;
                }
                if (expected > 0 && got < expected) throw new IOException("下载不完整");
                download.checkActive();
                File target = new File(filePath);
                if (target.exists()) target.delete();
                if (!temp.renameTo(target)) {
                    copyFileToFile(temp, target, download);
                    temp.delete();
                }
                synchronized (lock) {
                    task.totalBytes = got;
                    task.downloadedBytes = got;
                    task.updatedAt = System.currentTimeMillis();
                }
                return;
            } catch (PausedException e) {
                throw e;
            } catch (Throwable e) {
                if (download.stopped) throw new PausedException();
                if (download.aborted) throw new IOException("下载已中止");
                if (madeProgress) attempt = 0;
                attempt++;
                if (attempt >= MAX_RETRY) {
                    if (e instanceof Exception) throw (Exception) e;
                    throw new IOException(e.getMessage(), e);
                }
                sleepQuietly(400L * attempt);
            } finally {
                download.unregister(call);
            }
        }
    }

    private void downloadHls(ActiveDownload download) throws Exception {
        DownloadTask task = download.task;
        String playlistUrl;
        Map<String, String> headers;
        synchronized (lock) {
            playlistUrl = task.resolvedUrl;
            headers = new LinkedHashMap<>(task.headers == null ? Collections.emptyMap() : task.headers);
        }
        HlsPlaylist playlist = fetchPlaylist(download, playlistUrl, headers);
        download.checkActive();
        if (playlist.segments.isEmpty()) throw new IOException("播放列表没有分片");
        log("HLS 下载：分片 " + playlist.segments.size() + " 个，加密=" + playlist.segments.get(0).encrypted);
        String filePath;
        int existingDone = 0;
        long existingBytes = 0;
        synchronized (lock) {
            task.hls = true;
            task.resolvedUrl = playlist.mediaUrl;
            task.totalSegments = playlist.segments.size();
            ensureFilePathLocked(task, playlist.extension());
            filePath = task.filePath;
            for (int i = 0; i < playlist.segments.size(); i++) {
                File seg = segmentFile(filePath, i);
                if (seg.exists() && seg.length() > 0) {
                    existingDone++;
                    existingBytes += seg.length();
                } else if (seg.exists()) {
                    seg.delete();
                }
            }
            download.baseBytes = existingBytes;
            download.progressBytes.set(0);
            task.downloadedBytes = existingBytes;
            task.doneSegments = existingDone;
            task.speed = 0;
            task.totalBytes = 0;
            task.updatedAt = System.currentTimeMillis();
            persistLocked();
        }
        download.report(task, true);
        if (playlist.mapUrl != null && !TextUtils.isEmpty(playlist.mapUrl)) {
            downloadInitSegment(download, playlist.mapUrl, filePath, headers);
        }
        int workers = Math.min(clampThreads(task.threadCount), Math.max(1, playlist.segments.size()));
        ExecutorService pool = Executors.newFixedThreadPool(workers, r -> new Thread(r, "download-hls"));
        download.pool = pool;
        List<Future<?>> futures = new ArrayList<>();
        AtomicInteger done = new AtomicInteger(existingDone);
        for (int i = 0; i < playlist.segments.size(); i++) {
            final int index = i;
            File seg = segmentFile(filePath, i);
            if (seg.exists() && seg.length() > 0) continue;
            futures.add(pool.submit(() -> {
                try {
                    downloadHlsSegment(download, playlist.segments.get(index), index, seg, headers, done);
                    return null;
                } catch (Throwable e) {
                    download.aborted = true;
                    download.cancelCalls();
                    if (e instanceof Exception) throw (Exception) e;
                    throw new IOException(e == null ? "下载失败" : e.getMessage(), e);
                }
            }));
        }
        try {
            for (Future<?> future : futures) {
                try {
                    future.get();
                } catch (ExecutionException e) {
                    download.aborted = true;
                    download.cancelCalls();
                    pool.shutdownNow();
                    Throwable cause = e.getCause();
                    if (download.stopped) throw new PausedException();
                    if (cause instanceof PausedException) throw new IOException("下载失败");
                    if (cause instanceof Exception) throw (Exception) cause;
                    throw new IOException(cause == null ? "下载失败" : cause.getMessage(), cause);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    download.aborted = true;
                    download.cancelCalls();
                    pool.shutdownNow();
                    throw new PausedException();
                }
            }
        } finally {
            if (download.stopped) pool.shutdownNow();
        }
        if (download.isStoppedOrAborted()) throw new PausedException();
        pool.shutdownNow();
        download.checkActive();
        mergeHls(download, playlist, filePath);
    }

    private void mergeHls(ActiveDownload download, HlsPlaylist playlist, String filePath) throws Exception {
        File tmp = new File(filePath + ".tmp");
        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(tmp))) {
            if (playlist.mapUrl != null && !TextUtils.isEmpty(playlist.mapUrl)) {
                File init = new File(filePath + ".init" + PART);
                if (!init.exists()) throw new IOException("初始化分片缺失");
                copyToOutput(init, out, download);
            }
            for (int i = 0; i < playlist.segments.size(); i++) {
                download.checkActive();
                File seg = segmentFile(filePath, i);
                if (!seg.exists() || seg.length() <= 0) throw new IOException("分片缺失: " + (i + 1));
                copyToOutput(seg, out, download);
            }
        } catch (Throwable e) {
            tmp.delete();
            throw e;
        }
        File target = new File(filePath);
        if (target.exists()) target.delete();
        if (!tmp.renameTo(target)) {
            copyFileToFile(tmp, target, download);
            tmp.delete();
        }
        for (int i = 0; i < playlist.segments.size(); i++) segmentFile(filePath, i).delete();
        if (playlist.mapUrl != null) new File(filePath + ".init" + PART).delete();
        synchronized (lock) {
            long length = target.length();
            download.task.totalBytes = length;
            download.task.downloadedBytes = length;
            download.task.doneSegments = playlist.segments.size();
            download.task.updatedAt = System.currentTimeMillis();
        }
    }

    private void downloadInitSegment(ActiveDownload download, String url, String filePath, Map<String, String> headers) throws Exception {
        File target = new File(filePath + ".init" + PART);
        if (target.exists() && target.length() > 0) return;
        download.checkActive();
        Request request = requestBuilder(url, headers).build();
        Call call = client.newCall(request);
        download.register(call);
        File tmp = new File(filePath + ".init.tmp");
        try (Response response = call.execute()) {
            if (!response.isSuccessful() || response.body() == null) throw new IOException("初始化分片下载失败 (HTTP " + response.code() + ")");
            try (InputStream in = response.body().byteStream(); FileOutputStream out = new FileOutputStream(tmp)) {
                byte[] buffer = new byte[65536];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    download.checkActive();
                    out.write(buffer, 0, read);
                }
            }
            if (target.exists()) target.delete();
            if (!tmp.renameTo(target)) {
                copyFileToFile(tmp, target, download);
                tmp.delete();
            }
        } catch (Throwable e) {
            tmp.delete();
            if (e instanceof PausedException) throw e;
            if (download.stopped) throw new PausedException();
            throw e instanceof Exception ? (Exception) e : new IOException(e.getMessage(), e);
        } finally {
            download.unregister(call);
        }
    }

    private void downloadHlsSegment(ActiveDownload download, HlsSegment segment, int index, File target, Map<String, String> headers, AtomicInteger done) throws Exception {
        DownloadTask task = download.task;
        File tmp = new File(target.getAbsolutePath() + ".tmp");
        File raw = new File(target.getAbsolutePath() + ".raw");
        int attempt = 0;
        while (true) {
            download.checkActive();
            if (target.exists() && target.length() > 0) return;
            Request request = requestBuilder(segment.url, headers).build();
            Call call = client.newCall(request);
            download.register(call);
            boolean madeProgress = false;
            try (Response response = call.execute()) {
                if (!response.isSuccessful() || response.body() == null) throw new IOException("分片下载失败 (HTTP " + response.code() + ")");
                if (segment.encrypted && !TextUtils.isEmpty(segment.keyUrl)) {
                    try (InputStream in = response.body().byteStream(); FileOutputStream out = new FileOutputStream(raw)) {
                        byte[] buffer = new byte[65536];
                        int read;
                        while ((read = in.read(buffer)) != -1) {
                            download.checkActive();
                            out.write(buffer, 0, read);
                            download.noteBytes(task, read);
                            madeProgress = true;
                        }
                    }
                    byte[] key = fetchKey(download, segment.keyUrl, headers);
                    byte[] iv = parseIv(segment.ivHex, segment.sequence);
                    decryptFile(raw, tmp, key, iv);
                    raw.delete();
                } else {
                    try (InputStream in = response.body().byteStream(); FileOutputStream out = new FileOutputStream(tmp)) {
                        byte[] buffer = new byte[65536];
                        int read;
                        while ((read = in.read(buffer)) != -1) {
                            download.checkActive();
                            out.write(buffer, 0, read);
                            download.noteBytes(task, read);
                            madeProgress = true;
                        }
                    }
                }
                if (target.exists()) target.delete();
                if (!tmp.renameTo(target)) {
                    copyFileToFile(tmp, target, download);
                    tmp.delete();
                }
                int count = done.incrementAndGet();
                synchronized (lock) {
                    if (!download.stopped) {
                        task.doneSegments = count;
                        task.updatedAt = System.currentTimeMillis();
                        if (SystemClock.elapsedRealtime() - download.lastPersistTime >= 1000) {
                            download.lastPersistTime = SystemClock.elapsedRealtime();
                            persistLocked();
                        }
                    }
                }
                download.report(task, true);
                return;
            } catch (PausedException e) {
                tmp.delete();
                raw.delete();
                throw e;
            } catch (Throwable e) {
                tmp.delete();
                raw.delete();
                if (download.stopped) throw new PausedException();
                if (download.aborted) throw new IOException("下载已中止");
                if (madeProgress) attempt = 0;
                attempt++;
                if (attempt >= MAX_RETRY) {
                    if (e instanceof Exception) throw (Exception) e;
                    throw new IOException(e.getMessage(), e);
                }
                sleepQuietly(400L * attempt);
            } finally {
                download.unregister(call);
            }
        }
    }

    private byte[] fetchKey(ActiveDownload download, String keyUrl, Map<String, String> headers) throws Exception {
        byte[] cached = download.keys.get(keyUrl);
        if (cached != null) return cached;
        Request request = requestBuilder(keyUrl, headers).build();
        Call call = client.newCall(request);
        download.register(call);
        try (Response response = call.execute()) {
            if (!response.isSuccessful() || response.body() == null) throw new IOException("获取解密密钥失败");
            byte[] data = response.body().bytes();
            if (data.length != 16) throw new IOException("解密密钥长度异常");
            download.keys.put(keyUrl, data);
            return data;
        } finally {
            download.unregister(call);
        }
    }

    private void decryptFile(File raw, File out, byte[] key, byte[] iv) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
        try (InputStream in = new BufferedInputStream(new FileInputStream(raw));
             CipherInputStream cipherIn = new CipherInputStream(in, cipher);
             OutputStream output = new BufferedOutputStream(new FileOutputStream(out))) {
            byte[] buffer = new byte[65536];
            int read;
            while ((read = cipherIn.read(buffer)) != -1) output.write(buffer, 0, read);
        }
    }

    private HlsPlaylist fetchPlaylist(ActiveDownload download, String url, Map<String, String> headers) throws Exception {
        String current = url;
        for (int depth = 0; depth < 3; depth++) {
            download.checkActive();
            Request request = requestBuilder(current, headers).build();
            Call call = client.newCall(request);
            download.register(call);
            String content;
            String finalUrl;
            try (Response response = call.execute()) {
                if (!response.isSuccessful() || response.body() == null) throw new IOException("获取播放列表失败 (HTTP " + response.code() + ")");
                content = response.body().string();
                finalUrl = response.request().url().toString();
            } finally {
                download.unregister(call);
            }
            if (content == null || !content.contains("#EXTM3U")) throw new IOException("不是有效的 m3u8 播放列表");
            if (content.contains("#EXT-X-STREAM-INF")) {
                String variant = pickBestVariant(content, finalUrl);
                if (TextUtils.isEmpty(variant)) throw new IOException("播放列表中没有可用清晰度");
                current = variant;
                continue;
            }
            return parseMediaPlaylist(content, finalUrl);
        }
        throw new IOException("播放列表嵌套层数过多");
    }

    private String pickBestVariant(String content, String baseUrl) {
        String bestUrl = null;
        long bestBandwidth = -1;
        String[] lines = content.split("\\r?\\n");
        long bandwidth = -1;
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.startsWith("#EXT-X-STREAM-INF")) {
                try {
                    Matcher matcher = Pattern.compile("BANDWIDTH=(\\d+)").matcher(trimmed);
                    bandwidth = matcher.find() ? Long.parseLong(matcher.group(1)) : 0;
                } catch (Throwable ignored) {
                    bandwidth = 0;
                }
            } else if (!trimmed.isEmpty() && !trimmed.startsWith("#") && bandwidth >= 0) {
                String resolved = resolveUrl(baseUrl, trimmed);
                if (bandwidth > bestBandwidth) {
                    bestBandwidth = bandwidth;
                    bestUrl = resolved;
                } else if (bestUrl == null) {
                    bestUrl = resolved;
                }
                bandwidth = -1;
            }
        }
        return bestUrl;
    }

    private HlsPlaylist parseMediaPlaylist(String content, String baseUrl) throws IOException {
        HlsPlaylist playlist = new HlsPlaylist();
        playlist.mediaUrl = baseUrl;
        long mediaSequence = 0;
        String keyUrl = null;
        String keyIv = null;
        String mapUrl = null;
        String[] lines = content.split("\\r?\\n");
        int index = 0;
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            if (trimmed.startsWith("#EXT-X-MEDIA-SEQUENCE:")) {
                try {
                    mediaSequence = Long.parseLong(trimmed.substring(trimmed.indexOf(':') + 1).trim());
                } catch (Throwable ignored) {
                }
            } else if (trimmed.startsWith("#EXT-X-MAP:")) {
                Map<String, String> attrs = parseAttributes(trimmed);
                String uri = attrs.get("URI");
                if (!TextUtils.isEmpty(uri)) mapUrl = resolveUrl(baseUrl, uri);
            } else if (trimmed.startsWith("#EXT-X-KEY:")) {
                Map<String, String> attrs = parseAttributes(trimmed);
                String method = attrs.get("METHOD");
                if (method == null) method = "NONE";
                if ("NONE".equalsIgnoreCase(method)) {
                    keyUrl = null;
                    keyIv = null;
                } else if ("AES-128".equalsIgnoreCase(method)) {
                    String uri = attrs.get("URI");
                    if (TextUtils.isEmpty(uri)) throw new IOException("m3u8 缺少解密密钥地址");
                    keyUrl = resolveUrl(baseUrl, uri);
                    keyIv = attrs.get("IV");
                } else {
                    throw new IOException("暂不支持该 m3u8 加密方式: " + method);
                }
            } else if (!trimmed.startsWith("#")) {
                HlsSegment segment = new HlsSegment();
                segment.url = resolveUrl(baseUrl, trimmed);
                segment.sequence = mediaSequence + index;
                segment.keyUrl = keyUrl;
                segment.ivHex = keyIv;
                segment.encrypted = !TextUtils.isEmpty(keyUrl);
                playlist.segments.add(segment);
                index++;
            }
        }
        playlist.mapUrl = mapUrl;
        return playlist;
    }

    private Map<String, String> parseAttributes(String line) {
        Map<String, String> attrs = new HashMap<>();
        int colon = line.indexOf(':');
        if (colon < 0) return attrs;
        String body = line.substring(colon + 1);
        String[] parts = body.split(",(?=(?:[^\"]*\"[^\"]*\")*[^\"]*$)");
        for (String part : parts) {
            int eq = part.indexOf('=');
            if (eq <= 0) continue;
            String key = part.substring(0, eq).trim();
            String value = part.substring(eq + 1).trim();
            if (value.startsWith("\"") && value.endsWith("\"") && value.length() >= 2) {
                value = value.substring(1, value.length() - 1);
            }
            attrs.put(key, value);
        }
        return attrs;
    }

    private byte[] parseIv(String ivHex, long sequence) {
        byte[] iv = new byte[16];
        if (!TextUtils.isEmpty(ivHex)) {
            String hex = ivHex.trim().toLowerCase(Locale.ROOT).replace("0x", "");
            while (hex.length() < 32) hex = "0" + hex;
            if (hex.length() > 32) hex = hex.substring(hex.length() - 32);
            for (int i = 0; i < 16; i++) {
                try {
                    iv[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
                } catch (Throwable ignored) {
                    iv[i] = 0;
                }
            }
            return iv;
        }
        long value = sequence;
        for (int i = 15; i >= 8; i--) {
            iv[i] = (byte) (value & 0xff);
            value >>= 8;
        }
        return iv;
    }

    private String resolveUrl(String baseUrl, String reference) {
        try {
            return new URL(new URL(baseUrl), reference).toString();
        } catch (Throwable e) {
            return reference;
        }
    }

    private File segmentFile(String filePath, int index) {
        return new File(filePath + ".seg" + index + PART);
    }

    private Request.Builder requestBuilder(String url, Map<String, String> headers) {
        Request.Builder builder = new Request.Builder().url(url);
        boolean hasUa = false;
        boolean hasCookie = false;
        if (headers != null) {
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null) continue;
                String name = entry.getKey().trim();
                if (name.isEmpty()) continue;
                String lower = name.toLowerCase(Locale.ROOT);
                if (lower.equals("host") || lower.equals("connection") || lower.equals("content-length")
                        || lower.equals("transfer-encoding") || lower.equals("upgrade")
                        || lower.equals("accept-encoding") || lower.equals("range")) continue;
                String value = entry.getValue();
                if (lower.equals("user-agent") && !TextUtils.isEmpty(value.trim())) hasUa = true;
                if (lower.equals("cookie") && !TextUtils.isEmpty(value.trim())) hasCookie = true;
                try {
                    builder.header(name, value);
                } catch (Throwable ignored) {
                }
            }
        }
        if (!hasUa) {
            String ua = PlayerHelper.getUa();
            if (!TextUtils.isEmpty(ua)) builder.header("User-Agent", ua);
        }
        if (!hasCookie) {
            String cookie = cookieFor(url);
            if (!TextUtils.isEmpty(cookie)) builder.header("Cookie", cookie);
        }
        builder.header("Accept-Encoding", "identity");
        return builder;
    }

    private String cookieFor(String url) {
        try {
            String cookie = android.webkit.CookieManager.getInstance().getCookie(url);
            return cookie == null ? "" : cookie.trim();
        } catch (Throwable e) {
            return "";
        }
    }

    private void copyToOutput(File file, OutputStream out, ActiveDownload download) throws Exception {
        byte[] buffer = new byte[1024 * 1024];
        try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                download.checkActive();
                out.write(buffer, 0, read);
            }
        }
    }

    private void copyFileToFile(File source, File target, ActiveDownload download) throws Exception {
        File tmp = new File(target.getAbsolutePath() + ".copy");
        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(tmp))) {
            copyToOutput(source, out, download);
        }
        if (target.exists()) target.delete();
        if (!tmp.renameTo(target)) {
            copyFileSimple(tmp, target);
            tmp.delete();
        }
    }

    private void copyFileSimple(File source, File target) throws IOException {
        try (InputStream in = new BufferedInputStream(new FileInputStream(source));
             OutputStream out = new BufferedOutputStream(new FileOutputStream(target))) {
            byte[] buffer = new byte[1024 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
        }
    }

    private void deleteTempFiles(DownloadTask task) {
        if (task == null || TextUtils.isEmpty(task.filePath)) return;
        File target = new File(task.filePath);
        File parent = target.getParentFile();
        if (parent == null) return;
        String prefix = task.fileName == null ? target.getName() : task.fileName;
        File[] files = parent.listFiles();
        if (files != null) {
            for (File file : files) {
                String name = file.getName();
                if (name.startsWith(prefix + ".")) file.delete();
            }
        }
    }

    public void deleteTaskFiles(DownloadTask task) {
        if (task == null || TextUtils.isEmpty(task.filePath)) return;
        File target = new File(task.filePath);
        File parent = target.getParentFile();
        if (parent != null) {
            String prefix = task.fileName == null ? target.getName() : task.fileName;
            File[] files = parent.listFiles();
            if (files != null) {
                for (File file : files) {
                    String name = file.getName();
                    if (name.equals(prefix) || name.startsWith(prefix + ".")) file.delete();
                }
            }
        }
        if (target.exists()) target.delete();
    }

    private boolean isM3u8ContentType(String contentType) {
        if (contentType == null) return false;
        String value = contentType.toLowerCase(Locale.ROOT);
        return value.contains("mpegurl") || value.contains("m3u8");
    }

    private boolean looksLikeM3u8(String url) {
        if (TextUtils.isEmpty(url)) return false;
        String path = url.toLowerCase(Locale.ROOT);
        int query = path.indexOf('?');
        if (query >= 0) path = path.substring(0, query);
        return path.contains(".m3u8");
    }

    private boolean looksLikeDirectMedia(String url) {
        if (TextUtils.isEmpty(url)) return false;
        if (looksLikeM3u8(url)) return true;
        String path = url.toLowerCase(Locale.ROOT);
        int query = path.indexOf('?');
        if (query >= 0) path = path.substring(0, query);
        return path.matches(".*\\.(mp4|mkv|webm|flv|mov|avi|ts|m4v|mp3|m4a|aac|ogg|wav)$");
    }

    private static String hostOf(String url) {
        if (TextUtils.isEmpty(url)) return "空地址";
        try {
            java.net.URL parsed = new java.net.URL(url);
            return parsed.getHost();
        } catch (Throwable e) {
            return url.length() > 60 ? url.substring(0, 60) : url;
        }
    }

    private String sniffMediaUrl(String pageUrl, Map<String, String> headers) {
        try {
            Request request = requestBuilder(pageUrl, headers)
                    .header("Accept", "text/html,application/xhtml+xml,*/*")
                    .build();
            try (Response response = client.newCall(request).execute()) {
                if (!response.isSuccessful() || response.body() == null) return null;
                String body = response.body().string();
                if (body.length() > 2 * 1024 * 1024) body = body.substring(0, 2 * 1024 * 1024);
                body = body.replace("\\/", "/")
                        .replace("\\" + "u002F", "/")
                        .replace("\\" + "u002f", "/")
                        .replace("&amp;", "&");
                Matcher matcher = Pattern.compile("(?i)https?://[^\\s\"'<>\\\\)]+?\\.(?:m3u8|mp4)(?:\\?[^\\s\"'<>\\\\)]*)?").matcher(body);
                String fallback = null;
                while (matcher.find()) {
                    String candidate = matcher.group();
                    if (isSuspiciousMediaUrl(candidate)) continue;
                    if (looksLikeM3u8(candidate)) return candidate;
                    if (fallback == null) fallback = candidate;
                }
                return fallback;
            }
        } catch (Throwable e) {
            log("页面嗅探异常：" + e.getClass().getSimpleName() + " " + e.getMessage());
            return null;
        }
    }

    private boolean isSuspiciousMediaUrl(String url) {
        String lower = url.toLowerCase(Locale.ROOT);
        return lower.contains("/ad/") || lower.contains("/ads/") || lower.contains("advert")
                || lower.contains("preview") || lower.contains("trailer") || lower.contains("sample")
                || lower.contains("loading") || lower.contains("placeholder") || lower.contains("/demo");
    }

    private void validateDownloadedFile(ActiveDownload download) throws Exception {
        String path;
        synchronized (lock) {
            path = download.task.filePath;
        }
        if (TextUtils.isEmpty(path)) throw new IOException("下载文件路径为空");
        File file = new File(path);
        if (!file.exists() || file.length() <= 0) throw new IOException("下载文件为空");
        byte[] head = new byte[512];
        int read = 0;
        try (java.io.FileInputStream in = new java.io.FileInputStream(file)) {
            int n;
            while (read < head.length && (n = in.read(head, read, head.length - read)) != -1) read += n;
        }
        String text = new String(head, 0, read, java.nio.charset.StandardCharsets.UTF_8)
                .replace("\uFEFF", "").trim().toLowerCase(Locale.ROOT);
        if (text.startsWith("<!doctype html") || text.startsWith("<html") || text.contains("<head")
                || text.startsWith("#extm3u") || text.startsWith("<?xml")) {
            file.delete();
            throw new IOException("解析结果是网页或播放列表，不是真实视频地址");
        }
    }

    private String friendlyMessage(Throwable error) {
        if (error == null) return "下载失败";
        String message = error.getMessage();
        if (TextUtils.isEmpty(message)) message = error.getClass().getSimpleName();
        if (message.contains("Canceled")) return "已取消";
        if (message.contains("timeout") || message.contains("Timeout")) return "连接超时";
        if (message.length() > 120) message = message.substring(0, 120);
        return message;
    }

    private int clampThreads(int value) {
        return Math.max(1, Math.min(value, 16));
    }

    private void persistLocked() {
        try {
            String json = App.gson().toJson(tasks);
            store.saveAsync(json);
        } catch (Throwable ignored) {
        }
    }

    private void notifyListeners() {
        if (listeners.isEmpty()) return;
        if (!notifyPending.compareAndSet(false, true)) return;
        App.post(() -> {
            notifyPending.set(false);
            for (Listener listener : listeners) {
                try {
                    listener.onDownloadsChanged();
                } catch (Throwable ignored) {
                }
            }
        });
    }

    private void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new PausedException();
        }
    }

    private final class ActiveDownload {
        final DownloadTask task;
        final List<Call> calls = Collections.synchronizedList(new ArrayList<>());
        final AtomicLong progressBytes = new AtomicLong();
        final Map<String, byte[]> keys = new java.util.concurrent.ConcurrentHashMap<>();
        volatile boolean stopped;
        volatile boolean aborted;
        volatile String abortReason;
        volatile ExecutorService pool;
        long baseBytes;
        long lastReportTime;
        long lastReportBytes;
        long lastLogTime;
        long lastPersistTime = SystemClock.elapsedRealtime();

        ActiveDownload(DownloadTask task) {
            this.task = task;
        }

        boolean isStoppedOrAborted() {
            return stopped || aborted || Thread.currentThread().isInterrupted();
        }

        void checkActive() {
            if (isStoppedOrAborted()) throw new PausedException();
        }

        void register(Call call) {
            synchronized (calls) {
                if (isStoppedOrAborted()) {
                    call.cancel();
                    throw new PausedException();
                }
                calls.add(call);
            }
        }

        void unregister(Call call) {
            calls.remove(call);
        }

        void cancelCalls() {
            List<Call> copy;
            synchronized (calls) {
                copy = new ArrayList<>(calls);
            }
            for (Call call : copy) {
                try {
                    call.cancel();
                } catch (Throwable ignored) {
                }
            }
        }

        void stop() {
            stopped = true;
            cancelCalls();
            ExecutorService executor = pool;
            if (executor != null) executor.shutdownNow();
        }

        void awaitStop(long millis) {
            ExecutorService executor = pool;
            if (executor == null) return;
            try {
                executor.awaitTermination(millis, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        void noteBytes(DownloadTask task, long delta) {
            progressBytes.addAndGet(delta);
            report(task, false);
        }

        void report(DownloadTask task, boolean force) {
            long now = SystemClock.elapsedRealtime();
            synchronized (lock) {
                if (stopped) return;
                task.downloadedBytes = baseBytes + progressBytes.get();
                if (!force && now - lastReportTime < 350) return;
                if (lastReportTime > 0) {
                    long elapsed = now - lastReportTime;
                    if (elapsed > 0) {
                        long delta = task.downloadedBytes - lastReportBytes;
                        task.speed = Math.max(0, delta * 1000 / elapsed);
                    }
                }
                lastReportTime = now;
                lastReportBytes = task.downloadedBytes;
                if (now - lastPersistTime >= 1000) {
                    lastPersistTime = now;
                    task.updatedAt = System.currentTimeMillis();
                    persistLocked();
                }
                if (now - lastLogTime >= 5000) {
                    lastLogTime = now;
                    log("进度：[" + task.displayTitle() + "] " + DownloadTask.formatBytes(task.downloadedBytes)
                            + (task.totalBytes > 0 ? "/" + DownloadTask.formatBytes(task.totalBytes) : "")
                            + " " + DownloadTask.formatBytes(task.speed) + "/s");
                }
            }
            notifyListeners();
        }
    }
}