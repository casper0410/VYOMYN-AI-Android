package com.vyomyn.ai.ghost.v1

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.opencv.android.OpenCVLoader
import org.opencv.core.*
import org.opencv.imgproc.Imgproc
import org.opencv.video.Video
import kotlin.math.abs

/** Synthetic native OpenCV tracking gate, not footage or exact Python-source parity. */
@RunWith(AndroidJUnit4::class)
class V1NativeLkParityTest {
    @Test fun recoveredTrackingSettingsRecoverKnownMotionAndRejectStatic() {
        assertTrue("OpenCV native library unavailable", OpenCVLoader.initLocal())
        val w = 480
        val h = 216
        val a = Mat.zeros(h, w, CvType.CV_8UC1)
        val b = Mat()
        val mask = Mat.zeros(h, w, CvType.CV_8UC1)
        val roi = mask.submat(25, 145, 45, 435)
        val transform = Mat(2, 3, CvType.CV_64F)
        try {
            roi.setTo(Scalar(255.0))
            // Repeatable, non-periodic texture with enough separated corner features.
            val random = java.util.Random(611)
            repeat(180) {
                val x = 50 + random.nextInt(375)
                val y = 30 + random.nextInt(105)
                val v = 100.0 + random.nextInt(156)
                Imgproc.rectangle(a, Point(x.toDouble(), y.toDouble()),
                    Point(x+3.0, y+3.0), Scalar(v), -1)
            }
            fun measure(next: Mat): V1MotionEvidence? {
                val corners = MatOfPoint()
                val before = MatOfPoint2f()
                val after = MatOfPoint2f()
                val status = MatOfByte()
                val errors = MatOfFloat()
                try {
                    Imgproc.goodFeaturesToTrack(a, corners, 150, .02, 7.0, mask)
                    val points = corners.toArray()
                    assertTrue(points.size in 15..150)
                    assertTrue(points.all { it.x >= 45 && it.x < 435 && it.y >= 25 && it.y < 145 })
                    before.fromArray(*points)
                    Video.calcOpticalFlowPyrLK(a, next, before, after, status, errors, Size(21.0, 21.0), 3)
                    val moved = after.toArray()
                    val valid = status.toArray()
                    val kept = points.indices.filter { valid[it].toInt() == 1 }
                    val dx = kept.map { moved[it].x - points[it].x }.toDoubleArray()
                    val dy = kept.map { moved[it].y - points[it].y }.toDoubleArray()
                    val evidence = V1Motion.evidence(40L, 1, dx, dy)
                    android.util.Log.i("GhostLk", "corners=${points.size} tracks=${kept.size} dx=${evidence?.dx} dy=${evidence?.dy}")
                    return evidence
                } finally {
                    corners.release(); before.release(); after.release(); status.release(); errors.release()
                }
            }
            for ((dx,dy) in listOf(5.0 to 0.0, -4.0 to 3.0, 0.0 to -5.0)) {
                transform.put(0,0,1.0,0.0,dx,0.0,1.0,dy)
                Imgproc.warpAffine(a,b,transform,Size(w.toDouble(),h.toDouble()))
                val got = checkNotNull(measure(b))
                assertTrue("dx=${got.dx}, expected=$dx", abs(got.dx-dx) <= .25)
                assertTrue("dy=${got.dy}, expected=$dy", abs(got.dy-dy) <= .25)
            }
            assertNull(measure(a))
        } finally {
            roi.release(); mask.release(); a.release(); b.release(); transform.release()
        }
    }
}
