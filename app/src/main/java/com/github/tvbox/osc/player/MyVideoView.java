package com.github.tvbox.osc.player;

import android.content.Context;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.util.Log;

import com.github.tvbox.osc.BuildConfig;
import com.github.tvbox.osc.player.controller.VodController;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.github.tvbox.osc.base.App;

import master.flame.danmaku.controller.DrawHandler;
import master.flame.danmaku.danmaku.model.BaseDanmaku;
import master.flame.danmaku.danmaku.model.DanmakuTimer;
import master.flame.danmaku.ui.widget.DanmakuView;
import xyz.doikki.videoplayer.player.AbstractPlayer;
import xyz.doikki.videoplayer.player.AndroidMediaPlayer;
import xyz.doikki.videoplayer.player.VideoView;

public class MyVideoView extends VideoView implements DrawHandler.Callback {
    private DanmakuView danmuView;
    private Long recoveryPosition;
    private final ResumePoint resumePoint = new ResumePoint();
    private final StallGuard stall = new StallGuard();
    private boolean wantsPlayback;
    private boolean automatic;
    private Runnable refresh;
    private Runnable failed;
    private long lastStats;
    private final Runnable timeout = () -> {
        if (automatic) failRefresh();
        else if (recoveryPosition != null && mMediaPlayer != null && failed != null) failed.run();
    };
    private int hlsPrefetchThreads;
    private long recoveryBudgetMillis = -1;

    public void configureVodPlayback(int threads, long budgetMillis, Long position) {
        hlsPrefetchThreads = threads;
        recoveryBudgetMillis = budgetMillis;
        resumePoint.bind(mProgressKey);
        recoveryPosition = resumePoint.target();
        if (recoveryPosition == null) recoveryPosition = position;
    }

    public void setRefreshActions(Runnable refresh, Runnable failed) {
        this.refresh = refresh;
        this.failed = failed;
    }

    public void clearResumePoint() {
        removeCallbacks(timeout);
        automatic = false;
        stall.reset();
        resumePoint.bind(null);
        recoveryPosition = null;
    }

    public boolean beginManualRefresh() {
        if (automatic) return false;
        stall.claim();
        return true;
    }

    public boolean failRefresh() {
        if (!automatic) return false;
        automatic = false;
        removeCallbacks(timeout);
        if (failed != null) failed.run();
        return true;
    }

    @Override
    protected void initPlayer() {
        super.initPlayer();
        if (mMediaPlayer instanceof AndroidMediaPlayer) {
            ((AndroidMediaPlayer) mMediaPlayer).configureVodPrefetch(hlsPrefetchThreads, recoveryBudgetMillis);
        }
        mMediaPlayer.setStallRefresh(automatic);
        mMediaPlayer.setResumeTarget(recoveryPosition);
        if (recoveryPosition != null) {
            if (!automatic && recoveryBudgetMillis < 0) postDelayed(timeout, 45_000);
            resumePoint.seek(recoveryPosition, SystemClock.elapsedRealtime());
            mCurrentPosition = 0;
        }
    }

    public long getLastKnownPosition() {
        Long target = resumePoint.target();
        return target == null ? 0 : target;
    }

    @Override
    public void onPrepared() {
        if (mMediaPlayer == null) return;
        Long position = recoveryPosition;
        if (!automatic) removeCallbacks(timeout);
        recoveryPosition = null;
        if (position != null) {
            mCurrentPosition = 0;
            if (haveDanmu()) danmuView.seekTo(position);
        }
        super.onPrepared();
        removeCallbacks(poll);
        if (mMediaPlayer != null) postDelayed(poll, 500);
    }

