package com.fongmi.android.tv.ui.activity;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.widget.Toolbar;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.ActivityDownloadBinding;
import com.fongmi.android.tv.databinding.DialogDownloadSettingsBinding;
import com.fongmi.android.tv.download.DownloadGroup;
import com.fongmi.android.tv.download.DownloadManager;
import com.fongmi.android.tv.download.DownloadTask;
import com.fongmi.android.tv.setting.Setting;
import com.fongmi.android.tv.ui.adapter.DownloadAdapter;
import com.fongmi.android.tv.ui.base.BaseActivity;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.PermissionUtil;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.ArrayList;
import java.util.List;

public class DownloadActivity extends BaseActivity implements DownloadAdapter.Listener, DownloadManager.Listener {

    private static final int MENU_LOCAL = 1;
    private static final int MENU_SETTINGS = 2;
    private static final int MENU_PAUSE_ALL = 3;
    private static final int MENU_RESUME_ALL = 4;
    private static final int MENU_LOG = 6;

    private ActivityDownloadBinding mBinding;
    private DownloadAdapter mAdapter;
    private DownloadManager mManager;

    private final ActivityResultLauncher<Uri> mFolderPicker = registerForActivityResult(new ActivityResultContracts.OpenDocumentTree(), this::onFolderPicked);

    public static void start(Context context) {
        context.startActivity(new Intent(context, DownloadActivity.class));
    }

    @Override
    protected ViewBinding getBinding() {
        return mBinding = ActivityDownloadBinding.inflate(getLayoutInflater());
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
        mBinding.recycler.setLayoutManager(new GridLayoutManager(this, 3));
        mBinding.recycler.setAdapter(mAdapter = new DownloadAdapter(this));
        refresh();
    }

