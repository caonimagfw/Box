package xyz.doikki.videoplayer.exo;

import com.github.tvbox.osc.util.HawkConfig;
import com.github.tvbox.osc.util.PlaybackLog;
import com.orhanobut.hawk.Hawk;

/**
 * Exo judder A/B switches, read once per player instance. All switches are off unless playback diagnostics
 * are enabled, so turning diagnostics off always restores the shipped behavior.
 */
public final class ExoExperiment {
    private static final ExoExperiment BASELINE = new ExoExperiment(false, false, false, false);

    public final boolean plainSurfaceView;
    public final boolean nuPlayerCodecFormat;
    public final boolean syncCodecQueue;
    public final boolean nativeFrameRelease;

    private ExoExperiment(boolean plainSurfaceView, boolean nuPlayerCodecFormat,
                          boolean syncCodecQueue, boolean nativeFrameRelease) {
        this.plainSurfaceView = plainSurfaceView;
        this.nuPlayerCodecFormat = nuPlayerCodecFormat;
        this.syncCodecQueue = syncCodecQueue;
        this.nativeFrameRelease = nativeFrameRelease;
    }

    static ExoExperiment of(boolean diagnosticsEnabled, boolean plainSurfaceView, boolean nuPlayerCodecFormat,
                            boolean syncCodecQueue, boolean nativeFrameRelease) {
        if (!diagnosticsEnabled) return BASELINE;
        return new ExoExperiment(plainSurfaceView, nuPlayerCodecFormat, syncCodecQueue, nativeFrameRelease);
    }

    public static ExoExperiment current() {
        return of(PlaybackLog.isEnabled(),
                Hawk.get(HawkConfig.EXO_DIAG_PLAIN_SURFACE_VIEW, false),
                Hawk.get(HawkConfig.EXO_DIAG_NUPLAYER_CODEC_FORMAT, false),
                Hawk.get(HawkConfig.EXO_DIAG_SYNC_CODEC_QUEUE, false),
                Hawk.get(HawkConfig.EXO_DIAG_NATIVE_FRAME_RELEASE, false));
    }

    /** Log fragment naming each switch by its A/B matrix letter. */
    public String describe() {
        return "R_plainSurfaceView=" + plainSurfaceView
                + " O_nuPlayerCodecFormat=" + nuPlayerCodecFormat
                + " A_syncCodecQueue=" + syncCodecQueue
                + " T_nativeFrameRelease=" + nativeFrameRelease;
    }
}
