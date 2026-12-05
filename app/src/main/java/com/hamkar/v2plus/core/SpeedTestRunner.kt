package com.hamkar.v2plus.core

import com.hamkar.v2plus.core.log.AppLog
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.random.Random

/**
 * Network runner for the Cloudflare speed test. All calls are
 * blocking; run on a worker thread.
 *
 * Every request travels THROUGH the VPN tunnel: the runner dials
 * the app's local SOCKS5 upstream (the same proxy the DCS probe in
 * core/probe.go uses) and asks it to connect to
 * speed.cloudflare.com:443, then layers TLS on top — so the numbers
 * describe the VPN path, not the bare connection. The SOCKS5 client
 * below mirrors probe.go's socks5Dial (no-auth, domain target).
 *
 * Endpoints (the backend of speed.cloudflare.com):
 *  - GET  https://speed.cloudflare.com/__down?bytes=N  -> N bytes
 *  - POST https://speed.cloudflare.com/__up            -> measures upload
 * Latency reuses the existing DCS probe ([CoreBridge.connectionTest]).
 *
 * Resilience contract: [run] never throws. Every failure is
 * reported once through [Listener.onFailed] with a redacted reason
 * category (timeout/refused/tls/status/io) — no addresses or
 * payload data are logged. [cancel] is thread-safe and idempotent;
 * a cancelled run reports [Listener.onCancelled] instead.
 */
class SpeedTestRunner(private val proxyAddr: String) {

    enum class Phase { DOWNLOAD, UPLOAD }

    interface Listener {
        /** Live rate while a phase runs (throttled to ~5 updates/s). */
        fun onProgress(phase: Phase, mbps: Double)

        fun onComplete(result: SpeedTestResult)

        /** [reason] is a redacted category, safe to log. */
        fun onFailed(reason: String)

        fun onCancelled()
    }

    @Volatile
    private var cancelled = false

    @Volatile
    private var activeSocket: Socket? = null

    /** Stops the run at the next checkpoint and closes the live socket. */
    fun cancel() {
        cancelled = true
        closeActive()
    }

    fun run(listener: Listener) {
        val startedAt = System.nanoTime()
        try {
            // Latency first (existing DCS probe through the tunnel).
            // A failed latency probe does not fail the test: the
            // throughput stages validate the data path themselves.
            val latencyMs = if (cancelled) -1L else CoreBridge.connectionTest(proxyAddr)
            if (cancelled) return listener.onCancelled()

            val downloadStages = runStages(
                listener, Phase.DOWNLOAD, startedAt, failHard = true,
            ) { size -> downloadOnce(size, listener) }
            if (cancelled) return listener.onCancelled()
            if (downloadStages.isEmpty()) return listener.onFailed("download")
            val downloadMbps = SpeedTestPlan.aggregateMbps(downloadStages)

            // Upload is best-effort: a failed upload stage ends the
            // upload phase with whatever was measured (possibly
            // nothing) instead of failing the whole test.
            val uploadStages = runStages(
                listener, Phase.UPLOAD, startedAt, failHard = false,
            ) { size -> uploadOnce(size, listener) }
            if (cancelled) return listener.onCancelled()
            val uploadMbps = SpeedTestPlan.aggregateMbps(uploadStages)

            AppLog.i(
                "SpeedTest",
                "done down=${SpeedTestMath.formatMbps(downloadMbps)}Mbps " +
                    "up=${SpeedTestMath.formatMbps(uploadMbps)}Mbps " +
                    "latency=${latencyMs}ms " +
                    "bytes=${downloadStages.sumOf { it.bytes }}+" +
                    "${uploadStages.sumOf { it.bytes }}",
            )
            listener.onComplete(
                SpeedTestResult(
                    latencyMs = latencyMs,
                    downloadMbps = downloadMbps,
                    uploadMbps = uploadMbps,
                    downloadBytes = downloadStages.sumOf { it.bytes },
                    uploadBytes = uploadStages.sumOf { it.bytes },
                )
            )
        } catch (t: Throwable) {
            if (cancelled) {
                listener.onCancelled()
            } else {
                val reason = reasonOf(t)
                AppLog.w("SpeedTest", "failed reason=$reason", t)
                listener.onFailed(reason)
            }
        } finally {
            closeActive()
        }
    }

