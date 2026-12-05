package com.example.eyedistance

import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.view.View
import android.widget.LinearLayout
import androidx.core.view.ViewCompat

object AdaptiveScreenLayoutMaster {

    data class ScreenGeometry(
        val widthDp: Int,
        val heightDp: Int,
        val isSplitTwoColumn: Boolean,
        val isCompactLandscape: Boolean,
        val cutoutRect: Rect
    )

    fun analyzeScreen(rootView: View): ScreenGeometry {
        val res = rootView.resources
        val dm = res.displayMetrics
        val widthDp = (dm.widthPixels / dm.density).toInt()
        val heightDp = (dm.heightPixels / dm.density).toInt()
        val cutout = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            FoldableAndTabletBoundsMapper.getCutoutUnionRect(rootView.rootWindowInsets)
        } else Rect()

        return ScreenGeometry(
            widthDp = widthDp,
            heightDp = heightDp,
            isSplitTwoColumn = widthDp >= 600,
            isCompactLandscape = heightDp < 480 && res.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE,
            cutoutRect = cutout
        )
    }

    fun anchorNotchBioPill(pillView: View, geometry: ScreenGeometry) {
        val parentWidth = (pillView.parent as? View)?.width ?: return
        if (parentWidth <= 0) return
        val cutout = geometry.cutoutRect
        if (cutout.isEmpty) {
            pillView.translationX = 0f
            return
        }
        val screenCenter = parentWidth / 2f
        val offsetRatio = kotlin.math.abs(cutout.centerX() - screenCenter) / parentWidth.toFloat()
        if (offsetRatio > 0.15f) {
            pillView.translationX = if (cutout.centerX() < screenCenter) parentWidth * 0.18f else -parentWidth * 0.18f
        } else {
            pillView.translationX = 0f
        }
    }

    fun protectEdgeSwipeFromSystemBack(view: View) {
        val marginPx = (24 * view.resources.displayMetrics.density).toInt()
        view.post {
            if (view.width > marginPx * 2 && view.height > marginPx * 2) {
                val safeRect = Rect(marginPx, marginPx, view.width - marginPx, view.height - marginPx)
                ViewCompat.setSystemGestureExclusionRects(view, listOf(safeRect))
            }
        }
    }

    fun adaptBarrierOverlayOrientation(container: LinearLayout, geometry: ScreenGeometry) {
        container.orientation = if (geometry.isCompactLandscape) {
            LinearLayout.HORIZONTAL
        } else {
            LinearLayout.VERTICAL
        }
    }
}
