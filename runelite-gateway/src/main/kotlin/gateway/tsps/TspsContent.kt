package gateway.tsps

import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * Reads a tsps content resource (`/api/<name>`, next to the game socket): its body, "" when tsps
 * doesn't serve it (404), null when tsps can't be reached or fails.
 */
class TspsContent(private val url: String) : () -> String? {
    override fun invoke(): String? =
        try {
            val response = client.send(HttpRequest.newBuilder(URI.create(url)).timeout(REQUEST_TIMEOUT).GET().build(), HttpResponse.BodyHandlers.ofString())
            when (response.statusCode()) {
                OK -> response.body()
                NOT_FOUND -> ""
                else -> null
            }
        } catch (e: IOException) {
            null
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        }

    private companion object {
        // Share the HTTP/1.1 connection pool across the cache resources. TSPS handles protocol
        // upgrades as game socket requests, so the default HTTP/2 upgrade can't be used here.
        val client: HttpClient by lazy {
            HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(CONNECT_TIMEOUT).build()
        }
        val CONNECT_TIMEOUT: Duration = Duration.ofSeconds(2)
        val REQUEST_TIMEOUT: Duration = Duration.ofSeconds(10)
        const val OK = 200
        const val NOT_FOUND = 404
    }
}
