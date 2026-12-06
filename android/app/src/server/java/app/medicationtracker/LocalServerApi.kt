package app.medicationtracker

import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

internal data class ServerProfile(val id: String, val name: String)
internal data class ServerSnapshot(val revision: Long, val snapshot: String?)
internal data class GoogleChallenge(val state: String, val proof: String, val clientId: String)
internal data class YandexChallenge(val state: String, val proof: String, val authorizationUrl: String)

internal class LocalServerApi {
    private val host = if (Build.HARDWARE in setOf("ranchu", "goldfish")) "10.0.2.2" else "127.0.0.1"
    private val cloudUrl = BuildConfig.TRACKER_CLOUD_URL

    class Rejected(val status: Int) : IOException()

    suspend fun startGoogle(): GoogleChallenge = request("POST", "/v1/auth/google/start") {
        val json = JSONObject(it)
        GoogleChallenge(json.getString("state"), json.getString("proof"), json.getString("client_id"))
    }

    suspend fun exchangeGoogle(challenge: GoogleChallenge, idToken: String): String {
        return exchange("google", challenge.state, challenge.proof, idToken)
    }

    suspend fun startYandex(): YandexChallenge = request("POST", "/v1/auth/yandex/start") {
        val json = JSONObject(it)
        YandexChallenge(json.getString("state"), json.getString("proof"), json.getString("authorization_url"))
    }

    suspend fun exchangeYandex(challenge: YandexChallenge, code: String): String =
        exchange("yandex", challenge.state, challenge.proof, code)

    private suspend fun exchange(provider: String, state: String, proof: String, credential: String): String {
        val body = JSONObject().put("state", state).put("proof", proof).put("credential", credential)
        return request("POST", "/v1/auth/$provider/exchange", body = body.toString()) {
            JSONObject(it).getString("access_token")
        }
    }

    suspend fun account(token: String): String = request("GET", "/v1/me", token) {
        JSONObject(it).getString("id")
    }

    suspend fun profiles(token: String): List<ServerProfile> = request("GET", "/v1/profiles", token) {
        val items = JSONArray(it)
        List(items.length()) { index ->
            val item = items.getJSONObject(index)
            ServerProfile(item.getString("id"), item.getString("name"))
        }
    }

    suspend fun createProfile(token: String, name: String): ServerProfile =
        request("POST", "/v1/profiles", token, JSONObject().put("name", name).toString()) {
            val item = JSONObject(it)
            ServerProfile(item.getString("id"), item.getString("name"))
        }

    suspend fun logout(token: String) = request("DELETE", "/v1/session", token) { Unit }

    suspend fun snapshot(token: String, profileId: String): ServerSnapshot =
        request("GET", snapshotPath(profileId), token, decode = ::decodeSnapshot)

    suspend fun upload(token: String, profileId: String, revision: Long, snapshot: String): ServerSnapshot {
        val body = JSONObject().put("revision", revision).put("snapshot", snapshot)
        return request("PUT", snapshotPath(profileId), token, body.toString(), ::decodeSnapshot)
    }

    private fun snapshotPath(profileId: String) = "/v1/profiles/${java.util.UUID.fromString(profileId)}/snapshot"

    private fun decodeSnapshot(body: String): ServerSnapshot {
        val json = JSONObject(body)
        return ServerSnapshot(json.getLong("revision"), if (json.isNull("snapshot")) null else json.getString("snapshot"))
    }

    private suspend fun <T> request(
        method: String,
        path: String,
        token: String? = null,
        body: String? = null,
        decode: (String) -> T
    ): T = withContext(Dispatchers.IO) {
        val baseUrl = cloudUrl.ifEmpty { "http://$host:8080" }
        val connection = URL("$baseUrl$path").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.instanceFollowRedirects = false
            connection.connectTimeout = if (cloudUrl.isEmpty()) 5_000 else 15_000
            connection.readTimeout = if (cloudUrl.isEmpty()) 25_000 else 90_000
            connection.setRequestProperty("Connection", "close")
            if (token != null) connection.setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val status = connection.responseCode
            if (status !in 200..299) throw Rejected(status)
            decode(if (status == 204) "" else connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
        } finally {
            connection.disconnect()
        }
    }
}
