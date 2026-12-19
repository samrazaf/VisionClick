package com.visionclick.app

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/** Petits constructeurs de vues (thème sombre) partagés par l'écran principal et les éditeurs. */
class Ui(val c: Context) {
    val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    val MUTED = 0xFFB8C4D8.toInt()
    val GREEN = 0xFFBBF7D0.toInt()
    val ORANGE = 0xFFFDE68A.toInt()

    fun dp(v: Int): Int = (v * c.resources.displayMetrics.density).toInt()

    fun sectionTitle(value: String) = TextView(c).apply {
        text = value; textSize = 18f; setTextColor(Color.WHITE); setTypeface(null, Typeface.BOLD)
        setPadding(0, dp(22), 0, dp(8))
    }

    fun label(value: String, size: Float, color: Int) = TextView(c).apply {
        text = value; textSize = size; setTextColor(color); setPadding(0, dp(4), 0, dp(5))
    }

    fun input(value: String, hintText: String) = EditText(c).apply {
        setText(value); hint = hintText; textSize = 15f; setSingleLine(true)
        setTextColor(Color.WHITE); setHintTextColor(0xFF9EACC2.toInt())
        setPadding(dp(12), dp(10), dp(12), dp(10)); setBackgroundColor(0xFF18243A.toInt())
        layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(8) }
    }

    fun numberInput(value: String, hintText: String) = input(value, hintText).apply {
        inputType = InputType.TYPE_CLASS_NUMBER
    }

    fun actionButton(title: String, primary: Boolean, action: () -> Unit) = Button(c).apply {
        text = title; isAllCaps = false; textSize = 14f
        setTextColor(Color.WHITE)
        background = GradientDrawable().apply {
            setColor(if (primary) 0xFF2866B2.toInt() else 0xFF34445E.toInt())
            cornerRadius = dp(10).toFloat()
        }
        setOnClickListener { action() }
        layoutParams = LinearLayout.LayoutParams(MATCH, dp(50)).apply { topMargin = dp(5); bottomMargin = dp(5) }
    }

    fun buttonRow(vararg buttons: Button) = LinearLayout(c).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
        buttons.forEachIndexed { i, b ->
            b.layoutParams = LinearLayout.LayoutParams(0, dp(50), 1f).apply {
                topMargin = dp(5); bottomMargin = dp(5)
                if (i > 0) leftMargin = dp(8)
            }
            addView(b)
        }
    }

    fun check(label: String, checked: Boolean) = CheckBox(c).apply {
        text = label; isChecked = checked; setTextColor(Color.WHITE); textSize = 14f
        setPadding(dp(4), dp(8), dp(4), dp(8))
    }

    fun card() = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(10), dp(12), dp(10))
        setBackgroundColor(0xFF18243A.toInt())
        layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(8) }
    }
}
