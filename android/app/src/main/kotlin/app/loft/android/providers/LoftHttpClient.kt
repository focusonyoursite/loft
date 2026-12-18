package app.loft.android.providers

import app.loft.android.core.LoftLog
import app.loft.android.core.NetworkGate
import app.loft.android.core.NetworkMode
import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * Shared HTTP/2 keep-alive pool across Chat Completions and ElevenLabs TTS so subsequent
 * turns reuse warm TLS sockets instead of paying a 200-500 ms cold handshake penalty.
 */
object LoftHttpClient {
    private const val TAG = "http-pool"

    val shared: OkHttpClient = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    /**
     * Performs a lightweight non-blocking HEAD preconnect strictly gated by [NetworkGate].
     * Safe to call on service connect or resume; never sends API keys or user data.
     */
    fun preconnect(url: String, networkMode: NetworkMode, allowElevenLabs: Boolean = false) {
        if (networkMode == NetworkMode.AIR_GAPPED) return
        val decision = NetworkGate.evaluate(url, networkMode, allowElevenLabs = allowElevenLabs)
        if (!decision.allowed) return
        val request = try {
            Request.Builder()
                .url(url)
                .head()
                .header("Connection", "keep-alive")
                .build()
        } catch (_: IllegalArgumentException) {
            return
        }
        shared.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                LoftLog.trace(TAG, "Preconnect skipped: ${e.javaClass.simpleName}")
            }

            override fun onResponse(call: Call, response: Response) {
                response.close()
                LoftLog.trace(TAG, "Preconnect warmed host=${request.url.host} code=${response.code}")
            }
        })
    }
}
