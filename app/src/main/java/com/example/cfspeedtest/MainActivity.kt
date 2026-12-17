package com.example.cfspeedtest

import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    private lateinit var tvInfo: TextView
    private lateinit var tvStatus: TextView
    private lateinit var tvPing: TextView
    private lateinit var tvDownload: TextView
    private lateinit var tvUpload: TextView
    private lateinit var btnStart: Button
    private lateinit var btnLang: Button

    @Volatile
    private var isRunning = false

    private var currentLang: String = "ru"

    override fun attachBaseContext(newBase: Context) {
        val prefs = newBase.getSharedPreferences("cf_prefs", Context.MODE_PRIVATE)
        val savedLang = prefs.getString("lang", null)
            ?: if (Locale.getDefault().language.equals("ru", ignoreCase = true)) "ru" else "en"
        val locale = Locale(savedLang)
        Locale.setDefault(locale)
        val config = Configuration(newBase.resources.configuration)
        config.setLocale(locale)
        super.attachBaseContext(newBase.createConfigurationContext(config))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val prefs = getSharedPreferences("cf_prefs", Context.MODE_PRIVATE)
        currentLang = prefs.getString("lang", null)
            ?: if (Locale.getDefault().language.equals("ru", ignoreCase = true)) "ru" else "en"

        tvInfo = findViewById(R.id.tvInfo)
        tvStatus = findViewById(R.id.tvStatus)
        tvPing = findViewById(R.id.tvPing)
        tvDownload = findViewById(R.id.tvDownload)
        tvUpload = findViewById(R.id.tvUpload)
        btnStart = findViewById(R.id.btnStart)
        btnLang = findViewById(R.id.btnLang)

        btnStart.requestFocus()

        btnLang.setOnClickListener {
            val nextLang = if (currentLang == "ru") "en" else "ru"
            prefs.edit().putString("lang", nextLang).apply()
            recreate()
        }

        btnStart.setOnClickListener {
            if (!isRunning) {
                startSpeedTest()
            }
        }

        // Load IP / Cloudflare node info on startup
        thread { fetchCloudflareTrace() }
    }

    private fun fetchCloudflareTrace() {
        try {
            val url = URL("https://speed.cloudflare.com/cdn-cgi/trace")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 4000
                readTimeout = 4000
                useCaches = false
            }
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()

            var ip = "?"
            var colo = "?"
            var loc = "?"
            text.lineSequence().forEach { line ->
                when {
                    line.startsWith("ip=") -> ip = line.removePrefix("ip=").trim()
                    line.startsWith("colo=") -> colo = line.removePrefix("colo=").trim()
                    line.startsWith("loc=") -> loc = line.removePrefix("loc=").trim()
                }
            }
            runOnUiThread {
                tvInfo.text = getString(R.string.info_format, ip, colo, loc)
            }
        } catch (_: Exception) {
            // Leave placeholder if unavailable
        }
    }

    private fun startSpeedTest() {
        isRunning = true
        btnStart.isEnabled = false
        btnLang.isEnabled = false
        btnStart.text = getString(R.string.btn_running)
        tvPing.text = "-- ms"
        tvDownload.text = "-- Mbps"
        tvUpload.text = "-- Mbps"

        thread {
            try {
                // 0. IP & Node
                runOnUiThread { tvStatus.text = getString(R.string.status_ip) }
                fetchCloudflareTrace()

                // 1. PING & JITTER
                runOnUiThread { tvStatus.text = getString(R.string.status_ping) }
                val (pingMs, jitterMs) = measurePingAndJitter(5)
                runOnUiThread {
                    tvPing.text = String.format(Locale.US, "%.0f / %.0f ms", pingMs, jitterMs)
                }

                // 2. DOWNLOAD (4 parallel threads, 8 seconds max)
                runOnUiThread { tvStatus.text = getString(R.string.status_download) }
                val dlMbps = measureDownloadMultiThread(threads = 4, bytesPerThread = 25_000_000, maxDurationMs = 8000)
                runOnUiThread {
                    tvDownload.text = String.format(Locale.US, "%.1f Mbps", dlMbps)
                }

                // 3. UPLOAD (2 parallel threads, 8 seconds max)
                runOnUiThread { tvStatus.text = getString(R.string.status_upload) }
                val ulMbps = measureUploadMultiThread(threads = 2, bytesPerThread = 10_000_000, maxDurationMs = 8000)
                runOnUiThread {
                    tvUpload.text = String.format(Locale.US, "%.1f Mbps", ulMbps)
                    tvStatus.text = getString(R.string.status_done)
                }

            } catch (e: Exception) {
                runOnUiThread {
                    val msg = e.message ?: "network error"
                    tvStatus.text = getString(R.string.status_error, msg)
                }
            } finally {
                isRunning = false
                runOnUiThread {
                    btnStart.isEnabled = true
                    btnLang.isEnabled = true
                    btnStart.text = getString(R.string.btn_retry)
                    btnStart.requestFocus()
                }
            }
        }
    }

    private fun measurePingAndJitter(samples: Int): Pair<Double, Double> {
        val times = mutableListOf<Double>()
        for (i in 0 until samples) {
            val url = URL("https://speed.cloudflare.com/__down?bytes=0&r=${System.nanoTime()}")
            val start = System.nanoTime()
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5000
                readTimeout = 5000
                useCaches = false
            }
            conn.inputStream.use { it.readBytes() }
            val elapsedMs = (System.nanoTime() - start) / 1_000_000.0
            times.add(elapsedMs)
            conn.disconnect()
        }

        val avgPing = times.average()
        var jitterSum = 0.0
        for (i in 1 until times.size) {
            jitterSum += abs(times[i] - times[i - 1])
        }
        val jitter = if (times.size > 1) jitterSum / (times.size - 1) else 0.0
        return Pair(avgPing, jitter)
    }

    private fun measureDownloadMultiThread(threads: Int, bytesPerThread: Int, maxDurationMs: Long): Double {
        val totalRead = AtomicLong(0L)
        val startMs = System.currentTimeMillis()
        val lastUiUpdate = AtomicLong(startMs)

        val workers = (0 until threads).map { id ->
            thread {
                try {
                    val url = URL("https://speed.cloudflare.com/__down?bytes=$bytesPerThread&t=$id&r=${System.nanoTime()}")
                    val conn = (url.openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 5000
                        readTimeout = 10000
                        useCaches = false
                    }
                    val buffer = ByteArray(64 * 1024)
                    conn.inputStream.use { stream: InputStream ->
                        while (true) {
                            val read = stream.read(buffer)
                            if (read == -1) break
                            val currentTotal = totalRead.addAndGet(read.toLong())

                            val now = System.currentTimeMillis()
                            val prev = lastUiUpdate.get()
                            if (now - prev > 200 && lastUiUpdate.compareAndSet(prev, now)) {
                                val elapsedSec = (now - startMs) / 1000.0
                                if (elapsedSec > 0) {
                                    val mbps = (currentTotal * 8.0) / (elapsedSec * 1_000_000.0)
                                    runOnUiThread {
                                        tvDownload.text = String.format(Locale.US, "%.1f Mbps", mbps)
                                    }
                                }
                            }
                            if (now - startMs >= maxDurationMs) break
                        }
                    }
                    conn.disconnect()
                } catch (_: Exception) {}
            }
        }
        workers.forEach { it.join() }

        val totalSec = ((System.currentTimeMillis() - startMs).coerceAtLeast(1)) / 1000.0
        return (totalRead.get() * 8.0) / (totalSec * 1_000_000.0)
    }

    private fun measureUploadMultiThread(threads: Int, bytesPerThread: Int, maxDurationMs: Long): Double {
        val totalSent = AtomicLong(0L)
        val startMs = System.currentTimeMillis()
        val lastUiUpdate = AtomicLong(startMs)

        val workers = (0 until threads).map { id ->
            thread {
                try {
                    val url = URL("https://speed.cloudflare.com/__up?t=$id&r=${System.nanoTime()}")
                    val conn = (url.openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        doOutput = true
                        connectTimeout = 5000
                        readTimeout = 10000
                        setFixedLengthStreamingMode(bytesPerThread)
                        setRequestProperty("Content-Type", "application/octet-stream")
                    }
                    val chunk = ByteArray(64 * 1024)
                    var sentThisThread = 0
                    conn.outputStream.use { out: OutputStream ->
                        while (sentThisThread < bytesPerThread) {
                            val toWrite = minOf(chunk.size, bytesPerThread - sentThisThread)
                            out.write(chunk, 0, toWrite)
                            sentThisThread += toWrite
                            val currentTotal = totalSent.addAndGet(toWrite.toLong())

                            val now = System.currentTimeMillis()
                            val prev = lastUiUpdate.get()
                            if (now - prev > 200 && lastUiUpdate.compareAndSet(prev, now)) {
                                val elapsedSec = (now - startMs) / 1000.0
                                if (elapsedSec > 0) {
                                    val mbps = (currentTotal * 8.0) / (elapsedSec * 1_000_000.0)
                                    runOnUiThread {
                                        tvUpload.text = String.format(Locale.US, "%.1f Mbps", mbps)
                                    }
                                }
                            }
                            if (now - startMs >= maxDurationMs) break
                        }
                        out.flush()
                    }
                    try {
                        conn.inputStream.use { it.readBytes() }
                    } catch (_: Exception) {}
                    conn.disconnect()
                } catch (_: Exception) {}
            }
        }
        workers.forEach { it.join() }

        val totalSec = ((System.currentTimeMillis() - startMs).coerceAtLeast(1)) / 1000.0
        return (totalSent.get() * 8.0) / (totalSec * 1_000_000.0)
    }
}
