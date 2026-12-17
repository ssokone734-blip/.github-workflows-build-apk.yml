package com.example.cfspeedtest

import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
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
        val downloadUrl: String,
        val uploadUrl: String?,
        val supportsUpload: Boolean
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
            downloadUrl = "https://fsn1-speed.hetzner.com/1GB.bin",
            uploadUrl = null,
            supportsUpload = false
        ),
        HETZNER_ASH(
            titleRu = "Hetzner ASH (US)",
            titleEn = "Hetzner ASH (US)",
            downloadUrl = "https://ash-speed.hetzner.com/1GB.bin",
            uploadUrl = null,
            supportsUpload = false
        ),
        OVH_PROOF(
            titleRu = "OVH 1GB",
            titleEn = "OVH 1GB",
            downloadUrl = "https://proof.ovh.net/files/1Gb.dat",
            uploadUrl = null,
            supportsUpload = false
        ),
        CUSTOM_URL(
            titleRu = "Свой URL",
            titleEn = "Custom URL",
            downloadUrl = "https://speed.cloudflare.com/__down?bytes=250000000",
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
    private lateinit var btnAction: Button

    private var isRu = true
    private var isRunning = false
    private var selectedServer = ServerPreset.CLOUDFLARE
    private var customDownloadUrl = "https://speed.cloudflare.com/__down?bytes=250000000"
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
        btnAction = findViewById(R.id.btnAction)

        btnServerDropdown.setOnClickListener { view ->
            if (!isRunning) showServerMenu(view)
        }

        btnThreadsDropdown.setOnClickListener { view ->
            if (!isRunning) showThreadsMenu(view)
        }

        btnLang.setOnClickListener {
            isRu = !isRu
            updateTexts()
        }

        btnAction.setOnClickListener {
            if (!isRunning) {
                startSpeedTest()
            }
        }

        updateTexts()
        fetchTraceInfo()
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
                    updateTexts()
                }
            }
            .setNegativeButton(if (isRu) "Отмена" else "Cancel", null)
            .show()
    }

    private fun activeDownloadUrl(): String {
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
            tvStatus.text = if (isRu) {
                "Готово! ($srvName)"
            } else {
                "Ready! ($srvName)"
            }
            btnAction.text = if (isRu) "ПОВТОРИТЬ" else "RUN AGAIN"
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

        isRunning = true
        btnAction.isEnabled = false
        btnServerDropdown.isEnabled = false
        btnThreadsDropdown.isEnabled = false
        tvPing.text = "-- / -- ms"
        tvDownload.text = "-- Mbps"
        tvUpload.text = "-- Mbps"
        tvStatus.text = if (isRu) {
            "Замер пинга ($srvName)..."
        } else {
            "Measuring ping ($srvName)..."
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

            if (selectedServer.supportsUpload && selectedServer.uploadUrl != null) {
                tvStatus.text = if (isRu) {
                    "Отдача (${profile.up} пот.)..."
                } else {
                    "Upload (${profile.up} thr.)..."
                }
                val upMbps = withContext(Dispatchers.IO) {
                    measureUpload(selectedServer.uploadUrl, profile.up, durationMs = 6000L) { currentMbps ->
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
            btnAction.isEnabled = true
            btnServerDropdown.isEnabled = true
            btnThreadsDropdown.isEnabled = true
            tvStatus.text = if (isRu) {
                "Готово! ($srvName)"
            } else {
                "Done! ($srvName)"
            }
            btnAction.text = if (isRu) "ПОВТОРИТЬ" else "RUN AGAIN"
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
                            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                                connectTimeout = 6000
                                readTimeout = 8000
                                useCaches = false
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
