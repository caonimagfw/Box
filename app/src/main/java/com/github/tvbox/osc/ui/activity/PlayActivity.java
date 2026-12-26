package com.github.tvbox.osc.ui.activity;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.app.Activity;
import android.app.PendingIntent;
import android.app.PictureInPictureParams;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Message;
import android.text.TextUtils;
import android.util.Rational;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.ConsoleMessage;
import android.webkit.CookieManager;
import android.webkit.JsPromptResult;
import android.webkit.JsResult;
import android.webkit.SslErrorHandler;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.Player;
import androidx.media3.common.text.Cue;
import androidx.recyclerview.widget.DiffUtil;

import com.github.catvod.crawler.Spider;
import com.github.tvbox.osc.util.PlaybackLog;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.base.BaseActivity;
import com.github.tvbox.osc.bean.ParseBean;
import com.github.tvbox.osc.bean.SourceBean;
import com.github.tvbox.osc.bean.SubtitleBean;
import com.github.tvbox.osc.bean.VodInfo;
import com.github.tvbox.osc.cache.CacheManager;
import com.github.tvbox.osc.event.RefreshEvent;
import com.github.tvbox.osc.player.EXOmPlayer;
import com.github.tvbox.osc.player.IjkmPlayer;
import com.github.tvbox.osc.player.MyVideoView;
import com.github.tvbox.osc.player.SystemPlaybackRecovery;
import xyz.doikki.videoplayer.exo.ExoMediaPlayer;
import xyz.doikki.videoplayer.player.AndroidMediaPlayer;
import com.github.tvbox.osc.player.TrackInfo;
import com.github.tvbox.osc.player.TrackInfoBean;
import com.github.tvbox.osc.player.controller.VodController;
import com.github.tvbox.osc.player.danmu.Parser;
import com.github.tvbox.osc.player.thirdparty.Kodi;
import com.github.tvbox.osc.player.thirdparty.MXPlayer;
import com.github.tvbox.osc.player.thirdparty.ReexPlayer;
import com.github.tvbox.osc.server.BufferProxy;
import com.github.tvbox.osc.server.ControlManager;
import com.github.tvbox.osc.server.RemoteServer;
import com.github.tvbox.osc.subtitle.model.Subtitle;
import com.github.tvbox.osc.ui.adapter.SelectDialogAdapter;
import com.github.tvbox.osc.ui.dialog.DanmuSettingDialog;
import com.github.tvbox.osc.ui.dialog.SearchSubtitleDialog;
import com.github.tvbox.osc.ui.dialog.SelectDialog;
import com.github.tvbox.osc.ui.dialog.SubtitleDialog;
import com.github.tvbox.osc.util.AdBlocker;
import com.github.tvbox.osc.util.AdSkipCoordinator;
import com.github.tvbox.osc.util.DefaultConfig;
import com.github.tvbox.osc.util.FileUtils;
import com.github.tvbox.osc.util.HawkConfig;
import com.github.tvbox.osc.util.HawkUtils;
import com.github.tvbox.osc.util.LOG;
import com.github.tvbox.osc.util.MD5;
import com.github.tvbox.osc.util.PlayerHelper;
import com.github.tvbox.osc.util.parser.SuperParse;
import com.github.tvbox.osc.util.StringUtils;
import com.github.tvbox.osc.util.SubtitleHelper;
import com.github.tvbox.osc.util.VideoParseRuler;
import com.github.tvbox.osc.util.XWalkUtils;
import com.github.tvbox.osc.util.thunder.Jianpian;
import com.github.tvbox.osc.util.thunder.Thunder;
import com.github.tvbox.osc.viewmodel.SourceViewModel;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.lzy.okgo.OkGo;
import com.lzy.okgo.callback.AbsCallback;
import com.lzy.okgo.model.HttpHeaders;
import com.lzy.okgo.model.Response;
import com.obsez.android.lib.filechooser.ChooserDialog;
import com.orhanobut.hawk.Hawk;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;
import org.jetbrains.annotations.NotNull;
import org.json.JSONException;
import org.json.JSONObject;
import org.xwalk.core.XWalkJavascriptResult;
import org.xwalk.core.XWalkResourceClient;
import org.xwalk.core.XWalkSettings;
import org.xwalk.core.XWalkUIClient;
import org.xwalk.core.XWalkView;
import org.xwalk.core.XWalkWebResourceRequest;
import org.xwalk.core.XWalkWebResourceResponse;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import master.flame.danmaku.danmaku.model.BaseDanmaku;
import master.flame.danmaku.danmaku.model.IDisplayer;
import master.flame.danmaku.danmaku.model.android.DanmakuContext;
import master.flame.danmaku.ui.widget.DanmakuView;
import me.jessyan.autosize.AutoSize;
import tv.danmaku.ijk.media.player.IMediaPlayer;
import tv.danmaku.ijk.media.player.IjkTimedText;
import xyz.doikki.videoplayer.player.AbstractPlayer;
import xyz.doikki.videoplayer.player.ProgressManager;

public class PlayActivity extends BaseActivity {
    private MyVideoView mVideoView;
    private TextView mPlayLoadTip;
    private ImageView mPlayLoadErr;
    private ProgressBar mPlayLoading;
    private VodController mController;
    private SourceViewModel sourceViewModel;
    private Handler mHandler;

    private String videoURL;
    private long videoDuration = -1;
    private List<String> videoSegmentationURL = new ArrayList<>();

    private BroadcastReceiver pipActionReceiver;
    public static final String BROADCAST_ACTION = "VOD_CONTROL";
    public static final int BROADCAST_ACTION_PREV = 0;
    public static final int BROADCAST_ACTION_PLAYPAUSE = 1;
    public static final int BROADCAST_ACTION_NEXT = 2;

    ExecutorService executorService;
    private DanmakuView mDanmuView;
    private DanmakuContext mDanmakuContext;
    private String danmuText;

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_play;
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void refresh(RefreshEvent event) {
        if (event.type == RefreshEvent.TYPE_SUBTITLE_SIZE_CHANGE) {
            mController.mSubtitleView.setTextSize((int) event.obj);
        }
        if (event.type == RefreshEvent.TYPE_SET_DANMU_SETTINGS) {
            setDanmuViewSettings((Boolean) event.obj);
        }
    }

    @Override
    protected void init() {
        EventBus.getDefault().register(this);
        initView();
        initViewModel();
        initData();
        initDanmuView();
    }
    private void initDanmuView() {
        mDanmuView  = findViewById(R.id.danmaku);
        mDanmakuContext = DanmakuContext.create();
        mVideoView.setDanmuView(mDanmuView);
    }

