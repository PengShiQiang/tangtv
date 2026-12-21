package com.fongmi.android.tv.ui.adapter;

import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.config.LiveConfig;
import com.fongmi.android.tv.bean.Live;
import com.fongmi.android.tv.databinding.AdapterLiveSourceBinding;

import java.util.List;

public class LiveSourceAdapter extends RecyclerView.Adapter<LiveSourceAdapter.ViewHolder> {

    public interface OnClickListener {

        void onItemClick(Live item);
    }

    private final List<Live> mItems;
    private final OnClickListener listener;

    public LiveSourceAdapter(OnClickListener listener) {
        this.listener = listener;
        this.mItems = LiveConfig.get().getLives();
    }

    public void setSelected(Live item) {
        mItems.forEach(live -> live.setSelected(live == item));
        notifyDataSetChanged();
    }

    @Override
    public int getItemCount() {
        return mItems.size();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new ViewHolder(AdapterLiveSourceBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        Live item = mItems.get(position);
        holder.binding.name.setText(item.getName());
        holder.binding.count.setText(holder.itemView.getContext().getString(R.string.live_source_group_count, item.getGroups().size()));
        holder.binding.check.setVisibility(item.isSelected() ? android.view.View.VISIBLE : android.view.View.INVISIBLE);
        holder.binding.getRoot().setOnClickListener(view -> listener.onItemClick(item));
    }

    public static class ViewHolder extends RecyclerView.ViewHolder {

        private final AdapterLiveSourceBinding binding;

        ViewHolder(@NonNull AdapterLiveSourceBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}