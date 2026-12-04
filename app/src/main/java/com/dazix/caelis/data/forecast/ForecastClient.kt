package com.dazix.caelis.data.forecast

import com.dazix.caelis.domain.forecast.ForecastPoints
import com.dazix.caelis.domain.forecast.ForecastRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Fetches the weather (Open-Meteo) and the Kp outlook (NOAA SWPC) for the forecast screen.
 *
 * ## The second of the two files in `app/src/main` allowed to touch the network
 *
 * `data/horizon/DemTileDownloader.kt` was the only one, and sent nothing but a tile number. A weather
 * forecast cannot be had without saying roughly where for, so adding it was decided out loud, and it is
 * kept as narrow and as checkable as the first:
 *  - `NetworkIsolationTest` lists exactly these two files and fails the build on a third;
 *  - every URL is built by [ForecastRequest]: the weather request carries the observer's position
 *    rounded to 0.1° (~10 km) and horizon points derived from that rounded position, the Kp request no
 *    position at all; no identifiers, no cookies, no request body;
 *  - [consent] (its own, separate from the terrain's) is consulted on every call, so withdrawing it in
 *    Settings stops the very next request;
 *  - a build without the `INTERNET` permission still opens the screen and says the forecast is not
 *    available.
 *
 * @param consent whether the user agreed to forecast downloads. Checked per call.
 */
open class ForecastClient(
    private val consent: suspend () -> Boolean,
) {

    /** Thrown instead of connecting when the user has not agreed, or has said no. */
    class NotPermittedException : IOException("forecast download not permitted by the user")

    /** Thrown when the server answered, but not with a forecast. */
    class ServerException(val status: Int) : IOException("forecast server returned HTTP $status")

    /** The Open-Meteo response for [points], as raw JSON bytes. */
    open suspend fun fetchWeather(points: ForecastPoints): ByteArray {
        if (!consent()) throw NotPermittedException()
        return get(ForecastRequest.weatherUrl(points))
    }

    /** SWPC's three-day planetary Kp forecast, as raw JSON bytes. */
    open suspend fun fetchKp(): ByteArray {
        if (!consent()) throw NotPermittedException()
        return get(ForecastRequest.NOAA_KP_URL)
    }

    private suspend fun get(url: String): ByteArray = withContext(Dispatchers.IO) {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = true
            useCaches = false
            // No cookies, no identifying headers: the URL is the whole request.
            setRequestProperty("Accept", "application/json")
        }
        try {
            val status = connection.responseCode
            if (status != HttpURLConnection.HTTP_OK) throw ServerException(status)
            connection.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    // A forecast is ~100 kB; anything near this is not one, and must not fill the heap.
                    if (total > MAX_RESPONSE_BYTES) throw IOException("forecast response too large")
                    out.write(buffer, 0, n)
                }
                out.toByteArray()
            }
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 30_000
        private const val MAX_RESPONSE_BYTES = 4L * 1024 * 1024
    }
}