    private boolean capturePosition(long now) {
        if (!isInPlaybackState() || mCurrentPlayState == STATE_PREPARED) return false;
        long duration = getDuration();
        if (duration <= 0) return false;
        return resumePoint.sample(now, mMediaPlayer.getCurrentPosition(), duration, getSpeed());
    }

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (!isInPlaybackState()) return;
            long now = SystemClock.elapsedRealtime();
            boolean eligible = wantsPlayback && isShown() && getWindowVisibility() == VISIBLE
                    && (!(mVideoController instanceof VodController)
                    || !((VodController) mVideoController).isSeekingPosition());
            boolean valid = eligible && capturePosition(now);
            if (BuildConfig.DEBUG && eligible && now - lastStats >= 1_000) {
                lastStats = now;
                Log.d("TVBoxPlayback", "tMs=" + now + " player=" + System.identityHashCode(mMediaPlayer)
                        + " confirmed=" + resumePoint.confirmed() + " target=" + resumePoint.target()
                        + " duration=" + getDuration() + " speed=" + getSpeed());
                if (mMediaPlayer instanceof IjkmPlayer) ((IjkmPlayer) mMediaPlayer).traceFrames();
            }
            boolean trigger = stall.sample(now, valid ? resumePoint.confirmed() : -1L, valid,
                    mCurrentPlayState == STATE_BUFFERING);
            if (automatic && !stall.claimed()) {
                removeCallbacks(timeout);
                automatic = false;
                mMediaPlayer.setStallRefresh(false);
            }
            if (trigger && refresh != null) {
                if (BuildConfig.DEBUG) Log.d("TVBoxPlayback", "stall tMs=" + now + " position=" + resumePoint.confirmed());
                if (StallGuard.AUTO_REFRESH_ENABLED) {
                    automatic = true;
                    postDelayed(timeout, 45_000);
                    refresh.run();
                    return;
                }
            }
            postDelayed(this, 500);
        }
    };

    @Override
    protected void saveProgress() {
        Long position = resumePoint.confirmed();
        if (mProgressManager == null || mProgressKey == null) {
            super.saveProgress();
        } else if (position != null) {
            mCurrentPosition = position;
            if (position == 0) mProgressManager.saveProgress(mProgressKey, 0);
            else super.saveProgress();
        }
    }

    @Override
    public void onCompletion() {
        removeCallbacks(poll);
        clearResumePoint();
        super.onCompletion();
    }

    public MyVideoView(@NonNull Context context) {
        super(context, null);
    }

    public MyVideoView(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs, 0);
    }

    public MyVideoView(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    public AbstractPlayer getMediaPlayer() {
        return mMediaPlayer;
    }

    public int[] getVideoSize(){
        return mVideoSize;
    }

    @Override
    public void seekTo(long pos) {
        if (isInPlaybackState()) {
            resumePoint.seek(pos, SystemClock.elapsedRealtime());
            stall.interrupt();
        }
        super.seekTo(pos);
        if (haveDanmu()) danmuView.seekTo(pos);
    }

    @Override
    public void resume() {
        wantsPlayback = true;
        if (recoveryPosition != null && mMediaPlayer != null && mCurrentPlayState == STATE_PREPARING) {
            mMediaPlayer.start();
            return;
        }
        super.resume();
        if (haveDanmu()) danmuView.resume();
    }

    @Override
    public void start() {
        wantsPlayback = true;
        super.start();
        if (haveDanmu()) danmuView.resume();
    }

    @Override
    public void pause() {
        wantsPlayback = false;
        stall.interrupt();
        if (recoveryPosition != null && mMediaPlayer != null && mCurrentPlayState == STATE_PREPARING) {
            mMediaPlayer.pause();
        }
        super.pause();
        if (haveDanmu()) danmuView.pause();
    }

    @Override
    public void stopPlay() {
        super.stopPlay();
        if (haveDanmu()) danmuView.stop();
    }

    @Override
    public void release() {
        removeCallbacks(poll);
        if (!automatic) removeCallbacks(timeout);
        stall.interrupt();
        capturePosition(SystemClock.elapsedRealtime());
        super.release();
        if (haveDanmu()) danmuView.release();
    }

    private boolean haveDanmu() {
        return danmuView != null && danmuView.isPrepared();
    }

    public void setDanmuView(DanmakuView view) {
        view.setCallback(this);
        danmuView = view;
    }
    public DanmakuView getDanmuView() {
        return danmuView;
    }

    @Override
    public void prepared() {
        App.post(() -> {
            if (danmuView == null) return;
            if (isPlaying() && danmuView.isPrepared()) danmuView.start(getCurrentPosition());
        });
    }

    @Override
    public void updateTimer(DanmakuTimer timer) {

    }

    @Override
    public void danmakuShown(BaseDanmaku danmaku) {

    }

    @Override
    public void drawingFinished() {

    }
}
