package com.warehouse.ordercapture

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.material.switchmaterial.SwitchMaterial
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private val PERM_REQ = 42

    private lateinit var setupCard: LinearLayout
    private lateinit var mainCard: LinearLayout
    private lateinit var apiKeyInput: EditText
    private lateinit var verifyBtn: Button
    private lateinit var setupStatus: TextView
    private lateinit var autoSwitch: SwitchMaterial
    private lateinit var statusText: TextView
    private lateinit var manualBtn: Button
    private lateinit var recordingsList: LinearLayout
    private lateinit var progressText: TextView
    private lateinit var resultCard: LinearLayout
    private lateinit var resultText: TextView
    private lateinit var excelBtn: Button
    private lateinit var whatsappBtn: Button
    private lateinit var copyBtn: Button
    private lateinit var changeKeyBtn: Button

    private var suppressSwitch = false
    private var manualRecorder: MediaRecorder? = null
    private var manualFile: File? = null

    private var lastResult: String = ""
    private var lastItems: List<List<String>> = emptyList()

    private val prefs by lazy { getSharedPreferences("oc", Context.MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        setupCard = findViewById(R.id.setupCard)
        mainCard = findViewById(R.id.mainCard)
        apiKeyInput = findViewById(R.id.apiKeyInput)
        verifyBtn = findViewById(R.id.verifyBtn)
        setupStatus = findViewById(R.id.setupStatus)
        autoSwitch = findViewById(R.id.autoSwitch)
        statusText = findViewById(R.id.statusText)
        manualBtn = findViewById(R.id.manualBtn)
        recordingsList = findViewById(R.id.recordingsList)
        progressText = findViewById(R.id.progressText)
        resultCard = findViewById(R.id.resultCard)
        resultText = findViewById(R.id.resultText)
        excelBtn = findViewById(R.id.excelBtn)
        whatsappBtn = findViewById(R.id.whatsappBtn)
        copyBtn = findViewById(R.id.copyBtn)
        changeKeyBtn = findViewById(R.id.changeKeyBtn)

        verifyBtn.setOnClickListener { verifyKey() }
        changeKeyBtn.setOnClickListener {
            setupCard.visibility = View.VISIBLE
            apiKeyInput.setText(prefs.getString("api_key", "") ?: "")
        }

        autoSwitch.setOnCheckedChangeListener { _, checked ->
            if (suppressSwitch) return@setOnCheckedChangeListener
            if (checked) enableMonitoring() else disableMonitoring()
        }

        manualBtn.setOnClickListener { toggleManualRecord() }
        excelBtn.setOnClickListener { exportExcel() }
        whatsappBtn.setOnClickListener { shareWhatsApp() }
        copyBtn.setOnClickListener { copyResult() }

        refreshUi()
    }

    override fun onResume() {
        super.onResume()
        refreshRecordings()
        syncSwitch()
    }

    override fun onStop() {
        // stop manual recording if user leaves the app
        if (manualRecorder != null) stopManualRecord()
        super.onStop()
    }

    // ─────────── UI state ───────────
    private fun refreshUi() {
        val key = prefs.getString("api_key", null)
        if (key.isNullOrBlank()) {
            setupCard.visibility = View.VISIBLE
            mainCard.visibility = View.GONE
        } else {
            setupCard.visibility = View.GONE
            mainCard.visibility = View.VISIBLE
            refreshRecordings()
            syncSwitch()
        }
    }

    private fun syncSwitch() {
        suppressSwitch = true
        autoSwitch.isChecked = CallMonitorService.running
        suppressSwitch = false
        statusText.text = if (CallMonitorService.running)
            "ON — every call will be auto-recorded"
        else
            "OFF — calls will not be recorded"
    }

    // ─────────── API key ───────────
    private fun verifyKey() {
        val key = apiKeyInput.text.toString().trim()
        if (key.length < 10) {
            setupStatus.text = "Please paste a valid key"
            return
        }
        verifyBtn.isEnabled = false
        setupStatus.text = "Verifying…"
        lifecycleScope.launch {
            val err = withContext(Dispatchers.IO) { GroqClient.verifyKey(key) }
            verifyBtn.isEnabled = true
            if (err == null) {
                prefs.edit().putString("api_key", key).apply()
                setupStatus.text = "✅ Key verified!"
                Toast.makeText(this@MainActivity, "API key saved", Toast.LENGTH_SHORT).show()
                refreshUi()
            } else {
                setupStatus.text = "❌ $err"
            }
        }
    }

    // ─────────── Monitoring toggle ───────────
    private fun enableMonitoring() {
        val need = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) need += Manifest.permission.RECORD_AUDIO
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) need += Manifest.permission.POST_NOTIFICATIONS

        if (need.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, need.toTypedArray(), PERM_REQ)
            suppressSwitch = true; autoSwitch.isChecked = false; suppressSwitch = false
            return
        }
        val i = Intent(this, CallMonitorService::class.java).setAction(CallMonitorService.ACTION_START)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
        statusText.text = "ON — every call will be auto-recorded"
        Toast.makeText(this, "Auto recording ON", Toast.LENGTH_SHORT).show()
    }

    private fun disableMonitoring() {
        startService(
            Intent(this, CallMonitorService::class.java)
                .setAction(CallMonitorService.ACTION_STOP)
        )
        statusText.text = "OFF — calls will not be recorded"
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == PERM_REQ &&
            grantResults.isNotEmpty() &&
            grantResults[0] == PackageManager.PERMISSION_GRANTED
        ) {
            autoSwitch.isChecked = true
        } else {
            Toast.makeText(this, "Microphone permission is required", Toast.LENGTH_LONG).show()
        }
    }

    // ─────────── Manual recording (dictation/test) ───────────
    private fun toggleManualRecord() {
        if (manualRecorder == null) startManualRecord() else stopManualRecord()
    }

    private fun startManualRecord() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this, arrayOf(Manifest.permission.RECORD_AUDIO), PERM_REQ
            )
            return
        }
        try {
            val dir = File(filesDir, "recordings").apply { mkdirs() }
            val f = File(
                dir, "manual_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
                    .format(Date()) + ".m4a"
            )
            val rec = if (Build.VERSION.SDK_INT >= 31)
                MediaRecorder(this) else @Suppress("DEPRECATION") MediaRecorder()
            rec.setAudioSource(MediaRecorder.AudioSource.MIC)
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            rec.setAudioSamplingRate(16000)
            rec.setAudioEncodingBitRate(48000)
            rec.setAudioChannels(1)
            rec.setOutputFile(f.absolutePath)
            rec.prepare(); rec.start()
            manualRecorder = rec
            manualFile = f
            manualBtn.text = "⏹ Stop Recording"
        } catch (e: Exception) {
            Toast.makeText(this, "Cannot record: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun stopManualRecord() {
        try { manualRecorder?.stop() } catch (_: Exception) {}
        try { manualRecorder?.release() } catch (_: Exception) {}
        manualRecorder = null
        manualBtn.text = "🎤 Manual Record (dictation / test)"
        refreshRecordings()
    }

    // ─────────── Recordings list ───────────
    private fun refreshRecordings() {
        recordingsList.removeAllViews()
        val dir = File(filesDir, "recordings")
        val files = dir.listFiles { f -> f.extension == "m4a" }
            ?.sortedByDescending { it.lastModified() } ?: emptyList()

        if (files.isEmpty()) {
            val tv = TextView(this)
            tv.text = "No recordings yet. Turn the switch ON, then receive a call — or use Manual Record to test."
            tv.setTextColor(0xFF5A7394.toInt())
            tv.textSize = 12f
            recordingsList.addView(tv)
            return
        }

        for (f in files) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.setBackgroundColor(0xFF12213A.toInt())
            row.setPadding(24, 20, 16, 20)
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.bottomMargin = 12
            row.layoutParams = lp

            val label = TextView(this)
            val kb = f.length() / 1024
            label.text = "${f.name}\n${kb} KB"
            label.setTextColor(0xFFE4EAF5.toInt())
            label.textSize = 12f
            label.layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            )
            row.addView(label)

            val extract = Button(this)
            extract.text = "🤖 Extract"
            extract.textSize = 11f
            extract.setOnClickListener { extractOrder(f) }
            row.addView(extract)

            val del = Button(this)
            del.text = "🗑"
            del.textSize = 11f
            del.setOnClickListener { f.delete(); refreshRecordings() }
            row.addView(del)

            recordingsList.addView(row)
        }
    }

    // ─────────── Extraction pipeline ───────────
    private fun extractOrder(file: File) {
        val key = prefs.getString("api_key", null) ?: return
        progressText.visibility = View.VISIBLE
        resultCard.visibility = View.GONE
        setButtonsEnabled(false)

        lifecycleScope.launch {
            try {
                progressText.text = "🎧 Step 1/2 — Whisper transcribing audio…"
                val transcript = withContext(Dispatchers.IO) {
                    GroqClient.transcribe(key, file)
                }

                progressText.text = "🧠 Step 2/2 — Llama extracting order…"
                val order = withContext(Dispatchers.IO) {
                    GroqClient.extractOrder(key, transcript)
                }

                lastResult = order
                lastItems = parseItems(order)
                resultText.text = order
                resultCard.visibility = View.VISIBLE
                progressText.visibility = View.GONE

                // auto-delete the recording after successful extraction
                file.delete()
                refreshRecordings()
                Toast.makeText(
                    this@MainActivity,
                    "✅ Done — recording deleted automatically",
                    Toast.LENGTH_SHORT
                ).show()
            } catch (e: Exception) {
                progressText.visibility = View.GONE
                Toast.makeText(this@MainActivity, "❌ ${e.message}", Toast.LENGTH_LONG).show()
            } finally {
                setButtonsEnabled(true)
            }
        }
    }

    private fun setButtonsEnabled(on: Boolean) {
        for (i in 0 until recordingsList.childCount) {
            val row = recordingsList.getChildAt(i)
            if (row is LinearLayout) {
                for (j in 0 until row.childCount) row.getChildAt(j).isEnabled = on
            }
        }
    }

    /** Parse the ORDERED ITEMS pipe-table into rows for Excel/WhatsApp. */
    private fun parseItems(text: String): List<List<String>> {
        val out = mutableListOf<List<String>>()
        var inItems = false
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.contains("ORDERED ITEMS")) { inItems = true; continue }
            if (line.startsWith("===")) { if (inItems) inItems = false; continue }
            if (inItems && line.contains("|")) {
                val parts = line.split("|").map { it.trim() }
                if (parts.size >= 4 &&
                    parts[1].isNotEmpty() &&
                    !parts[0].startsWith("No", true) &&
                    parts[1] != "-" && !parts[1].equals("None", true)
                ) {
                    out.add(
                        listOf(
                            parts.getOrElse(0) { "" },
                            parts.getOrElse(1) { "" },
                            parts.getOrElse(2) { "" },
                            parts.getOrElse(3) { "" },
                            parts.getOrElse(4) { "-" },
                            parts.getOrElse(5) { "-" },
                            parts.getOrElse(6) { "" }
                        )
                    )
                }
            }
        }
        return out
    }

    // ─────────── Excel export ───────────
    private fun exportExcel() {
        if (lastItems.isEmpty()) {
            Toast.makeText(this, "No items table found in result", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val dir = File(filesDir, "exports").apply { mkdirs() }
            val name = "order_" + SimpleDateFormat("yyyyMMdd_HHmm", Locale.US)
                .format(Date()) + ".xlsx"
            val f = File(dir, name)
            XlsxWriter.write(
                f,
                listOf("#", "Item", "Qty", "Unit", "Price", "Modified Price", "Notes"),
                lastItems
            )
            val uri = FileProvider.getUriForFile(this, "$packageName.provider", f)
            val share = Intent(Intent.ACTION_SEND).apply {
                type = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(share, "Share Excel order"))
        } catch (e: Exception) {
            Toast.makeText(this, "Excel error: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    // ─────────── WhatsApp text share ───────────
    private fun shareWhatsApp() {
        if (lastResult.isBlank()) return
        val sb = StringBuilder("📦 *NEW ORDER*\n")
        sb.append("📅 ").append(
            SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.ITALY).format(Date())
        ).append("\n\n")
        if (lastItems.isNotEmpty()) {
            sb.append("*ITEMS:*\n")
            lastItems.forEachIndexed { i, it ->
                sb.append(i + 1).append(". ").append(it[1])
                    .append(" — ").append(it[2]).append(" ").append(it[3])
                val price = if (it[5] != "-" && it[5].isNotBlank()) it[5] else it[4]
                if (price != "-" && price.isNotBlank()) sb.append(" — ").append(price)
                sb.append("\n")
            }
            sb.append("\n📊 Total: ").append(lastItems.size).append(" items")
        } else {
            sb.append(lastResult.take(1500))
        }

        val i = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, sb.toString())
            setPackage("com.whatsapp")
        }
        try {
            startActivity(i)
        } catch (_: Exception) {
            i.setPackage(null)
            startActivity(Intent.createChooser(i, "Share order"))
        }
    }

    private fun copyResult() {
        if (lastResult.isBlank()) return
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("order", lastResult))
        Toast.makeText(this, "Copied!", Toast.LENGTH_SHORT).show()
    }
}
