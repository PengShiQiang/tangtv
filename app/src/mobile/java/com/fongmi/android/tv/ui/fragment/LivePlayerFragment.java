package com.fongmi.android.tv.ui.fragment;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.os.IBinder;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.LinearLayoutCompat;
import androidx.appcompat.widget.PopupMenu;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.C;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.LiveApi;
import com.fongmi.android.tv.api.config.LiveConfig;
import com.fongmi.android.tv.bean.CastVideo;
import com.fongmi.android.tv.bean.Channel;
import com.fongmi.android.tv.bean.Config;
import com.fongmi.android.tv.bean.Epg;
import com.fongmi.android.tv.bean.EpgData;
import com.fongmi.android.tv.bean.Group;
import com.fongmi.android.tv.bean.Live;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.databinding.FragmentLivePlayerBinding;
import com.fongmi.android.tv.event.ConfigEvent;
import com.fongmi.android.tv.impl.Callback;
import com.fongmi.android.tv.impl.ConfigListener;
import com.fongmi.android.tv.impl.LiveListener;
import com.fongmi.android.tv.model.LiveViewModel;
import com.fongmi.android.tv.player.PlayerManager;
import com.fongmi.android.tv.player.VideoAspectMode;
import com.fongmi.android.tv.player.engine.PlaySpec;
import com.fongmi.android.tv.player.exo.ExoUtil;
import com.fongmi.android.tv.service.PlaybackService;
import com.fongmi.android.tv.setting.DanmakuSetting;
import com.fongmi.android.tv.setting.LiveSetting;
import com.fongmi.android.tv.setting.PlayerSetting;
import com.fongmi.android.tv.ui.activity.HomeActivity;
import com.fongmi.android.tv.ui.adapter.ChannelAdapter;
import com.fongmi.android.tv.ui.adapter.EpgDataAdapter;
import com.fongmi.android.tv.ui.adapter.GroupAdapter;
import com.fongmi.android.tv.ui.base.BaseFragment;
import com.fongmi.android.tv.ui.dialog.CastDialog;
import com.fongmi.android.tv.ui.dialog.DanmakuDialog;
import com.fongmi.android.tv.ui.dialog.InfoDialog;
import com.fongmi.android.tv.ui.dialog.LiveLineDialog;
import com.fongmi.android.tv.ui.dialog.LiveProgramDialog;
import com.fongmi.android.tv.ui.dialog.LiveSourceDialog;
import com.fongmi.android.tv.ui.dialog.PlayerKernelDialog;
import com.fongmi.android.tv.ui.dialog.TrackDialog;
import com.fongmi.android.tv.ui.dialog.VideoAspectModeDialog;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.PiP;
import com.fongmi.android.tv.utils.ResUtil;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

import java.util.ArrayList;
import java.util.List;

public class LivePlayerFragment extends BaseFragment implements ServiceConnection, LiveListener, ConfigListener {

    private FragmentLivePlayerBinding mBinding;
    private GroupAdapter mGroupAdapter;
    private ChannelAdapter mChannelAdapter;
    private EpgDataAdapter mEpgDataAdapter;
    private PlaybackService mService;
    private LiveViewModel mViewModel;
    private Group mGroup;
    private Channel mChannel;
    private Result mPendingResult;
    private Player.Listener mPlayerListener;
    private Player mBoundPlayer;
    private boolean bound;
    private boolean loading;
    private boolean ensured;
    private boolean fullscreen;
    private final Runnable hideControl = () -> {
        if (mBinding != null) mBinding.control.getRoot().setVisibility(View.GONE);
    };

    public static LivePlayerFragment newInstance() {
        return new LivePlayerFragment();
    }

    @Override
    protected ViewBinding getBinding(@NonNull LayoutInflater inflater, @Nullable ViewGroup container) {
        return mBinding = FragmentLivePlayerBinding.inflate(inflater, container, false);
    }

