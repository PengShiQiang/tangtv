package com.fongmi.android.tv.ui.activity;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.appcompat.widget.Toolbar;
import androidx.core.content.FileProvider;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.SiteApi;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.databinding.ActivityDownloadShowBinding;
import com.fongmi.android.tv.db.AppDatabase;
import com.fongmi.android.tv.setting.Setting;
import com.fongmi.android.tv.download.DownloadGroup;
import com.fongmi.android.tv.download.DownloadManager;
import com.fongmi.android.tv.download.DownloadTask;
import com.fongmi.android.tv.ui.adapter.DownloadEpisodeAdapter;
import com.fongmi.android.tv.ui.base.BaseActivity;
import com.fongmi.android.tv.ui.dialog.DownloadOrderDialog;
import com.fongmi.android.tv.utils.ImgUtil;
import com.fongmi.android.tv.utils.Notify;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

public class DownloadShowActivity extends BaseActivity implements DownloadEpisodeAdapter.Listener, DownloadManager.Listener {

    private static final String EXTRA_KEY = "group_key";
    private static final String EXTRA_TITLE = "group_title";
    private static final String EXTRA_POSTER = "group_poster";
    private static final String EXTRA_LOCAL = "group_local";
    private static final int MENU_ORDER = 1;

    private ActivityDownloadShowBinding mBinding;
    private DownloadEpisodeAdapter mAdapter;
    private DownloadManager mManager;
    private GridLayoutManager mLayout;
    private String mKey;
    private boolean mLocal;
    private MenuItem mOrderItem;

    public static void start(Context context, DownloadGroup group) {
        Intent intent = new Intent(context, DownloadShowActivity.class);
        intent.putExtra(EXTRA_KEY, group.key);
        intent.putExtra(EXTRA_TITLE, group.title);
        intent.putExtra(EXTRA_POSTER, group.poster);
        intent.putExtra(EXTRA_LOCAL, group.local);
        context.startActivity(intent);
    }

    @Override
    protected ViewBinding getBinding() {
        return mBinding = ActivityDownloadShowBinding.inflate(getLayoutInflater());
    }

