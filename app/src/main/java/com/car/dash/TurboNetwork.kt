package com.car.dash

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * IPv4-first DNS resolver ported from Kino v4.5.2:
 * Eliminates 15–20s IPv6 SYN blackholes on dual-stack ISPs/hotspots (JioFiber, Airtel, phone tether)
 * while preserving IPv6 fallback on IPv6-only networks.
 */
object Ipv4FirstDns : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val all = Dns.SYSTEM.lookup(hostname)
        val v4 = all.filterIsInstance<Inet4Address>()
        val v6 = all.filterNot { it is Inet4Address }
        return if (v4.isNotEmpty()) v4 + v6 else all
    }
}

/**
 * High-throughput SocketFactory ported from Kino v4.5.2:
 * Tunes SO_RCVBUF = 2 MB and TCP_NODELAY before connect() for fast initial buffering & scrubbing.
 */
class TurboSocketFactory(
    private val recvBufBytes: Int = 2 * 1024 * 1024
) : SocketFactory() {
    private val delegate = getDefault()

    private fun tune(s: Socket): Socket {
        try { s.receiveBufferSize = recvBufBytes } catch (_: Exception) {}
        try { s.tcpNoDelay = true } catch (_: Exception) {}
        return s
    }

    override fun createSocket(): Socket = tune(delegate.createSocket())
    override fun createSocket(host: String?, port: Int): Socket = tune(delegate.createSocket(host, port))
    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
        tune(delegate.createSocket(host, port, localHost, localPort))
    override fun createSocket(host: InetAddress?, port: Int): Socket = tune(delegate.createSocket(host, port))
    override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
        tune(delegate.createSocket(address, port, localAddress, localPort))
}

/**
 * Shared Kino-grade fast-fail & high-throughput networking layer for Kino, YouTube, YT Music, and Maps.
 */
object TurboNetwork {
    const val CHROME_DESKTOP_UA =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"
    const val CHROME_MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Mobile Safari/537.36"

    // Fast ALPN HTTP/2 + HTTP/1.1 client with 15s pingInterval for sub-300ms Google FIFE / Innertube probes
    val playbackClient: OkHttpClient = OkHttpClient.Builder()
        .dns(Ipv4FirstDns)
        .pingInterval(15, TimeUnit.SECONDS)
        .connectionPool(ConnectionPool(8, 30, TimeUnit.SECONDS))
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .callTimeout(16, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .followRedirects(true)
        .build()

    val playbackNoRedirectClient: OkHttpClient = OkHttpClient.Builder()
        .dns(Ipv4FirstDns)
        .pingInterval(15, TimeUnit.SECONDS)
        .connectionPool(ConnectionPool(8, 30, TimeUnit.SECONDS))
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .callTimeout(16, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    // Dedicated ExoPlayer OkHttpDataSource client with 2MB TCP receive buffer & 16-connection pool
    val mediaClient: OkHttpClient = OkHttpClient.Builder()
        .dispatcher(Dispatcher(Executors.newCachedThreadPool()).apply {
            maxRequests = 48
            maxRequestsPerHost = 16
        })
        .dns(Ipv4FirstDns)
        .socketFactory(TurboSocketFactory())
        .connectionPool(ConnectionPool(16, 45, TimeUnit.SECONDS))
        .pingInterval(15, TimeUnit.SECONDS)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .followRedirects(true)
        .build()

    /**
     * Truly coroutine-cancellable OkHttp call: cancelling a losing race branch closes the TCP socket immediately.
     */
    suspend fun executeCancellable(
        httpClient: OkHttpClient,
        request: Request
    ): Pair<Call, Response> = suspendCancellableCoroutine { cont ->
        val call = httpClient.newCall(request)
        cont.invokeOnCancellation {
            try { call.cancel() } catch (_: Exception) {}
        }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                if (cont.isActive) {
                    cont.resume(call to response)
                } else {
                    try { response.close() } catch (_: Exception) {}
                    try { call.cancel() } catch (_: Exception) {}
                }
            }
        })
    }

    suspend fun executeFastWithRetry(
        httpClient: OkHttpClient,
        request: Request,
        maxAttempts: Int = 2
    ): Pair<Call, Response> {
        var lastEx: Exception? = null
        for (attempt in 1..maxAttempts) {
            try {
                return executeCancellable(httpClient, request)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                lastEx = e
                if (attempt < maxAttempts) {
                    try { httpClient.connectionPool.evictAll() } catch (_: Exception) {}
                    delay(180L)
                }
            }
        }
        throw lastEx ?: IOException("Connection timed out")
    }

    /**
     * True first-winner race: returns the first non-null result immediately and cancels all losing branches.
     */
    suspend fun <T> raceFirstNonNull(
        vararg blocks: suspend () -> T?
    ): T? = coroutineScope {
        val ch = Channel<T?>(blocks.size)
        val jobs = blocks.map { block ->
            launch(Dispatchers.IO) {
                val res = try {
                    block()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                ch.trySend(res)
            }
        }
        var remaining = blocks.size
        try {
            while (remaining > 0) {
                val res = ch.receive()
                remaining--
                if (res != null) {
                    jobs.forEach { it.cancel() }
                    return@coroutineScope res
                }
            }
            null
        } finally {
            jobs.forEach { it.cancel() }
            ch.close()
        }
    }

    /**
     * Reads at most [maxBytes] from an HTTP response and cancels the socket if upstream streams a large binary.
     */
    fun readBoundedString(resp: Response, call: Call, maxBytes: Int = 1_500_000): String {
        val body = resp.body ?: return ""
        val declaredLen = body.contentLength()
        if (declaredLen > maxBytes.toLong()) {
            try { call.cancel() } catch (_: Exception) {}
            return ""
        }
        val stream = body.byteStream()
        val out = ByteArrayOutputStream(minOf(maxBytes, 65536))
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = stream.read(buf)
            if (n <= 0) break
            total += n
            if (total > maxBytes) {
                try { call.cancel() } catch (_: Exception) {}
                return ""
            }
            out.write(buf, 0, n)
        }
        return out.toString("UTF-8")
    }
}