    @Override
    protected void initView() {
        EventBus.getDefault().register(this);
        mViewModel = new ViewModelProvider(requireActivity()).get(LiveViewModel.class);
        mViewModel.epg().observe(getViewLifecycleOwner(), this::onEpg);
        mViewModel.live().observe(getViewLifecycleOwner(), this::onLive);
        mBinding.epgData.setItemAnimator(null);
        mBinding.epgData.setAdapter(mEpgDataAdapter = new EpgDataAdapter(this::onEpgClick));
        mBinding.group.setItemAnimator(null);
        mBinding.channel.setItemAnimator(null);
        mBinding.group.setHasFixedSize(true);
        mBinding.channel.setHasFixedSize(true);
        mBinding.group.setAdapter(mGroupAdapter = new GroupAdapter(new GroupAdapter.OnClickListener() {
            @Override
            public void setWidth(Group item) {
                LivePlayerFragment.this.setWidth(item);
            }

            @Override
            public void onItemClick(Group item) {
                setGroup(item);
            }
        }));
        mBinding.channel.setAdapter(mChannelAdapter = new ChannelAdapter(new ChannelAdapter.OnClickListener() {
            @Override
            public void onItemClick(Channel item) {
                play(item);
            }

            @Override
            public boolean onLongClick(Channel item) {
                return false;
            }
        }));
        setupControl();
        setupCurrent();
        showProgress();
        mBinding.video.post(() -> {
            if (!isPortrait()) enterFullscreen();
            else updateVideoHeight();
        });
    }

    private void setupCurrent() {
        if (mBinding.liveCurrent == null) return;
        mBinding.liveSource.setOnClickListener(view -> LiveSourceDialog.show(this, this));
        mBinding.liveSetting.setOnClickListener(this::showMore);
        mBinding.liveTitle.setSelected(true);
    }

    private void showMore(View anchor) {
        PopupMenu popup = new PopupMenu(requireContext(), anchor);
        popup.getMenu().add(0, 1, 0, R.string.live_action_program);
        popup.getMenu().add(0, 2, 1, R.string.live_action_source);
        popup.getMenu().add(0, 3, 2, R.string.live_action_line);
        popup.getMenu().add(0, 4, 3, R.string.live_action_scale);
        popup.getMenu().add(0, 5, 4, R.string.live_action_danmaku);
        popup.getMenu().add(0, 6, 5, R.string.live_action_cast);
        popup.getMenu().add(0, 7, 6, R.string.live_action_info);
        popup.setOnMenuItemClickListener(this::onMoreClick);
        popup.show();
    }

    private boolean onMoreClick(MenuItem item) {
        int id = item.getItemId();
        if (id == 1) showProgram();
        else if (id == 2) LiveSourceDialog.show(this, this);
        else if (id == 3) showLine();
        else if (id == 4) showScale();
        else if (id == 5) showDanmaku();
        else if (id == 6) showCast();
        else if (id == 7) showInfo();
        return true;
    }

    private void setupControl() {
        mBinding.control.play.setOnClickListener(view -> togglePlay());
        mBinding.control.prev.setOnClickListener(view -> moveChannel(-1));
        mBinding.control.next.setOnClickListener(view -> moveChannel(1));
        mBinding.control.back.setOnClickListener(view -> {
            if (fullscreen) exitFullscreen();
            else hideControl();
        });
        mBinding.control.cast.setOnClickListener(view -> showCast());
        mBinding.control.info.setOnClickListener(view -> showInfo());
        mBinding.control.right.pip.setVisibility(View.GONE);
        mBinding.control.right.lock.setVisibility(View.GONE);
        mBinding.control.right.rotate.setOnClickListener(view -> toggleFullscreen());
        mBinding.control.cast.setVisibility(View.GONE);
        mBinding.control.action.getRoot().setVisibility(isPortrait() ? View.GONE : View.VISIBLE);
        mBinding.control.action.config.setText(R.string.live_action_program);
        mBinding.control.action.config.setOnClickListener(view -> showProgram());
        mBinding.control.action.source.setText(R.string.live_action_source);
        mBinding.control.action.source.setOnClickListener(view -> LiveSourceDialog.show(this, this));
        mBinding.control.action.player.setText(R.string.play_exo);
        mBinding.control.action.player.setOnClickListener(view -> showKernel());
        mBinding.control.action.decode.setText(R.string.play_decode);
        mBinding.control.action.decode.setOnClickListener(view -> toggleDecode());
        mBinding.control.action.line.setText(R.string.live_action_line);
        mBinding.control.action.line.setOnClickListener(view -> showLine());
        mBinding.control.action.scale.setText(R.string.live_action_scale);
        mBinding.control.action.scale.setOnClickListener(view -> showScale());
        mBinding.control.action.text.setOnClickListener(this::showTrack);
        mBinding.control.action.audio.setOnClickListener(this::showTrack);
        mBinding.control.action.video.setOnClickListener(this::showTrack);
        mBinding.control.action.invert.setSelected(LiveSetting.isInvert());
        mBinding.control.action.invert.setOnClickListener(view -> {
            LiveSetting.putInvert(!LiveSetting.isInvert());
            view.setSelected(LiveSetting.isInvert());
        });
        mBinding.control.action.across.setSelected(LiveSetting.isAcross());
        mBinding.control.action.across.setOnClickListener(view -> {
            LiveSetting.putAcross(!LiveSetting.isAcross());
            view.setSelected(LiveSetting.isAcross());
        });
        mBinding.control.action.change.setSelected(LiveSetting.isChange());
        mBinding.control.action.change.setOnClickListener(view -> {
            LiveSetting.putChange(!LiveSetting.isChange());
            view.setSelected(LiveSetting.isChange());
        });
        mBinding.control.action.speed.setVisibility(View.GONE);
        mBinding.video.setOnClickListener(view -> toggleUi());
        mBinding.video.setOnLongClickListener(view -> {
            showControl();
            return true;
        });
        mBinding.exo.setOnClickListener(view -> toggleUi());
    }

