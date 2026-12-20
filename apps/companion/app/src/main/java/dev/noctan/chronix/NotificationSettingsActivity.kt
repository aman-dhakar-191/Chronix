package dev.noctan.chronix

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Switch
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/**
 * Lets the user turn phone-notification forwarding on and pick which apps forward.
 * Forwarding is off until they switch it on here, so nothing leaves the phone by
 * default. It also points them to grant notification access, which Android
 * requires before the listener runs.
 */
class NotificationSettingsActivity : AppCompatActivity() {

    private lateinit var apps: List<Pair<String, String>>   // package to label
    private lateinit var listView: ListView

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

        val pick = TextView(this).apply { text = "Apps to forward:" }

        listView = ListView(this).apply { choiceMode = ListView.CHOICE_MODE_MULTIPLE }
        apps = loadApps()
        listView.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_multiple_choice, apps.map { it.second })
        val chosen = NotificationPrefs.apps(this)
        apps.forEachIndexed { i, (pkg, _) -> if (pkg in chosen) listView.setItemChecked(i, true) }
        listView.setOnItemClickListener { _, _, _, _ -> saveChecked() }

        root.addView(warn); root.addView(grant); root.addView(sw); root.addView(pick)
        root.addView(listView, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    private fun saveChecked() {
        val checked = listView.checkedItemPositions
        val set = mutableSetOf<String>()
        for (i in apps.indices) if (checked.get(i)) set += apps[i].first
        NotificationPrefs.setApps(this, set)
    }

    /** User-facing apps (ones with a launcher), minus ourselves, sorted by name. */
    private fun loadApps(): List<Pair<String, String>> {
        val pm = packageManager
        return pm.getInstalledApplications(0)
            .filter { pm.getLaunchIntentForPackage(it.packageName) != null && it.packageName != packageName }
            .map { it.packageName to pm.getApplicationLabel(it).toString() }
            .sortedBy { it.second.lowercase() }
    }
}
