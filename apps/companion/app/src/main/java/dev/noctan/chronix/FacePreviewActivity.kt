package dev.noctan.chronix

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Shows what a built watch face will look like before it's uploaded: the picture
 * decoded straight out of the face file (so it's exactly what the watch gets),
 * drawn in a round frame with a mock clock on top the way the watch draws it.
 * From here the user uploads it to the watch or deletes it. Nothing is sent until
 * they tap Upload.
 */
class FacePreviewActivity : AppCompatActivity() {

    private val density get() = resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()
    private fun color(id: Int) = ContextCompat.getColor(this, id)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val path = intent.getStringExtra(EXTRA_PATH)
        val file = path?.let { File(it) }
        val pad = dp(20)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(pad, dp(28), pad, pad)
            setBackgroundColor(color(R.color.chronix_bg))
        }

        col.addView(TextView(this).apply {
            text = "Preview"
            textSize = 26f; setTypeface(typeface, Typeface.BOLD)
            setTextColor(color(R.color.chronix_text))
            gravity = Gravity.START
            layoutParams = LinearLayout.LayoutParams(-1, -2)
        })
        col.addView(TextView(this).apply {
            text = file?.let { FaceStore.displayName(it) } ?: "Face"
            textSize = 14f; setTextColor(color(R.color.chronix_muted))
            gravity = Gravity.START
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(20) }
        })

        val bytes = runCatching { file?.readBytes() }.getOrNull()
        val preview = bytes?.let { PhotoFace.decodePreview(it) }
        val dim = dp(260)
        if (preview != null) {
            val frame = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(dim, dim)
            }
            frame.addView(ImageView(this).apply {
                setImageBitmap(roundify(preview, dim))
                layoutParams = FrameLayout.LayoutParams(dim, dim)
            })
            // Mock clock overlay (the watch draws the real one; this shows placement).
            frame.addView(TextView(this).apply {
                text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
                textSize = 40f; setTypeface(typeface, Typeface.BOLD); setTextColor(Color.WHITE)
                setShadowLayer(8f, 0f, 0f, Color.BLACK)
                gravity = Gravity.CENTER
                layoutParams = FrameLayout.LayoutParams(-1, -1).apply { topMargin = dp(40) }
            })
            frame.addView(TextView(this).apply {
                text = SimpleDateFormat("EEE d", Locale.getDefault()).format(Date()).uppercase()
                textSize = 14f; setTextColor(Color.WHITE); setShadowLayer(6f, 0f, 0f, Color.BLACK)
                gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
                layoutParams = FrameLayout.LayoutParams(-1, -1).apply { bottomMargin = dp(60) }
            })
            col.addView(frame)
        } else {
            col.addView(TextView(this).apply {
                text = "Couldn't read this face's picture."
                setTextColor(color(R.color.chronix_negative))
            })
        }

        col.addView(TextView(this).apply {
            text = "This is the picture from the face file itself — what the watch will show."
            textSize = 13f; setTextColor(color(R.color.chronix_muted))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dim, -2).apply { topMargin = dp(14); bottomMargin = dp(20) }
        })

        val upload = MaterialButton(this).apply {
            text = "Upload to watch"
            layoutParams = LinearLayout.LayoutParams(dim, -2)
            isEnabled = file != null
            setOnClickListener {
                file?.let {
                    ConnectionService.uploadSavedFace(this@FacePreviewActivity, it.absolutePath)
                    android.widget.Toast.makeText(this@FacePreviewActivity, "Sending to the watch…", android.widget.Toast.LENGTH_SHORT).show()
                    finish()
                }
            }
        }
        col.addView(upload)
        col.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Delete this face"
            layoutParams = LinearLayout.LayoutParams(dim, -2).apply { topMargin = dp(10) }
            setOnClickListener { runCatching { file?.delete() }; finish() }
        })

        setContentView(android.widget.ScrollView(this).apply { addView(col) })
    }

    /** Crop a square bitmap into a circle at the given pixel size. */
    private fun roundify(src: Bitmap, size: Int): Bitmap {
        val scaled = Bitmap.createScaledBitmap(src, size, size, true)
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = BitmapShader(scaled, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        }
        c.drawCircle(size / 2f, size / 2f, size / 2f, p)
        return out
    }

    companion object {
        const val EXTRA_PATH = "path"
    }
}