    @Override
    protected void initEvent() {
        bindService();
        render();
    }

    private void toggleUi() {
        if (mBinding == null) return;
        if (fullscreen || isPortrait()) {
            if (mBinding.control.getRoot().getVisibility() == View.VISIBLE) hideControl();
            else showControl();
            return;
        }
        if (mBinding.control.getRoot().getVisibility() == View.VISIBLE) {
            hideControl();
        } else if (mBinding.recycler.getVisibility() == View.VISIBLE) {
            hideDrawer();
        } else {
            showDrawer();
        }
    }

    private boolean isPortrait() {
        return getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT;
    }

    private void showDrawer() {
        if (mBinding == null || isPortrait() || fullscreen) return;
        hideControl();
        mBinding.recycler.setVisibility(View.VISIBLE);
        mBinding.group.setVisibility(View.VISIBLE);
        mBinding.channel.setVisibility(View.VISIBLE);
        mBinding.epgData.setVisibility(View.GONE);
        mBinding.channel.requestFocus();
    }

    private void hideDrawer() {
        if (mBinding == null || isPortrait()) return;
        mBinding.recycler.setVisibility(View.GONE);
    }

    private void showControl() {
        if (mBinding == null) return;
        hideDrawer();
        mBinding.control.getRoot().setVisibility(View.VISIBLE);
        App.removeCallbacks(hideControl);
        App.post(hideControl, 5000);
    }

    private void hideControl() {
        if (mBinding == null) return;
        App.removeCallbacks(hideControl);
        mBinding.control.getRoot().setVisibility(View.GONE);
    }

    private void togglePlay() {
        PlayerManager manager = player();
        if (manager == null) return;
        if (manager.isPlaying()) manager.pause();
        else manager.play();
        App.post(this::setPlayIcon, 120);
    }

    private void setPlayIcon() {
        if (mBinding == null) return;
        PlayerManager manager = player();
        boolean playing = manager != null && manager.isPlaying();
        mBinding.control.play.setImageResource(playing ? androidx.media3.ui.R.drawable.exo_icon_pause : androidx.media3.ui.R.drawable.exo_icon_play);
    }

    private PlayerManager player() {
        return mService == null ? null : mService.player();
    }

    private void bindService() {
        if (bound) return;
        try {
            requireContext().startService(new Intent(requireContext(), PlaybackService.class));
        } catch (Throwable ignored) {
        }
        try {
            requireContext().bindService(new Intent(requireContext(), PlaybackService.class).setAction(PlaybackService.LOCAL_BIND_ACTION), this, Context.BIND_AUTO_CREATE);
            bound = true;
        } catch (Throwable ignored) {
        }
    }

    private void unbindService() {
        if (!bound) return;
        bound = false;
        try {
            requireContext().unbindService(this);
        } catch (Throwable ignored) {
        }
        mService = null;
    }

    @Override
    public void onServiceConnected(ComponentName name, IBinder binder) {
        if (!(binder instanceof PlaybackService.LocalBinder)) return;
        mService = ((PlaybackService.LocalBinder) binder).getService();
        if (mService == null) return;
        ExoUtil.setPlayerView(mBinding.exo);
        attachPlayer();
        mService.player().setDanmakuController(mBinding.exo.getDanmakuController());
        mService.player().setDanmakuForeground(true);
        try {
            mService.setPlaybackForeground(true);
        } catch (Throwable ignored) {
        }
        attachPlayerListener();
        applyScale(LiveSetting.getScale());
        if (mPendingResult != null) {
            Result result = mPendingResult;
            mPendingResult = null;
            start(result);
        } else if (mChannel != null) {
            fetch(mChannel);
        } else {
            render();
        }
        setPlayIcon();
        mBinding.control.action.decode.setText(mService.player().getDecodeText());
        mBinding.control.action.player.setText(mService.player().getPlayerText());
    }