    @Override
    public void setSupportActionBar(Toolbar toolbar) {
        super.setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) getSupportActionBar().setDisplayHomeAsUpEnabled(true);
    }

    @Override
    protected void initView(Bundle savedInstanceState) {
        setSupportActionBar(mBinding.toolbar);
        mManager = DownloadManager.get();
        mKey = getIntent().getStringExtra(EXTRA_KEY);
        mLocal = getIntent().getBooleanExtra(EXTRA_LOCAL, false);
        String title = getIntent().getStringExtra(EXTRA_TITLE);
        if (title == null) title = "";
        mBinding.toolbar.setTitle(title);
        ImgUtil.load(title, getIntent().getStringExtra(EXTRA_POSTER), mBinding.poster, true, 252, 378);
        mLayout = new GridLayoutManager(this, mLocal ? 2 : 6);
        mBinding.recycler.setLayoutManager(mLayout);
        mBinding.recycler.setAdapter(mAdapter = new DownloadEpisodeAdapter(this));
        refresh();
    }

    @Override
    protected void initEvent() {
        mBinding.toolbar.setNavigationOnClickListener(v -> finish());
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(Menu.NONE, MENU_ORDER, 0, R.string.download_edit_order).setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER);
        mOrderItem = menu.findItem(MENU_ORDER);
        if (mOrderItem != null) mOrderItem.setVisible(mLocal);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        if (item.getItemId() == MENU_ORDER) {
            editOrder();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private void editOrder() {
        DownloadGroup group = findGroup(DownloadGroup.from(mManager.getTasks()));
        if (group == null || group.tasks.isEmpty()) return;
        DownloadOrderDialog.show(this, group.tasks, mManager::reorder);
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (mManager != null) {
            mManager.addListener(this);
            refresh();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (mManager != null) mManager.removeListener(this);
    }

    @Override
    public void onDownloadsChanged() {
        refresh();
    }

    private DownloadGroup findGroup(List<DownloadGroup> groups) {
        for (DownloadGroup group : groups) if (group.key.equals(mKey)) return group;
        return null;
    }

    private void refresh() {
        if (mBinding == null || mManager == null) return;
        DownloadGroup group = findGroup(DownloadGroup.from(mManager.getTasks()));
        if (group == null) {
            finish();
            return;
        }
        mBinding.toolbar.setTitle(group.title);
        mBinding.name.setText(group.title);
        mLocal = group.local;
        if (mOrderItem != null) mOrderItem.setVisible(group.local);
        if (group.local) {
            String meta = getString(R.string.download_show_meta_local, group.tasks.size());
            if (group.totalBytes() > 0) meta += " · " + DownloadTask.formatBytes(group.totalBytes());
            mBinding.meta.setText(meta);
        } else {
            String meta = getString(R.string.download_show_meta, group.doneCount(), group.activeCount());
            long speed = group.speed();
            long downloaded = group.downloadedBytes();
            long total = group.totalBytes();
            if (downloaded > 0) meta += " · " + DownloadTask.formatBytes(downloaded) + (total > 0 ? "/" + DownloadTask.formatBytes(total) : "");
            if (speed > 0) meta += " · " + DownloadTask.formatBytes(speed) + "/s";
            if (group.hasActive() && group.hasKnownProgress()) meta += " · " + group.progressPercent() + "%";
            mBinding.meta.setText(meta);
        }
        boolean active = group.hasActive();
        mBinding.overall.setVisibility(active ? View.VISIBLE : View.GONE);
        if (active) {
            boolean known = group.hasKnownProgress();
            mBinding.overall.setIndeterminate(!known);
            if (known) mBinding.overall.setProgress(group.progressPercent());
        }
        ImgUtil.load(group.title, group.poster, mBinding.poster, true, 252, 378);
        int span = group.local ? 2 : 6;
        if (mLayout.getSpanCount() != span) mLayout.setSpanCount(span);
        mAdapter.setItems(group.tasks, group.local);
        mBinding.empty.setVisibility(group.tasks.isEmpty() ? View.VISIBLE : View.GONE);
    }

    @Override
    public void onClick(DownloadTask task) {
        if (task == null) return;
        if (task.isDone()) play(task);
        else if (task.isRunning() || task.isQueued()) mManager.pause(task.id);
        else if (task.isPaused()) mManager.resume(task.id);
        else if (task.isError()) mManager.retry(task.id);
    }

    @Override
    public void onLongClick(DownloadTask task) {
        if (task == null) return;
        List<String> labels = new ArrayList<>();
        List<Integer> actions = new ArrayList<>();
        labels.add(getString(R.string.download_detail));
        actions.add(7);
        if (task.isDone()) {
            labels.add(getString(R.string.download_btn_play));
            actions.add(0);
            labels.add(getString(R.string.download_open_with));
            actions.add(1);
            labels.add(getString(R.string.download_share));
            actions.add(2);
        } else if (task.isActive()) {
            labels.add(getString(R.string.download_btn_pause));
            actions.add(3);
        } else if (task.isPaused()) {
            labels.add(getString(R.string.download_btn_resume));
            actions.add(4);
        } else if (task.isError()) {
            labels.add(getString(R.string.download_btn_retry));
            actions.add(5);
        }
        labels.add(getString(R.string.download_btn_delete));
        actions.add(6);
        new MaterialAlertDialogBuilder(this, R.style.ThemeOverlay_WebHTV_LightDialog)
                .setTitle(task.displayTitle())
                .setItems(labels.toArray(new String[0]), (dialog, which) -> {
                    int action = actions.get(which);
                    if (action == 0) play(task);
                    else if (action == 1) openWith(task);
                    else if (action == 2) share(task);
                    else if (action == 3) mManager.pause(task.id);
                    else if (action == 4) mManager.resume(task.id);
                    else if (action == 5) mManager.retry(task.id);
                    else if (action == 7) showDetail(task);
                    else confirmDelete(task);
                })
                .show();
    }

    private void showDetail(DownloadTask task) {
        StringBuilder builder = new StringBuilder();
        builder.append(getString(R.string.download_detail_state)).append(": ").append(getString(statusString(task))).append('\n');
        builder.append(getString(R.string.download_detail_size)).append(": ").append(DownloadTask.formatBytes(task.downloadedBytes));
        if (task.totalBytes > 0) builder.append(" / ").append(DownloadTask.formatBytes(task.totalBytes));
        if (task.hls && task.totalSegments > 0) {
            builder.append('\n').append(getString(R.string.download_detail_segments)).append(": ").append(task.doneSegments).append('/').append(task.totalSegments);
        }
        if (task.isRunning() && task.speed > 0) {
            builder.append('\n').append(getString(R.string.download_detail_speed)).append(": ").append(DownloadTask.formatBytes(task.speed)).append("/s");
        }
        if (!DownloadTask.safe(task.error).isEmpty()) {
            builder.append('\n').append(getString(R.string.download_detail_error)).append(": ").append(task.error);
        }
        if (!DownloadTask.safe(task.filePath).isEmpty()) {
            builder.append('\n').append(task.filePath);
        }
        new MaterialAlertDialogBuilder(this, R.style.ThemeOverlay_WebHTV_LightDialog)
                .setTitle(task.displayTitle())
                .setMessage(builder.toString())
                .setNegativeButton(R.string.dialog_negative, null)
                .show();
    }

    private int statusString(DownloadTask task) {
        if (task.local) return R.string.download_status_local;
        switch (task.status) {
            case DownloadTask.STATUS_QUEUED:
                return R.string.download_status_queued;
            case DownloadTask.STATUS_RUNNING:
                return DownloadTask.safe(task.resolvedUrl).isEmpty() ? R.string.download_status_resolving : R.string.download_status_running;
            case DownloadTask.STATUS_PAUSED:
                return R.string.download_status_paused;
            case DownloadTask.STATUS_DONE:
                return R.string.download_status_done;
            default:
                return R.string.download_status_error;
        }
    }

    private void confirmDelete(DownloadTask task) {
        new MaterialAlertDialogBuilder(this, R.style.ThemeOverlay_WebHTV_LightDialog)
                .setTitle(R.string.download_delete_title)
                .setMessage(R.string.download_delete_confirm)
                .setNegativeButton(R.string.dialog_negative, null)
                .setPositiveButton(R.string.dialog_positive, (dialog, which) -> mManager.delete(task.id))
                .show();
    }

    private void play(DownloadTask task) {
        File file = fileOf(task);
        if (file == null) {
            Notify.show(R.string.download_file_missing);
            return;
        }
        DownloadGroup group = findGroup(DownloadGroup.from(mManager.getTasks()));
        List<DownloadTask> groupTasks = group != null && !group.tasks.isEmpty()
                ? group.tasks : java.util.Collections.singletonList(task);
        String title = DownloadTask.safe(task.title);
        if (title.isEmpty() && group != null) title = DownloadTask.safe(group.title);
        if (title.isEmpty()) title = task.displayTitle();
        String clickedUrl = Uri.fromFile(file).toString();
        String clickedName = episodeName(task);
        ArrayList<String> episodeUrls = new ArrayList<>();
        ArrayList<String> episodeNames = new ArrayList<>();
        for (DownloadTask item : groupTasks) {
            File itemFile = fileOf(item);
            if (itemFile == null) continue;
            episodeUrls.add(Uri.fromFile(itemFile).toString());
            episodeNames.add(episodeName(item));
        }
        if (episodeUrls.isEmpty()) {
            episodeUrls.add(clickedUrl);
            episodeNames.add(clickedName);
        }
        boolean local = group != null ? group.local : mLocal;
        String poster = DownloadTask.safe(task.poster);
        recordHistory(task, file, title, clickedUrl, clickedName);
        Intent intent = new Intent(this, VideoActivity.class);
        intent.putExtra("key", SiteApi.PUSH);
        intent.putExtra("id", clickedUrl + "|" + title);
        intent.putExtra("name", title);
        intent.putExtra("pic", poster);
        intent.putExtra("mark", clickedName);
        intent.putExtra("collect", false);
        intent.putExtra("tmdbMode", false);
        intent.putExtra("dl_episode_urls", episodeUrls);
        intent.putExtra("dl_episode_names", episodeNames);
        intent.putExtra("dl_flag_name", getString(local ? R.string.download_status_local : R.string.download_route_downloaded));
        startActivity(intent);
    }

    private String episodeName(DownloadTask task) {
        String name = DownloadTask.safe(task.episodeName);
        if (name.isEmpty()) name = DownloadTask.safe(task.fileName);
        if (name.isEmpty()) name = task.displayTitle();
        return name;
    }

    private void recordHistory(DownloadTask task, File file, String title, String url, String episodeName) {
        if (Setting.isIncognito()) return;
        try {
            String id = url + "|" + title;
            String key = SiteApi.PUSH + AppDatabase.SYMBOL + id + AppDatabase.SYMBOL + VodConfig.getCid();
            History history = History.find(key);
            if (history == null) {
                history = new History();
                history.setKey(key);
                history.setCid(VodConfig.getCid());
            } else if (!url.equals(DownloadTask.safe(history.getEpisodeUrl()))
                    || !episodeName.equals(DownloadTask.safe(history.getVodRemarks()))) {
                history.resetPlaybackPosition();
            }
            history.setVodName(title);
            history.setVodPic(task.poster);
            history.setVodRemarks(episodeName);
            history.setEpisodeUrl(url);
            history.setCreateTime(System.currentTimeMillis());
            boolean ok = com.fongmi.android.tv.history.HistoryWriter.save(history);
            if (!ok) DownloadManager.get().log("历史记录写入失败：" + history.getVodName());
            else DownloadManager.get().log("已记录观看历史：" + history.getVodName()
                    + " / " + DownloadTask.safe(history.getVodRemarks())
                    + "（cid=" + history.getCid() + "）");
        } catch (Throwable e) {
            android.util.Log.w("DownloadShowActivity", "recordHistory failed", e);
            try {
                DownloadManager.get().log("历史记录写入异常：" + e);
            } catch (Throwable ignored) {
            }
        }
    }

    private void openWith(DownloadTask task) {
        File file = fileOf(task);
        if (file == null) {
            Notify.show(R.string.download_file_missing);
            return;
        }
        try {
            Uri uri = FileProvider.getUriForFile(this, App.realPackageName() + ".provider", file);
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, resolveMimeType(file));
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Throwable e) {
            Notify.show(R.string.download_no_player);
        }
    }

    private void share(DownloadTask task) {
        File file = fileOf(task);
        if (file == null) {
            Notify.show(R.string.download_file_missing);
            return;
        }
        try {
            Uri uri = FileProvider.getUriForFile(this, App.realPackageName() + ".provider", file);
            Intent intent = new Intent(Intent.ACTION_SEND);
            intent.setType(resolveMimeType(file));
            intent.putExtra(Intent.EXTRA_STREAM, uri);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(intent, getString(R.string.download_share)));
        } catch (Throwable e) {
            Notify.show(R.string.download_no_player);
        }
    }

    private File fileOf(DownloadTask task) {
        if (task == null || task.filePath == null || task.filePath.isEmpty()) return null;
        File file = new File(task.filePath);
        return file.exists() ? file : null;
    }

    private String resolveMimeType(File file) {
        String name = file.getName();
        int dot = name.lastIndexOf('.');
        String ext = dot >= 0 ? name.substring(dot + 1).toLowerCase(java.util.Locale.ROOT) : "mp4";
        if ("ts".equals(ext)) return "video/mp2t";
        if ("flv".equals(ext)) return "video/x-flv";
        if ("mkv".equals(ext)) return "video/x-matroska";
        if ("webm".equals(ext)) return "video/webm";
        if ("mp3".equals(ext)) return "audio/mpeg";
        if ("m4a".equals(ext) || "aac".equals(ext)) return "audio/mp4";
        String mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        return mime == null ? "video/*" : mime;
    }
}