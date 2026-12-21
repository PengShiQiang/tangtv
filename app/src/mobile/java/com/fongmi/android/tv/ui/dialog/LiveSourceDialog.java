package com.fongmi.android.tv.ui.dialog;

import android.app.Dialog;
import android.view.LayoutInflater;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.DialogLiveSourceBinding;
import com.fongmi.android.tv.impl.LiveListener;
import com.fongmi.android.tv.ui.adapter.LiveSourceAdapter;
import com.fongmi.android.tv.utils.ResUtil;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;

public class LiveSourceDialog extends BaseBottomSheetDialog {

    private DialogLiveSourceBinding binding;
    private LiveSourceAdapter adapter;
    private LiveListener listener;
    private Fragment host;

    public static void show(Fragment fragment, LiveListener listener) {
        if (fragment == null || !fragment.isAdded() || fragment.isStateSaved() || fragment.getActivity() == null) return;
        LiveSourceDialog dialog = new LiveSourceDialog();
        dialog.listener = listener;
        dialog.host = fragment;
        dialog.show(fragment.getChildFragmentManager(), null);
    }

    @Override
    protected ViewBinding getBinding(@NonNull LayoutInflater inflater, @Nullable ViewGroup container) {
        return binding = DialogLiveSourceBinding.inflate(inflater, container, false);
    }

    @Override
    protected void initView() {
        adapter = new LiveSourceAdapter(item -> {
            if (listener != null) listener.setLive(item);
            dismissAllowingStateLoss();
        });
        binding.recycler.setItemAnimator(null);
        binding.recycler.setHasFixedSize(true);
        binding.recycler.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.recycler.setAdapter(adapter);
    }

    @Override
    protected void initEvent() {
        binding.add.setOnClickListener(view -> onAdd());
    }

    @Override
    public void onStart() {
        super.onStart();
        if (adapter != null && adapter.getItemCount() == 0) dismissAllowingStateLoss();
    }

    private void onAdd() {
        Fragment fragment = host;
        dismissAllowingStateLoss();
        if (fragment != null && fragment.isAdded()) ConfigDialog.create().live().show(fragment);
    }

    @Override
    protected boolean transparent() {
        return true;
    }

    @Override
    protected boolean stableOverlay() {
        return true;
    }

    @Override
    protected void setBehavior(BottomSheetDialog dialog) {
        FrameLayout sheet = dialog.findViewById(com.google.android.material.R.id.design_bottom_sheet);
        if (sheet == null) return;
        sheet.setBackgroundColor(ResUtil.getColor(R.color.transparent));
        int height = panelHeight();
        ViewGroup.LayoutParams params = sheet.getLayoutParams();
        params.height = height;
        sheet.setLayoutParams(params);
        BottomSheetBehavior<FrameLayout> behavior = BottomSheetBehavior.from(sheet);
        behavior.setPeekHeight(height);
        behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
        behavior.setSkipCollapsed(true);
        behavior.setDraggable(false);
    }

    @Override
    public Dialog onCreateDialog(android.os.Bundle savedInstanceState) {
        Dialog dialog = super.onCreateDialog(savedInstanceState);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        return dialog;
    }

    private int panelHeight() {
        int screen = ResUtil.getScreenHeight(requireContext());
        return Math.max(ResUtil.dp2px(340), Math.min(ResUtil.dp2px(560), Math.round(screen * 0.62f)));
    }
}