    /**
     * Runs one phase's progressive stages until the plan says stop,
     * the overall deadline passes, or a stage fails (null). A stage
     * that fails after at least one success just ends the phase.
     */
    private fun runStages(
        listener: Listener,
        phase: Phase,
        startedAtNanos: Long,
        failHard: Boolean,
        once: (Long) -> SpeedStage?,
    ): List<SpeedStage> {
        val stages = mutableListOf<SpeedStage>()
        while (!cancelled) {
            val next = if (phase == Phase.DOWNLOAD) {
                SpeedTestPlan.nextDownloadSize(stages)
            } else {
                SpeedTestPlan.nextUploadSize(stages)
            } ?: break
            if (elapsedMs(startedAtNanos) > OVERALL_TIMEOUT_MS) break
            val stage = try {
                once(next)
            } catch (t: Throwable) {
                if (cancelled) break
                // First stage failing with failHard means the path
                // is broken: propagate so run() can classify it.
                // Otherwise a failed stage only truncates the phase.
                if (stages.isEmpty() && failHard) throw t
                AppLog.w("SpeedTest", "$phase stage failed, keeping partial result", t)
                null
            } ?: break
            stages += stage
            // Between stages, show the aggregate-so-far rate.
            listener.onProgress(phase, SpeedTestPlan.aggregateMbps(stages))
        }
        return stages
    }

    // -- one download stage -------------------------------------------------

    /**
     * Downloads [size] bytes from __down and times the body transfer.
     * Returns the measured stage (possibly partial when the stage
     * time cap cut it short), or null when no bytes arrived.
     */
    private fun downloadOnce(size: Long, listener: Listener): SpeedStage? {
        val socket = tunnel()
        val out = socket.getOutputStream()
        val input = socket.getInputStream()
        val request = "GET /__down?bytes=$size HTTP/1.1\r\n" +
            "Host: $HOST\r\nUser-Agent: $USER_AGENT\r\n" +
            "Accept: */*\r\nConnection: close\r\n\r\n"
        val start = System.nanoTime()
        out.write(request.toByteArray(Charsets.US_ASCII))
        out.flush()
        val header = readHeaderBlock(input) ?: throw IOException("no response headers")
        val status = parseStatus(header)
        if (status != 200) throw StatusException(status)
        val contentLength = parseContentLength(header)

        val estimator = ThroughputEstimator()
        val buffer = ByteArray(CHUNK_BYTES)
        var received = 0L
        var lastProgressAt = 0L
        while (!cancelled) {
            val n = input.read(buffer)
            if (n < 0) break
            received += n
            val elapsed = elapsedMs(start)
            estimator.add(elapsed, received)
            if (elapsed - lastProgressAt >= PROGRESS_INTERVAL_MS) {
                lastProgressAt = elapsed
                listener.onProgress(Phase.DOWNLOAD, estimator.currentMbps())
            }
            if (contentLength > 0 && received >= contentLength) break
            if (elapsed > STAGE_MAX_MS) break // partial stage still counts
        }
        val duration = elapsedMs(start)
        if (cancelled) return null
        if (received <= 0L) return null
        return SpeedStage(received, duration)
    }

    // -- one upload stage ---------------------------------------------------

