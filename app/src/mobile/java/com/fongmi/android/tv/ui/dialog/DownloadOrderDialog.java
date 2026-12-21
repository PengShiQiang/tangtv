package com.fongmi.android.tv.ui.dialog;

import android.content.Context;
import android.view.LayoutInflater;

import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.DialogDownloadOrderBinding;
import com.fongmi.android.tv.download.DownloadTask;
import com.fongmi.android.tv.ui.adapter.DownloadOrderAdapter;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.List;

public class DownloadOrderDialog {

    public interface Callback {
        void onConfirmed(List<DownloadTask> ordered);
    }

    public static void show(Context context, List<DownloadTask> tasks, Callback callback) {
        DialogDownloadOrderBinding binding = DialogDownloadOrderBinding.inflate(LayoutInflater.from(context));
        DownloadOrderAdapter adapter = new DownloadOrderAdapter();
        adapter.setItems(tasks);
        binding.recycler.setLayoutManager(new LinearLayoutManager(context));
        binding.recycler.setAdapter(adapter);
        ItemTouchHelper helper = new ItemTouchHelper(new ItemTouchHelper.SimpleCallback(
                ItemTouchHelper.UP | ItemTouchHelper.DOWN, 0) {
            @Override
            public boolean onMove(RecyclerView recyclerView, RecyclerView.ViewHolder viewHolder, RecyclerView.ViewHolder target) {
                adapter.move(viewHolder.getBindingAdapterPosition(), target.getBindingAdapterPosition());
                return true;
            }

            @Override
            public void onSwiped(RecyclerView.ViewHolder viewHolder, int direction) {
            }

            @Override
            public boolean isLongPressDragEnabled() {
                return true;
            }
        });
        helper.attachToRecyclerView(binding.recycler);
        new MaterialAlertDialogBuilder(context, R.style.ThemeOverlay_WebHTV_LightDialog)
                .setTitle(R.string.download_edit_order)
                .setView(binding.getRoot())
                .setNegativeButton(R.string.dialog_negative, null)
                .setPositiveButton(R.string.dialog_positive, (dialog, which) -> {
                    if (callback != null) callback.onConfirmed(adapter.getItems());
                })
                .show();
    }
}