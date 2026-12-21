package com.fongmi.android.tv.ui.adapter;

import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.databinding.ItemDownloadOrderBinding;
import com.fongmi.android.tv.download.DownloadTask;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class DownloadOrderAdapter extends RecyclerView.Adapter<DownloadOrderAdapter.Holder> {

    private final List<DownloadTask> items = new ArrayList<>();

    public void setItems(List<DownloadTask> tasks) {
        items.clear();
        if (tasks != null) items.addAll(tasks);
        notifyDataSetChanged();
    }

    public List<DownloadTask> getItems() {
        return new ArrayList<>(items);
    }

    public void move(int from, int to) {
        if (from < 0 || to < 0 || from >= items.size() || to >= items.size() || from == to) return;
        Collections.swap(items, from, to);
        notifyItemMoved(from, to);
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new Holder(ItemDownloadOrderBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        DownloadTask task = items.get(position);
        holder.binding.index.setText(String.valueOf(position + 1));
        holder.binding.name.setText(DownloadTask.safe(task.episodeName).isEmpty() ? task.fileName : task.episodeName);
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final ItemDownloadOrderBinding binding;

        Holder(ItemDownloadOrderBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}