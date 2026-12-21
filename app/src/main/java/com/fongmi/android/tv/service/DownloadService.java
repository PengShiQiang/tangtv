package com.fongmi.android.tv.service;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.download.DownloadManager;
import com.fongmi.android.tv.download.DownloadTask;
import com.fongmi.android.tv.ui.activity.DownloadActivity;

import java.util.List;

public class DownloadService extends Service {

    private static final String TAG = "DownloadService";
    private static final String CHANNEL_ID = "download";
    private static final int NOTIFY_ID = 9531;
    private static final String ACTION_PAUSE_ALL = "com.fongmi.android.tv.action.DOWNLOAD_PAUSE_ALL";

    private final DownloadManager.Listener listener = this::updateNotification;
    private boolean foregroundStarted;

    public static void start(Context context) {
        try {
            Intent intent = new Intent(context, DownloadService.class);
            ContextCompat.startForegroundService(context, intent);
        } catch (Throwable e) {
            Log.w(TAG, "start failed", e);
        }
    }

    public static void stop(Context context) {
        try {
            context.stopService(new Intent(context, DownloadService.class));
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
        try {
            startForegroundCompat(buildNotification());
            foregroundStarted = true;
        } catch (Throwable e) {
            Log.w(TAG, "startForeground failed", e);
        }
        DownloadManager.get().addListener(listener);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_PAUSE_ALL.equals(intent.getAction())) {
            DownloadManager.get().pauseAll();
            return START_NOT_STICKY;
        }
        if (!foregroundStarted) {
            try {
                startForegroundCompat(buildNotification());
                foregroundStarted = true;
            } catch (Throwable e) {
                Log.w(TAG, "startForeground failed", e);
            }
        }
        updateNotification();
        return START_NOT_STICKY;
    }

    private void updateNotification() {
        DownloadManager manager = DownloadManager.get();
        if (!manager.hasWork()) {
            stopSelf();
            return;
        }
        try {
            Notification notification = buildNotification();
            androidx.core.app.NotificationManagerCompat.from(this).notify(NOTIFY_ID, notification);
        } catch (Throwable e) {
            Log.w(TAG, "notify failed", e);
        }
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager manager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null || manager.getNotificationChannel(CHANNEL_ID) != null) return;
        NotificationChannel channel = new NotificationChannel(CHANNEL_ID, "下载", NotificationManager.IMPORTANCE_LOW);
        channel.setShowBadge(false);
        manager.createNotificationChannel(channel);
    }

    private Notification buildNotification() {
        DownloadManager manager = DownloadManager.get();
        List<DownloadTask> tasks = manager.getTasks();
        DownloadTask current = null;
        int active = 0;
        int queued = 0;
        for (DownloadTask task : tasks) {
            if (task.status == DownloadTask.STATUS_RUNNING) {
                active++;
                if (current == null) current = task;
            } else if (task.status == DownloadTask.STATUS_QUEUED) {
                queued++;
            }
        }
        String title = current == null ? "下载管理" : current.displayTitle();
        int percent = current == null ? 0 : current.progressPercent();
        String text;
        if (current != null) {
            String name = current.displayTitle();
            if (name.length() > 14) name = name.substring(0, 14) + "…";
            text = "正在下载 " + name + " · " + percent + "%";
            text += " · " + DownloadTask.formatBytes(current.downloadedBytes);
            if (current.speed > 0) text += " · " + DownloadTask.formatBytes(current.speed) + "/s";
            if (active + queued > 1) text += "（共 " + (active + queued) + " 个任务）";
        } else {
            text = queued > 0 ? "等待下载 " + queued + " 个任务" : "暂无下载任务";
        }
        Intent open = new Intent(this, DownloadActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent contentIntent = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent pause = new Intent(this, DownloadService.class).setAction(ACTION_PAUSE_ALL);
        PendingIntent pauseIntent = PendingIntent.getService(this, 1, pause, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(contentIntent)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .addAction(0, getString(R.string.download_pause_all), pauseIntent);
        if (current != null) {
            builder.setProgress(100, Math.max(0, Math.min(100, percent)), current.totalBytes <= 0 && current.totalSegments <= 0);
        } else {
            builder.setProgress(0, 0, true);
        }
        return builder.build();
    }

    private void startForegroundCompat(Notification notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFY_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIFY_ID, notification);
        }
    }

    @Override
    public void onDestroy() {
        DownloadManager.get().removeListener(listener);
        foregroundStarted = false;
        try {
            stopForeground(true);
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}