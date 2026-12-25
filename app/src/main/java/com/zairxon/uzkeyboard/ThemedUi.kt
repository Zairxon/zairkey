package com.zairxon.uzkeyboard

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.view.ActionMode
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView

/** Элементы экрана настроек в цветах и шрифтах выбранной темы (без системных меню, кнопок и тостов). */
object ThemedUi {

    private fun dp(ctx: Context, v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    fun rounded(ctx: Context, color: Int, radius: Int = 10) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(ctx, radius).toFloat()
    }

    private fun ripple(ctx: Context, color: Int, pressed: Int) =
        RippleDrawable(ColorStateList.valueOf(pressed), rounded(ctx, color), null)

    fun button(ctx: Context, t: KbTheme, label: String, accent: Boolean = false) = TextView(ctx).apply {
        text = label
        textSize = 16f
        gravity = Gravity.CENTER
        typeface = Fonts.medium(ctx)
        setTextColor(if (accent) t.textOnAccent else t.text)
        background = ripple(ctx, if (accent) t.accent else t.keyNormal, t.hint)
        setPadding(dp(ctx, 16), dp(ctx, 13), dp(ctx, 16), dp(ctx, 13))
        isClickable = true
        isFocusable = true
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(ctx, 10) }
    }

    /** Короткое уведомление в стиле темы. */
    fun toast(activity: Activity, t: KbTheme, message: String) {
        val anchor = activity.window.decorView
        anchor.post {
            if (activity.isFinishing) return@post
            val view = TextView(activity).apply {
                text = message
                textSize = 14f
                typeface = Fonts.medium(activity)
                setTextColor(t.textOnAccent)
                background = rounded(activity, t.accent, 20)
                setPadding(dp(activity, 18), dp(activity, 12), dp(activity, 18), dp(activity, 12))
            }
            val popup = PopupWindow(view, -2, -2)
            popup.showAtLocation(anchor, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, dp(activity, 72))
            anchor.postDelayed({ runCatching { popup.dismiss() } }, 2200)
        }
    }

    /** Заменяет системное меню выделения/вставки поля своим — в цветах темы. */
    fun themeSelectionMenu(field: EditText, t: KbTheme) {
        val ctx = field.context
        field.highlightColor = (t.accent and 0x00FFFFFF) or 0x66000000
        if (Build.VERSION.SDK_INT >= 29) {
            field.textSelectHandle?.mutate()?.let { it.setTint(t.accent); field.setTextSelectHandle(it) }
            field.textSelectHandleLeft?.mutate()?.let { it.setTint(t.accent); field.setTextSelectHandleLeft(it) }
            field.textSelectHandleRight?.mutate()?.let { it.setTint(t.accent); field.setTextSelectHandleRight(it) }
            field.textCursorDrawable?.mutate()?.let { it.setTint(t.accent); field.textCursorDrawable = it }
        }

        var popup: PopupWindow? = null
        fun hide() {
            popup?.dismiss()
            popup = null
        }

        fun show(mode: ActionMode) {
            hide()
            if (!field.isAttachedToWindow) return
            val bar = LinearLayout(ctx).apply {
                background = rounded(ctx, t.keyNormal, 12).apply { setStroke(dp(ctx, 1), t.accent) }
                setPadding(dp(ctx, 4), dp(ctx, 4), dp(ctx, 4), dp(ctx, 4))
            }
            fun item(label: String, id: Int, close: Boolean) {
                bar.addView(TextView(ctx).apply {
                    text = label
                    textSize = 14f
                    typeface = Fonts.medium(ctx)
                    setTextColor(t.text)
                    background = ripple(ctx, t.keyNormal, t.accent)
                    setPadding(dp(ctx, 10), dp(ctx, 10), dp(ctx, 10), dp(ctx, 10))
                    setOnClickListener {
                        field.onTextContextMenuItem(id)
                        if (close) { hide(); mode.finish() }
                    }
                })
            }
            val selected = field.selectionStart != field.selectionEnd
            if (selected) {
                item("Копировать", android.R.id.copy, true)
                item("Вырезать", android.R.id.cut, true)
            }
            val clipboard = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            if (clipboard.hasPrimaryClip()) item("Вставить", android.R.id.paste, true)
            if (field.text.isNotEmpty()) item("Выделить всё", android.R.id.selectAll, false)
            if (bar.childCount == 0) return
            bar.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
            popup = PopupWindow(bar, -2, -2).apply {
                isOutsideTouchable = false
                inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
                // Над полем ввода, чтобы не закрывать текст.
                showAsDropDown(field, 0, -(field.height + bar.measuredHeight + dp(ctx, 6)))
            }
        }

        val callback = object : ActionMode.Callback {
            override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                menu.clear()
                field.post { show(mode) }
                return true
            }

            // Система может добавить свои пункты заново — убираем их, тогда её панель не видна.
            override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
                menu.clear()
                field.post { if (popup != null) show(mode) }
                return true
            }

            override fun onActionItemClicked(mode: ActionMode, item: MenuItem) = false
            override fun onDestroyActionMode(mode: ActionMode) = hide()
        }
        field.customSelectionActionModeCallback = callback
        field.customInsertionActionModeCallback = callback
    }
}
