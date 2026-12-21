package com.fongmi.android.tv.ui.adapter;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.ItemDownloadShowEpisodeBinding;
import com.fongmi.android.tv.download.DownloadTask;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class DownloadEpisodeAdapter extends RecyclerView.Adapter<DownloadEpisodeAdapter.Holder> {

    public interface Listener {
        void onClick(DownloadTask task);

        void onLongClick(DownloadTask task);
    }

    private static final Pattern EPISODE = Pattern.compile("第\\s*(\\d+)\\s*[集话話期]");
    private static final Pattern NUMBER = Pattern.compile("(\\d{1,4})");

    private final Listener listener;
    private final List<DownloadTask> items = new ArrayList<>();
    private boolean local;

    public DownloadEpisodeAdapter(Listener listener) {
        this.listener = listener;
    }

    public void setItems(List<DownloadTask> tasks, boolean local) {
        items.clear();
        if (tasks != null) items.addAll(tasks);
        this.local = local;
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new Holder(ItemDownloadShowEpisodeBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        DownloadTask task = items.get(position);
        holder.binding.text.setText(local ? task.episodeName : label(task));
        holder.binding.text.setTextSize(local ? 11 : 15);
        holder.binding.text.setAlpha(task.isDone() ? 1f : 0.6f);
        boolean running = task.isRunning();
        boolean known = task.hasKnownProgress();
        holder.binding.progress.setVisibility(running && known ? View.VISIBLE : View.GONE);
        if (running && known) holder.binding.progress.setProgress(task.progressPercent());
        String badge = badge(task);
        holder.binding.badge.setText(badge);
        holder.binding.badge.setVisibility(badge.isEmpty() ? View.GONE : View.VISIBLE);
        holder.binding.text.setOnClickListener(v -> listener.onClick(task));
        holder.itemView.setOnLongClickListener(v -> {
            listener.onLongClick(task);
            return true;
        });
    }

    private String label(DownloadTask task) {
        String name = DownloadTask.safe(task.episodeName);
        Matcher episode = EPISODE.matcher(name);
        if (episode.find()) return episode.group(1);
        Matcher number = NUMBER.matcher(name);
        if (number.find()) return number.group(1);
        return name;
    }

    private String badge(DownloadTask task) {
        switch (task.status) {
            case DownloadTask.STATUS_RUNNING:
                if (DownloadTask.safe(task.resolvedUrl).isEmpty()) return App.get().getString(R.string.download_episode_resolving);
                if (task.hls && task.totalSegments <= 0) return "…";
                if (task.hasKnownProgress()) return String.format(Locale.getDefault(), "%d%%", task.progressPercent());
                return DownloadTask.formatBytes(task.downloadedBytes);
            case DownloadTask.STATUS_PAUSED:
                return App.get().getString(R.string.download_episode_paused);
            case DownloadTask.STATUS_ERROR:
                return App.get().getString(R.string.download_episode_error);
            case DownloadTask.STATUS_QUEUED:
                return App.get().getString(R.string.download_episode_queued);
            default:
                return "";
        }
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final ItemDownloadShowEpisodeBinding binding;

        Holder(ItemDownloadShowEpisodeBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}