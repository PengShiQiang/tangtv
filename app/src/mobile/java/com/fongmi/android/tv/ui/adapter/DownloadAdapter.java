package com.fongmi.android.tv.ui.adapter;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.ItemDownloadShowBinding;
import com.fongmi.android.tv.download.DownloadGroup;
import com.fongmi.android.tv.download.DownloadTask;
import com.fongmi.android.tv.utils.ImgUtil;

import java.util.ArrayList;
import java.util.List;

public class DownloadAdapter extends RecyclerView.Adapter<DownloadAdapter.Holder> {

    public interface Listener {
        void onShow(DownloadGroup group);

        void onLongClick(DownloadGroup group);
    }

    private final Listener listener;
    private final List<DownloadGroup> items = new ArrayList<>();

    public DownloadAdapter(Listener listener) {
        this.listener = listener;
    }

    public void setItems(List<DownloadGroup> groups) {
        items.clear();
        if (groups != null) items.addAll(groups);
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new Holder(ItemDownloadShowBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        DownloadGroup group = items.get(position);
        holder.binding.name.setText(group.title);
        boolean active = group.hasActive();
        holder.binding.progress.setVisibility(active ? View.VISIBLE : View.GONE);
        if (active) {
            boolean known = group.hasKnownProgress();
            holder.binding.progress.setIndeterminate(!known);
            if (known) holder.binding.progress.setProgress(group.progressPercent());
            holder.binding.badge.setText(known
                    ? String.format(java.util.Locale.getDefault(), "%d%%", group.progressPercent())
                    : DownloadTask.formatBytes(group.downloadedBytes()));
        } else {
            holder.binding.badge.setText(group.local
                    ? App.get().getString(R.string.download_show_badge_local, group.tasks.size())
                    : App.get().getString(R.string.download_show_badge, group.tasks.size()));
        }
        ImgUtil.load(group.title, group.poster, holder.binding.image, true, 0, 0);
        holder.itemView.setOnClickListener(v -> listener.onShow(group));
        holder.itemView.setOnLongClickListener(v -> {
            listener.onLongClick(group);
            return true;
        });
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final ItemDownloadShowBinding binding;

        Holder(ItemDownloadShowBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}