    private void attachPlayer() {
        if (mBinding == null || mBinding.exo == null) return;
        PlayerManager manager = player();
        if (manager == null) return;
        if (mBinding.exo.getPlayer() == manager.getPlayer()) return;
        mBinding.exo.setPlayer(null);
        mBinding.exo.setRender(PlayerSetting.RENDER_TEXTURE);
        ExoUtil.setPlayerView(mBinding.exo);
        mBinding.exo.setRender(PlayerSetting.RENDER_TEXTURE);
        mBinding.exo.setPlayer(manager.getPlayer());
    }

    private void attachPlayerListener() {
        if (mService == null) return;
        detachPlayerListener();
        mBoundPlayer = mService.player().getPlayer();
        mPlayerListener = new Player.Listener() {
            @Override
            public void onIsPlayingChanged(boolean isPlaying) {
                setPlayIcon();
                if (mBinding == null || !isPlaying) return;
                mBinding.widget.error.setVisibility(View.GONE);
                mBinding.progress.getRoot().setVisibility(View.GONE);
            }

            @Override
            public void onPlaybackStateChanged(int state) {
                setPlayIcon();
                if (state == Player.STATE_READY) attachPlayer();
            }
        };
        mBoundPlayer.addListener(mPlayerListener);
    }

    private void detachPlayerListener() {
        if (mPlayerListener == null) return;
        try {
            if (mBoundPlayer != null) mBoundPlayer.removeListener(mPlayerListener);
        } catch (Throwable ignored) {
        }
        mPlayerListener = null;
        mBoundPlayer = null;
    }

    @Override
    public void onServiceDisconnected(ComponentName name) {
        mService = null;
    }

    @Override
    public void setLive(Live item) {
        if (item == null || mBinding == null) return;
        if (item.isSelected()) item.getGroups().clear();
        LiveConfig.get().setHome(item);
        stopPlayback();
        mPendingResult = null;
        mChannel = null;
        mGroup = null;
        ensured = false;
        loading = true;
        mGroupAdapter.clear();
        mChannelAdapter.clear();
        mEpgDataAdapter.clear();
        mBinding.control.title.setText("");
        hideDrawer();
        showProgress();
        mViewModel.parse(item);
    }

    @Override
    public void setConfig(Config config) {
        if (config == null || mBinding == null) return;
        loading = true;
        showProgress();
        LiveConfig.load(config, new Callback() {
            @Override
            public void success() {
                if (mBinding == null) return;
                stopPlayback();
                mPendingResult = null;
                mChannel = null;
                mGroup = null;
                ensured = true;
                loading = false;
                mGroupAdapter.clear();
                mChannelAdapter.clear();
                mEpgDataAdapter.clear();
                mViewModel.parse(LiveConfig.get().getHome());
            }

            @Override
            public void error(String msg) {
                if (mBinding == null) return;
                loading = false;
                showError(TextUtils.isEmpty(msg) ? "直播源加载失败" : msg);
            }
        });
    }

    private void onLive(Live live) {
        if (mBinding == null) return;
        loading = false;
        if (live == null || live.getGroups().isEmpty()) {
            showError("直播源加载失败或没有频道");
            return;
        }
        ensured = true;
        render();
    }

