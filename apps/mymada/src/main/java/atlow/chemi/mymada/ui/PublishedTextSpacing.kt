package atlow.chemi.mymada.ui

import android.os.Build
import android.text.BoringLayout
import android.text.TextDirectionHeuristics
import android.view.View
import android.widget.TextView

/** Preserve target29's StaticLayout/BoringLayout distinction for popup/history/headings. */
internal fun TextView.matchPublishedSpacing(widthMeasureSpec: Int) {
    if (Build.VERSION.SDK_INT >= 28) {
        val direction = if (layoutDirection == View.LAYOUT_DIRECTION_RTL)
            TextDirectionHeuristics.FIRSTSTRONG_RTL else TextDirectionHeuristics.FIRSTSTRONG_LTR
        val boring = BoringLayout.isBoring(text, paint)
        setFallbackLineSpacing(direction.isRtl(text, 0, text.length) || boring == null ||
            boring.width > View.MeasureSpec.getSize(widthMeasureSpec) - compoundPaddingLeft - compoundPaddingRight)
    }
}
