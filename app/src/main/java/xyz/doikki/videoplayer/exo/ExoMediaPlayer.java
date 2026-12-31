package xyz.doikki.videoplayer.exo;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.net.TrafficStats;
import android.os.Handler;
import android.os.Looper;
import android.view.Surface;
import android.view.SurfaceHolder;

import androidx.annotation.NonNull;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.ParserException;
import androidx.media3.common.PlaybackException;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.exoplayer.DecoderCounters;
import androidx.media3.exoplayer.DecoderReuseEvaluation;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.LoadControl;
import androidx.media3.exoplayer.source.LoadEventInfo;
import androidx.media3.exoplayer.source.MediaLoadData;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector;
import androidx.media3.exoplayer.trackselection.TrackSelectionArray;
import androidx.media3.ui.PlayerView;

import com.github.tvbox.osc.util.PlaybackLog;
import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.util.HawkConfig;
import com.github.tvbox.osc.util.HawkUtils;
import com.github.tvbox.osc.util.PlayerHelper;
import com.orhanobut.hawk.Hawk;

import java.io.EOFException;
import java.io.IOException;
import java.util.Locale;
import java.util.Map;

import xyz.doikki.videoplayer.player.AbstractPlayer;
import xyz.doikki.videoplayer.player.PlaybackPreparation;
import xyz.doikki.videoplayer.util.PlayerUtils;

public class ExoMediaPlayer extends AbstractPlayer implements Player.Listener {

    protected Context mAppContext;
    protected ExoPlayer mMediaPlayer;
    protected MediaSource mMediaSource;
    protected ExoMediaSourceHelper mMediaSourceHelper;
    protected ExoTrackNameProvider trackNameProvider;
    protected TrackSelectionArray mTrackSelections;
    private PlaybackParameters mSpeedPlaybackParameters;
    private boolean mIsPreparing;

    private LoadControl mLoadControl;
    private DefaultRenderersFactory mRenderersFactory;
    private DefaultTrackSelector mTrackSelector;

    private int errorCode = -100;
    private String path;
    private Map<String, String> headers;
    private long lastTotalRxBytes = 0;
    private long lastTimeStamp = 0;

    private int retriedTimes = 0;

    private final Handler retryHandler = new Handler(Looper.getMainLooper());
    private Runnable retryTask;

    public ExoMediaPlayer(Context context) {
        mAppContext = context.getApplicationContext();
        mMediaSourceHelper = ExoMediaSourceHelper.getInstance(context);
    }

