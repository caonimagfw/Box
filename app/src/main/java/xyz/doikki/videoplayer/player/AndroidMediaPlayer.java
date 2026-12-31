package xyz.doikki.videoplayer.player;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.PersistableBundle;
import android.os.SystemClock;
import android.view.Surface;
import android.view.SurfaceHolder;

import com.github.tvbox.osc.util.PlaybackLog;
import com.github.tvbox.osc.player.TrackInfo;
import com.github.tvbox.osc.player.TrackInfoBean;
import com.github.tvbox.osc.util.PlayerHelper;

import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import xyz.doikki.videoplayer.util.PlayerUtils;
/**
 * 封装系统的MediaPlayer，不推荐，系统的MediaPlayer兼容性较差，建议使用IjkPlayer或者ExoPlayer
 */
public class AndroidMediaPlayer extends AbstractPlayer implements MediaPlayer.OnErrorListener,
        MediaPlayer.OnCompletionListener, MediaPlayer.OnInfoListener,
        MediaPlayer.OnBufferingUpdateListener, MediaPlayer.OnPreparedListener,
        MediaPlayer.OnVideoSizeChangedListener {

    protected MediaPlayer mMediaPlayer;
    private int mBufferedPercent;
    protected Context mAppContext;
    private boolean mIsPreparing;
    private boolean renderedVideo;
    private boolean startedAudioOnly;
    private boolean unsupportedMedia;
    private boolean transientReadError;
    private boolean surfaceAttached;
    private boolean pendingStartForSurface;
    private boolean vodSmoothing;
    private SurfaceHolder boundHolder;
    private Surface boundSurface;

    public void enableVodSmoothing() {
        vodSmoothing = true;
        playbackSource.enableSegmentValidation();
        PlaybackLog.info("event=system_vod_smoothing enabled=true");
    }

    private void clearDisplayBinding() {
        boundHolder = null;
        boundSurface = null;
    }

    private static final long RELEASE_WAIT_TIMEOUT_MS = 500;
    private static final ExecutorService RELEASE_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "system-media-release");
        thread.setDaemon(true);
        return thread;
    });

    public boolean hasStartedPlayback() {
        return renderedVideo || startedAudioOnly;
    }

    public boolean isUnsupportedMedia() {
        return unsupportedMedia;
    }

    public boolean isTransientReadError() {
        return transientReadError;
    }
    private int mBufferingStartCount;
    private int mBufferingEndCount;
    private long mBufferingStartElapsedMs;
    private long mBufferingTotalMs;

    public AndroidMediaPlayer(Context context) {
        mAppContext = context.getApplicationContext();
    }

    @Override
    public void initPlayer() {
        mMediaPlayer = new MediaPlayer();
        setOptions();
        mMediaPlayer.setAudioStreamType(AudioManager.STREAM_MUSIC);
        mMediaPlayer.setOnErrorListener(this);
        mMediaPlayer.setOnCompletionListener(this);
        mMediaPlayer.setOnInfoListener(this);
        mMediaPlayer.setOnBufferingUpdateListener(this);
        mMediaPlayer.setOnPreparedListener(this);
        mMediaPlayer.setOnVideoSizeChangedListener(this);
    }

    private final com.github.tvbox.osc.server.PlaybackHttpProxy.Session playbackSource =
            new com.github.tvbox.osc.server.PlaybackHttpProxy.Session();

    private int hlsPrefetchThreads;
    private long recoveryBudgetMillis = -1;

    public void configureVodPrefetch(int threads, long recoveryBudgetMillis) {
        hlsPrefetchThreads = threads;
        this.recoveryBudgetMillis = recoveryBudgetMillis;
    }

    @Override
    public void setDataSource(String path, Map<String, String> headers) {
        renderedVideo = false;
        startedAudioOnly = false;
        unsupportedMedia = false;
        transientReadError = false;
        try {
            String source = playbackSource.wrap(path, headers, hlsPrefetchThreads, recoveryBudgetMillis);
            mMediaPlayer.setDataSource(mAppContext, Uri.parse(source), path != null && path.equals(source) ? headers : null);
        } catch (Exception e) {
            mPlayerEventListener.onError(-1, PlayerHelper.getRootCauseMessage(e));
        }
    }

    @Override
    public void setDataSource(AssetFileDescriptor fd) {
        playbackSource.close();
        try {
            mMediaPlayer.setDataSource(fd.getFileDescriptor(), fd.getStartOffset(), fd.getLength());
        } catch (Exception e) {
            mPlayerEventListener.onError(-1, PlayerHelper.getRootCauseMessage(e));
        }
    }

    @Override
    public void start() {
        if (!preparation.requestPlay(true)) return;
        if (preparation.controlsStart() && !hasStartedPlayback()) {
            startPrepared(mMediaPlayer);
            return;
        }
        try {
            mMediaPlayer.start();
        } catch (IllegalStateException e) {
            mPlayerEventListener.onError(-1, PlayerHelper.getRootCauseMessage(e));
        }
    }

    @Override
    public void pause() {
        if (!preparation.requestPlay(false)) return;
        try {
            mMediaPlayer.pause();
        } catch (IllegalStateException e) {
            mPlayerEventListener.onError(-1, PlayerHelper.getRootCauseMessage(e));
        }
    }

    @Override
    public void stop() {
        preparation.cancel();
        try {
            mMediaPlayer.stop();
        } catch (IllegalStateException e) {
            mPlayerEventListener.onError(-1, PlayerHelper.getRootCauseMessage(e));
        }
    }

    @Override
    public void prepareAsync() {
        try {
            PlaybackPreparation attempt = preparation;
            mMediaPlayer.setOnSeekCompleteListener(mp -> {
                if (mp == mMediaPlayer) handleSeekComplete(attempt);
            });
            mIsPreparing = true;
            mMediaPlayer.prepareAsync();
        } catch (IllegalStateException e) {
            mPlayerEventListener.onError(-1, PlayerHelper.getRootCauseMessage(e));
        }
    }

    @Override
    public void reset() {
        playbackSource.close();
        stop();
        resetPreparation();
        clearDisplayBinding();
        surfaceAttached = false;
        pendingStartForSurface = false;
        mMediaPlayer.reset();
        mMediaPlayer.setSurface(null);
        mMediaPlayer.setDisplay(null);
        mMediaPlayer.setVolume(1, 1);
    }

    @Override
    public boolean isPlaying() {
        return mMediaPlayer.isPlaying();
    }

    @Override
    public void seekTo(long time) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                // 续播与定位对齐前一个关键帧，避免 SEEK_CLOSEST 逐帧解码导致首帧黑屏与卡顿。
                mMediaPlayer.seekTo(time, MediaPlayer.SEEK_PREVIOUS_SYNC);
            } else {
                if (time > Integer.MAX_VALUE) {
                    preparation.cancel();
                    mPlayerEventListener.onError(-1, "恢复位置超出播放范围");
                    return;
                }
                mMediaPlayer.seekTo((int) time);
            }
        } catch (IllegalStateException e) {
            preparation.cancel();
            mPlayerEventListener.onError(-1, PlayerHelper.getRootCauseMessage(e));
        }
    }

    @Override
    public void release() {
        preparation.cancel();
        playbackSource.close();
        MediaPlayer mediaPlayer = mMediaPlayer;
        mMediaPlayer = null;
        clearDisplayBinding();
        surfaceAttached = false;
        pendingStartForSurface = false;
        if (mediaPlayer == null) return;
        if (PlaybackLog.isEnabled()) {
            logDebugMetricsSummary(mediaPlayer);
        }
        mediaPlayer.setOnErrorListener(null);
        mediaPlayer.setOnCompletionListener(null);
        mediaPlayer.setOnInfoListener(null);
        mediaPlayer.setOnBufferingUpdateListener(null);
        mediaPlayer.setOnSeekCompleteListener(null);
        mediaPlayer.setOnPreparedListener(null);
        mediaPlayer.setOnVideoSizeChangedListener(null);
        try {
            mediaPlayer.stop();
        } catch (IllegalStateException ignored) {
            // stop() 拒绝空闲或错误状态；仍需释放资源。
            // https://developer.android.com/reference/android/media/MediaPlayer#stop()
        }
        // Serialize release on one worker and wait briefly so the next player does not collide with
        // a still-held TV hardware decoder; a stalled release continues asynchronously after the timeout.
        Future<?> releaseTask = RELEASE_EXECUTOR.submit(() -> {
            try {
                mediaPlayer.release();
            } catch (Exception e) {
                e.printStackTrace();
            }
        });
        try {
            releaseTask.get(RELEASE_WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception ignored) {
        }
    }

    @Override
    public long getCurrentPosition() {
        return mMediaPlayer.getCurrentPosition();
    }

    @Override
    public long getDuration() {
        return mMediaPlayer.getDuration();
    }

    @Override
    public int getBufferedPercentage() {
        return mBufferedPercent;
    }

    @Override
    public void setSurface(Surface surface) {
        MediaPlayer player = mMediaPlayer;
        if (player == null) return;
        clearDisplayBinding();
        try {
            player.setSurface(surface);
        } catch (Exception e) {
            if (surface == null) return;
            mPlayerEventListener.onError(-1, PlayerHelper.getRootCauseMessage(e));
            return;
        }
        surfaceAttached = surface != null && surface.isValid();
        maybeStartAfterSurface(player);
    }

    @Override
    public void setDisplay(SurfaceHolder holder) {
        MediaPlayer player = mMediaPlayer;
        if (player == null) return;
        if (vodSmoothing && holder != null && holder == boundHolder && surfaceAttached
                && boundSurface != null && boundSurface == holder.getSurface() && boundSurface.isValid()) {
            maybeStartAfterSurface(player);
            return;
        }
        clearDisplayBinding();
        try {
            player.setDisplay(holder);
        } catch (Exception e) {
            if (holder == null) return;
            mPlayerEventListener.onError(-1, PlayerHelper.getRootCauseMessage(e));
            return;
        }
        Surface surface = holder == null ? null : holder.getSurface();
        surfaceAttached = surface != null && surface.isValid();
        if (vodSmoothing && surfaceAttached) {
            boundHolder = holder;
            boundSurface = surface;
        }
        maybeStartAfterSurface(player);
    }

    private void maybeStartAfterSurface(MediaPlayer player) {
        if (!pendingStartForSurface || !surfaceAttached || player != mMediaPlayer) return;
        pendingStartForSurface = false;
        startPrepared(player);
    }

    @Override
    public void setVolume(float v1, float v2) {
        mMediaPlayer.setVolume(v1, v2);
    }

    @Override
    public void setLooping(boolean isLooping) {
        mMediaPlayer.setLooping(isLooping);
    }

    @Override
    public void setOptions() {
    }

    @Override
    public void setSpeed(float speed) {
        // only support above Android M
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                android.media.PlaybackParams params = mMediaPlayer.getPlaybackParams();
                if (vodSmoothing && speed == 1f) {
                    try {
                        if (params.getSpeed() == 1f) return;
                    } catch (IllegalStateException unsetSpeed) {
                        // 未初始化的倍速不能视为正常倍速，仍需应用用户设置。
                        PlaybackLog.info("event=system_speed_unset");
                    }
                }
                mMediaPlayer.setPlaybackParams(params.setSpeed(speed));
            } catch (Exception e) {
                mPlayerEventListener.onError(-1, PlayerHelper.getRootCauseMessage(e));
            }
        }
    }

    @Override
    public float getSpeed() {
        // only support above Android M
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                float speed = mMediaPlayer.getPlaybackParams().getSpeed();
                if (speed == 0f) speed = 1f;
                return speed;
            } catch (Exception e) {
                return 1f;
            }
        }
        return 1f;
    }

    @Override
    public long getTcpSpeed() {
        return PlayerUtils.getNetSpeed(mAppContext);
    }

    @Override
    public boolean onError(MediaPlayer mp, int what, int extra) {
        if (mp != mMediaPlayer) return true;
        preparation.cancel();
        pendingStartForSurface = false;
        unsupportedMedia = what == MediaPlayer.MEDIA_ERROR_UNSUPPORTED || extra == MediaPlayer.MEDIA_ERROR_UNSUPPORTED
                || what == MediaPlayer.MEDIA_ERROR_MALFORMED || extra == MediaPlayer.MEDIA_ERROR_MALFORMED;
        transientReadError = what == MediaPlayer.MEDIA_ERROR_IO || extra == MediaPlayer.MEDIA_ERROR_IO
                || what == MediaPlayer.MEDIA_ERROR_TIMED_OUT || extra == MediaPlayer.MEDIA_ERROR_TIMED_OUT;
        if (PlaybackLog.isEnabled()) {
            PlaybackLog.info("SystemPlayerError player=" + System.identityHashCode(this) + " elapsedMs="
                    + SystemClock.elapsedRealtime() + " what=" + what + " extra=" + extra);
        }
        mPlayerEventListener.onError(-1, "未知播放错误");
        return true;
    }

    @Override
    public void onCompletion(MediaPlayer mp) {
        if (mp != mMediaPlayer) return;
        if (recoveryBudgetMillis >= 0 && !hasStartedPlayback()) {
            mPlayerEventListener.onError(-1, "未知播放错误");
            return;
        }
        mPlayerEventListener.onCompletion();
    }

    @Override
    public boolean onInfo(MediaPlayer mp, int what, int extra) {
        if (mp != mMediaPlayer) return true;
        if (preparation.controlsStart() && !preparation.acceptPosition()
                && (what == MEDIA_INFO_BUFFERING_START || what == MEDIA_INFO_BUFFERING_END
                || what == MEDIA_INFO_RENDERING_START)) return true;
        if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
            renderedVideo = true;
            playbackSource.clearHlsRecoveryDeadline();
        }
        if (PlaybackLog.isEnabled()) {
            if (what == AbstractPlayer.MEDIA_INFO_BUFFERING_START) {
                mBufferingStartCount++;
                mBufferingStartElapsedMs = SystemClock.elapsedRealtime();
            } else if (what == AbstractPlayer.MEDIA_INFO_BUFFERING_END) {
                mBufferingEndCount++;
                if (mBufferingStartElapsedMs > 0L) {
                    mBufferingTotalMs += Math.max(0L, SystemClock.elapsedRealtime() - mBufferingStartElapsedMs);
                    mBufferingStartElapsedMs = 0L;
                }
            }
        }
        //解决MEDIA_INFO_VIDEO_RENDERING_START多次回调问题
        if (what == AbstractPlayer.MEDIA_INFO_RENDERING_START) {
            if (mIsPreparing) {
                mPlayerEventListener.onInfo(what, extra);
                mIsPreparing = false;
            }
        } else {
            mPlayerEventListener.onInfo(what, extra);
        }
        return true;
    }

    private static String readFrameCounter(PersistableBundle metrics, String key) {
        try {
            // Android 12 的 NuPlayer 写入 Long，getInt 会把类型不匹配误报成零。
            return FrameCounter.format(metrics.get(key));
        } catch (RuntimeException e) {
            return "unavailable";
        }
    }

    private void logDebugMetricsSummary(MediaPlayer mp) {
        if (mBufferingStartElapsedMs > 0L) {
            mBufferingTotalMs += Math.max(0L, SystemClock.elapsedRealtime() - mBufferingStartElapsedMs);
            mBufferingStartElapsedMs = 0L;
        }
        String frames = "unavailable";
        String dropped = "unavailable";
        String mime = "unavailable";
        String size = "unavailable";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                PersistableBundle metrics = mp.getMetrics();
                if (metrics != null) {
                    frames = readFrameCounter(metrics, MediaPlayer.MetricsConstants.FRAMES);
                    dropped = readFrameCounter(metrics, MediaPlayer.MetricsConstants.FRAMES_DROPPED);
                    if (metrics.containsKey(MediaPlayer.MetricsConstants.MIME_TYPE_VIDEO)) {
                        String m = metrics.getString(MediaPlayer.MetricsConstants.MIME_TYPE_VIDEO);
                        if (m != null && !m.isEmpty()) mime = m;
                    }
                    if (metrics.containsKey(MediaPlayer.MetricsConstants.WIDTH)
                            && metrics.containsKey(MediaPlayer.MetricsConstants.HEIGHT)) {
                        size = metrics.getInt(MediaPlayer.MetricsConstants.WIDTH) + "x"
                                + metrics.getInt(MediaPlayer.MetricsConstants.HEIGHT);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        PlaybackLog.info("SystemPlayerMetrics player=" + System.identityHashCode(this)
                + " tMs=" + SystemClock.elapsedRealtime() + " scope=release"
                + " buf701=" + mBufferingStartCount
                + " buf702=" + mBufferingEndCount
                + " bufMs=" + mBufferingTotalMs
                + " frames=" + frames
                + " dropped=" + dropped
                + " mime=" + mime
                + " size=" + size);
    }

    @Override
    public void onBufferingUpdate(MediaPlayer mp, int percent) {
        mBufferedPercent = percent;
    }

    @Override
    public void onPrepared(MediaPlayer mp) {
        if (mp == mMediaPlayer) handlePrepared(preparation);
    }

    @Override
    protected void onPlaybackReady() {
        PlaybackPreparation attempt = preparation;
        super.onPlaybackReady();
        if (attempt == preparation && attempt.shouldStart()) startPrepared(mMediaPlayer);
    }

    private void startPrepared(MediaPlayer mp) {
        if (mp == null || mp != mMediaPlayer) return;
        if (isVideo() && !surfaceAttached) {
            pendingStartForSurface = true;
            return;
        }
        pendingStartForSurface = false;
        try {
            mp.start();
        } catch (IllegalStateException e) {
            mPlayerEventListener.onError(-1, PlayerHelper.getRootCauseMessage(e));
            return;
        }
        if (mp != mMediaPlayer) return;
        // 修复播放纯音频时状态出错问题
        if (!isVideo()) {
            startedAudioOnly = isAudioOnlyPlaying(mp);
            if (startedAudioOnly) playbackSource.clearHlsRecoveryDeadline();
            mPlayerEventListener.onInfo(AbstractPlayer.MEDIA_INFO_RENDERING_START, 0);
        }
    }

    private boolean isAudioOnlyPlaying(MediaPlayer player) {
        try {
            if (!player.isPlaying()) return false;
            boolean audio = false;
            for (MediaPlayer.TrackInfo track : player.getTrackInfo()) {
                if (track.getTrackType() == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_VIDEO) return false;
                audio |= track.getTrackType() == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO;
            }
            return audio;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private boolean isVideo() {
        try {
            MediaPlayer.TrackInfo[] trackInfo = mMediaPlayer.getTrackInfo();
            for (MediaPlayer.TrackInfo info :
                    trackInfo) {
                if (info.getTrackType() == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_VIDEO) {
                    return true;
                }
            }
        } catch (Exception e) {
            return false;
        }
        return false;
    }

    @Override
    public void onVideoSizeChanged(MediaPlayer mp, int width, int height) {
        if (mp != mMediaPlayer) return;
        int videoWidth = mp.getVideoWidth();
        int videoHeight = mp.getVideoHeight();
        if (videoWidth != 0 && videoHeight != 0) {
            mPlayerEventListener.onVideoSizeChanged(videoWidth, videoHeight);
        }
    }

    public TrackInfo getTrackInfo() {
        try {
            if (mMediaPlayer == null) return null;
            MediaPlayer.TrackInfo[] trackInfoArray = mMediaPlayer.getTrackInfo();
            if (trackInfoArray == null || trackInfoArray.length == 0) return null;
            TrackInfo data = new TrackInfo();
            int audioSelected = -1;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                try {
                    audioSelected = mMediaPlayer.getSelectedTrack(MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO);
                } catch (Exception ignored) {}
            }
            int index = 0;
            for (MediaPlayer.TrackInfo info : trackInfoArray) {
                int trackType = info.getTrackType();
                if (trackType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO) {
                    String language = info.getLanguage();
                    String trackName = (data.getAudio().size() + 1) + "：" + (language != null && !language.isEmpty() && !language.equals("und") ? language : "音轨" + (data.getAudio().size() + 1));
                    TrackInfoBean t = new TrackInfoBean();
                    t.name = trackName;
                    t.language = language != null ? language : "";
                    t.trackId = index;
                    t.selected = index == audioSelected;
                    data.addAudio(t);
                }
                index++;
            }
            return data;
        } catch (Exception e) {
            e.printStackTrace();
            return null;
        }
    }

    public void setTrack(int trackIndex) {
        try {
            mMediaPlayer.selectTrack(trackIndex);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }
}