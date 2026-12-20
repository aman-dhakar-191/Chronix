package dev.noctan.chronix

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Switch
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/**
 * Lets the user turn phone-notification forwarding on and pick which apps forward.
 * Forwarding is off until they switch it on here, so nothing leaves the phone by
 * default. It points them to grant notification access (Android requires it), and
 * lists launchable apps with the ones they'll likely want first.
 */
class NotificationSettingsActivity : AppCompatActivity() {

    private lateinit var all: List<Pair<String, String>>    // package to label, display order
    private var shown: List<Pair<String, String>> = emptyList()
    private lateinit var listView: ListView
    private lateinit var adapter: ArrayAdapter<String>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }

        val warn = TextView(this).apply {
            text = "Heads up: turn off Device Notifications in the Titan Smart app, or each alert will show on the watch twice — once from it and once from Chronix."
        }
        val grant = Button(this).apply { text = "Grant notification access" }
        grant.setOnClickListener { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }

        val sw = Switch(this).apply {
            text = "Forward notifications to watch"
            isChecked = NotificationPrefs.isEnabled(this@NotificationSettingsActivity)
        }
        sw.setOnCheckedChangeListener { _, on -> NotificationPrefs.setEnabled(this, on) }

        val search = EditText(this).apply { hint = "Search apps" }
        val pick = TextView(this).apply { text = "Apps to forward:" }

        listView = ListView(this).apply { choiceMode = ListView.CHOICE_MODE_MULTIPLE }
        all = loadApps()
        adapter = ArrayAdapter(this, android.R.layout.simple_list_item_multiple_choice, mutableListOf())
        listView.adapter = adapter
        show(all)

        listView.setOnItemClickListener { _, _, pos, _ ->
            val pkg = shown[pos].first
            val set = NotificationPrefs.apps(this).toMutableSet()
            if (listView.isItemChecked(pos)) set += pkg else set -= pkg
            NotificationPrefs.setApps(this, set)
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString()?.trim()?.lowercase().orEmpty()
                show(if (q.isEmpty()) all else all.filter { it.second.lowercase().contains(q) })
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })

        root.addView(warn); root.addView(grant); root.addView(sw); root.addView(search); root.addView(pick)
        root.addView(listView, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    private fun show(items: List<Pair<String, String>>) {
        shown = items
        adapter.clear()
        adapter.addAll(items.map { it.second })
        val chosen = NotificationPrefs.apps(this)
        items.forEachIndexed { i, (pkg, _) -> listView.setItemChecked(i, pkg in chosen) }
    }

    /** Launchable apps, with likely-wanted ones first: recent notifiers, then common apps, then the rest A–Z. */
    private fun loadApps(): List<Pair<String, String>> {
        val pm = packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val labels = pm.queryIntentActivities(launcher, 0)
            .asSequence()
            .map { it.activityInfo.packageName }
            .filter { it != packageName }
            .distinct()
            .associateWith { runCatching { pm.getApplicationLabel(pm.getApplicationInfo(it, 0)).toString() }.getOrDefault(it) }

        val common = listOf(
            "com.whatsapp", "org.telegram.messenger", "com.instagram.android", "com.google.android.gm",
            "com.google.android.apps.messaging", "com.android.messaging", "com.samsung.android.messaging",
            "com.google.android.dialer", "com.android.dialer", "com.samsung.android.dialer",
        )
        val recent = NotificationPrefs.recent(this)

        val ordered = LinkedHashSet<String>()
        (recent + common).forEach { if (it in labels) ordered += it }
        labels.keys.sortedBy { labels[it]!!.lowercase() }.forEach { ordered += it }
        return ordered.map { it to labels[it]!! }
    }
}