    private void setDanmuViewSettings(boolean reload) {
        float speed = HawkUtils.getDanmuSpeed();
        float alpha = HawkUtils.getDanmuAlpha();
        float sizeScale = HawkUtils.getDanmuSizeScale();
        int maxLine = HawkUtils.getDanmuMaxLine();
        HashMap<Integer, Integer> maxLines = new HashMap<>();
        maxLines.put(BaseDanmaku.TYPE_FIX_TOP, maxLine);
        maxLines.put(BaseDanmaku.TYPE_SCROLL_RL, maxLine);
        maxLines.put(BaseDanmaku.TYPE_SCROLL_LR, maxLine);
        maxLines.put(BaseDanmaku.TYPE_FIX_BOTTOM, maxLine);
        mDanmakuContext.setMaximumLines(maxLines).setScrollSpeedFactor(speed).setDanmakuTransparency(alpha).setScaleTextSize(sizeScale);
        mDanmakuContext.setDanmakuStyle(IDisplayer.DANMAKU_STYLE_STROKEN, 3).setDanmakuMargin(8);
        if (reload){
            if (executorService != null){
                executorService.shutdownNow();
                executorService = null;
            }
            executorService = Executors.newSingleThreadExecutor();
            executorService.execute(() -> {
                mDanmuView.release();
                mDanmuView.prepare(new Parser(danmuText), mDanmakuContext);
                App.post(()->{
                    if(mVideoView!=null && mVideoView.isPlaying()){
                        mDanmuView.seekTo(mVideoView.getCurrentPosition());
                    }
                });
            });
        }
    }
    private void initView() {

        // takagen99 : Hide only when video playing
        hideSystemUI(false);

        mHandler = new Handler(new Handler.Callback() {
            @Override
            public boolean handleMessage(@NonNull Message msg) {
                if (msg.what == 300) {
                    setTip((String)msg.obj, false, true);
                }
                return false;
            }
        });
        mVideoView = findViewById(R.id.mVideoView);
        mPlayLoadTip = findViewById(R.id.play_load_tip);
        mPlayLoading = findViewById(R.id.play_loading);
        mPlayLoadErr = findViewById(R.id.play_load_error);
        mController = new VodController(this);
        mController.setCanChangePosition(true);
        mController.setEnableInNormal(true);
        mController.setGestureEnabled(true);
        ProgressManager progressManager = new ProgressManager() {
            @Override
            public void saveProgress(String url, long progress) {
                if (videoDuration == 0) return;
                CacheManager.save(MD5.string2MD5(url), progress);
            }

            @Override
            public long getSavedProgress(String url) {
                int st = 0;
                try {
                    st = mVodPlayerCfg.getInt("st");
                } catch (JSONException e) {
                    e.printStackTrace();
                }
                long skip = st * 1000L;
                if (CacheManager.getCache(MD5.string2MD5(url)) == null) {
                    return skip;
                }
                long rec = (long) CacheManager.getCache(MD5.string2MD5(url));
                if (rec < skip)
                    return skip;
                return rec;
            }
        };
        mVideoView.setProgressManager(progressManager);
        mVideoView.setRefreshActions(this::handleStallRefresh, () -> {
            if (stallRefreshInPlace) {
                stallRefreshInPlace = false;
                play(false);
                return;
            }
            cancelRecoveryTasks();
            stopParse();
            mVideoView.release();
            setTip("播放恢复失败，请手动刷新", false, true);
            mController.showPlaybackRecoveryActions();
        });
        mVideoView.setStablePlaybackAction(this::onPlaybackStable);
        mVideoView.addOnStateChangeListener(new xyz.doikki.videoplayer.player.BaseVideoView.SimpleOnStateChangeListener() {
            @Override
            public void onPlayStateChanged(int state) {
                if (state == MyVideoView.STATE_PLAYING) stallRefreshInPlace = false;
                if (state != MyVideoView.STATE_PLAYING || !systemRecovery.isRecovering()) return;
                if (mVideoView.getMediaPlayer() instanceof AndroidMediaPlayer
                        && ((AndroidMediaPlayer) mVideoView.getMediaPlayer()).hasStartedPlayback()) {
                    if (systemRecovery.remaining(android.os.SystemClock.elapsedRealtime()) == 0) {
                        mHandler.post(recoveryTimeout);
                        return;
                    }
                    systemRecovery.recovered();
                    mHandler.removeCallbacks(recoveryTimeout);
                }
            }
        });
        mController.setListener(new VodController.VodControlListener() {

            @Override
            public void showDanmuSetting() {
                DanmuSettingDialog dialog = new DanmuSettingDialog(PlayActivity.this, mDanmuView);
                dialog.show();
            }

            @Override
            public void playNext(boolean rmProgress) {
                if (videoSegmentationURL.size() > 0) {
                    for (int i = 0; i < videoSegmentationURL.size() - 1; i++) {
                        if (videoSegmentationURL.get(i).equals(videoURL)) {
                            mVideoView.setPlayFromZeroPositionOnce(true);
                            startPlayUrl(videoSegmentationURL.get(i + 1), new HashMap<>());//todo header
                            return;
                        }
                    }
                }
                String preProgressKey = progressKey;
                PlayActivity.this.playNext(rmProgress);
                if (rmProgress && preProgressKey != null)
                    CacheManager.delete(MD5.string2MD5(preProgressKey), 0);
            }

            @Override
            public void playPre() {
                if (videoSegmentationURL.size() > 0) {
                    for (int i = 1; i < videoSegmentationURL.size(); i++) {
                        if (videoSegmentationURL.get(i).equals(videoURL)) {
                            mVideoView.setPlayFromZeroPositionOnce(true);
                            startPlayUrl(videoSegmentationURL.get(i - 1), new HashMap<>());//todo header
                            return;
                        }
                    }
                }
                PlayActivity.this.playPrevious();
            }

            @Override
            public void changeParse(ParseBean pb) {
                autoRetryCount = 0;
                cancelRecoveryTasks();
                playbackSession++;
                systemRecovery.reset();
                triedRecoveryUrls.clear();
                recoveryUrl = null;
                recoveryHeaders = null;
                recoveryPosition = 0;
                addressReuseCount = 0;
                stallRefreshInPlace = false;
                if (systemPlayback && mVideoView != null) mVideoView.release();
                doParse(pb);
            }

            @Override
            public void updatePlayerCfg() {
                mVodInfo.playerCfg = mVodPlayerCfg.toString();
                EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_REFRESH, mVodPlayerCfg));
            }

            @Override
            public void replay(boolean replay) {
                if (mVideoView == null || (!replay && !mVideoView.beginManualRefresh())) return;
                autoRetryCount = 0;
                play(replay);
            }

            @Override
            public void errReplay() {
                errorWithRetry("视频播放出错", false, true);
            }

            @Override
            public void selectSubtitle() {
                try {
                    selectMySubtitle();
                } catch (Exception e) {
                    e.printStackTrace();
                }
            }

            @Override
            public void selectAudioTrack() {
                selectMyAudioTrack();
            }

            @Override
            public void openVideo() {
                openMyVideo();
            }

            @Override
            public void prepared() {
                initSubtitleView();
            }

        });
        mVideoView.setVideoController(mController);
        mVideoView.setmHandler(mHandler);
    }

    //设置字幕
    void setSubtitle(String path) {
        if (path != null && path.length() > 0) {
            // 设置字幕
            mController.mSubtitleView.setVisibility(View.GONE);
            mController.mSubtitleView.setSubtitlePath(path);
            mController.mSubtitleView.setVisibility(View.VISIBLE);
        }
    }

    void selectMySubtitle() throws Exception {
        SubtitleDialog subtitleDialog = new SubtitleDialog(PlayActivity.this);

        subtitleDialog.setSubtitleViewListener(new SubtitleDialog.SubtitleViewListener() {
            @Override
            public void setTextSize(int size) {
                mController.mSubtitleView.setTextSize(size);
            }

            @Override
            public void setSubtitleDelay(int milliseconds) {
                mController.mSubtitleView.setSubtitleDelay(milliseconds);
            }

            @Override
            public void selectInternalSubtitle() {
                selectMyInternalSubtitle();
            }

            @Override
            public void setTextStyle(int style) {
                setSubtitleViewTextStyle(style);
            }
        });
        subtitleDialog.setSearchSubtitleListener(new SubtitleDialog.SearchSubtitleListener() {
            @Override
            public void openSearchSubtitleDialog() {
                SearchSubtitleDialog searchSubtitleDialog = new SearchSubtitleDialog(PlayActivity.this);
                searchSubtitleDialog.setSubtitleLoader(new SearchSubtitleDialog.SubtitleLoader() {
                    @Override
                    public void loadSubtitle(SubtitleBean subtitle) {
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                String zimuUrl = subtitle.getUrl();
                                LOG.i("Remote SubtitleBean Url: " + zimuUrl);
                                setSubtitle(zimuUrl); //设置字幕
                                if (searchSubtitleDialog != null) {
                                    searchSubtitleDialog.dismiss();
                                }
                            }
                        });
                    }
                });
              /*  EventBus.getDefault().register(searchSubtitleDialog);
                searchSubtitleDialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
                	@Override
                    public void onDismiss(DialogInterface dialog) {
                        EventBus.getDefault().unregister(dialog);
                    }
                });*/
                if (mVodInfo.playFlag.contains("Ali") || mVodInfo.playFlag.contains("parse")) {
                    searchSubtitleDialog.setSearchWord(mVodInfo.playNote);
                } else {
                    searchSubtitleDialog.setSearchWord(mVodInfo.name);
                }
                searchSubtitleDialog.show();
            }
        });
        subtitleDialog.setLocalFileChooserListener(new SubtitleDialog.LocalFileChooserListener() {
            @Override
            public void openLocalFileChooserDialog() {
                new ChooserDialog(PlayActivity.this)
                        .withFilter(false, false, "srt", "ass", "scc", "stl", "ttml")
                        .withStartFile("/storage/emulated/0/Download")
                        .withChosenListener(new ChooserDialog.Result() {
                            @Override
                            public void onChoosePath(String path, File pathFile) {
                                LOG.i("Local SubtitleBean Path: " + path);
                                setSubtitle(path);//设置字幕
                            }
                        })
                        .build()
                        .show();
            }
        });
        subtitleDialog.show();
    }

    void setSubtitleViewTextStyle(int style) {
        SubtitleHelper.upTextStyle(mController.mSubtitleView,style);
    }

    void selectMyInternalSubtitle() {
        AbstractPlayer mediaPlayer = mVideoView.getMediaPlayer();
        TrackInfo trackInfo = null;

        if (mediaPlayer instanceof EXOmPlayer) {
            trackInfo = ((EXOmPlayer) mediaPlayer).getTrackInfo();
        }
        if (mediaPlayer instanceof IjkmPlayer) {
            trackInfo = ((IjkmPlayer) mediaPlayer).getTrackInfo();
        }

        if (trackInfo == null) {
            Toast.makeText(mContext, "没有内置字幕", Toast.LENGTH_SHORT).show();
            return;
        }

        List<TrackInfoBean> bean = trackInfo.getSubtitle();
        if (bean.size() < 1) {
            Toast.makeText(mContext, getString(R.string.vod_sub_na), Toast.LENGTH_SHORT).show();
            return;
        }
        SelectDialog<TrackInfoBean> dialog = new SelectDialog<>(PlayActivity.this);
        dialog.setTip(getString(R.string.vod_sub_sel));
        dialog.setAdapter(null, new SelectDialogAdapter.SelectDialogInterface<TrackInfoBean>() {
            @Override
            public void click(TrackInfoBean value, int pos) {
                mController.mSubtitleView.setVisibility(View.VISIBLE);
                try {
                    for (TrackInfoBean subtitle : bean) {
                        subtitle.selected = subtitle.trackId == value.trackId;
                    }
                    mediaPlayer.pause();
                    long progress = mediaPlayer.getCurrentPosition();//保存当前进度，ijk 切换轨道 会有快进几秒

                    if (mediaPlayer instanceof IjkmPlayer) {
                        mController.mSubtitleView.destroy();
                        mController.mSubtitleView.clearSubtitleCache();
                        mController.mSubtitleView.isInternal = true;
                        ((IjkmPlayer) mediaPlayer).setTrack(value.trackId);
                        new Handler().postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                mediaPlayer.seekTo(progress);
                                mediaPlayer.start();
                            }
                        }, 800);
                    }
                    if (mediaPlayer instanceof EXOmPlayer) {
                        mController.mSubtitleView.destroy();
                        mController.mSubtitleView.clearSubtitleCache();
                        mController.mSubtitleView.isInternal = true;
                        ((EXOmPlayer) mediaPlayer).selectExoTrack(value);
                        new Handler().postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                mediaPlayer.seekTo(progress);
                                mediaPlayer.start();
                                mController.startProgress();
                            }
                        }, 800);
                    }
                    dialog.dismiss();
                } catch (Exception e) {
                    LOG.e("切换内置字幕出错");
                }
            }

            @Override
            public String getDisplay(TrackInfoBean val) {
                return val.name + (StringUtils.isEmpty(val.language) ? "" : " " + val.language);
            }
        }, new DiffUtil.ItemCallback<TrackInfoBean>() {
            @Override
            public boolean areItemsTheSame(@NonNull @NotNull TrackInfoBean oldItem, @NonNull @NotNull TrackInfoBean newItem) {
                return oldItem.trackId == newItem.trackId;
            }

            @Override
            public boolean areContentsTheSame(@NonNull @NotNull TrackInfoBean oldItem, @NonNull @NotNull TrackInfoBean newItem) {
                return oldItem.trackId == newItem.trackId;
            }
        }, bean, trackInfo.getSubtitleSelected(false));
        dialog.show();
    }

    void selectMyAudioTrack() {
        AbstractPlayer mediaPlayer = mVideoView.getMediaPlayer();

        TrackInfo trackInfo = null;
        if (mediaPlayer instanceof IjkmPlayer) {
            trackInfo = ((IjkmPlayer) mediaPlayer).getTrackInfo();
        }
        if (mediaPlayer instanceof EXOmPlayer) {
            trackInfo = ((EXOmPlayer) mediaPlayer).getTrackInfo();
        }
        if (mediaPlayer instanceof AndroidMediaPlayer) {
            trackInfo = ((AndroidMediaPlayer) mediaPlayer).getTrackInfo();
        }

        if (trackInfo == null) {
            Toast.makeText(mContext, getString(R.string.vod_no_audio), Toast.LENGTH_SHORT).show();
            return;
        }

        List<TrackInfoBean> bean = trackInfo.getAudio();
        if (bean.size() < 1) {
            Toast.makeText(mContext, getString(R.string.vod_no_audio), Toast.LENGTH_SHORT).show();
            return;
        }
        SelectDialog<TrackInfoBean> dialog = new SelectDialog<>(PlayActivity.this);
        dialog.setTip(getString(R.string.vod_audio));
        dialog.setAdapter(null, new SelectDialogAdapter.SelectDialogInterface<TrackInfoBean>() {
            @Override
            public void click(TrackInfoBean value, int pos) {
                try {
                    for (TrackInfoBean audio : bean) {
                        audio.selected = audio.trackId == value.trackId;
                    }
                    mediaPlayer.pause();
                    long progress = mediaPlayer.getCurrentPosition();//保存当前进度，ijk 切换轨道 会有快进几秒
                    if (mediaPlayer instanceof IjkmPlayer) {
                        ((IjkmPlayer) mediaPlayer).setTrack(value.trackId);
                    }
                    if (mediaPlayer instanceof EXOmPlayer) {
                        ((EXOmPlayer) mediaPlayer).selectExoTrack(value);
                    }
                    if (mediaPlayer instanceof AndroidMediaPlayer) {
                        ((AndroidMediaPlayer) mediaPlayer).setTrack(value.trackId);
                    }
                    new Handler().postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            mediaPlayer.seekTo(progress);
                            mediaPlayer.start();
                            mController.startProgress();
                        }
                    }, 800);
                    dialog.dismiss();
                } catch (Exception e) {
                    LOG.e("切换音轨出错");
                }
            }

            @Override
            public String getDisplay(TrackInfoBean val) {
                String name = val.name.replace("AUDIO,", "");
                name = name.replace("N/A,", "");
                name = name.replace(" ", "");
                return name + (StringUtils.isEmpty(val.language) ? "" : " " + val.language);
            }
        }, new DiffUtil.ItemCallback<TrackInfoBean>() {
            @Override
            public boolean areItemsTheSame(@NonNull @NotNull TrackInfoBean oldItem, @NonNull @NotNull TrackInfoBean newItem) {
                return oldItem.trackId == newItem.trackId;
            }

            @Override
            public boolean areContentsTheSame(@NonNull @NotNull TrackInfoBean oldItem, @NonNull @NotNull TrackInfoBean newItem) {
                return oldItem.trackId == newItem.trackId;
            }
        }, bean, trackInfo.getAudioSelected(false));
        dialog.show();
    }

    void openMyVideo() {
        Intent i = new Intent();
        i.addCategory(Intent.CATEGORY_DEFAULT);
        i.setAction(Intent.ACTION_VIEW);
        if (videoURL == null) return;
        i.setDataAndType(Uri.parse(videoURL), "video/*");
        startActivity(Intent.createChooser(i, "Open Video with ..."));
    }

    void setTip(String msg, boolean loading, boolean err) {
        runOnUiThread(new Runnable() { //影魔 解决解析偶发闪退
            @Override
            public void run() {
                mPlayLoadTip.setText(msg);
                mPlayLoadTip.setVisibility(View.VISIBLE);
                mPlayLoading.setVisibility(loading ? View.VISIBLE : View.GONE);
                mPlayLoadErr.setVisibility(err ? View.VISIBLE : View.GONE);
            }
        });
    }

    void hideTip() {
        mPlayLoadTip.setVisibility(View.GONE);
        mPlayLoading.setVisibility(View.GONE);
        mPlayLoadErr.setVisibility(View.GONE);
    }

    void errorWithRetry(String err, boolean finish) {
        errorWithRetry(err, finish, false);
    }

    private void errorWithRetry(String err, boolean finish, boolean playbackError) {
        if (mVideoView == null || mVideoView.failRefresh()) return;
        AbstractPlayer activePlayer = mVideoView.getMediaPlayer();
        boolean recoverInSystem = playbackError && activePlayer != null
                ? activePlayer instanceof AndroidMediaPlayer : systemPlayback;
        if (recoverInSystem) {
            long attempt = playbackAttempt;
            mHandler.post(() -> {
                if (!isFinishing() && !isDestroyed() && playbackAttempt == attempt) recoverSystemPlayback(playbackError);
            });
            return;
        }
        if (playbackError && AdSkipCoordinator.shouldRestoreOriginal()) {
            startPlayUrl(AdSkipCoordinator.originUrl(), AdSkipCoordinator.originHeaders());
            return;
        }
        if (!autoRetry(playbackError)) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (finish) {
                        Toast.makeText(mContext, err, Toast.LENGTH_SHORT).show();
                        finish();
                    } else {
                        setTip(err, false, true);
                    }
                }
            });
        }
    }

    private boolean yxdm(String url, Map<String, String> headers) {
        if (url.startsWith("https://www.ziyuantt.com/") && url.endsWith(".mp4")) {
            int st = url.indexOf("&url=");
            if (st > 1) {
                String[] urls = url.substring(st + 5).split("\\|");
                if (urls.length < 2) return false;
                stopLoadWebView(false);
                videoSegmentationURL.clear();
                videoSegmentationURL.addAll(Arrays.asList(urls));
                HashMap<String, String> hm = new HashMap<>();
                if (headers != null && headers.keySet().size() > 0) {
                    for (String k : headers.keySet()) {
                        hm.put(k, " " + headers.get(k));
                    }
                }
                loadFoundVideoUrls.add(urls[0]);
                loadFoundVideoUrlsHeader.put(videoSegmentationURL.get(0), hm);
                startPlayUrl(videoSegmentationURL.get(0), hm);
                return true;
            }
        }
        return false;
    }

    void playUrl(String url, HashMap<String, String> headers) {
        startPlayUrl(url, headers);
    }

    void startPlayUrl(String url, HashMap<String, String> headers) {
        startPlayUrl(url, headers, playbackAttempt);
    }

    private void startPlayUrl(String url, HashMap<String, String> headers, long attempt) {
        final String finalUrl = url;
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (isFinishing() || isDestroyed() || playbackAttempt != attempt || systemRecovery.isStopped()
                        || systemRecovery.isScheduled()) return;
                if (systemRecovery.isRecovering() && (systemRecovery.remaining(android.os.SystemClock.elapsedRealtime()) == 0
                        || finalUrl == null || finalUrl.startsWith("data:application/dash+xml;base64,")
                        || finalUrl.contains(".mpd") || finalUrl.contains("type=mpd"))) {
                    stopSystemRecovery();
                    return;
                }
                if (systemPlayback && finalUrl != null) playbackAttempt++;
                stopParse();
                if (mVideoView != null) {
                    mVideoView.release();
                    if (finalUrl != null) {
                        String url = finalUrl;
                        videoURL = url;
                        try {
                            int playerType = mVodPlayerCfg.getInt("pl");
                            // takagen99: Check for External Player
                            extPlay = false;
                            if (playerType >= 10) {
                                VodInfo.VodSeries vs = mVodInfo.seriesMap.get(mVodInfo.playFlag).get(mVodInfo.playIndex);
                                String playTitle = mVodInfo.name + " : " + vs.name;
                                setTip("调用外部播放器" + PlayerHelper.getPlayerName(playerType) + "进行播放", true, false);
                                boolean callResult = false;
                                switch (playerType) {
                                    case 10: {
                                        extPlay = true;
                                        callResult = MXPlayer.run(PlayActivity.this, url, playTitle, playSubtitle, headers);
                                        break;
                                    }
                                    case 11: {
                                        extPlay = true;
                                        callResult = ReexPlayer.run(PlayActivity.this, url, playTitle, playSubtitle, headers);
                                        break;
                                    }
                                    case 12: {
                                        extPlay = true;
                                        callResult = Kodi.run(PlayActivity.this, url, playTitle, playSubtitle, headers);
                                        break;
                                    }
                                }
                                setTip("调用外部播放器" + PlayerHelper.getPlayerName(playerType) + (callResult ? "成功" : "失败"), callResult, !callResult);
                                return;
                            }
                        } catch (JSONException e) {
                            e.printStackTrace();
                        }
                        boolean dash = url.startsWith("data:application/dash+xml;base64,")
                                || url.contains(".mpd") || url.contains("type=mpd");
                        systemPlayback = !dash && mVodPlayerCfg.optInt("pl", Hawk.get(HawkConfig.PLAY_TYPE, 0)) == 0;
                        if (systemPlayback) {
                            triedRecoveryUrls.add(url);
                        }
                        if (!dash) {
                            recoveryUrl = url;
                            recoveryHeaders = headers == null ? null : new HashMap<>(headers);
                        }
                        hideTip();
                        if (url.startsWith("data:application/dash+xml;base64,")) {
                            AdSkipCoordinator.cancel();
                            PlayerHelper.updateCfg(mVideoView, mVodPlayerCfg, 2);
                            App.getInstance().setDashData(url.split("base64,")[1]);
                            url = ControlManager.get().getAddress(true) + "dash/proxy.mpd";
                        } else if (url.contains(".mpd") || url.contains("type=mpd")) {
                            AdSkipCoordinator.cancel();
                            PlayerHelper.updateCfg(mVideoView, mVodPlayerCfg, 2);
                        } else {
                            PlayerHelper.updateCfg(mVideoView, mVodPlayerCfg);
                            int activePlayerType = mVodPlayerCfg.optInt("pl", Hawk.get(HawkConfig.PLAY_TYPE, 2));
                            if (AdSkipCoordinator.isRestoring()) {
                                AdSkipCoordinator.finishRestore();
                            } else {
                                AdSkipCoordinator.begin(url, headers, activePlayerType);
                            }
                            url = BufferProxy.wrap(url, headers, activePlayerType);
                        }
                        if (systemPlayback) recoveryProxyUrl = url;
                        mVideoView.setProgressKey(progressKey);
                        boolean recovering = systemPlayback && systemRecovery.isRecovering();
                        mVideoView.configureVodPlayback(systemPlayback ? Hawk.get(HawkConfig.PLAY_BUFFER_THREADS, 4) : 0,
                                recovering ? systemRecovery.remaining(android.os.SystemClock.elapsedRealtime()) : -1,
                                recovering && recoveryPosition > 0 ? recoveryPosition : null);
                        if (headers != null) {
                            mVideoView.setUrl(url, headers);
                        } else {
                            mVideoView.setUrl(url);
                        }
                        if (PlaybackLog.isEnabled()) {
                            PlaybackLog.info("tMs=" + android.os.SystemClock.elapsedRealtime()
                                    + " view=" + System.identityHashCode(mVideoView) + " session=" + playbackSession
                                    + " attempt=" + playbackAttempt + " event=start_play");
                        }
                        mVideoView.start();
                        mController.resetSpeed();
                    }
                }
            }
        });
    }

    private void initSubtitleView() {
        AbstractPlayer mediaPlayer = mVideoView.getMediaPlayer();
        TrackInfo trackInfo = null;
        if (mVideoView.getMediaPlayer() instanceof IjkmPlayer) {
            trackInfo = ((IjkmPlayer) (mVideoView.getMediaPlayer())).getTrackInfo();
            if (trackInfo != null && trackInfo.getSubtitle().size() > 0) {
                mController.mSubtitleView.hasInternal = true;
            }
            ((IjkmPlayer) (mVideoView.getMediaPlayer())).setOnTimedTextListener(new IMediaPlayer.OnTimedTextListener() {
                @Override
                public void onTimedText(IMediaPlayer mp, IjkTimedText text) {
                    if (mController.mSubtitleView.isInternal) {
                        Subtitle subtitle = new Subtitle();
                        subtitle.content = text.getText();
                        mController.mSubtitleView.onSubtitleChanged(subtitle);
                    }
                }
            });
        }

        if (mVideoView.getMediaPlayer() instanceof EXOmPlayer) {
            trackInfo = ((EXOmPlayer) (mVideoView.getMediaPlayer())).getTrackInfo();
            if (trackInfo != null && trackInfo.getSubtitle().size() > 0) {
                mController.mSubtitleView.hasInternal = true;
            }
            ((EXOmPlayer) (mVideoView.getMediaPlayer())).setOnTimedTextListener(new Player.Listener() {
                @Override
                public void onCues(@NonNull List<Cue> cues) {
                    if (cues.size() > 0) {
                        CharSequence ss = cues.get(0).text;
                        if (ss != null && mController.mSubtitleView.isInternal) {
                            Subtitle subtitle = new Subtitle();
                            subtitle.content = ss.toString();
                            mController.mSubtitleView.onSubtitleChanged(subtitle);
                        }
                    }else {
                        Subtitle subtitle = new Subtitle();
                        subtitle.content = "";
                        mController.mSubtitleView.onSubtitleChanged(subtitle);
                    }
                }
            });
        }

        mController.mSubtitleView.bindToMediaPlayer(mVideoView.getMediaPlayer());
        mController.mSubtitleView.setPlaySubtitleCacheKey(subtitleCacheKey);
        String subtitlePathCache = (String) CacheManager.getCache(MD5.string2MD5(subtitleCacheKey));
        if (subtitlePathCache != null && !subtitlePathCache.isEmpty()) {
            mController.mSubtitleView.setSubtitlePath(subtitlePathCache);
        } else {
            if (playSubtitle != null && playSubtitle.length() > 0) {
                mController.mSubtitleView.setSubtitlePath(playSubtitle);
            } else {
                if (mController.mSubtitleView.hasInternal) {
                    mController.mSubtitleView.isInternal = true;
                    if (mediaPlayer instanceof IjkmPlayer) {
                        if (trackInfo != null && trackInfo.getSubtitle().size() > 0) {
                            List<TrackInfoBean> subtitleTrackList = trackInfo.getSubtitle();
                            int selectedIndex = trackInfo.getSubtitleSelected(true);
                            boolean hasCh = false;
                            for (TrackInfoBean subtitleTrackInfoBean : subtitleTrackList) {
                                String lowerLang = subtitleTrackInfoBean.language.toLowerCase();
                                if (lowerLang.startsWith("zh") || lowerLang.startsWith("ch")) {
                                    hasCh = true;
                                    if (selectedIndex != subtitleTrackInfoBean.trackId) {
                                        ((IjkmPlayer) (mVideoView.getMediaPlayer())).setTrack(subtitleTrackInfoBean.trackId);
                                        break;
                                    }
                                }
                            }
                            if (!hasCh)
                                ((IjkmPlayer) (mVideoView.getMediaPlayer())).setTrack(subtitleTrackList.get(0).trackId);
                        }
                    }
                }
            }
        }
    }

    private void initViewModel() {
        sourceViewModel = new ViewModelProvider(this).get(SourceViewModel.class);
        sourceViewModel.playResult.observeForever(mObserverPlayResult);
    }

    private final Observer<SourceViewModel.PlayResult> mObserverPlayResult = new Observer<SourceViewModel.PlayResult>() {
        @Override
        public void onChanged(SourceViewModel.PlayResult result) {
            if (result == null || result.sessionId != playbackSession || result.attemptId != playbackAttempt) return;
            JSONObject info = result.info;
            if (info != null) {
                try {
                    progressKey = info.optString("proKey", null);
                    boolean parse = info.optString("parse", "1").equals("1");
                    boolean jx = info.optString("jx", "0").equals("1");
                    playSubtitle = info.optString("subt", /*"https://dash.akamaized.net/akamai/test/caption_test/ElephantsDream/ElephantsDream_en.vtt"*/"");
                    if (playSubtitle.isEmpty() && info.has("subs")) {
                        try {
                            JSONObject obj = info.getJSONArray("subs").optJSONObject(0);
                            String url = obj.optString("url", "");
                            if (!TextUtils.isEmpty(url) && !FileUtils.hasExtension(url)) {
                                String format = obj.optString("format", "");
                                String name = obj.optString("name", "字幕");
                                String ext = ".srt";
                                switch (format) {
                                    case "text/x-ssa":
                                        ext = ".ass";
                                        break;
                                    case "text/vtt":
                                        ext = ".vtt";
                                        break;
                                    case "application/x-subrip":
                                        ext = ".srt";
                                        break;
                                    case "text/lrc":
                                        ext = ".lrc";
                                        break;
                                }
                                String filename = name + (name.toLowerCase().endsWith(ext) ? "" : ext);
                                url += "#" + URLEncoder.encode(filename);
                            }
                            playSubtitle = url;
                        } catch (Throwable th) {
                        }
                    }
                    subtitleCacheKey = info.optString("subtKey", null);
                    String playUrl = info.optString("playUrl", "");
                    String msg = info.optString("msg", "");
                    if (!msg.isEmpty()) {
                        Toast.makeText(PlayActivity.this, msg, Toast.LENGTH_SHORT).show();
                    }
                    String flag = info.optString("flag");
                    String url = info.getString("url");
                    String danmaku = info.optString("danmaku");
                    HashMap<String, String> headers = null;
                    webUserAgent = null;
                    webHeaderMap = null;
                    if (info.has("header")) {
                        try {
                            JSONObject hds = new JSONObject(info.getString("header"));
                            Iterator<String> keys = hds.keys();
                            while (keys.hasNext()) {
                                String key = keys.next();
                                if (headers == null) {
                                    headers = new HashMap<>();
                                }
                                headers.put(key, hds.getString(key));
                                if (key.equalsIgnoreCase("user-agent")) {
                                    webUserAgent = hds.getString(key).trim();
                                } else if (key.equalsIgnoreCase("cookie")) {
                                    for (String split : hds.getString(key).split(";"))
                                        CookieManager.getInstance().setCookie(url, split.trim());
                                }
                            }
                            webHeaderMap = headers;
                        } catch (Throwable th) {

                        }
                    }
                    if (parse || jx) {
                        boolean userJxList = (playUrl.isEmpty() && ApiConfig.get().getVipParseFlags().contains(flag)) || jx;
                        initParse(flag, userJxList, playUrl, url);
                    } else {
                        mController.showParse(false);
                        playUrl(playUrl + url, headers);
                    }
                    checkDanmu(danmaku);
                } catch (Throwable th) {
                    errorWithRetry("获取播放信息错误", true);
                }
            } else {
                errorWithRetry("获取播放信息错误", true);
            }
        }
    };

    private void checkDanmu(String danmu) {
        danmuText = danmu;
        mDanmuView.release();
        mDanmuView.setVisibility(TextUtils.isEmpty(danmuText) || !HawkUtils.getDanmuOpen() ? View.GONE : View.VISIBLE);
        if (TextUtils.isEmpty(danmuText)
                || !HawkUtils.getDanmuOpen()
                || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode())) return;
        if (!danmuText.isEmpty()) {
            mController.setHasDanmu(true);
            setDanmuViewSettings(true);
        }
    }

    private void initData() {
        Intent intent = getIntent();
        if (intent != null && intent.getExtras() != null) {
            Bundle bundle = intent.getExtras();
            mVodInfo = (VodInfo) bundle.getSerializable("VodInfo");
            sourceKey = bundle.getString("sourceKey");
            sourceBean = ApiConfig.get().getSource(sourceKey);
            initPlayerCfg();
            play(false);
        }
    }

    void initPlayerCfg() {
        try {
            mVodPlayerCfg = new JSONObject(mVodInfo.playerCfg);
        } catch (Throwable th) {
            mVodPlayerCfg = new JSONObject();
        }
        try {
            if (!mVodPlayerCfg.has("pl")) {
                int playType = Hawk.get(HawkConfig.PLAY_TYPE, 1);
                boolean configurationFile = HawkUtils.getVodPlayerPreferredConfigurationFile();
                int playerType = sourceBean.getPlayerType();
                if (configurationFile && playerType != -1) {
                    playType = playerType;
                }
                mVodPlayerCfg.put("pl", playType);
            } else {
                //如果手动修改过那么该处的默认值不生效
//                boolean configurationFile = HawkUtils.getVodPlayerPreferredConfigurationFile();
//                if (!configurationFile) {
//                    int playType = Hawk.get(HawkConfig.PLAY_TYPE, 0);
//                    mVodPlayerCfg.put("pl", playType);
//                }
            }

            if (!mVodPlayerCfg.has("pr")) {
                mVodPlayerCfg.put("pr", Hawk.get(HawkConfig.PLAY_RENDER, 0));
            }
            if (!mVodPlayerCfg.has("ijk")) {
                mVodPlayerCfg.put("ijk", Hawk.get(HawkConfig.IJK_CODEC, ""));
            }
            if (!mVodPlayerCfg.has("sc")) {
                mVodPlayerCfg.put("sc", Hawk.get(HawkConfig.PLAY_SCALE, 0));
            }
            if (!mVodPlayerCfg.has("sp")) {
                mVodPlayerCfg.put("sp", 1.0f);
            }
            if (!mVodPlayerCfg.has("st")) {
                mVodPlayerCfg.put("st", 0);
            }
            if (!mVodPlayerCfg.has("et")) {
                mVodPlayerCfg.put("et", 0);
            }
        } catch (Throwable th) {

        }
        mController.setPlayerConfig(mVodPlayerCfg);
    }

    void initPlayerDrive() {
        try {
            if (!mVodPlayerCfg.has("pl")) {
                mVodPlayerCfg.put("pl", Hawk.get(HawkConfig.PLAY_TYPE, 1));
            }
            if (!mVodPlayerCfg.has("pr")) {
                mVodPlayerCfg.put("pr", Hawk.get(HawkConfig.PLAY_RENDER, 0));
            }
            if (!mVodPlayerCfg.has("ijk")) {
                mVodPlayerCfg.put("ijk", Hawk.get(HawkConfig.IJK_CODEC, ""));
            }
            if (!mVodPlayerCfg.has("sc")) {
                mVodPlayerCfg.put("sc", Hawk.get(HawkConfig.PLAY_SCALE, 0));
            }
            if (!mVodPlayerCfg.has("sp")) {
                mVodPlayerCfg.put("sp", 1.0f);
            }
            if (!mVodPlayerCfg.has("st")) {
                mVodPlayerCfg.put("st", 0);
            }
            if (!mVodPlayerCfg.has("et")) {
                mVodPlayerCfg.put("et", 0);
            }
        } catch (Throwable th) {

        }
        mController.setPlayerConfig(mVodPlayerCfg);
    }

    // takagen99 : Add check for external players not enter PIP    
    private boolean extPlay = false;

    @Override
    public void onUserLeaveHint() {
        if (supportsPiPMode() && !extPlay && Hawk.get(HawkConfig.BACKGROUND_PLAY_TYPE, 0) == 2) {
            // Calculate Video Resolution
            int vWidth = mVideoView.getVideoSize()[0];
            int vHeight = mVideoView.getVideoSize()[1];
            Rational ratio = null;
            if (vWidth != 0) {
                if ((((double) vWidth) / ((double) vHeight)) > 2.39) {
                    vHeight = (int) (((double) vWidth) / 2.35);
                }
                ratio = new Rational(vWidth, vHeight);
            } else {
                ratio = new Rational(16, 9);
            }

            List<android.app.RemoteAction> actions = new ArrayList<>();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                actions.add(generateRemoteAction(android.R.drawable.ic_media_previous, BROADCAST_ACTION_PREV, "Prev", "Play Previous"));
                actions.add(generateRemoteAction(android.R.drawable.ic_media_play, BROADCAST_ACTION_PLAYPAUSE, "Play/Pause", "Play or Pause"));
                actions.add(generateRemoteAction(android.R.drawable.ic_media_next, BROADCAST_ACTION_NEXT, "Next", "Play Next"));
            }
            PictureInPictureParams params = new PictureInPictureParams.Builder()
                    .setAspectRatio(ratio)
                    .setActions(actions).build();
            enterPictureInPictureMode(params);

            mController.hideBottom();
            mVideoView.postDelayed(() -> {
                if (!mVideoView.isPlaying()) {
                    mController.togglePlay();
                }
            }, 400);
        }
        super.onUserLeaveHint();
    }

    @Override
    public void onBackPressed() {
        if (mController.onBackPressed()) {
            return;
        }
        super.onBackPressed();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event != null) {
            if (mController.onKeyEvent(event)) {
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    // takagen99 : Use onStopCalled to track close activity
    private boolean onStopCalled;

    @Override
    protected void onResume() {
        super.onResume();
        if (mVideoView != null) {
            onStopCalled = false;
            mVideoView.resume();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        onStopCalled = true;
    }

    // takagen99
    @Override
    protected void onPause() {
        super.onPause();
        if (mVideoView != null) {
            mVideoView.pause();
        }
    }

    @RequiresApi(api = Build.VERSION_CODES.O)
    private android.app.RemoteAction generateRemoteAction(int iconResId, int actionCode, String title, String desc) {
        final PendingIntent intent = PendingIntent.getBroadcast(
                        PlayActivity.this,
                        actionCode,
                        new Intent(BROADCAST_ACTION).putExtra("action", actionCode),
                        0);
        final Icon icon = Icon.createWithResource(PlayActivity.this, iconResId);
        return (new android.app.RemoteAction(icon, title, desc, intent));
    }

    // takagen99 : PIP fix to close video when close window
    @Override
    public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode);
        if (supportsPiPMode() && isInPictureInPictureMode) {
            pipActionReceiver = new BroadcastReceiver() {

                @Override
                public void onReceive(Context context, Intent intent) {
                    if (intent == null || !intent.getAction().equals(BROADCAST_ACTION) || mController == null) {
                        return;
                    }

                    int currentStatus = intent.getIntExtra("action", 1);
                    if (currentStatus == BROADCAST_ACTION_PREV) {
                        playPrevious();
                    } else if (currentStatus == BROADCAST_ACTION_PLAYPAUSE) {
                        mController.togglePlay();
                    } else if (currentStatus == BROADCAST_ACTION_NEXT) {
                        playNext(false);
                    }
                }
            };
            registerReceiver(pipActionReceiver, new IntentFilter(BROADCAST_ACTION));

        } else {
            // Closed playback
            if (onStopCalled) {
                mVideoView.release();
            }
            unregisterReceiver(pipActionReceiver);
            pipActionReceiver = null;
        }
    }

    @Override
    protected void onDestroy() {
        cancelRecoveryTasks();
        super.onDestroy();
        EventBus.getDefault().unregister(this);
        if(executorService!=null){
            executorService.shutdownNow();
            executorService = null;
        }
        //手动注销
        sourceViewModel.playResult.removeObserver(mObserverPlayResult);
        if (mVideoView != null) {
            mVideoView.release();
            mVideoView.clearResumePoint();
            mVideoView = null;
        }
        stopLoadWebView(true);
        stopParse();
        BufferProxy.release();
        AdSkipCoordinator.cancel();
        Thunder.stop(false); // 停止磁力下载
        Jianpian.finish();//停止p2p下载
        App.getInstance().setDashData(null);
    }

    private VodInfo mVodInfo;
    private JSONObject mVodPlayerCfg;
    private String sourceKey;
    private SourceBean sourceBean;

    public void playNext(boolean inProgress) {
        boolean hasNext = true;
        if (mVodInfo == null || mVodInfo.seriesMap.get(mVodInfo.playFlag) == null) {
            hasNext = false;
        } else {
            hasNext = mVodInfo.getplayIndex() + 1 < mVodInfo.seriesMap.get(mVodInfo.playFlag).size();
        }
        if (!hasNext) {
            if (mVodInfo.reverseSort) {
                Toast.makeText(this, "已经是第一集了", Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, "已经是最后一集了", Toast.LENGTH_SHORT).show();
            }
            if (inProgress) {
                this.finish();
            }
            return;
        }
        mVodInfo.playIndex++;
        mVodInfo.playGroup += mVodInfo.playIndex / mVodInfo.playGroupCount;
        mVodInfo.playIndex = mVodInfo.playIndex % mVodInfo.playGroupCount;
        play(false);
    }

    public void playPrevious() {
        boolean hasPre = true;
        if (mVodInfo == null || mVodInfo.seriesMap.get(mVodInfo.playFlag) == null) {
            hasPre = false;
        } else {
            hasPre = mVodInfo.getplayIndex() - 1 >= 0;
        }
        if (!hasPre) {
            if (mVodInfo.reverseSort) {
                Toast.makeText(this, "已经是最后一集了", Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, "已经是第一集了", Toast.LENGTH_SHORT).show();
            }
            return;
        }
        if (mVodInfo.playIndex == 0) {
            mVodInfo.playGroup--;
            mVodInfo.playIndex = mVodInfo.playGroupCount - 1;
        } else {
            mVodInfo.playIndex--;
        }
        play(false);
    }

    private final SystemPlaybackRecovery systemRecovery = new SystemPlaybackRecovery();
    private long playbackSession;
    private volatile long playbackAttempt;
    private boolean systemPlayback;
    private String recoveryUrl;
    private String recoveryProxyUrl;
    private final java.util.Set<String> triedRecoveryUrls = new java.util.HashSet<>();
    private HashMap<String, String> recoveryHeaders;
    private long recoveryPosition;
    private Runnable recoveryRetry;
    private final Runnable recoveryTimeout = this::stopSystemRecovery;
    private static final int MAX_ADDRESS_REUSE = 3;
    private boolean stallRefreshInPlace;
    private int addressReuseCount;

    private void handleStallRefresh() {
        if (mVideoView == null) return;
        if (recoveryUrl != null && !stallRefreshInPlace) {
            stallRefreshInPlace = true;
            if (PlaybackLog.isEnabled()) {
                PlaybackLog.info("tMs=" + android.os.SystemClock.elapsedRealtime()
                        + " view=" + System.identityHashCode(mVideoView) + " session=" + playbackSession
                        + " event=stall_refresh_inplace");
            }
            startPlayUrl(recoveryUrl, recoveryHeaders);
            return;
        }
        stallRefreshInPlace = false;
        play(false);
    }

    private void onPlaybackStable() {
        systemRecovery.resetAttempts();
        addressReuseCount = 0;
        if (mVideoView != null && mVideoView.getMediaPlayer() instanceof ExoMediaPlayer) {
            ((ExoMediaPlayer) mVideoView.getMediaPlayer()).resetRetryBudget();
        }
    }

    private void cancelRecoveryTasks() {
        playbackAttempt++;
        BufferProxy.releasePlaybackUrl(recoveryProxyUrl);
        recoveryProxyUrl = null;
        if (sourceViewModel != null) sourceViewModel.cancelPlay();
        if (mHandler == null) return;
        if (systemPlayback) stopLoadWebView(true);
        mHandler.removeMessages(300);
        mHandler.removeCallbacks(recoveryTimeout);
        if (recoveryRetry != null) {
            mHandler.removeCallbacks(recoveryRetry);
            recoveryRetry = null;
        }
    }

    private void stopSystemRecovery() {
        cancelRecoveryTasks();
        stallRefreshInPlace = false;
        systemRecovery.stop();
        stopParse();
        initParseLoadFound();
        if (mVideoView != null) mVideoView.release();
        if (PlaybackLog.isEnabled()) {
            PlaybackLog.info("tMs=" + android.os.SystemClock.elapsedRealtime()
                    + " view=" + System.identityHashCode(mVideoView) + " session=" + playbackSession
                    + " event=system_recovery_stop attempts=" + systemRecovery.attempts());
        }
        setTip(getString(R.string.system_recovery_failed, systemRecovery.attempts()), false, true);
        mController.showPlaybackRecoveryActions();
    }

    private void recoverSystemPlayback(boolean playbackError) {
        if (systemRecovery.isStopped() || systemRecovery.isScheduled()) return;
        AbstractPlayer player = mVideoView == null ? null : mVideoView.getMediaPlayer();
        AndroidMediaPlayer systemPlayer = player instanceof AndroidMediaPlayer ? (AndroidMediaPlayer) player : null;
        boolean reuseAddress = playbackError && systemPlayer != null && systemPlayer.isTransientReadError()
                && recoveryUrl != null && addressReuseCount < MAX_ADDRESS_REUSE;
        if (systemPlayer != null && systemPlayer.hasStartedPlayback()) {
            recoveryPosition = mVideoView.getLastKnownPosition();
        }
        if (playbackError && systemPlayer != null && systemPlayer.isUnsupportedMedia()) {
            stopSystemRecovery();
            return;
        }
        long now = android.os.SystemClock.elapsedRealtime();
        long delay = systemRecovery.schedule(now);
        if (delay < 0) {
            stopSystemRecovery();
            return;
        }
        if (reuseAddress) addressReuseCount++;
        if (PlaybackLog.isEnabled()) {
            PlaybackLog.info("tMs=" + now + " view=" + System.identityHashCode(mVideoView) + " session=" + playbackSession
                    + " event=system_recovery_schedule delayMs=" + delay + " reuseAddress=" + reuseAddress
                    + " attempt=" + systemRecovery.attempts());
        }
        cancelRecoveryTasks();
        stopParse();
        mVideoView.release();
        mHandler.postDelayed(recoveryTimeout, systemRecovery.remaining(android.os.SystemClock.elapsedRealtime()));
        setTip(getString(R.string.system_recovery_retrying), true, false);
        recoveryRetry = () -> {
            recoveryRetry = null;
            if (!systemRecovery.begin(android.os.SystemClock.elapsedRealtime())) {
                stopSystemRecovery();
                return;
            }
            if (reuseAddress) {
                startPlayUrl(recoveryUrl, recoveryHeaders);
                return;
            }
            String candidate;
            while ((candidate = loadFoundVideoUrls.poll()) != null) {
                if (!candidate.isEmpty() && !triedRecoveryUrls.contains(candidate)) {
                    startPlayUrl(candidate, loadFoundVideoUrlsHeader.get(candidate));
                    return;
                }
            }
            play(false, true);
        };
        mHandler.postDelayed(recoveryRetry, delay);
    }

    private int autoRetryCount;
    private List<String> retryEpisode;

    boolean autoRetry(boolean playbackError) {
        boolean hasCandidate = loadFoundVideoUrls != null && !loadFoundVideoUrls.isEmpty();
        if (!hasCandidate && autoRetryCount >= 1) {
            return false;
        }
        if (playbackError) {
            switchPlayer();
        }
        if (hasCandidate) {
            autoRetryFromLoadFoundVideoUrls();
        } else {
            autoRetryCount++;
            play(false);
        }
        return true;
    }

    void switchPlayer() {
        try {
            int previousPlayerType = mVodPlayerCfg.getInt("pl");
            int playerType = previousPlayerType == 1 ? 2 : 1;
            mVodPlayerCfg.put("pl", playerType);
            if (PlaybackLog.isEnabled()) {
                int playerId = mVideoView == null ? 0 : System.identityHashCode(mVideoView.getMediaPlayer());
                PlaybackLog.info("PlayerFallbackConfig player=" + playerId
                        + " from=" + previousPlayerType + " to=" + playerType + " retryCount=" + autoRetryCount);
            }
            mController.setPlayerConfig(mVodPlayerCfg);
            mVodInfo.playerCfg = mVodPlayerCfg.toString();
            EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_REFRESH, mVodPlayerCfg));
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    void autoRetryFromLoadFoundVideoUrls() {
        String videoUrl = loadFoundVideoUrls.poll();
        HashMap<String, String> header = loadFoundVideoUrlsHeader.get(videoUrl);
        playUrl(videoUrl, header);
    }

    void initParseLoadFound() {
        loadFoundCount.set(0);
        loadFoundVideoUrls = new LinkedList<String>();
        loadFoundVideoUrlsHeader = new HashMap<String, HashMap<String, String>>();
    }

    public void play(boolean reset) {
        play(reset, false);
    }

    private void play(boolean reset, boolean automaticRecovery) {
        if (mVodInfo == null) return;
        if (PlaybackLog.isEnabled()) {
            PlaybackLog.info("tMs=" + android.os.SystemClock.elapsedRealtime()
                    + " view=" + System.identityHashCode(mVideoView) + " session=" + playbackSession
                    + " attempt=" + playbackAttempt + " event=request_play reset=" + reset
                    + " systemRecovery=" + automaticRecovery);
        }
        if (!automaticRecovery) {
            cancelRecoveryTasks();
            playbackSession++;
            systemRecovery.reset();
            triedRecoveryUrls.clear();
            recoveryUrl = null;
            recoveryHeaders = null;
            recoveryPosition = 0;
            addressReuseCount = 0;
            stallRefreshInPlace = false;
            systemPlayback = mVodPlayerCfg.optInt("pl", Hawk.get(HawkConfig.PLAY_TYPE, 0)) == 0;
        }
        List<String> episode = Arrays.asList(mVodInfo.sourceKey, mVodInfo.id, mVodInfo.playFlag,
                String.valueOf(mVodInfo.getplayIndex()));
        boolean episodeChanged = !episode.equals(retryEpisode);
        if (episodeChanged) {
            retryEpisode = episode;
            autoRetryCount = 0;
        }
        AdSkipCoordinator.cancel();
        VodInfo.VodSeries vs = mVodInfo.seriesMap.get(mVodInfo.playFlag).get(mVodInfo.getplayIndex());
        EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_REFRESH, mVodInfo.getplayIndex()));
        EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_REFRESH_NOTIFY, mVodInfo.name + "&&" + vs.name));
        String playTitleInfo = mVodInfo.name + " : " + vs.name;
        setTip("正在获取播放信息", true, false);
        mController.setTitle(playTitleInfo);
        RemoteServer.vodName = mVodInfo.name;
        RemoteServer.artist = vs.name;

        stopParse();
        initParseLoadFound();
        if (mVideoView != null) {
            mVideoView.release();
            if (episodeChanged) mVideoView.clearResumePoint();
        }
        subtitleCacheKey = mVodInfo.sourceKey + "-" + mVodInfo.id + "-" + mVodInfo.playFlag + "-" + mVodInfo.getplayIndex() + "-" + vs.name + "-subt";
        boolean drive = vs.url.startsWith("tvbox-drive://");
        progressKey = drive ? vs.url.substring("tvbox-drive://".length())
                : mVodInfo.sourceKey + mVodInfo.id + mVodInfo.playFlag + mVodInfo.getplayIndex();
        if (reset) {
            if (mVideoView != null) mVideoView.clearResumePoint();
            CacheManager.delete(MD5.string2MD5(progressKey), 0);
            CacheManager.delete(MD5.string2MD5(subtitleCacheKey), "");
        }
        if (drive) {
            // takagen99: Quick Fix for Media Options in Drive playback
            initPlayerDrive();
            mController.showParse(false);
            HashMap<String, String> headers = null;
            if (mVodInfo.playerCfg != null && mVodInfo.playerCfg.length() > 0) {
                JsonObject playerConfig = JsonParser.parseString(mVodInfo.playerCfg).getAsJsonObject();
                if (playerConfig.has("headers")) {
                    headers = new HashMap<>();
                    for (JsonElement headerEl : playerConfig.getAsJsonArray("headers")) {
                        JsonObject headerJson = headerEl.getAsJsonObject();
                        headers.put(headerJson.get("name").getAsString(), headerJson.get("value").getAsString());
                    }
                }
            }
            playUrl(vs.url.replace("tvbox-drive://", ""), headers);
            return;
        }
        if(Jianpian.isJpUrl(vs.url)){//荐片地址特殊判断
            String jp_url= vs.url;
            mController.showParse(false);
            if(vs.url.startsWith("tvbox-xg:")){
                playUrl(Jianpian.JPUrlDec(jp_url.substring(9)), null);
            }else {
                playUrl(Jianpian.JPUrlDec(jp_url), null);
            }
            return;
        }
        if (Thunder.play(vs.url, new Thunder.ThunderCallback() {
            @Override
            public void status(int code, String info) {
                if (code < 0) {
                    setTip(info, false, true);
                } else {
                    setTip(info, true, false);
                }
            }

            @Override
            public void list(Map<Integer, String> urlMap) {
            }

            private final long attempt = playbackAttempt;

            @Override
            public void play(String url) {
                startPlayUrl(url, null, attempt);
            }
        })) {
            mController.showParse(false);
            return;
        }
        sourceViewModel.getPlay(sourceKey, mVodInfo.playFlag, progressKey, vs.url, subtitleCacheKey,
                playbackSession, playbackAttempt);
    }

    private String playSubtitle;
    private String subtitleCacheKey;
    private String progressKey;
    private String parseFlag;
    private String webUrl;
    private String webUserAgent;
    private Map<String, String> webHeaderMap;

    private void initParse(String flag, boolean useParse, String playUrl, final String url) {
        parseFlag = flag;
        webUrl = url;
        ParseBean parseBean = null;
        mController.showParse(useParse);
        if (useParse) {
            parseBean = ApiConfig.get().getDefaultParse();
        } else {
            if (playUrl.startsWith("json:")) {
                parseBean = new ParseBean();
                parseBean.setType(1);
                parseBean.setUrl(playUrl.substring(5));
            } else if (playUrl.startsWith("parse:")) {
                String parseRedirect = playUrl.substring(6);
                for (ParseBean pb : ApiConfig.get().getParseBeanList()) {
                    if (pb.getName().equals(parseRedirect)) {
                        parseBean = pb;
                        break;
                    }
                }
            }
            if (parseBean == null) {
                parseBean = new ParseBean();
                parseBean.setType(0);
                parseBean.setUrl(playUrl);
            }
        }
        doParse(parseBean);
    }

    JSONObject jsonParse(String input, String json) throws JSONException {
        JSONObject jsonPlayData = new JSONObject(json);
        String url;
        if (jsonPlayData.has("data")) {
            url = jsonPlayData.getJSONObject("data").getString("url");
        } else {
            url = jsonPlayData.getString("url");
        }
        if (url.startsWith("//")) {
            url = "http:" + url;
        }
        if (!url.startsWith("http")) {
            return null;
        }
        JSONObject headers = new JSONObject();
        String ua = jsonPlayData.optString("user-agent", "");
        if (ua.trim().length() > 0) {
            headers.put("User-Agent", " " + ua);
        }
        String referer = jsonPlayData.optString("referer", "");
        if (referer.trim().length() > 0) {
            headers.put("Referer", " " + referer);
        }
        JSONObject taskResult = new JSONObject();
        taskResult.put("header", headers);
        taskResult.put("url", url);
        return taskResult;
    }

    void stopParse() {
        ParseRequest request = parseRequest;
        parseRequest = null;
        clearParseTimeout();
        stopLoadWebView(false);
        if (request != null) OkGo.getInstance().cancelTag(request);
        if (parseThreadPool != null) {
            try {
                parseThreadPool.shutdownNow();
                parseThreadPool = null;
            } catch (Throwable th) {
                th.printStackTrace();
            }
        }
    }

    ExecutorService parseThreadPool;

    private String encodeUrl(String url) {
        try {
            return URLEncoder.encode(url, "UTF-8");
        } catch (Exception e) {
            return url;
        }
    }

    private final class ParseRequest {
        final long attempt = playbackAttempt;
        final String url = webUrl;
        final String flag = parseFlag;
        final SourceBean source = sourceBean;
        final boolean superParse;

        ParseRequest(boolean superParse) {
            this.superParse = superParse;
        }
    }

    private volatile ParseRequest parseRequest;
    private Runnable parseTimeout;

    private boolean isCurrentParse(ParseRequest request) {
        return parseRequest == request && playbackAttempt == request.attempt;
    }

    private void runOnParseUi(ParseRequest request, Runnable action) {
        runOnUiThread(() -> {
            if (isCurrentParse(request) && !isFinishing() && !isDestroyed()) action.run();
        });
    }

    private void clearParseTimeout() {
        if (parseTimeout == null) return;
        mHandler.removeCallbacks(parseTimeout);
        parseTimeout = null;
    }

    private void scheduleParseTimeout(ParseRequest request) {
        clearParseTimeout();
        parseTimeout = () -> runOnParseUi(request, () -> {
            stopParse();
            errorWithRetry("嗅探错误", false);
        });
        mHandler.postDelayed(parseTimeout, 20 * 1000);
    }

    private void doParse(ParseBean pb) {
        stopParse();
        initParseLoadFound();
        ParseRequest request = new ParseRequest(pb.getType() == 4);
        parseRequest = request;
        if (pb.getType() == 4) {
            parseMix(pb, true, request);
        } else if (pb.getType() == 0) {
            setTip("正在嗅探播放地址", true, false);
            scheduleParseTimeout(request);
            if (pb.getExt() != null) {
                // 解析ext
                try {
                    HashMap<String, String> reqHeaders = new HashMap<>();
                    JSONObject jsonObject = new JSONObject(pb.getExt());
                    if (jsonObject.has("header")) {
                        JSONObject headerJson = jsonObject.optJSONObject("header");
                        Iterator<String> keys = headerJson.keys();
                        while (keys.hasNext()) {
                            String key = keys.next();
                            if (key.equalsIgnoreCase("user-agent")) {
                                webUserAgent = headerJson.getString(key).trim();
                            } else {
                                reqHeaders.put(key, headerJson.optString(key, ""));
                            }
                        }
                        if (reqHeaders.size() > 0) webHeaderMap = reqHeaders;
                    }
                } catch (Throwable e) {
                    e.printStackTrace();
                }
            }
            loadWebView(pb.getUrl() + request.url, request);
        } else if (pb.getType() == 1) { // json 解析
            setTip("正在解析播放地址", true, false);
            // 解析ext
            HttpHeaders reqHeaders = new HttpHeaders();
            try {
                JSONObject jsonObject = new JSONObject(pb.getExt());
                if (jsonObject.has("header")) {
                    JSONObject headerJson = jsonObject.optJSONObject("header");
                    Iterator<String> keys = headerJson.keys();
                    while (keys.hasNext()) {
                        String key = keys.next();
                        reqHeaders.put(key, headerJson.optString(key, ""));
                    }
                }
            } catch (Throwable e) {
                e.printStackTrace();
            }
            OkGo.<String>get(pb.getUrl() + encodeUrl(request.url))
                    .tag(request)
                    .headers(reqHeaders)
                    .execute(new AbsCallback<String>() {
                        @Override
                        public String convertResponse(okhttp3.Response response) throws Throwable {
                            if (response.body() != null) {
                                return response.body().string();
                            } else {
                                throw new IllegalStateException("网络请求错误");
                            }
                        }

                        @Override
                        public void onSuccess(Response<String> response) {
                            runOnParseUi(request, () -> {
                                try {
                                    JSONObject result = jsonParse(request.url, response.body());
                                    startPlayUrl(result.getString("url"), parseResultHeaders(result), request.attempt);
                                } catch (Throwable e) {
                                    e.printStackTrace();
                                    errorWithRetry("解析错误", false);
                                }
                            });
                        }

                        @Override
                        public void onError(Response<String> response) {
                            runOnParseUi(request, () -> {
                                super.onError(response);
                                errorWithRetry("解析错误", false);
                            });
                        }
                    });
        } else if (pb.getType() == 2) { // json 扩展
            setTip("正在解析播放地址", true, false);
            parseThreadPool = Executors.newSingleThreadExecutor();
            LinkedHashMap<String, String> jxs = new LinkedHashMap<>();
            for (ParseBean p : ApiConfig.get().getParseBeanList()) {
                if (p.getType() == 1) {
                    jxs.put(p.getName(), p.mixUrl());
                }
            }
            parseThreadPool.execute(() -> {
                if (!isCurrentParse(request)) return;
                JSONObject result = ApiConfig.get().jsonExt(pb.getUrl(), jxs, request.url);
                runOnParseUi(request, () -> {
                    if (!hasParseUrl(result)) {
                        if (systemPlayback) errorWithRetry("解析错误", false);
                        else setTip("解析错误", false, true);
                        return;
                    }
                    if (result.optInt("parse", 0) == 1) {
                        showParseSource(result);
                        scheduleParseTimeout(request);
                        loadWebView(DefaultConfig.checkReplaceProxy(result.optString("url")), request);
                    } else {
                        playParseResult(result, request);
                    }
                });
            });
        } else if (pb.getType() == 3) { // json 聚合
            parseMix(pb, false, request);
        }
    }

    private void parseMix(ParseBean pb, boolean isSuper, ParseRequest request) {
        setTip("正在解析播放地址", true, false);
        parseThreadPool = Executors.newSingleThreadExecutor();
        LinkedHashMap<String, HashMap<String, String>> jxs = new LinkedHashMap<>();
        String extendName = "";
        for (ParseBean p : ApiConfig.get().getParseBeanList()) {
            HashMap<String, String> data = new HashMap<String, String>();
            data.put("url", p.getUrl());
            if (p.getUrl().equals(pb.getUrl())) {
                extendName = p.getName();
            }
            data.put("type", p.getType() + "");
            data.put("ext", p.getExt());
            jxs.put(p.getName(), data);
        }
        String finalExtendName = extendName;
        parseThreadPool.execute(() -> {
            if (!isCurrentParse(request)) return;
            JSONObject result = isSuper
                    ? SuperParse.parse(jxs, request.flag + "123", request.url)
                    : ApiConfig.get().jsonExtMix(request.flag + "111", pb.getUrl(), finalExtendName, jxs, request.url);
            boolean sniff = hasParseUrl(result) && result.optInt("parse", 0) == 1;
            runOnParseUi(request, () -> {
                if (!hasParseUrl(result)) {
                    if (systemPlayback) errorWithRetry("解析错误", false);
                    else setTip("解析错误", false, true);
                } else if (sniff) {
                    if (result.has("ua")) webUserAgent = result.optString("ua").trim();
                    setTip(isSuper ? "超级解析中" : "正在嗅探播放地址", true, false);
                    scheduleParseTimeout(request);
                    loadWebView(DefaultConfig.checkReplaceProxy(result.optString("url")), request);
                } else {
                    playParseResult(result, request);
                }
            });
            if (isSuper && sniff && isCurrentParse(request)) {
                JSONObject jsonResult = SuperParse.doJsonJx(request.url);
                runOnParseUi(request, () -> {
                    if (hasParseUrl(jsonResult)) playParseResult(jsonResult, request);
                });
            }
        });
    }

    private boolean hasParseUrl(JSONObject result) {
        return result != null && !result.optString("url").isEmpty();
    }

    private void showParseSource(JSONObject result) {
        if (result.has("jxFrom")) {
            Toast.makeText(mContext, "解析来自:" + result.optString("jxFrom"), Toast.LENGTH_SHORT).show();
        }
    }

    private void playParseResult(JSONObject result, ParseRequest request) {
        showParseSource(result);
        startPlayUrl(result.optString("url"), parseResultHeaders(result), request.attempt);
    }

    private HashMap<String, String> parseResultHeaders(JSONObject result) {
        HashMap<String, String> headers = null;
        JSONObject values = result.optJSONObject("header");
        if (values == null) return null;
        Iterator<String> keys = values.keys();
        try {
            while (keys.hasNext()) {
                String key = keys.next();
                if (headers == null) headers = new HashMap<>();
                headers.put(key, values.getString(key));
            }
        } catch (JSONException e) {
            e.printStackTrace();
        }
        return headers;
    }

    // webview
    private XWalkView mXwalkWebView;
    private volatile XWalkWebClient mX5WebClient;
    private WebView mSysWebView;
    private volatile SysWebClient mSysWebClient;
    private final Map<String, Boolean> loadedUrls = new HashMap<>();
    private int adHostRevision = -1;
    private LinkedList<String> loadFoundVideoUrls = new LinkedList<>();
    private HashMap<String, HashMap<String, String>> loadFoundVideoUrlsHeader = new HashMap<>();
    private final AtomicInteger loadFoundCount = new AtomicInteger(0);

    private void loadWebView(String url, ParseRequest request) {
        if (mSysWebView != null || mXwalkWebView != null) {
            loadUrl(url, request);
            return;
        }
        if (Hawk.get(HawkConfig.PARSE_WEBVIEW, true)) {
            finishWebViewInit(url, request, true, null);
            return;
        }
        if (!XWalkUtils.xWalkLibExist(mContext)) {
            finishWebViewInit(url, request, true, "XWalkView运行组件未下载，已替换为系统自带WebView");
            return;
        }
        org.xwalk.core.XWalkInitializer initializer = new org.xwalk.core.XWalkInitializer(
                new org.xwalk.core.XWalkInitializer.XWalkInitListener() {
                    @Override
                    public void onXWalkInitStarted() {
                    }

                    @Override
                    public void onXWalkInitCancelled() {
                    }

                    @Override
                    public void onXWalkInitFailed() {
                        finishWebViewInit(url, request, true, "XWalkView不兼容，已替换为系统自带WebView");
                    }

                    @Override
                    public void onXWalkInitCompleted() {
                        finishWebViewInit(url, request, !request.source.getClickSelector().isEmpty(), null);
                    }
                }, mContext);
        if (initializer.isXWalkReady()) {
            finishWebViewInit(url, request, !request.source.getClickSelector().isEmpty(), null);
        } else {
            initializer.initAsync();
        }
    }

    private void finishWebViewInit(String url, ParseRequest request, boolean useSystemWebView, String message) {
        runOnParseUi(request, () -> {
            if (mSysWebView != null || mXwalkWebView != null) return;
            if (message != null) Toast.makeText(mContext, message, Toast.LENGTH_SHORT).show();
            initWebView(useSystemWebView);
            loadUrl(url, request);
        });
    }

    private void initWebView(boolean useSystemWebView) {
        if (useSystemWebView) {
            mSysWebView = new MyWebView(mContext);
            configWebViewSys(mSysWebView);
        } else {
            mXwalkWebView = new MyXWalkView(mContext);
            configWebViewX5(mXwalkWebView);
        }
    }

    private void loadUrl(String url, ParseRequest request) {
        if (mXwalkWebView != null) {
            mXwalkWebView.stopLoading();
            if (webUserAgent != null) mXwalkWebView.getSettings().setUserAgentString(webUserAgent);
            mX5WebClient = new XWalkWebClient(mXwalkWebView, request);
            mXwalkWebView.setResourceClient(mX5WebClient);
            if (webHeaderMap != null) {
                mXwalkWebView.loadUrl(url, webHeaderMap);
            } else {
                mXwalkWebView.loadUrl(url);
            }
        }
        if (mSysWebView != null) {
            mSysWebView.stopLoading();
            if (webUserAgent != null) mSysWebView.getSettings().setUserAgentString(webUserAgent);
            mSysWebClient = new SysWebClient(request);
            mSysWebView.setWebViewClient(mSysWebClient);
            if (webHeaderMap != null) {
                mSysWebView.loadUrl(url, webHeaderMap);
            } else {
                mSysWebView.loadUrl(url);
            }
        }
    }

    void stopLoadWebView(boolean destroy) {
        long attempt = playbackAttempt;
        ParseRequest request = parseRequest;
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (playbackAttempt != attempt || parseRequest != request) return;
                mSysWebClient = null;
                mX5WebClient = null;
                if (mXwalkWebView != null) {
                    mXwalkWebView.stopLoading();
                    mXwalkWebView.loadUrl("about:blank");
                    if (destroy) {
//                        mXwalkWebView.clearCache(true);
                        mXwalkWebView.removeAllViews();
                        mXwalkWebView.onDestroy();
                        mXwalkWebView = null;
                    }
                }
                if (mSysWebView != null) {
                    mSysWebView.stopLoading();
                    mSysWebView.loadUrl("about:blank");
                    if (destroy) {
//                        mSysWebView.clearCache(true);
                        mSysWebView.removeAllViews();
                        mSysWebView.destroy();
                        mSysWebView = null;
                    }
                }
            }
        });
    }

    private void recordWebVideo(String url, HashMap<String, String> headers, ParseRequest request) {
        loadFoundVideoUrls.add(url);
        loadFoundVideoUrlsHeader.put(url, headers);
        LOG.i("loadFoundVideoUrl:" + url);
        if (loadFoundCount.incrementAndGet() != 1) return;
        String firstUrl = loadFoundVideoUrls.poll();
        clearParseTimeout();
        mHandler.post(() -> runOnParseUi(request, () -> {
            String cookie = CookieManager.getInstance().getCookie(firstUrl);
            if (!TextUtils.isEmpty(cookie)) headers.put("Cookie", " " + cookie);
            startPlayUrl(firstUrl, headers, request.attempt);
            if (request.superParse) SuperParse.stopJsonJx();
        }));
    }

    private boolean isAdResource(String url) {
        synchronized (loadedUrls) {
            int hostRev = AdBlocker.getRevision();
            if (adHostRevision != hostRev) {
                loadedUrls.clear();
                adHostRevision = hostRev;
            }
            Boolean ad = loadedUrls.get(url);
            if (ad == null) {
                ad = AdBlocker.isAd(url);
                loadedUrls.put(url, ad);
            }
            return ad;
        }
    }

    private boolean checkVideoFormat(String url, ParseRequest request) {
        if (url.contains("url=http") || url.contains(".html")) {
            return false;
        }
        try {
            if (request.source.getType() == 3) {
                Spider sp = ApiConfig.get().getCSP(request.source);
                if (sp != null && sp.manualVideoCheck())
                    return sp.isVideoFormat(url);
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return VideoParseRuler.checkIsVideoForParse(request.url, url);
    }

    class MyWebView extends WebView {
        public MyWebView(@NonNull Context context) {
            super(context);
        }

        @Override
        public void setOverScrollMode(int mode) {
            super.setOverScrollMode(mode);
            if (mContext instanceof Activity)
                AutoSize.autoConvertDensityOfCustomAdapt((Activity) mContext, PlayActivity.this);
        }

        @Override
        public boolean dispatchKeyEvent(KeyEvent event) {
            return false;
        }
    }

    class MyXWalkView extends XWalkView {
        public MyXWalkView(Context context) {
            super(context);
        }

        @Override
        public void setOverScrollMode(int mode) {
            super.setOverScrollMode(mode);
            if (mContext instanceof Activity)
                AutoSize.autoConvertDensityOfCustomAdapt((Activity) mContext, PlayActivity.this);
        }

        @Override
        public boolean dispatchKeyEvent(KeyEvent event) {
            return false;
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void configWebViewSys(WebView webView) {
        if (webView == null) {
            return;
        }
        ViewGroup.LayoutParams layoutParams = Hawk.get(HawkConfig.DEBUG_OPEN, false)
                ? new ViewGroup.LayoutParams(800, 400) :
                new ViewGroup.LayoutParams(1, 1);
        webView.setFocusable(false);
        webView.setFocusableInTouchMode(false);
        webView.clearFocus();
        webView.setOverScrollMode(View.OVER_SCROLL_ALWAYS);
        addContentView(webView, layoutParams);
        /* 添加webView配置 */
        final WebSettings settings = webView.getSettings();
        settings.setNeedInitialFocus(false);
        settings.setAllowContentAccess(true);
        settings.setAllowFileAccess(true);
        settings.setAllowUniversalAccessFromFileURLs(true);
        settings.setAllowFileAccessFromFileURLs(true);
        settings.setDatabaseEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setJavaScriptEnabled(true);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
            settings.setMediaPlaybackRequiresUserGesture(false);
        }
        settings.setBlockNetworkImage(!Hawk.get(HawkConfig.DEBUG_OPEN, false));
        settings.setUseWideViewPort(true);
        settings.setDomStorageEnabled(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setSupportMultipleWindows(false);
        settings.setLoadWithOverviewMode(true);
        settings.setBuiltInZoomControls(true);
        settings.setSupportZoom(false);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        }
//        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        /* 添加webView配置 */
        //设置编码
        settings.setDefaultTextEncodingName("utf-8");
        settings.setUserAgentString(webView.getSettings().getUserAgentString());
        // settings.setUserAgentString(ANDROID_UA);

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage consoleMessage) {
                return false;
            }

            @Override
            public boolean onJsAlert(WebView view, String url, String message, JsResult result) {
                return true;
            }

            @Override
            public boolean onJsConfirm(WebView view, String url, String message, JsResult result) {
                return true;
            }

            @Override
            public boolean onJsPrompt(WebView view, String url, String message, String defaultValue, JsPromptResult result) {
                return true;
            }
        });
        webView.setBackgroundColor(Color.BLACK);
    }

    private class SysWebClient extends WebViewClient {
        private final ParseRequest request;

        SysWebClient(ParseRequest request) {
            this.request = request;
        }

        private boolean isCurrent() {
            return mSysWebClient == this && isCurrentParse(request);
        }

        @Override
        public void onReceivedSslError(WebView webView, SslErrorHandler sslErrorHandler, SslError sslError) {
            if (isCurrent()) {
                sslErrorHandler.proceed();
            } else {
                sslErrorHandler.cancel();
            }
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            return false;
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, String url) {
            return false;
        }

        @Override
        public void onPageStarted(WebView view, String url, Bitmap favicon) {
            super.onPageStarted(view, url, favicon);
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            super.onPageFinished(view,url);
            runOnParseUi(request, () -> {
                if (!isCurrent() || "about:blank".equals(url)) return;
                LOG.i("echo-onPageFinished url:" + url);
                mController.evaluateScript(request.source, url, view, null);
                if (parseTimeout != null) setTip("加载完成，嗅探视频中", true, false);
            });
        }

        WebResourceResponse checkIsVideo(String url, HashMap<String, String> headers) {
            if (!isCurrent()) return null;
            if (url.endsWith("/favicon.ico")) {
                if (url.startsWith("http://127.0.0.1")) {
                    return new WebResourceResponse("image/x-icon", "UTF-8", null);
                }
                return null;
            }

            if (VideoParseRuler.isFilter(request.url, url)) {
                LOG.i("shouldInterceptLoadRequest filter:" + url);
                return null;
            }

            boolean ad = isAdResource(url);
            if (!ad) {
                if (url.startsWith("https://www.ziyuantt.com/") && url.endsWith(".mp4")) {
                    int start = url.indexOf("&url=");
                    if (start > 1 && url.substring(start + 5).split("\\|").length > 1) {
                        runOnParseUi(request, () -> {
                            if (isCurrent()) yxdm(url, headers);
                        });
                        return null;
                    }
                }
                if (checkVideoFormat(url, request)) {
                    runOnParseUi(request, () -> {
                        if (isCurrent()) recordWebVideo(url, headers, request);
                    });
                    return AdBlocker.createEmptyResource();
                }
            }

            return ad || loadFoundCount.get() > 0 ?
                    AdBlocker.createEmptyResource() :
                    null;
        }

        @Nullable
        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, String url) {
            return null;
        }

        @Nullable
        @Override
        @TargetApi(Build.VERSION_CODES.LOLLIPOP)
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            String url = request.getUrl().toString();
            LOG.i("shouldInterceptRequest url:" + url);
            HashMap<String, String> webHeaders = new HashMap<>();
            Map<String, String> hds = request.getRequestHeaders();
            if (hds != null && hds.keySet().size() > 0) {
                for (String k : hds.keySet()) {
                    if (k.equalsIgnoreCase("user-agent")
                            || k.equalsIgnoreCase("referer")
                            || k.equalsIgnoreCase("origin")) {
                        webHeaders.put(k, " " + hds.get(k));
                    }
                }
            }
            return checkIsVideo(url, webHeaders);
        }

        @Override
        public void onLoadResource(WebView webView, String url) {
            super.onLoadResource(webView, url);
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void configWebViewX5(XWalkView webView) {
        if (webView == null) {
            return;
        }
        ViewGroup.LayoutParams layoutParams = Hawk.get(HawkConfig.DEBUG_OPEN, false)
                ? new ViewGroup.LayoutParams(800, 400) :
                new ViewGroup.LayoutParams(1, 1);
        webView.setFocusable(false);
        webView.setFocusableInTouchMode(false);
        webView.clearFocus();
        webView.setOverScrollMode(View.OVER_SCROLL_ALWAYS);
        addContentView(webView, layoutParams);
        /* 添加webView配置 */
        final XWalkSettings settings = webView.getSettings();
        settings.setAllowContentAccess(true);
        settings.setAllowFileAccess(true);
        settings.setAllowUniversalAccessFromFileURLs(true);
        settings.setAllowFileAccessFromFileURLs(true);
        settings.setDatabaseEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setJavaScriptEnabled(true);

        settings.setBlockNetworkImage(!Hawk.get(HawkConfig.DEBUG_OPEN, false));

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
            settings.setMediaPlaybackRequiresUserGesture(false);
        }
        settings.setUseWideViewPort(true);
        settings.setDomStorageEnabled(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setSupportMultipleWindows(false);
        settings.setLoadWithOverviewMode(true);
        settings.setBuiltInZoomControls(true);
        settings.setSupportZoom(false);
//        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        // settings.setUserAgentString(ANDROID_UA);

        webView.setBackgroundColor(Color.BLACK);
        webView.setUIClient(new XWalkUIClient(webView) {
            @Override
            public boolean onConsoleMessage(XWalkView view, String message, int lineNumber, String sourceId, ConsoleMessageType messageType) {
                return false;
            }

            @Override
            public boolean onJsAlert(XWalkView view, String url, String message, XWalkJavascriptResult result) {
                return true;
            }

            @Override
            public boolean onJsConfirm(XWalkView view, String url, String message, XWalkJavascriptResult result) {
                return true;
            }

            @Override
            public boolean onJsPrompt(XWalkView view, String url, String message, String defaultValue, XWalkJavascriptResult result) {
                return true;
            }
        });
    }

    private class XWalkWebClient extends XWalkResourceClient {
        private final ParseRequest request;

        XWalkWebClient(XWalkView view, ParseRequest request) {
            super(view);
            this.request = request;
        }

        private boolean isCurrent() {
            return mX5WebClient == this && isCurrentParse(request);
        }

        @Override
        public void onDocumentLoadedInFrame(XWalkView view, long frameId) {
            super.onDocumentLoadedInFrame(view, frameId);
        }

        @Override
        public void onLoadStarted(XWalkView view, String url) {
            super.onLoadStarted(view, url);
        }

        @Override
        public void onLoadFinished(XWalkView view, String url) {
            super.onLoadFinished(view, url);
            runOnParseUi(request, () -> {
                if (!isCurrent() || "about:blank".equals(url)) return;
                LOG.i("echo-onPageFinished url:" + url);
                mController.evaluateScript(request.source, url, null, view);
            });
        }

        @Override
        public void onProgressChanged(XWalkView view, int progressInPercent) {
            super.onProgressChanged(view, progressInPercent);
        }

        @Override
        public XWalkWebResourceResponse shouldInterceptLoadRequest(XWalkView view, XWalkWebResourceRequest resource) {
            if (!isCurrent()) return null;
            String url = resource.getUrl().toString();
            LOG.i("shouldInterceptLoadRequest url:" + url);
            // suppress favicon requests as we don't display them anywhere
            if (url.endsWith("/favicon.ico")) {
                if (url.startsWith("http://127.0.0.1")) {
                    return createXWalkWebResourceResponse("image/x-icon", "UTF-8", null);
                }
                return null;
            }

            if (VideoParseRuler.isFilter(request.url, url)) {
                LOG.i("shouldInterceptLoadRequest filter:" + url);
                return null;
            }

            boolean ad = isAdResource(url);
            boolean video = !ad && checkVideoFormat(url, request);
            if (video) {
                HashMap<String, String> webHeaders = new HashMap<>();
                Map<String, String> headers = resource.getRequestHeaders();
                if (headers != null) {
                    for (String key : headers.keySet()) {
                        if (key.equalsIgnoreCase("user-agent") || key.equalsIgnoreCase("referer")
                                || key.equalsIgnoreCase("origin")) {
                            webHeaders.put(key, " " + headers.get(key));
                        }
                    }
                }
                runOnParseUi(request, () -> {
                    if (isCurrent()) recordWebVideo(url, webHeaders, request);
                });
            }
            return ad || video || loadFoundCount.get() > 0 ?
                    createXWalkWebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream("".getBytes())) :
                    null;
        }

        @Override
        public boolean shouldOverrideUrlLoading(XWalkView view, String s) {
            return false;
        }

        @Override
        public void onReceivedSslError(XWalkView view, ValueCallback<Boolean> callback, SslError error) {
            callback.onReceiveValue(isCurrent());
        }
    }

}
