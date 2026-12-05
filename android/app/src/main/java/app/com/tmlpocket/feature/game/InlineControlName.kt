package app.com.tmlpocket.feature.game

import android.graphics.Rect
import android.graphics.RectF
import android.text.InputFilter
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import androidx.core.widget.doAfterTextChanged
import org.json.JSONObject
import kotlin.math.roundToInt

/** A real IME target positioned over the value half of the in-game property row. */
internal class InlineControlName(private val activity: GameActivity) {
    private var editor: EditText? = null
    private var previousSoftInputMode = 0
    private var token = 0
    val active get() = editor != null
    private external fun publish(token: Int, value: String, start: Int, end: Int, finished: Boolean)

    fun open(id: Int, options: JSONObject, surface: View) {
        close()
        token = id
        val host = activity.findViewById<FrameLayout>(android.R.id.content)
        val rect = RectF(options.getDouble("x").toFloat(), options.getDouble("y").toFloat(),
            options.getDouble("right").toFloat(), options.getDouble("bottom").toFloat())
        val field = object : EditText(activity) {
            override fun onSelectionChanged(selStart: Int, selEnd: Int) {
                super.onSelectionChanged(selStart, selEnd)
                if (editor === this) publish(id, text.toString(), selStart, selEnd, false)
            }

            override fun onKeyPreIme(keyCode: Int, event: KeyEvent): Boolean {
                if (keyCode != KeyEvent.KEYCODE_BACK) return super.onKeyPreIme(keyCode, event)
                if (event.action == KeyEvent.ACTION_UP) close()
                return true
            }
        }
        previousSoftInputMode = activity.window.attributes.softInputMode
        // Pan the game and its transparent editor together if the keyboard covers this row.
        activity.window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN)
        editor = field
        field.setSingleLine(true)
        field.inputType = InputType.TYPE_CLASS_TEXT
        field.imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        field.filters = arrayOf(InputFilter.LengthFilter(64))
        field.gravity = Gravity.CENTER_VERTICAL or Gravity.RIGHT
        field.background = null
        // Keep the IME target active while the game renders its own font and selection.
        field.alpha = 0f
        field.hint = options.getString("hint")
        field.setText(options.getString("value"))
        field.setSelection(field.length())
        field.doAfterTextChanged { if (editor === field) publish(id, it.toString(), field.selectionStart, field.selectionEnd, false) }
        field.setOnEditorActionListener { _, action, event ->
            val done = action == EditorInfo.IME_ACTION_DONE || (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_UP)
            if (done) close()
            done
        }
        fun position() {
            val origin = IntArray(2); val offset = IntArray(2)
            surface.getLocationOnScreen(origin); host.getLocationOnScreen(offset)
            val h = (rect.height() * surface.height).roundToInt().coerceAtLeast(1)
            val w = (rect.width() * surface.width).roundToInt().coerceAtLeast(1)
            field.setTextSize(TypedValue.COMPLEX_UNIT_PX, h * .52f)
            field.setPadding((h * .12f).toInt(), 0, (h * .12f).toInt(), 0)
            field.layoutParams = FrameLayout.LayoutParams(w, h, Gravity.TOP or Gravity.LEFT).apply {
                leftMargin = origin[0] - offset[0] + (rect.left * surface.width).roundToInt()
                topMargin = origin[1] - offset[1] + (rect.top * surface.height).roundToInt()
            }
        }
        host.addView(field)
        position()
        val listener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> if (editor === field) position() }
        surface.addOnLayoutChangeListener(listener)
        field.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) { surface.removeOnLayoutChangeListener(listener) }
        })
        field.requestFocus()
        field.post { if (editor === field) activity.getSystemService(InputMethodManager::class.java).showSoftInput(field, InputMethodManager.SHOW_IMPLICIT) }
    }

    fun outside(event: MotionEvent) {
        val field = editor ?: return
        if (event.actionMasked != MotionEvent.ACTION_DOWN) return
        val visible = Rect(); field.getGlobalVisibleRect(visible)
        if (!visible.contains(event.rawX.toInt(), event.rawY.toInt())) close()
    }

    fun close(id: Int = token) {
        val field = editor ?: return
        if (token != id) return
        editor = null
        publish(id, field.text.toString(), field.selectionStart, field.selectionEnd, true)
        activity.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(field.windowToken, 0)
        (field.parent as? FrameLayout)?.removeView(field)
        activity.window.setSoftInputMode(previousSoftInputMode)
        activity.restoreGameFocus()
    }
}