    @SuppressLint("UnsafeOptInUsageError")
    @Override
    public void initPlayer() {
        if (mRenderersFactory == null) {
            mRenderersFactory = HawkUtils.createExoRendererActualValue(mAppContext);
        }
        //https://github.com/androidx/media/blob/release/libraries/decoder_ffmpeg/README.md
        mRenderersFactory.setExtensionRendererMode(HawkUtils.getExoRendererModeActualValue());

        if (mTrackSelector == null) {
            mTrackSelector = new DefaultTrackSelector(mAppContext);
        }
        if (mLoadControl == null) {
            mLoadControl = new DefaultLoadControl.Builder()
                    .setBufferDurationsMs(25_000, 50_000, 1_500, 3_500)
                    .setTargetBufferBytes(48 * 1024 * 1024)
                    .setPrioritizeTimeOverSizeThresholds(false)
                    .build();
        }
        boolean requestTunneling = false;
        mTrackSelector.setParameters(mTrackSelector.getParameters().buildUpon()
                .setPreferredTextLanguage(Locale.getDefault().getISO3Language())
                .setTunnelingEnabled(requestTunneling));
        /*mMediaPlayer = new ExoPlayer.Builder(
                mAppContext,
                mRenderersFactory,
                mTrackSelector,
                new DefaultMediaSourceFactory(mAppContext),
                mLoadControl,
                DefaultBandwidthMeter.getSingletonInstance(mAppContext),
                new AnalyticsCollector(Clock.DEFAULT))
                .build();*/
        mMediaPlayer = new ExoPlayer.Builder(mAppContext)
                .setLoadControl(mLoadControl)
                .setRenderersFactory(mRenderersFactory)
                .setTrackSelector(mTrackSelector).build();

        setOptions();

        mMediaPlayer.addListener(this);
        // MTK TV video planes pace by the declared surface frame rate; streams stamped on a different grid
        // (e.g. 23.976fps metadata with 25fps timestamps) then get re-timed once per second and judder.
        mMediaPlayer.setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF);
        if (PlaybackLog.isEnabled()) traceMetric("init tunnelingRequested=" + requestTunneling + " surfaceFrameRate=off");
        if (PlaybackLog.isEnabled()) mMediaPlayer.addAnalyticsListener(new AnalyticsListener() {
            @Override
            public void onRenderedFirstFrame(EventTime time, Object output, long renderTimeMs) {
                traceMetric("first_frame renderMs=" + renderTimeMs);
            }

            @Override
            public void onDroppedVideoFrames(EventTime time, int count, long elapsedMs) {
                traceMetric("dropped count=" + count + " intervalMs=" + elapsedMs);
            }

            @Override
            public void onLoadError(EventTime time, LoadEventInfo load, MediaLoadData data,
                                    IOException error, boolean wasCanceled) {
                if (!PlaybackLog.isEnabled()) return;
                String category = "io";
                if (error instanceof ParserException) category = "parser";
                else if (error instanceof EOFException) category = "unexpected_eof";
                else if (error instanceof HttpDataSource.HttpDataSourceException) category = "http";
                PlaybackLog.info("tMs=" + time.realtimeMs + " player=" + System.identityHashCode(ExoMediaPlayer.this)
                        + " event=exo_load_error loadId=" + load.loadTaskId + " category=" + category
                        + " dataType=" + data.dataType
                        + (data.mediaStartTimeMs == C.TIME_UNSET ? "" : " mediaStartMs=" + data.mediaStartTimeMs)
                        + (data.mediaEndTimeMs == C.TIME_UNSET ? "" : " mediaEndMs=" + data.mediaEndTimeMs));
            }

            @Override
            public void onVideoDisabled(EventTime time, DecoderCounters counters) {
                if (!PlaybackLog.isEnabled()) return;
                counters.ensureUpdated();
                PlaybackLog.info("tMs=" + time.realtimeMs + " player=" + System.identityHashCode(ExoMediaPlayer.this)
                        + " event=exo_video_disabled rendered=" + counters.renderedOutputBufferCount
                        + " dropped=" + counters.droppedBufferCount + " skipped=" + counters.skippedOutputBufferCount);
            }

            @Override
            public void onAudioUnderrun(EventTime time, int size, long bufferMs, long elapsedMs) {
                traceMetric("underrun bufferMs=" + bufferMs + " sinceFeedMs=" + elapsedMs);
            }

            @Override
            public void onVideoDecoderInitialized(EventTime time, String name, long timestampMs, long durationMs) {
                traceMetric("decoder name=" + name + " initMs=" + durationMs);
            }

            @Override
            public void onVideoInputFormatChanged(EventTime time, Format format, DecoderReuseEvaluation reuse) {
                traceMetric("video mime=" + format.sampleMimeType + " size=" + format.width + "x"
                        + format.height + " fps=" + format.frameRate);
            }

            @Override
            public void onAudioInputFormatChanged(EventTime time, Format format, DecoderReuseEvaluation reuse) {
                traceMetric("audio mime=" + format.sampleMimeType + " rate=" + format.sampleRate
                        + " channels=" + format.channelCount);
            }
        });
        mMediaSourceHelper.clearSocksProxy();
    }

    private void traceMetric(String event) {
        if (!PlaybackLog.isEnabled() || mMediaPlayer == null) return;
        PlaybackLog.info("tMs=" + android.os.SystemClock.elapsedRealtime()
                + " player=" + System.identityHashCode(this) + " event=exo_" + event
                + " positionMs=" + getCurrentPosition() + " loading=" + mMediaPlayer.isLoading()
                + " bufferedMs=" + mMediaPlayer.getTotalBufferedDuration());
    }

    @Override
    public void onIsLoadingChanged(boolean isLoading) {
        traceMetric("loading");
    }

    public DefaultTrackSelector getTrackSelector() {
        return mTrackSelector;
    }

    @Override
    public void setDataSource(String path, Map<String, String> headers) {
        this.path = path;
        this.headers = headers;
        mMediaSource = mMediaSourceHelper.getMediaSource(path, headers);
        errorCode = -1;
    }

    @Override
    public void setDataSource(AssetFileDescriptor fd) {
        //no support
    }

    @Override
    public void start() {
        if (mMediaPlayer == null)
            return;
        mMediaPlayer.setPlayWhenReady(true);
    }

    @Override
    public void pause() {
        if (mMediaPlayer == null)
            return;
        mMediaPlayer.setPlayWhenReady(false);
    }

    @Override
    public void stop() {
        if (mMediaPlayer == null)
            return;
        mMediaPlayer.stop();
    }

    @SuppressLint("UnsafeOptInUsageError")
    @Override
    public void prepareAsync() {
        if (mMediaPlayer == null)
            return;
        if (mMediaSource == null) return;
        if (mSpeedPlaybackParameters != null) {
            mMediaPlayer.setPlaybackParameters(mSpeedPlaybackParameters);
        }
        mIsPreparing = true;
        Long target = preparation.targetMs;
        if (target == null) {
            mMediaPlayer.setMediaSource(mMediaSource);
        } else if (target < 0) {
            mPlayerEventListener.onError(-1, "恢复位置超出播放范围");
            return;
        } else {
            mMediaPlayer.setMediaSource(mMediaSource, target.longValue());
        }
        mMediaPlayer.prepare();
    }

    @Override
    public void reset() {
        cancelRetryTask();
        resetPreparation();
        retrying = false;
        if (mMediaPlayer != null) {
            mMediaPlayer.stop();
            mMediaPlayer.clearMediaItems();
            mMediaPlayer.setVideoSurface(null);
            mIsPreparing = false;
        }
    }

    @Override
    public boolean isPlaying() {
        if (mMediaPlayer == null)
            return false;
        int state = mMediaPlayer.getPlaybackState();
        switch (state) {
            case Player.STATE_BUFFERING:
            case Player.STATE_READY:
                return mMediaPlayer.getPlayWhenReady();
            case Player.STATE_IDLE:
            case Player.STATE_ENDED:
            default:
                return false;
        }
    }

    @Override
    public void seekTo(long time) {
        if (mMediaPlayer == null)
            return;
        mMediaPlayer.seekTo(time);
    }

    @Override
    public void release() {
        cancelRetryTask();
        if (mMediaPlayer != null) {
            mMediaPlayer.removeListener(this);
            mMediaPlayer.release();
            mMediaPlayer = null;
        }
        lastTotalRxBytes = 0;
        lastTimeStamp = 0;
        mIsPreparing = false;
        mSpeedPlaybackParameters = null;
    }

    @Override
    public long getCurrentPosition() {
        if (mMediaPlayer == null)
            return 0;
        return mMediaPlayer.getCurrentPosition();
    }

    @Override
    public long getDuration() {
        if (mMediaPlayer == null)
            return 0;
        return mMediaPlayer.getDuration();
    }

    @Override
    public int getBufferedPercentage() {
        return mMediaPlayer == null ? 0 : mMediaPlayer.getBufferedPercentage();
    }

    public void setPlayerView(PlayerView view) {
        if (mMediaPlayer != null) {
            view.setPlayer(mMediaPlayer);
        }
    }

    @Override
    public void setSurface(Surface surface) {
        if (mMediaPlayer != null) {
            mMediaPlayer.setVideoSurface(surface);
        }
    }

    @Override
    public void setDisplay(SurfaceHolder holder) {
        if (holder == null)
            setSurface(null);
        else
            setSurface(holder.getSurface());
    }

    @Override
    public void setVolume(float leftVolume, float rightVolume) {
        if (mMediaPlayer != null)
            mMediaPlayer.setVolume((leftVolume + rightVolume) / 2);
    }

    @Override
    public void setLooping(boolean isLooping) {
        if (mMediaPlayer != null)
            mMediaPlayer.setRepeatMode(isLooping ? Player.REPEAT_MODE_ALL : Player.REPEAT_MODE_OFF);
    }

    @Override
    public void setOptions() {
        //准备好就开始播放
        mMediaPlayer.setPlayWhenReady(true);
    }

    @Override
    public float getSpeed() {
        if (mSpeedPlaybackParameters != null) {
            return mSpeedPlaybackParameters.speed;
        }
        return 1f;
    }

    @Override
    public void setSpeed(float speed) {
        PlaybackParameters playbackParameters = new PlaybackParameters(speed);
        mSpeedPlaybackParameters = playbackParameters;
        if (mMediaPlayer != null) {
            mMediaPlayer.setPlaybackParameters(playbackParameters);
        }
    }

    private boolean unsupported() {
        return TrafficStats.getUidRxBytes(App.getInstance().getApplicationInfo().uid) == TrafficStats.UNSUPPORTED;
    }

    @Override
    public long getTcpSpeed() {
        if (mAppContext == null || unsupported()) {
            return 0;
        }
        return PlayerUtils.getNetSpeed(mAppContext);
    }

    @Override
    public void onTracksChanged(Tracks tracks) {
        if (trackNameProvider == null)
            trackNameProvider = new ExoTrackNameProvider(mAppContext.getResources());
    }

    @Override
    public void onPlaybackStateChanged(int playbackState) {
        if (mPlayerEventListener == null || mMediaPlayer == null) return;
        if (PlaybackLog.isEnabled()) traceMetric("state value=" + playbackState);
        if (mIsPreparing) {
            Long target = preparation.targetMs;
            if (target != null && (playbackState == Player.STATE_ENDED ||
                    (playbackState == Player.STATE_READY && getDuration() > 0 && target >= getDuration()))) {
                mIsPreparing = false;
                mMediaPlayer.pause();
                mPlayerEventListener.onError(-1, "恢复位置超出播放范围");
                return;
            }
            if (playbackState == Player.STATE_READY) {
                mIsPreparing = false;
                if (!retrying) mPlayerEventListener.onPrepared();
                retrying = false;
                if (mMediaPlayer != null && mMediaPlayer.getPlayWhenReady()) {
                    mPlayerEventListener.onInfo(MEDIA_INFO_RENDERING_START, 0);
                }
            }
            return;
        }
        switch (playbackState) {
            case Player.STATE_BUFFERING:
                mPlayerEventListener.onInfo(MEDIA_INFO_BUFFERING_START, getBufferedPercentage());
                break;
            case Player.STATE_READY:
                mPlayerEventListener.onInfo(MEDIA_INFO_BUFFERING_END, getBufferedPercentage());
                break;
            case Player.STATE_ENDED:
                mPlayerEventListener.onCompletion();
                break;
            case Player.STATE_IDLE:
                break;
        }
    }

    private void traceRetry() {
        if (!PlaybackLog.isEnabled()) return;
        PlaybackLog.info("tMs=" + android.os.SystemClock.elapsedRealtime()
                + " player=" + System.identityHashCode(this) + " event=exo_retry attempt=" + retriedTimes);
    }

    private boolean retrying;

    public void resetRetryBudget() {
        if (retriedTimes != 0) retriedTimes = 0;
    }

    private void cancelRetryTask() {
        if (retryTask == null) return;
        retryHandler.removeCallbacks(retryTask);
        retryTask = null;
    }

    private void retrySource() {
        Long target = preparation.retryTarget(mIsPreparing,
                mMediaPlayer.isCurrentMediaItemSeekable() && !mMediaPlayer.isCurrentMediaItemLive(),
                getCurrentPosition());
        retrying = retrying || !mIsPreparing;
        setResumeTarget(target);
        traceRetry();
        setDataSource(path, headers);
        prepareAsync();
    }

    private static boolean isNetworkPlaybackError(PlaybackException error) {
        int httpStatus = -1;
        Throwable cause = error.getCause();
        if (cause instanceof HttpDataSource.InvalidResponseCodeException) {
            httpStatus = ((HttpDataSource.InvalidResponseCodeException) cause).responseCode;
        }
        return ExoRetryPolicy.isRetryableNetworkError(error.errorCode, httpStatus);
    }

    @Override
    public void onPlayerError(@NonNull PlaybackException error) {
        if (mMediaPlayer == null) return;
        errorCode = error.errorCode;
        if (!isNetworkPlaybackError(error)) {
            reportError(error);
            return;
        }
        String proxyServer = Hawk.get(HawkConfig.PROXY_SERVER, "");
        String[] proxyServers = proxyServer.isEmpty() ? null : proxyServer.split("\\s+|,|;|，");
        int limit = proxyServers == null ? ExoRetryPolicy.MAX_NETWORK_RETRIES : proxyServers.length;
        if (!PlaybackPreparation.canRetry(stallRefresh, retriedTimes, limit)) {
            reportError(error);
            return;
        }
        final int retryIndex = retriedTimes;
        String[] proxy = null;
        if (proxyServers != null) {
            proxy = proxyServers[retryIndex].split(":");
            if (proxy.length != 2) {
                reportError(error);
                return;
            }
        }
        retriedTimes++;
        long delayMs = proxyServers == null ? ExoRetryPolicy.playerRetryDelayMs(retryIndex) : 0L;
        cancelRetryTask();
        final String[] proxyConfig = proxy;
        retryTask = () -> {
            retryTask = null;
            if (mMediaPlayer == null) return;
            try {
                if (proxyConfig != null) {
                    mMediaSourceHelper.setSocksProxy(proxyConfig[0], Integer.parseInt(proxyConfig[1]));
                }
                retrySource();
            } catch (Exception e) {
                reportError(error);
            }
        };
        if (delayMs > 0) {
            retryHandler.postDelayed(retryTask, delayMs);
        } else {
            retryTask.run();
        }
    }

    private void reportError(PlaybackException error) {
        if (mPlayerEventListener != null) {
            mPlayerEventListener.onError(error.errorCode, PlayerHelper.getRootCauseMessage(error));
        }
    }

    @Override
    public void onVideoSizeChanged(@NonNull VideoSize videoSize) {
        if (mPlayerEventListener != null) {
            mPlayerEventListener.onVideoSizeChanged(videoSize.width, videoSize.height);
            if (videoSize.unappliedRotationDegrees > 0) {
                mPlayerEventListener.onInfo(MEDIA_INFO_VIDEO_ROTATION_CHANGED, videoSize.unappliedRotationDegrees);
            }
        }
    }
}
