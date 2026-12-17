package org.quantumbadger.redreader

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class AuthException(message: String) : Exception(message)

/**
 * Reddit OAuth (port of `reddit/api/RedditOAuth.kt`):
 *  - logged-in users: authorization-code grant (permanent) + refresh tokens
 *  - anonymous browsing: installed-client device grant
 * Token request URLs/bodies and the Basic-auth header are built by the
 * Rust core (`oauth.*` methods); HTTP happens here in the shell.
 */
object AccountManager {

    private const val TOKEN_URL = "https://www.reddit.com/api/v1/access_token"
    private const val ME_URL = "https://oauth.reddit.com/api/v1/me"

    val userAgent: String
        get() = RustCore.callString(
            "oauth.user_agent",
            JSONObject().put("username", Prefs.username ?: ""),
            "text"
        )

    fun isLoggedIn(): Boolean = !Prefs.username.isNullOrEmpty()

    fun requireClientId(context: Context): String {
        val clientId = Prefs.clientId(context)
        if (clientId.isEmpty()) {
            throw AuthException(
                "No Reddit client ID configured. Add one under " +
                    "Settings -> Network -> Reddit client ID override " +
                    "(or bundle assets/reddit_auth.txt at build time)."
            )
        }
        return clientId
    }

    fun authorizeUrl(context: Context): String {
        val clientId = requireClientId(context)
        return RustCore.callString(
            "oauth.authorize_url",
            JSONObject().put("clientId", clientId),
            "url"
        )
    }

    /** Returns a valid access token, refreshing / device-granting as needed. */
    @Synchronized
    fun ensureAccessToken(context: Context, forceRefresh: Boolean = false): String {
        val nowSec = System.currentTimeMillis() / 1000
        val existing = Prefs.accessToken
        if (!forceRefresh && !existing.isNullOrEmpty()) {
            val usable = RustCore.call(
                "oauth.token_usable",
                JSONObject()
                    .put("hasToken", true)
                    .put("nowSec", nowSec)
                    .put("expiry", Prefs.tokenExpiryEpochSec)
            ).optBoolean("usable")
            if (usable) return existing
        }
        val refresh = Prefs.refreshToken
        if (!refresh.isNullOrEmpty()) {
            try {
                val body = RustCore.callString(
                    "oauth.token_body_refresh",
                    JSONObject().put("refreshToken", refresh),
                    "body"
                )
                return requestToken(context, body)
            } catch (e: Exception) {
                // Fall through to a fresh device grant.
            }
        }
        if (isLoggedIn()) {
            throw AuthException("Session expired. Please log in again.")
        }
        val body = RustCore.callString(
            "oauth.token_body_device",
            JSONObject().put("deviceId", Prefs.deviceId),
            "body"
        )
        return requestToken(context, body)
    }

    private fun requestToken(context: Context, formBody: String): String {
        val clientId = requireClientId(context)
        val basic = RustCore.callString(
            "oauth.basic_auth",
            JSONObject().put("clientId", clientId),
            "header"
        )
        val conn = (URL(TOKEN_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 30000
            readTimeout = 30000
            setRequestProperty("Authorization", basic)
            setRequestProperty("User-Agent", userAgent)
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        }
        conn.outputStream.use { it.write(formBody.toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
        if (code !in 200..299) {
            throw AuthException("Token request failed (HTTP $code): $text")
        }
        val parsed = RustCore.call(
            "oauth.parse_token_response",
            JSONObject()
                .put("text", text)
                .put("nowSec", System.currentTimeMillis() / 1000)
        )
        val token = parsed.optString("accessToken")
        if (token.isEmpty()) throw AuthException("Token response had no access_token: $text")
        Prefs.accessToken = token
        Prefs.tokenExpiryEpochSec = parsed.optLong("expiry")
        parsed.optString("refreshToken").takeIf { it.isNotEmpty() }
            ?.let { Prefs.refreshToken = it }
        return token
    }

    /** Exchanges an authorization code, then fetches and stores the username. */
    fun exchangeCode(context: Context, code: String) {
        val body = RustCore.callString(
            "oauth.token_body_code",
            JSONObject().put("code", code),
            "body"
        )
        requestToken(context, body)
        val token = Prefs.accessToken ?: throw AuthException("No access token after login")
        val conn = (URL(ME_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 30000
            readTimeout = 30000
            setRequestProperty("Authorization", "bearer $token")
            setRequestProperty("User-Agent", userAgent)
        }
        val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        val name = RustCore.callString(
            "oauth.me_username", JSONObject().put("text", text), "name"
        )
        if (name.isEmpty()) throw AuthException("Could not fetch username: $text")
        Prefs.username = name
    }

    fun logout() {
        Prefs.clearAccount()
    }

    /** Scope list constant, kept for parity with the original OAuth helper. */
    val scopes: JSONArray get() = JSONArray()
}