    /**
     * POSTs [size] bytes to __up and times from the first payload
     * byte until the response is drained. Returns the measured
     * stage, or null when nothing could be written.
     */
    private fun uploadOnce(size: Long, listener: Listener): SpeedStage? {
        val socket = tunnel()
        val out = socket.getOutputStream()
        val input = socket.getInputStream()
        val headers = "POST /__up HTTP/1.1\r\n" +
            "Host: $HOST\r\nUser-Agent: $USER_AGENT\r\n" +
            "Content-Type: application/octet-stream\r\n" +
            "Content-Length: $size\r\nConnection: close\r\n\r\n"
        out.write(headers.toByteArray(Charsets.US_ASCII))
        out.flush()

        val estimator = ThroughputEstimator()
        var sent = 0L
        var lastProgressAt = 0L
        val start = System.nanoTime()
        while (sent < size && !cancelled) {
            val n = minOf(CHUNK_BYTES.toLong(), size - sent).toInt()
            out.write(PAYLOAD, 0, n)
            sent += n
            val elapsed = elapsedMs(start)
            estimator.add(elapsed, sent)
            if (elapsed - lastProgressAt >= PROGRESS_INTERVAL_MS) {
                lastProgressAt = elapsed
                listener.onProgress(Phase.UPLOAD, estimator.currentMbps())
            }
            if (elapsed > STAGE_MAX_MS) break
        }
        out.flush()
        if (cancelled) return null
        if (sent <= 0L) return null
        val header = readHeaderBlock(input) ?: throw IOException("no response headers")
        val status = parseStatus(header)
        if (status != 200) throw StatusException(status)
        drain(input, MAX_RESPONSE_DRAIN_BYTES)
        return SpeedStage(sent, elapsedMs(start))
    }

    // -- tunnel plumbing ----------------------------------------------------

    /**
     * Opens a TLS connection to speed.cloudflare.com:443 through the
     * local SOCKS5 upstream and registers it for [cancel].
     */
    private fun tunnel(): Socket {
        val raw = socks5Dial(HOST, HTTPS_PORT)
        val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
        val ssl = factory.createSocket(raw, HOST, HTTPS_PORT, true) as SSLSocket
        try {
            val params = ssl.sslParameters
            params.serverNames = listOf(SNIHostName(HOST))
            params.endpointIdentificationAlgorithm = "HTTPS"
            ssl.sslParameters = params
        } catch (e: Exception) {
            // SNI/hostname-verification hints are best-effort; the
            // default trust manager still validates the chain.
            AppLog.w("SpeedTest", "TLS params not applied: ${e.message}")
        }
        activeSocket = ssl
        ssl.startHandshake()
        return ssl
    }

    /**
     * Minimal SOCKS5 CONNECT client (no-auth, domain target) —
     * the Kotlin twin of probe.go's socks5Dial.
     */
    private fun socks5Dial(targetHost: String, targetPort: Int): Socket {
        val parts = proxyAddr.split(":")
        if (parts.size != 2) throw IOException("bad proxy address")
        val proxyHost = when (val h = parts[0]) {
            "", "0.0.0.0" -> "127.0.0.1"
            else -> h
        }
        val proxyPort = parts[1].toIntOrNull() ?: throw IOException("bad proxy port")
        val socket = Socket()
        socket.tcpNoDelay = true
        socket.connect(InetSocketAddress(proxyHost, proxyPort), CONNECT_TIMEOUT_MS)
        socket.soTimeout = IO_TIMEOUT_MS
        activeSocket = socket
        val out = socket.getOutputStream()
        val input = socket.getInputStream()

        out.write(byteArrayOf(0x05, 0x01, 0x00))
        out.flush()
        val greeting = readExactly(input, 2)
        if (greeting[0] != 0x05.toByte() || greeting[1] != 0x00.toByte()) {
            throw IOException("socks5: no acceptable auth method")
        }
        val hostBytes = targetHost.toByteArray(Charsets.US_ASCII)
        if (hostBytes.size > 255) throw IOException("socks5: host too long")
        val request = ByteArray(4 + 1 + hostBytes.size + 2)
        request[0] = 0x05
        request[1] = 0x01
        request[2] = 0x00
        request[3] = 0x03
        request[4] = hostBytes.size.toByte()
        hostBytes.copyInto(request, 5)
        request[5 + hostBytes.size] = (targetPort ushr 8).toByte()
        request[6 + hostBytes.size] = (targetPort and 0xFF).toByte()
        out.write(request)
        out.flush()
        val head = readExactly(input, 4)
        if (head[0] != 0x05.toByte()) throw IOException("socks5: bad reply version")
        if (head[1] != 0x00.toByte()) {
            throw IOException("socks5: connect rejected, code ${head[1]}")
        }
        val skip = when (head[3].toInt()) {
            0x01 -> 4
            0x04 -> 16
            0x03 -> readExactly(input, 1)[0].toInt() and 0xFF
            else -> throw IOException("socks5: bad address type ${head[3]}")
        }
        readExactly(input, skip + 2) // bound address + port
        return socket
    }

