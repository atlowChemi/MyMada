package atlow.chemi.mymada.helpers

import android.content.Context
import android.graphics.drawable.Drawable

open class UtilsJava {
    companion object {
        @JvmStatic fun getDrawable(context: Context, id: Int): Drawable? =
            context.getDrawable(id)

        @JvmStatic fun getColorWrapper(context: Context, id: Int): Int =
            context.getColor(id)
    }
}
