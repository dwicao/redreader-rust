package org.quantumbadger.redreader.activities

import android.content.Context
import android.content.Intent
import org.json.JSONObject
import org.quantumbadger.redreader.ImageLoader
import org.quantumbadger.redreader.Prefs
import org.quantumbadger.redreader.RedditApi
import org.quantumbadger.redreader.RedditApiException
import org.quantumbadger.redreader.UiHelpers
import java.net.HttpURLConnection
import java.net.URL

/**
 * Uploads an image to Imgur (port of ImgurUploadActivity). Requires an
 * Imgur client id, set as the `pref_imgur_client_id` preference string
 * (Settings -> Network in the original app); without one the screen
 * explains what to do instead of failing silently.
 */
class ImgurUploadActivity : FormActivity() {

    private var imageUrl: String = ""

    override fun setupFields() {
        supportActionBar?.title = "Upload to Imgur"
        imageUrl = intent.getStringExtra(EXTRA_URL).orEmpty()
        showField(1, "Image URL", imageUrl)
        hideField(2)
        hideField(3)
        sendButton.text = "Upload"
    }

    override fun onSend() {
        val url = text(1).trim()
        if (url.isEmpty()) {
            UiHelpers.toast(this, "No image URL")
            return
        }
        val clientId = Prefs.prefs.getString(KEY_IMGUR_CLIENT_ID, "") ?: ""
        if (clientId.isEmpty()) {
            UiHelpers.showError(
                this, "Imgur client ID needed",
                "Set your Imgur client ID with: adb shell / settings, " +
                    "or add the string preference '$KEY_IMGUR_CLIENT_ID' " +
                    "in the app preferences. Get one at api.imgur.com/oauth2/addclient."
            )
            return
        }
        setSendEnabled(false)
        apiCall(
            block = {
                val bytes = ImageLoader.downloadBytes(this, url)
                    ?: throw IllegalStateException("Failed to download image")
                uploadToImgur(clientId, bytes)
            },
            ui = { link ->
                setSendEnabled(true)
                UiHelpers.copyToClipboard(this, "imgur", link)
                androidx.appcompat.app.AlertDialog.Builder(this)
                    .setTitle("Uploaded")
                    .setMessage(link)
                    .setPositiveButton("Open") { _, _ -> UiHelpers.openExternal(this, link) }
                    .setNegativeButton(android.R.string.ok, null)
                    .show()
            },
            onError = { e ->
                setSendEnabled(true)
                UiHelpers.showError(this, "Upload failed", e.message ?: "Unknown error")
            }
        )
    }

    private fun uploadToImgur(clientId: String, bytes: ByteArray): String {
        val boundary = "----RedReaderRustBoundary7MA4YWxkTrZu0gW"
        val conn = URL("https://api.imgur.com/3/image").openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = 30000
        conn.readTimeout = 60000
        conn.setRequestProperty("Authorization", "Client-ID $clientId")
        conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        conn.setRequestProperty("User-Agent", org.quantumbadger.redreader.AccountManager.userAgent)
        val prefix = "--$boundary\r\nContent-Disposition: form-data; name=\"image\"; filename=\"image.jpg\"\r\nContent-Type: image/jpeg\r\n\r\n"
        val suffix = "\r\n--$boundary--\r\n"
        conn.outputStream.use { out ->
            out.write(prefix.toByteArray(Charsets.UTF_8))
            out.write(bytes)
            out.write(suffix.toByteArray(Charsets.UTF_8))
        }
        val code = conn.responseCode
        val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
        conn.disconnect()
        if (code !in 200..299) throw RedditApiException("Imgur HTTP $code: ${body.take(300)}")
        val link = JSONObject(body).optJSONObject("data")?.optString("link").orEmpty()
        if (link.isEmpty()) throw RedditApiException("Imgur response had no link: ${body.take(300)}")
        return link
    }

    override fun sendLabel(): String = "Upload"

    companion object {
        const val EXTRA_URL = "url"
        const val KEY_IMGUR_CLIENT_ID = "pref_imgur_client_id"

        fun intent(context: Context, url: String): Intent =
            Intent(context, ImgurUploadActivity::class.java).putExtra(EXTRA_URL, url)
    }
}
