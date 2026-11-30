package dev.kestrel.testapp

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The sensitive fields of the "Ask Kestrel?" offer's tests (design spec, section 22.7.2): a plain Name field, a Card
 * number field (the credentials category by its name, section 12.2), a Secret note that marks itself as data-sensitive
 * (from Android 14), and a Password field. A focusable Start button takes the first focus, so that no field has it, and
 * the keyboard stays hidden until a field asks for it. Started with `--es focus name|card|secret|password`, that field
 * takes the focus with the keyboard hidden. While the page is open, the broadcast [ACTION] with `--es change password`
 * turns the Name field into a password field and gives it the focus with the keyboard hidden, and with `--es change
 * focus` gives the Name field the focus and shows the keyboard. The status line says what changed.
 */
class SensitiveActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var name: EditText

    private val changes = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = change(intent.getStringExtra(EXTRA_CHANGE))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        val page = fixturePage("Sensitive fixture")
        status = page.addStatus()
        val start = Button(this).apply {
            text = "Start"
            isFocusableInTouchMode = true
        }.also(page::addView)
        name = page.field(R.id.sensitive_name, "Name", InputType.TYPE_CLASS_TEXT)
        val card = page.field(R.id.sensitive_card, "Card number", InputType.TYPE_CLASS_TEXT)
        val secret = page.field(R.id.sensitive_secret, "Secret note", InputType.TYPE_CLASS_TEXT)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) secret.setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES)
        val password = page.field(R.id.sensitive_password, "Password", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val focused = mapOf("name" to name, "card" to card, "secret" to secret, "password" to password)[intent.getStringExtra(EXTRA_FOCUS)]
        (focused ?: start).requestFocus()
        registerReceiver(changes, IntentFilter(ACTION), RECEIVER_EXPORTED)
    }

    override fun onDestroy() {
        unregisterReceiver(changes)
        super.onDestroy()
    }

    private fun LinearLayout.field(id: Int, hint: String, type: Int): EditText = EditText(context).apply {
        this.id = id
        this.hint = hint
        inputType = type
        isSingleLine = true
    }.also(::addView)

    private fun change(what: String?) {
        val keyboard = getSystemService(InputMethodManager::class.java)
        when (what) {
            "password" -> {
                name.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                name.requestFocus()
                keyboard.hideSoftInputFromWindow(name.windowToken, 0)
                status.text = "Name is a password field"
            }
            "focus" -> {
                name.requestFocus()
                keyboard.showSoftInput(name, InputMethodManager.SHOW_IMPLICIT)
                status.text = "Name has the focus"
            }
        }
    }

    companion object {
        const val ACTION = "dev.kestrel.testapp.SENSITIVE"
        const val EXTRA_CHANGE = "change"
        const val EXTRA_FOCUS = "focus"
    }
}
