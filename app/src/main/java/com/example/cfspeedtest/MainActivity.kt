package com.example.cfspeedtest

import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private enum class ServerPreset(
        val titleRu: String,
        val titleEn: String,
        val downloadUrl: String?,
        val uploadUrl: String?,
        val supportsUpload: Boolean,
        val disabledNoticeRu: String? = null,
        val disabledNoticeEn: String? = null
    ) {
        CLOUDFLARE(
            titleRu = "Cloudflare HTTPS",
            titleEn = "Cloudflare HTTPS",
            downloadUrl = "https://speed.cloudflare.com/__down?bytes=250000000",
            uploadUrl = "https://speed.cloudflare.com/__up",
            supportsUpload = true
        ),
        HETZNER_FSN(
            titleRu = "Hetzner FSN (DE)",
            titleEn = "Hetzner FSN (DE)",
            downloadUrl = "https://fsn1-speed.hetzner.com/100MB.bin",
            uploadUrl = null,
            supportsUpload = false
        ),
        OPENSPEEDTEST(
            titleRu = "OpenSpeedTest",
            titleEn = "OpenSpeedTest",
            downloadUrl = "https://fsn1-speed.hetzner.com/100MB.bin",
            uploadUrl = null,
            supportsUpload = false
        ),
        SPEEDTEST(
            titleRu = "Speedtest",
            titleEn = "Speedtest",
            downloadUrl = null,
            uploadUrl = null,
            supportsUpload = false,
            disabledNoticeRu = "Speedtest недоступен на этом устройстве (укажите Свой URL или выберите другой сервер)",
            disabledNoticeEn = "Speedtest is unavailable on this device (use Custom URL or another server)"
        ),
        CUSTOM_URL(
            titleRu = "Свой URL",
            titleEn = "Custom URL",
            downloadUrl = "https://fsn1-speed.hetzner.com/100MB.bin",
            uploadUrl = null,
            supportsUpload = false
        )
    }

    private data class ThreadProfile(
        val down: Int,
        val up: Int,
        val label: String
    )

    private val threadProfiles = listOf(
        ThreadProfile(1, 1, "1/1"),
        ThreadProfile(4, 2, "4/2"),
        ThreadProfile(6, 4, "6/4"),
        ThreadProfile(8, 4, "8/4")
    )

    private val uiScope = CoroutineScope(Dispatchers.Main + Job())

    private lateinit var tvMetaInfo: TextView
    private lateinit var btnServerDropdown: TextView
    private lateinit var btnThreadsDropdown: TextView
    private lateinit var btnLang: TextView
    private lateinit var tvStatus: TextView
    private lateinit var tvPing: TextView
    private lateinit var tvDownload: TextView
    private lateinit var tvUpload: TextView
    private lateinit var uploadColumn: LinearLayout
    private lateinit var btnAction: Button

    private var isRu = true
    private var isRunning = false
    private var hasRunOnce = false
    private var selectedServer = ServerPreset.CLOUDFLARE
    private var customDownloadUrl = "https://fsn1-speed.hetzner.com/100MB.bin"
    private var profileIndex = 2

    private var ipAddress = "..."
    private var coloCode = "..."
    private var countryCode = "..."

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvMetaInfo = findViewById(R.id.tvMetaInfo)
        btnServerDropdown = findViewById(R.id.btnServerDropdown)
        btnThreadsDropdown = findViewById(R.id.btnThreadsDropdown)
        btnLang = findViewById(R.id.btnLang)
        tvStatus = findViewById(R.id.tvStatus)
        tvPing = findViewById(R.id.tvPing)
        tvDownload = findViewById(R.id.tvDownload)
        tvUpload = findViewById(R.id.tvUpload)
        uploadColumn = findViewById(R.id.uploadColumn)
        btnAction = findViewById(R.id.btnAction)

        setupFocusStyling(btnServerDropdown, scaleFocused = 1.07f)
        setupFocusStyling(btnThreadsDropdown, scaleFocused = 1.07f)
        setupFocusStyling(btnLang, scaleFocused = 1.07f)
        setupFocusStyling(btnAction, scaleFocused = 1.08f)

        btnServerDropdown.setOnClickListener { view ->
            if (!isRunning) showServerMenu(view)
        }

        btnThreadsDropdown.setOnClickListener { view ->
            if (!isRunning) showThreadsMenu(view)
        }

        btnLang.setOnClickListener {
            if (!isRunning) {
                isRu = !isRu
                updateTexts()
            }
        }

        btnAction.setOnClickListener {
            if (!isRunning) {
                startSpeedTest()
            }
        }

        updateUploadVisibility()
        updateTexts()
        btnAction.requestFocus()
        fetchTraceInfo()
    }

    private fun setupFocusStyling(view: View, scaleFocused: Float) {
        view.setOnFocusChangeListener { v, hasFocus ->
            if (hasFocus) {
                v.scaleX = scaleFocused
                v.scaleY = scaleFocused
                v.elevation = 12f
                if (v is TextView && v.id != R.id.btnAction) {
                    v.setTextColor(Color.parseColor("#29E3FF"))
                }
            } else {
                v.scaleX = 1.0f
                v.scaleY = 1.0f
                v.elevation = 0f
                if (v is TextView && v.id != R.id.btnAction) {
                    v.setTextColor(Color.WHITE)
                }
            }
        }
    }

    private fun updateUploadVisibility() {
        val showUpload = if (selectedServer == ServerPreset.CUSTOM_URL) {
            false
        } else {
            selectedServer.supportsUpload
        }
        uploadColumn.visibility = if (showUpload) View.VISIBLE else View.GONE
    }

    private fun showServerMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        ServerPreset.entries.forEachIndexed { index, preset ->
            val label = if (isRu) preset.titleRu else preset.titleEn
            popup.menu.add(0, index, index, label)
        }
        popup.setOnMenuItemClickListener { item ->
            val chosen = ServerPreset.entries[item.itemId]
            if (chosen == ServerPreset.CUSTOM_URL) {
                promptCustomUrl()
            } else {
                selectedServer = chosen
                updateUploadVisibility()
                updateTexts()
            }
            true
        }
        popup.show()
    }

    private fun showThreadsMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        threadProfiles.forEachIndexed { index, profile ->
            val suffix = if (isRu) "пот." else "thr."
            popup.menu.add(0, index, index, "${profile.label} $suffix")
        }
        popup.setOnMenuItemClickListener { item ->
            profileIndex = item.itemId
            updateTexts()
            true
        }
        popup.show()
    }

    private fun promptCustomUrl() {
        val input = EditText(this).apply {
            setText(customDownloadUrl)
            hint = "https://..."
        }
        AlertDialog.Builder(this)
            .setTitle(if (isRu) "Свой URL для теста загрузки" else "Custom download URL")
            .setView(input)
            .setPositiveButton("OK") { _, _ ->
                val entered = input.text.toString().trim()
                if (entered.startsWith("http://") || entered.startsWith("https://")) {
                    customDownloadUrl = entered
                    selectedServer = ServerPreset.CUSTOM_URL
                    updateUploadVisibility()
                    updateTexts()
                }
            }
            .setNegativeButton(if (isRu) "Отмена" else "Cancel", null)
            .show()
    }

    private fun activeDownloadUrl(): String? {
        return if (selectedServer == ServerPreset.CUSTOM_URL) {
            customDownloadUrl
        } else {
            selectedServer.downloadUrl
        }
    }

    private fun serverDisplayName(): String {
        return if (isRu) selectedServer.titleRu else selectedServer.titleEn
    }

    private fun updateTexts() {
        val profile = threadProfiles[profileIndex]
        val srvName = serverDisplayName()

        tvMetaInfo.text = if (isRu) {
            "IP: $ipAddress | Узел: $coloCode | Страна: $countryCode"
        } else {
            "IP: $ipAddress | Colo: $coloCode | Country: $countryCode"
        }

        btnServerDropdown.text = "$srvName ▾"
        btnThreadsDropdown.text = if (isRu) {
            "${profile.label} ПОТ. ▾"
        } else {
            "${profile.label} THR. ▾"
        }
        btnLang.text = if (isRu) "ЯЗЫК: RU" else "LANG: EN"

        if (!isRunning) {
            val notice = if (isRu) selectedServer.disabledNoticeRu else selectedServer.disabledNoticeEn
            tvStatus.text = notice ?: if (isRu) {
                "Готово! ($srvName)"
            } else {
                "Ready! ($srvName)"
            }
            btnAction.text = if (isRu) {
                if (hasRunOnce) "ПОВТОРИТЬ" else "СТАРТ"
            } else {
                if (hasRunOnce) "RUN AGAIN" else "START"
            }
        }
    }

    private fun fetchTraceInfo() {
        uiScope.launch {
            withContext(Dispatchers.IO) {
                try {
                    val conn = (URL("https://speed.cloudflare.com/cdn-cgi/trace").openConnection() as HttpURLConnection).apply {
                        connectTimeout = 4000
                        readTimeout = 4000
                    }
                    val text = conn.inputStream.bufferedReader().use { it.readText() }
                    conn.disconnect()

                    val map = text.lines()
                        .mapNotNull { line ->
                            val idx = line.indexOf('=')
                            if (idx > 0) line.substring(0, idx) to line.substring(idx + 1) else null
                        }
                        .toMap()

                    ipAddress = map["ip"] ?: ipAddress
                    coloCode = map["colo"] ?: coloCode
                    countryCode = map["loc"] ?: countryCode
                } catch (_: Exception) {
                }
            }
            updateTexts()
        }
    }

    private fun startSpeedTest() {
        val profile = threadProfiles[profileIndex]
        val dlUrl = activeDownloadUrl()
        val srvName = serverDisplayName()

        if (dlUrl == null) {
            val notice = if (isRu) selectedServer.disabledNoticeRu else selectedServer.disabledNoticeEn
            tvStatus.text = notice ?: if (isRu) {
                "Сервер не настроен ($srvName)"
            } else {
                "Server not configured ($srvName)"
            }
            return
        }

        isRunning = true
        hasRunOnce = true
        updateUploadVisibility()

        btnAction.isClickable = false
        btnServerDropdown.isClickable = false
        btnThreadsDropdown.isClickable = false
        btnLang.isClickable = false

        btnAction.text = if (isRu) "ТЕСТ ИДЁТ..." else "TESTING..."
        tvPing.text = "-- / -- ms"
        tvDownload.text = "0.0 Mbps"
        tvUpload.text = if (uploadColumn.visibility == View.VISIBLE) "0.0 Mbps" else "N/A"
        tvStatus.text = if (isRu) {
            "Запуск • Пинг ($srvName)..."
        } else {
            "Starting • Ping ($srvName)..."
        }

        uiScope.launch {
            val (pingMs, jitterMs) = withContext(Dispatchers.IO) {
                measurePingAndJitter(dlUrl)
            }
            tvPing.text = if (pingMs != null && jitterMs != null) {
                "$pingMs / $jitterMs ms"
            } else {
                "-- / -- ms"
            }

            tvStatus.text = if (isRu) {
                "Загрузка (${profile.down} пот.)..."
            } else {
                "Download (${profile.down} thr.)..."
            }

            val downMbps = withContext(Dispatchers.IO) {
                measureDownload(dlUrl, profile.down, durationMs = 7000L) { currentMbps ->
                    uiScope.launch {
                        tvDownload.text = String.format(Locale.US, "%.1f Mbps", currentMbps)
                    }
                }
            }
            tvDownload.text = String.format(Locale.US, "%.1f Mbps", downMbps)

            val upUrl = selectedServer.uploadUrl
            if (uploadColumn.visibility == View.VISIBLE && upUrl != null) {
                tvStatus.text = if (isRu) {
                    "Отдача (${profile.up} пот.)..."
                } else {
                    "Upload (${profile.up} thr.)..."
                }
                val upMbps = withContext(Dispatchers.IO) {
                    measureUpload(upUrl, profile.up, durationMs = 6000L) { currentMbps ->
                        uiScope.launch {
                            tvUpload.text = String.format(Locale.US, "%.1f Mbps", currentMbps)
                        }
                    }
                }
                tvUpload.text = String.format(Locale.US, "%.1f Mbps", upMbps)
            } else {
                tvUpload.text = "N/A"
            }

            isRunning = false
            btnAction.isClickable = true
            btnServerDropdown.isClickable = true
            btnThreadsDropdown.isClickable = true
            btnLang.isClickable = true
            updateTexts()
            btnAction.requestFocus()
        }
    }

    private fun measurePingAndJitter(targetUrl: String): Pair<Int?, Int?> {
        val samples = mutableListOf<Long>()
        repeat(5) {
            val start = System.nanoTime()
            try {
                val conn = (URL(targetUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    setRequestProperty("Range", "bytes=0-1")
                    connectTimeout = 4000
                    readTimeout = 4000
                }
                conn.responseCode
                conn.inputStream.close()
                conn.disconnect()
                val elapsedMs = (System.nanoTime() - start) / 1_000_000
                samples.add(elapsedMs)
            } catch (_: Exception) {
            }
        }
        if (samples.isEmpty()) return null to null
        val avgPing = samples.average().roundToInt()
        val jitter = if (samples.size > 1) {
            samples.zipWithNext { a, b -> abs(b - a) }.average().roundToInt()
        } else {
            0
        }
        return avgPing to jitter
    }

    private suspend fun measureDownload(
        urlStr: String,
        threadsCount: Int,
        durationMs: Long,
        onProgressMbps: (Double) -> Unit
    ): Double {
        val totalBytes = AtomicLong(0L)
        val startTime = System.nanoTime()
        val endTime = startTime + durationMs * 1_000_000L

        return withContext(Dispatchers.IO) {
            val jobs = (1..threadsCount).map {
                launch {
                    val buffer = ByteArray(65536)
                    while (isActive && System.nanoTime() < endTime) {
                        var conn: HttpURLConnection? = null
                        var stream: InputStream? = null
                        try {
                            val effectiveUrl = if (urlStr.contains("speed.cloudflare.com/__down")) {
                                val sep = if (urlStr.contains("?")) "&" else "?"
                                "$urlStr${sep}r=${System.nanoTime()}"
                            } else {
                                urlStr
                            }
                            conn = (URL(effectiveUrl).openConnection() as HttpURLConnection).apply {
                                connectTimeout = 6000
                                readTimeout = 8000
                                useCaches = false
                                setRequestProperty("Accept-Encoding", "identity")
                            }
                            stream = conn.inputStream
                            while (isActive && System.nanoTime() < endTime) {
                                val read = stream.read(buffer)
                                if (read <= 0) break
                                totalBytes.addAndGet(read.toLong())
                            }
                        } catch (_: Exception) {
                        } finally {
                            try {
                                stream?.close()
                            } catch (_: Exception) {
                            }
                            conn?.disconnect()
                        }
                    }
                }
            }

            while (isActive && System.nanoTime() < endTime) {
                delay(350L)
                val elapsedSec = ((System.nanoTime() - startTime).coerceAtLeast(1L)) / 1_000_000_000.0
                val mbps = (totalBytes.get() * 8.0) / (elapsedSec * 1_000_000.0)
                onProgressMbps(mbps)
            }

            jobs.forEach { it.join() }

            val elapsedSec = ((System.nanoTime() - startTime).coerceAtLeast(1L)) / 1_000_000_000.0
            (totalBytes.get() * 8.0) / (elapsedSec * 1_000_000.0)
        }
    }

    private suspend fun measureUpload(
        urlStr: String,
        threadsCount: Int,
        durationMs: Long,
        onProgressMbps: (Double) -> Unit
    ): Double {
        val totalBytes = AtomicLong(0L)
        val startTime = System.nanoTime()
        val endTime = startTime + durationMs * 1_000_000L

        return withContext(Dispatchers.IO) {
            val jobs = (1..threadsCount).map {
                launch {
                    val payloadChunk = ByteArray(65536) { 0x5A }
                    while (isActive && System.nanoTime() < endTime) {
                        var conn: HttpURLConnection? = null
                        var out: OutputStream? = null
                        try {
                            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                                requestMethod = "POST"
                                doOutput = true
                                setChunkedStreamingMode(65536)
                                setRequestProperty("Content-Type", "application/octet-stream")
                                connectTimeout = 6000
                                readTimeout = 8000
                            }
                            out = conn.outputStream
                            var writtenInReq = 0L
                            while (isActive && System.nanoTime() < endTime && writtenInReq < 20_000_000L) {
                                out.write(payloadChunk)
                                writtenInReq += payloadChunk.size
                                totalBytes.addAndGet(payloadChunk.size.toLong())
                            }
                            out.flush()
                            out.close()
                            conn.responseCode
                        } catch (_: Exception) {
                        } finally {
                            try {
                                out?.close()
                            } catch (_: Exception) {
                            }
                            conn?.disconnect()
                        }
                    }
                }
            }

            while (isActive && System.nanoTime() < endTime) {
                delay(350L)
                val elapsedSec = ((System.nanoTime() - startTime).coerceAtLeast(1L)) / 1_000_000_000.0
                val mbps = (totalBytes.get() * 8.0) / (elapsedSec * 1_000_000.0)
                onProgressMbps(mbps)
            }

            jobs.forEach { it.join() }

            val elapsedSec = ((System.nanoTime() - startTime).coerceAtLeast(1L)) / 1_000_000_000.0
            (totalBytes.get() * 8.0) / (elapsedSec * 1_000_000.0)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        uiScope.cancel()
    }
}
