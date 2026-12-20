package xyz.doikki.videoplayer.exo;

import android.content.Context;
import android.media.MediaCrypto;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Handler;

import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;
import androidx.media3.common.Format;
import androidx.media3.exoplayer.ExoPlaybackException;
import androidx.media3.exoplayer.Renderer;
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer;
import androidx.media3.exoplayer.video.VideoRendererEventListener;

import com.github.tvbox.osc.util.PlaybackLog;

import java.util.ArrayList;

/**
 * MediaCodec video renderer that keeps an even release cadence on MTK TV panels with unreliable
 * Choreographer vsync timestamps, and drops frames whose timestamp does not advance (seen on 25fps-stamped
 * 24p sources); otherwise such a frame flashes for a single vsync.
 */
public final class SmoothVideoRenderer extends MediaCodecVideoRenderer {
    private static final int MAX_DROPPED_FRAMES_TO_NOTIFY = 50;

    private final FrameReleaseSmoother smoother;
    private final boolean nuPlayerCodecFormat;
    private float playbackSpeed = 1f;

    private SmoothVideoRenderer(Context context, MediaCodecAdapter.Factory adapterFactory,
                                MediaCodecSelector selector, long allowedJoiningTimeMs,
                                boolean enableDecoderFallback, @Nullable Handler eventHandler,
                                @Nullable VideoRendererEventListener eventListener, ExoExperiment experiment) {
        super(context, adapterFactory, selector, allowedJoiningTimeMs, enableDecoderFallback,
                eventHandler, eventListener, MAX_DROPPED_FRAMES_TO_NOTIFY);
        smoother = new FrameReleaseSmoother(experiment.nativeFrameRelease);
        nuPlayerCodecFormat = experiment.nuPlayerCodecFormat;
    }

    /** Replaces the default MediaCodec video renderer in place, keeping extension renderer order. */
    public static void replaceDefault(ArrayList<Renderer> renderers, Context context,
                               MediaCodecAdapter.Factory adapterFactory, MediaCodecSelector selector,
                               long allowedJoiningTimeMs, boolean enableDecoderFallback,
                               @Nullable Handler eventHandler, @Nullable VideoRendererEventListener eventListener,
                               ExoExperiment experiment) {
        for (int i = 0; i < renderers.size(); i++) {
            if (renderers.get(i).getClass() != MediaCodecVideoRenderer.class) continue;
            renderers.set(i, new SmoothVideoRenderer(context, adapterFactory, selector,
                    allowedJoiningTimeMs, enableDecoderFallback, eventHandler, eventListener, experiment));
            return;
        }
    }

    @Override
    protected MediaCodecAdapter.Configuration getMediaCodecConfiguration(MediaCodecInfo codecInfo, Format format,
                                                                         @Nullable MediaCrypto crypto,
                                                                         float codecOperatingRate) {
        MediaCodecAdapter.Configuration configuration =
                super.getMediaCodecConfiguration(codecInfo, format, crypto, codecOperatingRate);
        // NuPlayer configures the decoder without these keys; MTK may pick a different video-plane mode from them.
        if (nuPlayerCodecFormat && Build.VERSION.SDK_INT >= 29) {
            configuration.mediaFormat.removeKey(MediaFormat.KEY_PRIORITY);
            configuration.mediaFormat.removeKey(MediaFormat.KEY_MAX_WIDTH);
            configuration.mediaFormat.removeKey(MediaFormat.KEY_MAX_HEIGHT);
        }
        return configuration;
    }

    @Override
    public void setPlaybackSpeed(float currentPlaybackSpeed, float targetPlaybackSpeed) throws ExoPlaybackException {
        playbackSpeed = currentPlaybackSpeed;
        smoother.reset();
        super.setPlaybackSpeed(currentPlaybackSpeed, targetPlaybackSpeed);
    }

    @RequiresApi(21)
    @Override
    protected void renderOutputBufferV21(MediaCodecAdapter codec, int index, long presentationTimeUs, long releaseTimeNs) {
        boolean active = getState() == STATE_STARTED && playbackSpeed == 1f;
        if (smoother.shouldDrop(presentationTimeUs, active)) {
            PlaybackLog.info("exo_stale_frame_dropped ptsUs=" + presentationTimeUs);
            dropOutputBuffer(codec, index, presentationTimeUs);
            return;
        }
        long nowNs = System.nanoTime();
        if (active && PlaybackLog.isEnabled() && releaseTimeNs - nowNs < 1_000_000L) {
            PlaybackLog.info("exo_immediate_release ptsUs=" + presentationTimeUs);
        }
        long adjusted = smoother.adjust(presentationTimeUs, releaseTimeNs, nowNs, active);
        super.renderOutputBufferV21(codec, index, presentationTimeUs, adjusted);
    }
}
