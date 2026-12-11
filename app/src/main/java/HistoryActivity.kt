package com.example.test1

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class HistoryActivity : AppCompatActivity() {

    private data class Row(val text: String, val lat: String, val lng: String)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val rows = loadRows()
        if (rows.isEmpty()) {
            val empty = TextView(this).apply {
                text = "No hazards saved yet."
                textSize = 18f
                setPadding(48, 200, 48, 48)
            }
            setContentView(empty)
            return
        }

        val list = ListView(this)
        list.adapter = ArrayAdapter(
            this, android.R.layout.simple_list_item_1, rows.map { it.text }
        )
        list.setOnItemClickListener { _, _, pos, _ ->
            val r = rows[pos]
            val uri = Uri.parse("geo:${r.lat},${r.lng}?q=${r.lat},${r.lng}(Pothole)")
            try {
                startActivity(Intent(Intent.ACTION_VIEW, uri))
            } catch (e: ActivityNotFoundException) {
                Toast.makeText(this, "No map app found", Toast.LENGTH_SHORT).show()
            }
        }
        ViewCompat.setOnApplyWindowInsetsListener(list) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(0, bars.top, 0, bars.bottom)
            insets
        }
        setContentView(list)
    }

    private fun loadRows(): List<Row> {
        val file = File(filesDir, "hazards.csv")
        if (!file.exists()) return emptyList()
        val fmt = SimpleDateFormat("dd MMM, HH:mm:ss", Locale.getDefault())

        return file.readLines().drop(1).mapNotNull { line ->
            val p = line.split(",")
            if (p.size < 6) return@mapNotNull null
            val time = fmt.format(Date(p[0].toLongOrNull() ?: 0L))
            val pct = ((p[2].toFloatOrNull() ?: 0f) * 100).toInt()
            Row("$time  •  ${p[1]} $pct%\n${p[3]}, ${p[4]}  (tap to open map)", p[3], p[4])
        }.reversed() // newest first
    }
}