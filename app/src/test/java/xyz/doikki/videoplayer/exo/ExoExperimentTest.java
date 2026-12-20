package xyz.doikki.videoplayer.exo;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ExoExperimentTest {
    @Test public void diagnosticsOffForcesBaselineEvenWithStoredSwitches() {
        ExoExperiment experiment = ExoExperiment.of(false, true, true, true, true);
        assertFalse(experiment.plainSurfaceView);
        assertFalse(experiment.nuPlayerCodecFormat);
        assertFalse(experiment.syncCodecQueue);
        assertFalse(experiment.nativeFrameRelease);
    }

    @Test public void defaultsMatchShippedBehavior() {
        ExoExperiment experiment = ExoExperiment.of(true, false, false, false, false);
        assertFalse(experiment.plainSurfaceView);
        assertFalse(experiment.nuPlayerCodecFormat);
        assertFalse(experiment.syncCodecQueue);
        assertFalse(experiment.nativeFrameRelease);
    }

    @Test public void eachSwitchMapsToItsOwnField() {
        assertTrue(ExoExperiment.of(true, true, false, false, false).plainSurfaceView);
        assertTrue(ExoExperiment.of(true, false, true, false, false).nuPlayerCodecFormat);
        assertTrue(ExoExperiment.of(true, false, false, true, false).syncCodecQueue);
        assertTrue(ExoExperiment.of(true, false, false, false, true).nativeFrameRelease);
        assertFalse(ExoExperiment.of(true, true, false, false, false).nuPlayerCodecFormat);
    }

    @Test public void describeNamesEveryMatrixLetter() {
        assertEquals("R_plainSurfaceView=true O_nuPlayerCodecFormat=false"
                        + " A_syncCodecQueue=true T_nativeFrameRelease=false",
                ExoExperiment.of(true, true, false, true, false).describe());
    }
}