    // -- HTTP helpers ---------------------------------------------------------

    /** Reads until the CRLFCRLF header terminator; null on immediate EOF. */
    private fun readHeaderBlock(input: InputStream): String? {
        val buf = ByteArray(MAX_HEADER_BYTES)
        var len = 0
        var state = 0 // bytes of the \r\n\r\n terminator matched so far
        while (len < buf.size) {
            val b = input.read()
            if (b < 0) break
            buf[len++] = b.toByte()
            state = when {
                state == 0 && b == '\r'.code -> 1
                state == 1 && b == '\n'.code -> 2
                state == 2 && b == '\r'.code -> 3
                state == 3 && b == '\n'.code -> 4
                b == '\r'.code -> 1
                else -> 0
            }
            if (state == 4) break
        }
        if (len == 0) return null
        return String(buf, 0, len, Charsets.US_ASCII)
    }

    private fun parseStatus(header: String): Int {
        val firstLine = header.substringBefore("\r\n")
        val parts = firstLine.split(" ")
        return parts.getOrNull(1)?.toIntOrNull() ?: -1
    }

    private fun parseContentLength(header: String): Long {
        for (line in header.split("\r\n")) {
            val idx = line.indexOf(':')
            if (idx > 0 && line.substring(0, idx).trim()
                    .equals("Content-Length", ignoreCase = true)
            ) {
                return line.substring(idx + 1).trim().toLongOrNull() ?: -1L
            }
        }
        return -1L
    }

    private fun drain(input: InputStream, maxBytes: Long) {
        val buffer = ByteArray(CHUNK_BYTES)
        var left = maxBytes
        while (left > 0 && !cancelled) {
            val n = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
            if (n < 0) break
            left -= n
        }
    }

    private fun readExactly(input: InputStream, count: Int): ByteArray {
        val buf = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val n = input.read(buf, offset, count - offset)
            if (n < 0) throw IOException("socks5: unexpected EOF")
            offset += n
        }
        return buf
    }

    private fun closeActive() {
        try {
            activeSocket?.close()
        } catch (e: Exception) {
            // Already closed/reset; cancel must never throw.
        }
        activeSocket = null
    }

    private fun elapsedMs(startNanos: Long): Long =
        (System.nanoTime() - startNanos) / 1_000_000L

    private fun reasonOf(t: Throwable): String = when (t) {
        is StatusException -> "status"
        is SocketTimeoutException -> "timeout"
        is ConnectException -> "refused"
        is SSLException -> "tls"
        else -> {
            val msg = (t.message ?: "").lowercase()
            when {
                "timeout" in msg || "deadline" in msg -> "timeout"
                "refused" in msg -> "refused"
                "ssl" in msg || "tls" in msg || "handshake" in msg -> "tls"
                else -> "io"
            }
        }
    }

    private class StatusException(val status: Int) :
        IOException("unexpected status $status")

    companion object {
        const val HOST = "speed.cloudflare.com"
        const val HTTPS_PORT = 443
        const val USER_AGENT = "v2plus"

        const val CONNECT_TIMEOUT_MS = 8_000
        const val IO_TIMEOUT_MS = 10_000

        /** Hard ceiling for one stage so a trickling link cannot stall the test. */
        const val STAGE_MAX_MS = 20_000L

        /** Whole-run deadline across latency + download + upload. */
        const val OVERALL_TIMEOUT_MS = 60_000L

        const val PROGRESS_INTERVAL_MS = 200L
        const val CHUNK_BYTES = 32 * 1024
        const val MAX_HEADER_BYTES = 32 * 1024
        const val MAX_RESPONSE_DRAIN_BYTES = 64 * 1024L

        /** Incompressible-ish payload block, generated once and reused. */
        private val PAYLOAD: ByteArray = ByteArray(CHUNK_BYTES).also {
            Random(0xC10D).nextBytes(it)
        }
    }
}
