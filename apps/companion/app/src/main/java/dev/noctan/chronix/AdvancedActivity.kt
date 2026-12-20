package dev.noctan.chronix

import android.annotation.SuppressLint
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton

/**
 * Advanced screen: the technical log and the developer actions. Kept off the home
 * screen so the everyday app stays simple. Nothing here sends anything new to the
 * watch — the byte preview only shows what a command would look like.
 */
class AdvancedActivity : AppCompatActivity() {

    private val main = Handler(Looper.getMainLooper())
    private lateinit var logView: TextView
    private val onLog: (String) -> Unit = { line -> main.post { logView.append("\n$line") } }
    private val density get() = resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    @SuppressLint("SetTextI18n")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = dp(20)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dp(24), pad, pad)
        }

        col.addView(TextView(this).apply {
            text = "Advanced"
            textSize = 26f; setTypeface(typeface, Typeface.BOLD)
            setTextColor(color(R.color.chronix_text))
            setPadding(0, 0, 0, dp(16))
        })

        col.addView(outlined("Send a test notification") {
            Log.ring("Test notification tapped")
            ConnectionService.sendTestNotification(this)
        })
        col.addView(outlined("Preview command bytes") {
            val t = TitanCommands.timeSync()
            Log.ring("time-sync → 0x27F1: ${TitanCommands.hex(t.bytes)}")
            val n = TitanCommands.notification("Chronix test", "Hello from Chronix", 0x40)
            Log.ring("notification → 0x27F6: ${TitanCommands.hex(n.bytes)}")
        })
        col.addView(outlined("Copy log") {
            val cm = getSystemService(android.content.ClipboardManager::class.java)
            cm.setPrimaryClip(android.content.ClipData.newPlainText("chronix log", Log.snapshot()))
            android.widget.Toast.makeText(this, "Log copied", android.widget.Toast.LENGTH_SHORT).show()
        })

        col.addView(TextView(this).apply {
            text = "LOG"; textSize = 12f; letterSpacing = 0.08f
            setTextColor(color(R.color.chronix_muted)); setPadding(dp(4), dp(16), 0, dp(8))
        })

        logView = TextView(this).apply {
            setTextIsSelectable(true); textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextColor(color(R.color.chronix_text))
            text = Log.snapshot()
        }
        col.addView(logView)

        setContentView(ScrollView(this).apply {
            setBackgroundColor(color(R.color.chronix_bg))
            addView(col)
        })

        Log.observe(onLog)
    }

    private fun outlined(text: String, onClick: () -> Unit) =
        MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            this.text = text
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }
            setOnClickListener { onClick() }
        }

    private fun color(id: Int) = ContextCompat.getColor(this, id)

    override fun onDestroy() { Log.unobserve(onLog); super.onDestroy() }
}
