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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * IPv4-first DNS resolver:
 * Eliminates 15–20s IPv6 SYN blackholes on dual-stack ISPs/hotspots (JioFiber, Airtel, phone tether)
 * while preserving IPv6 fallback on IPv6-only networks.
 */
object Ipv4FirstDns : Dns {
    private const val TTL_MS = 60_000L
    private val cache = ConcurrentHashMap<String, Pair<Long, List<InetAddress>>>()

    override fun lookup(hostname: String): List<InetAddress> {
        val now = System.currentTimeMillis()
        cache[hostname]?.let { (exp, addrs) ->
            if (now < exp && addrs.isNotEmpty()) return addrs
        }
        val all = Dns.SYSTEM.lookup(hostname)
        val v4 = all.filterIsInstance<Inet4Address>()
        val v6 = all.filterNot { it is Inet4Address }
        val sorted = if (v4.isNotEmpty()) v4 + v6 else all
        if (sorted.isNotEmpty()) {
            if (cache.size > 128) cache.clear()
            cache[hostname] = (now + TTL_MS) to sorted
        }
        return sorted
    }
}

/**
 * High-throughput SocketFactory:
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
 * Separates foreground high-priority playback probes from low-priority background pre-warming/title tasks
 * so active taps NEVER queue behind background requests on lh3.googleusercontent.com!
 */
object TurboNetwork {
    const val CHROME_DESKTOP_UA =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"
    const val CHROME_MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Mobile Safari/537.36"

    private fun fastDispatcher(maxReq: Int, maxPerHost: Int, name: String = "VektorNet"): Dispatcher {
        val pool = java.util.concurrent.ThreadPoolExecutor(
            0,
            maxReq.coerceAtLeast(4),
            45L,
            TimeUnit.SECONDS,
            java.util.concurrent.SynchronousQueue(),
            java.util.concurrent.ThreadFactory { r ->
                Thread(r, name).apply { isDaemon = true }
            },
            java.util.concurrent.ThreadPoolExecutor.CallerRunsPolicy()
        )
        return Dispatcher(pool).apply {
            maxRequests = maxReq
            maxRequestsPerHost = maxPerHost
        }
    }

    // High-concurrency foreground client (Innertube, OSRM, Overpass, album fetch)
    val playbackClient: OkHttpClient = OkHttpClient.Builder()
        .dispatcher(fastDispatcher(32, 16, "VektorPlayNet"))
        .dns(Ipv4FirstDns)
        .pingInterval(15, TimeUnit.SECONDS)
        .connectionPool(ConnectionPool(12, 60, TimeUnit.SECONDS))
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .callTimeout(14, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .followRedirects(true)
        .build()

    // Ultra-snappy fail-fast probe client for Kino DASH/MP4 stream races (<5s cap)
    val fastProbeClient: OkHttpClient = OkHttpClient.Builder()
        .dispatcher(fastDispatcher(24, 12, "VektorProbeNet"))
        .dns(Ipv4FirstDns)
        .pingInterval(15, TimeUnit.SECONDS)
        .connectionPool(ConnectionPool(12, 60, TimeUnit.SECONDS))
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS)
        .callTimeout(6, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .followRedirects(true)
        .build()

    val playbackNoRedirectClient: OkHttpClient = OkHttpClient.Builder()
        .dispatcher(fastDispatcher(24, 12, "VektorNoRedirNet"))
        .dns(Ipv4FirstDns)
        .pingInterval(15, TimeUnit.SECONDS)
        .connectionPool(ConnectionPool(12, 60, TimeUnit.SECONDS))
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .writeTimeout(6, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    // Isolated low-priority background client for Kino pre-warming & title HEAD lookups
    // Never blocks foreground taps or ExoPlayer sockets!
    val backgroundClient: OkHttpClient = OkHttpClient.Builder()
        .dispatcher(fastDispatcher(10, 4, "VektorBgNet"))
        .dns(Ipv4FirstDns)
        .connectionPool(ConnectionPool(6, 45, TimeUnit.SECONDS))
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(7, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS)
        .callTimeout(9, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .followRedirects(true)
        .build()

    // Dedicated ExoPlayer OkHttpDataSource client with 2MB TCP receive buffer & 12-connection pool
    val mediaClient: OkHttpClient = OkHttpClient.Builder()
        .dispatcher(fastDispatcher(24, 12, "VektorMediaNet"))
        .dns(Ipv4FirstDns)
        .socketFactory(TurboSocketFactory())
        .connectionPool(ConnectionPool(12, 60, TimeUnit.SECONDS))
        .pingInterval(15, TimeUnit.SECONDS)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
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
                    delay(150L)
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
