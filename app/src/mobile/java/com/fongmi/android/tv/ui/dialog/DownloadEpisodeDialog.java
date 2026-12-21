package com.fongmi.android.tv.ui.dialog;

import android.app.Activity;
import android.content.DialogInterface;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.bean.Episode;
import com.fongmi.android.tv.databinding.DialogDownloadEpisodesBinding;
import com.fongmi.android.tv.databinding.ItemDownloadEpisodeBinding;
import com.fongmi.android.tv.setting.Setting;
import com.fongmi.android.tv.utils.Notify;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.ArrayList;
import java.util.List;

public final class DownloadEpisodeDialog {

    public interface Listener {
        void onStart(List<Episode> episodes, int threads);
    }

    private static final int[] THREAD_OPTIONS = new int[]{2, 4, 8, 16};

    private DownloadEpisodeDialog() {
    }

    public static void show(Activity activity, String lineName, List<Episode> sourceEpisodes, Episode currentEpisode, Listener listener) {
        if (activity == null || activity.isFinishing() || sourceEpisodes == null || sourceEpisodes.isEmpty()) return;
        final List<Episode> episodes = new ArrayList<>(sourceEpisodes);
        final boolean[] selected = new boolean[episodes.size()];
        int currentIndex = 0;
        if (currentEpisode != null) {
            for (int i = 0; i < episodes.size(); i++) {
                Episode item = episodes.get(i);
                if (item == currentEpisode || (item.getUrl().equals(currentEpisode.getUrl()) && item.getName().equals(currentEpisode.getName()))) {
                    currentIndex = i;
                    break;
                }
            }
        }
        if (episodes.size() > 0) selected[currentIndex] = true;
        final int defaultIndex = episodes.isEmpty() ? 0 : currentIndex;
        final int[] selectedThreads = new int[]{Setting.getDownloadThreads()};

        DialogDownloadEpisodesBinding binding = DialogDownloadEpisodesBinding.inflate(LayoutInflater.from(activity));
        final EpisodeSelectAdapter adapter = new EpisodeSelectAdapter(episodes, selected);
        binding.recycler.setLayoutManager(new GridLayoutManager(activity, 4));
        binding.recycler.setAdapter(adapter);

        final Runnable updateSummary = () -> {
            int count = 0;
            for (boolean value : selected) if (value) count++;
            binding.summary.setText(activity.getString(R.string.download_select_summary, lineName == null ? "" : lineName, count));
        };
        adapter.setOnChanged(updateSummary);

        binding.btnCurrent.setOnClickListener(v -> {
            java.util.Arrays.fill(selected, false);
            if (defaultIndex >= 0 && defaultIndex < selected.length) selected[defaultIndex] = true;
            adapter.notifyDataSetChanged();
            updateSummary.run();
        });
        binding.btnAll.setOnClickListener(v -> {
            java.util.Arrays.fill(selected, true);
            adapter.notifyDataSetChanged();
            updateSummary.run();
        });
        binding.btnClear.setOnClickListener(v -> {
            java.util.Arrays.fill(selected, false);
            adapter.notifyDataSetChanged();
            updateSummary.run();
        });
        binding.btnThreads.setText(activity.getString(R.string.download_threads, selectedThreads[0]));
        binding.btnThreads.setOnClickListener(v -> {
            int current = selectedThreads[0];
            int next = THREAD_OPTIONS[0];
            for (int option : THREAD_OPTIONS) {
                if (option > current) {
                    next = option;
                    break;
                }
            }
            selectedThreads[0] = next;
            Setting.putDownloadThreads(next);
            binding.btnThreads.setText(activity.getString(R.string.download_threads, next));
        });
        updateSummary.run();

        AlertDialog dialog = new MaterialAlertDialogBuilder(activity, R.style.ThemeOverlay_WebHTV_LightDialog)
                .setTitle(R.string.download_select_title)
                .setView(binding.getRoot())
                .setNegativeButton(R.string.dialog_negative, null)
                .setPositiveButton(R.string.download_start, null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(v -> {
            List<Episode> chosen = new ArrayList<>();
            for (int i = 0; i < episodes.size(); i++) {
                if (selected[i]) chosen.add(episodes.get(i));
            }
            if (chosen.isEmpty()) {
                Notify.show(R.string.download_none_selected);
                return;
            }
            Setting.putDownloadThreads(selectedThreads[0]);
            dialog.dismiss();
            listener.onStart(chosen, selectedThreads[0]);
        }));
        dialog.show();
    }

    private static final class EpisodeSelectAdapter extends RecyclerView.Adapter<EpisodeSelectAdapter.Holder> {

        private final List<Episode> items;
        private final boolean[] selected;
        private Runnable onChanged;

        EpisodeSelectAdapter(List<Episode> items, boolean[] selected) {
            this.items = items;
            this.selected = selected;
        }

        void setOnChanged(Runnable onChanged) {
            this.onChanged = onChanged;
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            ItemDownloadEpisodeBinding binding = ItemDownloadEpisodeBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false);
            return new Holder(binding);
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            Episode episode = items.get(position);
            String title = episode.getDisplayName();
            if (title == null || title.trim().isEmpty()) title = episode.getName();
            holder.text.setText(title);
            holder.text.setSelected(selected[position]);
            holder.text.setOnClickListener(v -> {
                int current = holder.getBindingAdapterPosition();
                if (current == RecyclerView.NO_POSITION) return;
                selected[current] = !selected[current];
                notifyItemChanged(current);
                if (onChanged != null) onChanged.run();
            });
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        static final class Holder extends RecyclerView.ViewHolder {
            final ItemDownloadEpisodeBinding binding;
            final android.widget.TextView text;

            Holder(ItemDownloadEpisodeBinding binding) {
                super(binding.getRoot());
                this.binding = binding;
                this.text = binding.text;
            }
        }
    }
}