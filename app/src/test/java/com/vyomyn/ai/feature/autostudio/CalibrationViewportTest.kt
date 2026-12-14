package com.vyomyn.ai.feature.autostudio

import androidx.compose.ui.geometry.Offset
import com.vyomyn.ai.ghost.api.HudRegion
import org.junit.Assert.*
import org.junit.Test

class CalibrationViewportTest {
    @Test fun fullFrameFitsExactly() {
        assertEquals(HudRegion(0.0, 0.0, 1.0, 1.0), calibrationViewport(.5, .5, 1.0))
    }
    @Test fun zoomNearBottomRightStaysInsideFrame() {
        val v = calibrationViewport(.98, .99, 4.0)
        assertEquals(.75, v.left, 1e-9)
        assertEquals(.75, v.top, 1e-9)
        assertEquals(1.0, v.right, 1e-9)
        assertEquals(1.0, v.bottom, 1e-9)
    }
    @Test fun reverseDragMapsToOriginalFrame() {
        val v = HudRegion(.75, .75, 1.0, 1.0)
        val box = requireNotNull(calibrationRegion(v, Offset(.8f, .9f), Offset(.2f, .4f)))
        assertEquals(.8, box.left, 1e-6)
        assertEquals(.85, box.top, 1e-6)
        assertEquals(.95, box.right, 1e-6)
        assertEquals(.975, box.bottom, 1e-6)
    }
    @Test fun tapIsNotASelection() {
        assertNull(calibrationRegion(calibrationViewport(.5, .5, 4.0), Offset(.5f, .5f), Offset(.5f, .5f)))
    }
}