    private void stopPlayback() {
        PlayerManager manager = player();
        if (manager == null) return;
        try {
            manager.clear();
            manager.stop();
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        super.onHiddenChanged(hidden);
        if (requireActivity() instanceof HomeActivity) ((HomeActivity) requireActivity()).setLiveChrome(!hidden);
        PlayerManager manager = player();
        if (hidden) {
            if (fullscreen) exitFullscreen();
            hideDrawer();
            hideControl();
            if (manager != null) manager.pause();
        } else {
            render();
            if (manager != null && mChannel != null) manager.play();
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        if (!isHidden() && mBinding != null && requireActivity() instanceof HomeActivity) ((HomeActivity) requireActivity()).setLiveChrome(true);
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (mBinding == null) return;
        boolean landscape = newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE;
        mBinding.getRoot().post(() -> {
            if (mBinding == null) return;
            if (landscape && !fullscreen) enterFullscreen();
            else if (!landscape && fullscreen) exitFullscreen();
            else updateVideoHeight();
        });
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onConfigEvent(ConfigEvent event) {
        if (event.type() != ConfigEvent.Type.LIVE && event.type() != ConfigEvent.Type.COMMON) return;
        if (event.type() == ConfigEvent.Type.LIVE) ensured = false;
        if (mGroupAdapter != null) render();
    }

    @Override
    public void onDestroyView() {
        EventBus.getDefault().unregister(this);
        App.removeCallbacks(hideControl);
        if (requireActivity() instanceof HomeActivity) ((HomeActivity) requireActivity()).setLiveChrome(false);
        detachPlayerListener();
        if (fullscreen) exitFullscreen();
        if (mBinding != null && mBinding.exo != null) mBinding.exo.setPlayer(null);
        unbindService();
        super.onDestroyView();
    }

    private void render() {
        if (mBinding == null) return;
        List<Group> groups = new ArrayList<>();
        Live home = LiveConfig.get().getHome();
        if (home != null) {
            for (Group group : home.getGroups()) {
                if (!group.isHidden()) groups.add(group);
            }
        }
        if (groups.isEmpty()) {
            mGroupAdapter.clear();
            mChannelAdapter.clear();
            mGroup = null;
            showError(loading ? "正在加载直播源…" : "暂无直播频道");
            if (!loading && !ensured) {
                ensured = true;
                loadLive();
            }
            return;
        }
        mBinding.widget.error.setVisibility(View.GONE);
        mBinding.progress.getRoot().setVisibility(View.GONE);
        Group previous = mGroup;
        mGroupAdapter.clear();
        mChannelAdapter.clear();
        mGroup = null;
        mGroupAdapter.addAll(groups);
        setWidth(home);
        Group target = previous != null && groups.contains(previous) ? groups.get(groups.indexOf(previous)) : groups.get(0);
        setGroup(target);
        if (mChannel == null && !target.getChannel().isEmpty()) play(target.getChannel().get(0));
    }

    private void loadLive() {
        loading = true;
        showProgress();
        new Thread(() -> {
            try {
                LiveConfig.get().ensureLoaded();
            } catch (Throwable ignored) {
            }
            App.post(() -> {
                loading = false;
                if (mBinding != null) render();
            });
        }, "live-source-load").start();
    }

    private void setGroup(Group group) {
        if (group == null) return;
        mGroup = group;
        mGroupAdapter.setSelected(group);
        mChannelAdapter.addAll(group.getChannel(), group.getPosition());
        setWidth(group);
        mBinding.group.setVisibility(View.VISIBLE);
        mBinding.channel.setVisibility(View.VISIBLE);
        mBinding.epgData.setVisibility(View.GONE);
        mBinding.channel.post(() -> mBinding.channel.scrollToPosition(Math.max(group.getPosition(), 0)));
    }

    private void play(Channel item) {
        if (mGroup != null) item.group(mGroup);
        stopPlayback();
        mPendingResult = null;
        mChannel = item;
        mChannelAdapter.setSelected(mGroup == null ? -1 : mGroup.getChannel().indexOf(item));
        mBinding.control.title.setText(item.getShow());
        mBinding.control.title.setSelected(true);
        updateCurrent(item);
        hideDrawer();
        showProgress();
        if (item.getGroup() != null && !item.getGroup().isHidden()) LiveConfig.get().setKeep(item);
        mViewModel.getEpg(item);
        fetch(item);
    }

    private void updateCurrent(Channel item) {
        if (mBinding == null || mBinding.liveCurrent == null || item == null) return;
        mBinding.liveTitle.setText(item.getShow());
        mBinding.liveTitle.setSelected(true);
        mBinding.liveProgram.setText("暂无节目信息");
        mBinding.liveProgramNext.setText("暂无节目信息");
        mBinding.liveLogo.setImageDrawable(null);
        if (!TextUtils.isEmpty(item.getLogo())) item.loadLogo(mBinding.liveLogo);
    }

    private void updateProgram(Epg epg) {
        if (mBinding == null || mBinding.liveCurrent == null || epg == null) return;
        epg.selected();
        EpgData current = epg.getEpgData();
        if (!TextUtils.isEmpty(current.getTitle())) mBinding.liveProgram.setText("正在播出：" + current.getTitle());
        List<EpgData> list = epg.getList();
        int index = epg.getSelected();
        if (index >= 0 && index + 1 < list.size()) mBinding.liveProgramNext.setText("下一档：" + list.get(index + 1).getTitle());
        else mBinding.liveProgramNext.setText("暂无节目信息");
    }

    private void fetch(Channel item) {
        if (item == null) return;
        new Thread(() -> {
            Result result;
            try {
                result = LiveApi.getUrl(item);
            } catch (Throwable e) {
                result = null;
            }
            Result finalResult = result;
            App.post(() -> start(finalResult));
        }, "live-url").start();
    }

    private void start(Result result) {
        if (result == null) {
            showError("无法获取直播地址");
            return;
        }
        if (result.hasMsg()) {
            showError(result.getMsg());
            return;
        }
        if (TextUtils.isEmpty(result.getRealUrl())) {
            showError("无法获取直播地址");
            return;
        }
        PlayerManager manager = player();
        if (manager == null) {
            mPendingResult = result;
            return;
        }
        if (mBinding.exo.getPlayer() != manager.getPlayer()) attachPlayer();
        mBinding.widget.error.setVisibility(View.GONE);
        mBinding.progress.getRoot().setVisibility(View.GONE);
        Live home = LiveConfig.get().getHome();
        long timeout = home == null ? 15000 : home.getTimeout();
        String title = mChannel == null ? "" : mChannel.getShow();
        MediaMetadata metadata = new MediaMetadata.Builder().setTitle(title).build();
        manager.start(PlaySpec.from(result, result.getRealUrl(), metadata), timeout, true, C.TIME_UNSET);
        manager.play();
        attachPlayer();
        setPlayIcon();
    }

    private void showProgress() {
        if (mBinding == null) return;
        mBinding.progress.getRoot().setVisibility(View.VISIBLE);
        mBinding.widget.error.setVisibility(View.GONE);
    }

    private void showError(String msg) {
        if (mBinding == null) return;
        mBinding.progress.getRoot().setVisibility(View.GONE);
        mBinding.widget.error.setVisibility(View.VISIBLE);
        mBinding.widget.error.setText(TextUtils.isEmpty(msg) ? "播放失败" : msg);
        setPlayIcon();
    }

    private void onEpg(Epg epg) {
        if (mBinding == null || mChannel == null || epg == null) return;
        if (!TextUtils.isEmpty(mChannel.getTvgId()) && !mChannel.getTvgId().equals(epg.getKey())) return;
        mEpgDataAdapter.addAll(epg.getList());
        mEpgDataAdapter.setSelected(epg.getSelected());
        updateProgram(epg);
        setWidth(epg);
    }

    private void onEpgClick(EpgData data) {
        if (mChannel == null || data == null) return;
        if (data.isSelected()) {
            fetch(mChannel);
        } else if (mChannel.hasCatchup() || mChannel.isRtsp()) {
            playCatchup(data);
        }
    }

    private void showProgram() {
        if (mChannel == null) return;
        mViewModel.getEpg(mChannel);
        LiveProgramDialog.create().channel(mChannel).listener(this::onEpgClick).show(requireActivity());
    }

    private void playCatchup(EpgData data) {
        if (mChannel == null) return;
        new Thread(() -> {
            Result result;
            try {
                result = LiveApi.getUrl(mChannel, data);
            } catch (Throwable e) {
                result = null;
            }
            Result finalResult = result;
            App.post(() -> start(finalResult));
        }, "live-catchup").start();
    }

    private void showLine() {
        if (mChannel == null) return;
        LiveLineDialog.create().channel(mChannel).listener(this::setLine).show(requireActivity());
    }

    private void setLine(int position) {
        if (mChannel == null || position < 0 || position >= mChannel.getUrls().size()) return;
        if (mChannel.getIndex() == position) return;
        mChannel.setIndex(position);
        fetch(mChannel);
    }

    private void showScale() {
        VideoAspectModeDialog.show(this, LiveSetting.getScale(), mode -> {
            LiveSetting.putScale(mode);
            applyScale(mode);
        });
    }

    private void showKernel() {
        PlayerManager manager = player();
        if (manager == null) return;
        PlayerKernelDialog.show(this, manager.getPlayerType(), type -> {
            manager.switchPlayer(type);
            mBinding.control.action.player.setText(manager.getPlayerText());
            mBinding.control.action.decode.setText(manager.getDecodeText());
        });
    }

    private void toggleDecode() {
        PlayerManager manager = player();
        if (manager == null) return;
        manager.toggleDecode();
        mBinding.control.action.decode.setText(manager.getDecodeText());
    }

    private void showTrack(View view) {
        PlayerManager manager = player();
        if (manager == null || view.getTag() == null) return;
        try {
            int type = Integer.parseInt(view.getTag().toString());
            TrackDialog.create().type(type).player(manager).show(requireActivity());
            hideControl();
        } catch (Throwable ignored) {
        }
    }

    private void applyScale(int scale) {
        if (mBinding == null) return;
        int mode = VideoAspectMode.sanitize(scale);
        mBinding.exo.setResizeMode(mode);
        PlayerManager manager = player();
        if (manager == null) return;
        float viewport = viewportRatio();
        VideoAspectMode.Spec spec = VideoAspectMode.resolve(mode, viewport, PlayerSetting.getCustomAspectRatio());
        manager.setVideoAspect(spec.targetAspectRatio(), spec.stretch());
        FrameLayout.LayoutParams params = playerParams();
        float ratio = spec.targetAspectRatio();
        if (ratio > 0f) {
            int width = mBinding.video.getWidth();
            int height = mBinding.video.getHeight();
            if (width <= 0 || height <= 0) return;
            int targetHeight = Math.round(width / ratio);
            if (targetHeight > height) {
                targetHeight = height;
                width = Math.round(height * ratio);
            }
            params.width = width;
            params.height = targetHeight;
        } else {
            params.width = ViewGroup.LayoutParams.MATCH_PARENT;
            params.height = ViewGroup.LayoutParams.MATCH_PARENT;
        }
        params.gravity = Gravity.CENTER;
        mBinding.exo.setLayoutParams(params);
    }

    private float viewportRatio() {
        int width = mBinding.video.getWidth();
        int height = mBinding.video.getHeight();
        if (width <= 0 || height <= 0) {
            width = getResources().getDisplayMetrics().widthPixels;
            height = getResources().getDisplayMetrics().heightPixels;
        }
        return width > 0 && height > 0 ? (float) width / height : 16f / 9f;
    }

    private FrameLayout.LayoutParams playerParams() {
        ViewGroup.LayoutParams params = mBinding.exo.getLayoutParams();
        if (params instanceof FrameLayout.LayoutParams frame) return frame;
        return new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER);
    }

    private void showDanmaku() {
        PlayerManager manager = player();
        if (manager == null) {
            Notify.show("播放器还没准备好");
            return;
        }
        boolean hasData = manager.getDanmakus() != null && !manager.getDanmakus().isEmpty();
        if (!hasData && !DanmakuSetting.hasValidApiUrl()) {
            Notify.show("当前直播源没有弹幕数据");
            return;
        }
        String title = mChannel == null ? "" : mChannel.getShow();
        DanmakuDialog.create().player(manager).identity("live", title, title, "").show(requireActivity());
    }

    private void showCast() {
        PlayerManager manager = player();
        if (manager == null) return;
        String title = mChannel == null ? "" : mChannel.getShow();
        CastDialog.create().video(new CastVideo(title, manager.getUrl(), C.TIME_UNSET, manager.getHeaders())).fm(false).show(requireActivity());
    }

    private void showInfo() {
        PlayerManager manager = player();
        if (manager == null) return;
        String title = mChannel == null ? "" : mChannel.getShow();
        InfoDialog.create().title(title).headers(manager.getHeaders()).url(manager.getUrl()).show(requireActivity());
    }

    private void enterPip() {
        PiP pip = new PiP();
        pip.update(requireActivity(), mBinding.video);
        pip.enter(requireActivity(), 16, 9, LiveSetting.getScale(), true);
    }

    public void setPipMode(boolean pip) {
        if (mBinding == null) return;
        if (pip && fullscreen) exitFullscreen();
        if (!isPortrait()) mBinding.recycler.setVisibility(pip ? View.GONE : View.VISIBLE);
        mBinding.control.getRoot().setVisibility(pip ? View.GONE : View.VISIBLE);
    }

    private void toggleFullscreen() {
        if (fullscreen) exitFullscreen();
        else enterFullscreen();
    }

    private void enterFullscreen() {
        if (mBinding == null || !isAdded()) return;
        fullscreen = true;
        if (requireActivity() instanceof HomeActivity) ((HomeActivity) requireActivity()).setLiveFullscreen(true);
        hideDrawer();
        showControl();
        setFullscreenLayout(true);
        mBinding.control.right.rotate.setImageResource(R.drawable.ic_control_fullscreen_exit);
        requireActivity().setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
        Window window = requireActivity().getWindow();
        WindowCompat.getInsetsController(window, window.getDecorView()).hide(WindowInsetsCompat.Type.systemBars());
    }

    private void updateVideoHeight() {
        if (mBinding == null || fullscreen || !isPortrait()) return;
        ViewGroup.LayoutParams raw = mBinding.video.getLayoutParams();
        if (!(raw instanceof LinearLayoutCompat.LayoutParams params)) return;
        int width = ResUtil.getScreenWidth();
        int screen = ResUtil.getScreenHeight(requireActivity());
        int height = Math.round(width * 9f / 16f);
        int max = Math.round(screen * 0.40f);
        height = Math.max(ResUtil.dp2px(180), Math.min(height, max));
        if (params.height == height && params.weight == 0) return;
        params.height = height;
        params.weight = 0;
        mBinding.video.setLayoutParams(params);
    }

    private void setFullscreenLayout(boolean fullscreen) {
        if (mBinding == null) return;
        LinearLayoutCompat.LayoutParams params = (LinearLayoutCompat.LayoutParams) mBinding.video.getLayoutParams();
        if (fullscreen) {
            params.height = ViewGroup.LayoutParams.MATCH_PARENT;
            params.weight = 0;
            mBinding.recycler.setVisibility(View.GONE);
            mBinding.video.setLayoutParams(params);
        } else {
            mBinding.recycler.setVisibility(View.VISIBLE);
            updateVideoHeight();
        }
        mBinding.control.action.getRoot().setVisibility(fullscreen || !isPortrait() ? View.VISIBLE : View.GONE);
    }

    private void exitFullscreen() {
        if (mBinding == null || !isAdded()) {
            fullscreen = false;
            return;
        }
        fullscreen = false;
        if (requireActivity() instanceof HomeActivity) {
            ((HomeActivity) requireActivity()).setLiveFullscreen(false);
            ((HomeActivity) requireActivity()).setNavigationVisible(true);
        }
        hideControl();
        setFullscreenLayout(false);
        mBinding.control.right.rotate.setImageResource(R.drawable.ic_control_fullscreen);
        requireActivity().setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        Window window = requireActivity().getWindow();
        WindowCompat.getInsetsController(window, window.getDecorView()).show(WindowInsetsCompat.Type.systemBars());
    }

    private void moveChannel(int delta) {
        if (mGroup == null) return;
        List<Channel> items = mGroup.getChannel();
        if (items.isEmpty()) return;
        int index = mChannel == null ? 0 : items.indexOf(mChannel);
        if (index < 0) index = 0;
        int target = (index + delta + items.size()) % items.size();
        play(items.get(target));
    }

    private void setWidth(Live live) {
        int padding = ResUtil.dp2px(48);
        if (live.getWidth() == 0) {
            for (Group item : live.getGroups()) live.setWidth(Math.max(live.getWidth(), ResUtil.getTextWidth(item.getName(), 14)));
        }
        int width = live.getWidth() == 0 ? 0 : Math.min(live.getWidth() + padding, ResUtil.getScreenWidth() / 4);
        setWidth(mBinding.group, width);
    }

    public void setWidth(Group group) {
        int logo = ResUtil.dp2px(56);
        int padding = ResUtil.dp2px(60);
        if (group.isKeep()) group.setWidth(0);
        if (group.getWidth() == 0) {
            for (Channel item : group.getChannel()) {
                group.setWidth(Math.max(group.getWidth(), (item.getLogo().isEmpty() ? 0 : logo) + ResUtil.getTextWidth(item.getNumber() + item.getName(), 14)));
            }
        }
        int width = group.getWidth() == 0 ? 0 : Math.min(group.getWidth() + padding, ResUtil.getScreenWidth() / 2);
        setWidth(mBinding.channel, width);
    }

    private void setWidth(Epg epg) {
        int padding = ResUtil.dp2px(48);
        if (epg.getList().isEmpty()) return;
        int minWidth = ResUtil.getTextWidth(epg.getList().get(0).getTime(), 12);
        if (epg.getWidth() == 0) {
            for (EpgData item : epg.getList()) epg.setWidth(Math.max(epg.getWidth(), ResUtil.getTextWidth(item.getTitle(), 14)));
        }
        int maxWidth = ResUtil.getScreenWidth() / 2;
        int minContentWidth = Math.min(minWidth + padding, maxWidth);
        int width = epg.getWidth() == 0 ? 0 : Math.clamp(epg.getWidth() + padding, minContentWidth, maxWidth);
        setWidth(mBinding.epgData, width);
    }

    private void setWidth(View view, int width) {
        ViewGroup.LayoutParams params = view.getLayoutParams();
        if (params.width == width) return;
        params.width = width;
        view.setLayoutParams(params);
    }
}