    @Override
    protected void initEvent() {
        mBinding.toolbar.setNavigationOnClickListener(v -> finish());
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(Menu.NONE, MENU_LOCAL, 0, R.string.download_add_local).setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER);
        menu.add(Menu.NONE, MENU_SETTINGS, 2, R.string.download_settings).setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER);
        menu.add(Menu.NONE, MENU_PAUSE_ALL, 3, R.string.download_pause_all).setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER);
        menu.add(Menu.NONE, MENU_RESUME_ALL, 4, R.string.download_resume_all).setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER);
        menu.add(Menu.NONE, MENU_LOG, 5, R.string.download_log).setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        if (item.getItemId() == MENU_LOCAL) {
            pickLocalFolder();
            return true;
        }
        if (item.getItemId() == MENU_SETTINGS) {
            showSettings();
            return true;
        }
        if (item.getItemId() == MENU_PAUSE_ALL) {
            mManager.pauseAll();
            return true;
        }
        if (item.getItemId() == MENU_RESUME_ALL) {
            mManager.resumeAll();
            return true;
        }
        if (item.getItemId() == MENU_LOG) {
            showLog();
            return true;
        }
        return super.onOptionsItemSelected(item);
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

    private void refresh() {
        if (mBinding == null || mManager == null) return;
        List<DownloadTask> tasks = mManager.getTasks();
        List<DownloadGroup> groups = DownloadGroup.from(tasks);
        mAdapter.setItems(groups);
        int active = 0;
        for (DownloadTask task : tasks) if (task.isActive()) active++;
        mBinding.summary.setText(getString(R.string.download_show_summary, groups.size(), active));
        mBinding.empty.setVisibility(groups.isEmpty() ? View.VISIBLE : View.GONE);
        mBinding.recycler.setVisibility(groups.isEmpty() ? View.GONE : View.VISIBLE);
    }

    @Override
    public void onShow(DownloadGroup group) {
        if (group != null) DownloadShowActivity.start(this, group);
    }

    @Override
    public void onLongClick(DownloadGroup group) {
        if (group == null || group.tasks.isEmpty()) return;
        List<String> labels = new ArrayList<>();
        int pause = -1;
        int resume = -1;
        if (group.hasActive()) {
            pause = labels.size();
            labels.add(getString(R.string.download_btn_pause));
        }
        if (hasPaused(group)) {
            resume = labels.size();
            labels.add(getString(R.string.download_btn_resume));
        }
        int delete = labels.size();
        labels.add(getString(R.string.download_btn_delete));
        final int pauseIndex = pause;
        final int resumeIndex = resume;
        final int deleteIndex = delete;
        new MaterialAlertDialogBuilder(this, R.style.ThemeOverlay_WebHTV_LightDialog)
                .setTitle(group.title)
                .setItems(labels.toArray(new String[0]), (dialog, which) -> {
                    if (which == pauseIndex) {
                        for (DownloadTask item : group.allTasks) if (item.isActive()) mManager.pause(item.id);
                    } else if (which == resumeIndex) {
                        for (DownloadTask item : group.allTasks) if (item.isPaused()) mManager.resume(item.id);
                    } else if (which == deleteIndex) {
                        confirmDeleteGroup(group);
                    }
                })
                .show();
    }

    private boolean hasPaused(DownloadGroup group) {
        for (DownloadTask task : group.tasks) if (task.isPaused()) return true;
        return false;
    }

    private void confirmDeleteGroup(DownloadGroup group) {
        new MaterialAlertDialogBuilder(this, R.style.ThemeOverlay_WebHTV_LightDialog)
                .setTitle(R.string.download_delete_group_title)
                .setMessage(getString(R.string.download_delete_group_confirm, group.title))
                .setNegativeButton(R.string.dialog_negative, null)
                .setPositiveButton(R.string.dialog_positive, (dialog, which) -> {
                    for (DownloadTask task : new ArrayList<>(group.allTasks)) mManager.delete(task.id);
                })
                .show();
    }

    private void pickLocalFolder() {
        try {
            mFolderPicker.launch(null);
        } catch (Throwable e) {
            Notify.show(R.string.download_no_player);
        }
    }

    private void onFolderPicked(Uri uri) {
        if (uri == null || mManager == null) return;
        Notify.show(R.string.download_folder_importing);
        mManager.importLocalFolder(uri, (added, failed) -> {
            if (added == 0 && failed == 0) Notify.show(R.string.download_folder_empty);
            else Notify.show(getString(R.string.download_import_result, added, failed));
            refresh();
        });
    }

    private void showSettings() {
        DialogDownloadSettingsBinding binding = DialogDownloadSettingsBinding.inflate(LayoutInflater.from(this));
        View view = binding.getRoot();
        final String dir = mManager.getDownloadDirPath();
        binding.storageGroup.check(mManager.getStorageMode() == DownloadManager.STORAGE_PUBLIC ? R.id.storagePublic : R.id.storageApp);
        binding.threadGroup.check(threadId(Setting.getDownloadThreads()));
        binding.path.setText(getString(R.string.download_path_now, dir));
        binding.copyPath.setOnClickListener(v -> copyPath(dir));
        new MaterialAlertDialogBuilder(this, R.style.ThemeOverlay_WebHTV_LightDialog)
                .setTitle(R.string.download_settings)
                .setView(view)
                .setNegativeButton(R.string.dialog_negative, null)
                .setNeutralButton(R.string.download_scan_local, (dialog, which) -> scanLocal())
                .setPositiveButton(R.string.dialog_positive, (dialog, which) -> applySettings(
                        binding.storageGroup.getCheckedRadioButtonId() == R.id.storagePublic ? DownloadManager.STORAGE_PUBLIC : DownloadManager.STORAGE_APP,
                        threadValue(binding.threadGroup.getCheckedRadioButtonId())))
                .show();
    }

    private void showLog() {
        String text = mManager.getLogText();
        if (text.trim().isEmpty()) text = getString(R.string.download_log_empty);
        TextView view = new TextView(this);
        int pad = (int) (14 * getResources().getDisplayMetrics().density);
        view.setPadding(pad, pad, pad, pad);
        view.setText(text);
        view.setTextSize(11);
        view.setTextColor(getResources().getColor(R.color.lm_text_primary));
        view.setTextIsSelectable(true);
        view.setTypeface(android.graphics.Typeface.MONOSPACE);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(view, new android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT));
        final String content = text;
        new MaterialAlertDialogBuilder(this, R.style.ThemeOverlay_WebHTV_LightDialog)
                .setTitle(R.string.download_log)
                .setView(scroll)
                .setNegativeButton(R.string.dialog_negative, null)
                .setNeutralButton(R.string.download_log_copy, (dialog, which) -> {
                    ClipboardManager manager = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    if (manager == null) return;
                    manager.setPrimaryClip(ClipData.newPlainText("download-log", content));
                    Notify.show(R.string.download_copied);
                })
                .show();
    }

    private void copyPath(String path) {
        ClipboardManager manager = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (manager == null) return;
        manager.setPrimaryClip(ClipData.newPlainText("path", path));
        Notify.show(R.string.download_path_copied);
    }

    private int threadId(int threads) {
        if (threads <= 2) return R.id.thread2;
        if (threads <= 4) return R.id.thread4;
        if (threads <= 8) return R.id.thread8;
        return R.id.thread16;
    }

    private int threadValue(int id) {
        if (id == R.id.thread2) return 2;
        if (id == R.id.thread4) return 4;
        if (id == R.id.thread16) return 16;
        return 8;
    }

    private void applySettings(int storage, int threads) {
        Setting.putDownloadThreads(threads);
        if (storage == DownloadManager.STORAGE_PUBLIC && !DownloadManager.canUsePublicDir()) {
            PermissionUtil.requestFile(this, granted -> {
                if (granted && DownloadManager.canUsePublicDir()) {
                    mManager.setStorageMode(DownloadManager.STORAGE_PUBLIC);
                    Notify.show(getString(R.string.download_path_now, mManager.getDownloadDirPath()));
                } else {
                    mManager.setStorageMode(DownloadManager.STORAGE_APP);
                    Notify.show(R.string.download_storage_denied);
                }
                refresh();
            });
            return;
        }
        mManager.setStorageMode(storage);
        refresh();
        Notify.show(getString(R.string.download_path_now, mManager.getDownloadDirPath()));
    }

    private void scanLocal() {
        new Thread(() -> {
            int added = mManager.scanLocalDir();
            App.post(() -> {
                Notify.show(getString(R.string.download_scan_result, added));
                refresh();
            });
        }, "download-scan").start();
    }
}