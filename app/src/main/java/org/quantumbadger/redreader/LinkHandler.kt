package org.quantumbadger.redreader

import android.content.Context
import android.content.Intent
import org.json.JSONObject
import org.quantumbadger.redreader.activities.AlbumListingActivity
import org.quantumbadger.redreader.activities.CommentListingActivity
import org.quantumbadger.redreader.activities.ImageViewActivity
import org.quantumbadger.redreader.activities.OAuthLoginActivity
import org.quantumbadger.redreader.activities.PMSendActivity
import org.quantumbadger.redreader.activities.PostListingActivity
import org.quantumbadger.redreader.activities.SubredditAboutActivity
import org.quantumbadger.redreader.activities.WebViewActivity

/**
 * Opens a URL the way the original `LinkHandler` does: the Rust core
 * (`url.route`, port of `RedditURLParser` + routing) decides the route
 * and parameters; this object only executes the matching in-app intent.
 * Everything unrouted goes to the browser.
 */
object LinkHandler {

    fun open(context: Context, url: String) {
        val route = RustCore.call("url.route", JSONObject().put("url", url))
        fun s(key: String): String = route.optString(key)
        fun sn(key: String): String? = s(key).takeIf { it.isNotEmpty() }

        when (route.optString("route")) {
            "external" -> openExternalHonoringPrefs(context, url)
            "frontpage" -> context.startActivity(
                PostListingActivity.frontpageIntent(context, PostSortLite.default(context))
            )
            "subreddit" -> context.startActivity(
                PostListingActivity.subredditIntent(context, s("subreddit"), s("sort"), s("timeFilter"))
            )
            "post_comments" -> context.startActivity(
                CommentListingActivity.intent(
                    context,
                    subreddit = sn("subreddit"),
                    postId = s("postId"),
                    commentId = sn("commentId"),
                    sort = sn("sort"),
                    postJson = null
                )
            )
            "post" -> openPostById(context, s("postId"))
            "video" -> openVideoPlayer(context, url, s("postId"), s("videoId"), s("dashUrl"))
            "gallery" -> context.startActivity(
                AlbumListingActivity.intent(context, galleryId = s("galleryId"))
            )
            "search" -> context.startActivity(
                PostListingActivity.searchIntent(
                    context,
                    query = s("query"),
                    subreddit = sn("subreddit"),
                    sort = s("sort")
                )
            )
            "user" -> context.startActivity(
                PostListingActivity.userIntent(context, s("kind"), s("username"), s("sort"))
            )
            "multireddit" -> context.startActivity(
                PostListingActivity.multiredditIntent(
                    context,
                    username = s("username"),
                    multiName = s("multiName"),
                    sort = s("sort")
                )
            )
            "subreddit_about" -> context.startActivity(
                SubredditAboutActivity.intent(context, s("subreddit"))
            )
            "compose" -> context.startActivity(
                PMSendActivity.intent(
                    context,
                    to = s("to"),
                    subject = s("subject"),
                    message = s("message")
                )
            )
            "none" -> Unit
            else -> openExternalHonoringPrefs(context, url)
        }
    }

    /**
     * External-link routing honoring Settings (Behaviour): Custom Tabs
     * when enabled, else the in-app WebView when enabled, else the
     * system browser. Both default off (absent keys keep today's routing).
     */
    private fun openExternalHonoringPrefs(context: Context, url: String) {
        if (Prefs.useCustomTabs(context)) {
            try {
                val intent = androidx.browser.customtabs.CustomTabsIntent.Builder()
                    .build().intent.apply { data = android.net.Uri.parse(url) }
                if (context !is android.app.Activity) {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                return
            } catch (e: Exception) {
                CrashLog.log("LinkHandler", "custom tab failed url=$url", e)
            }
        }
        if (Prefs.useInternalBrowser(context)) {
            val intent = WebViewActivity.intent(context, url)
            if (context !is android.app.Activity) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            return
        }
        UiHelpers.openExternal(context, url)
    }

    /**
     * Comment-embedded video (`/link/<postId>/video/<videoId>/player`):
     * fetch the post for its authoritative DASH manifest and play it in
     * the viewer. The manifest derived from the video slug
     * (`https://v.redd.it/<videoId>/DASHPlaylist.mpd`) is playable on its
     * own, so it is used whenever the post fetch yields no manifest —
     * a null/failed fetch must not block playback.
     */
    private fun openVideoPlayer(
        context: Context, sourceUrl: String, postId: String, videoId: String,
        derivedDash: String
    ) {
        Thread {
            val main = android.os.Handler(android.os.Looper.getMainLooper())
            fun openViewer(dash: String, title: String) {
                context.startActivity(
                    ImageViewActivity.intent(context, sourceUrl, title, dash)
                )
            }
            try {
                val post = if (postId.isNotEmpty()) {
                    RedditApi.fetchPostById(context, postId)
                } else {
                    null
                }
                val postDash = post?.mediaDashUrl?.takeIf { it.isNotEmpty() }
                val dash = postDash ?: derivedDash
                main.post {
                    if (dash.isNotEmpty()) {
                        if (postDash == null) {
                            CrashLog.log(
                                "LinkHandler",
                                "video_player using derived dash postId=$postId " +
                                    "videoId=$videoId postFetched=${post != null}"
                            )
                        }
                        openViewer(dash, post?.title?.takeIf { it.isNotEmpty() } ?: "Video")
                    } else {
                        UiHelpers.toast(context, "Video not available")
                    }
                }
            } catch (e: Exception) {
                CrashLog.log("LinkHandler", "video_player fetch failed postId=$postId videoId=$videoId", e)
                main.post {
                    if (derivedDash.isNotEmpty()) {
                        CrashLog.log(
                            "LinkHandler",
                            "video_player fetch threw, using derived dash postId=$postId videoId=$videoId",
                            e
                        )
                        openViewer(derivedDash, "Video")
                        return@post
                    }
                    val activity = context as? android.app.Activity
                    if (activity != null && !activity.isFinishing) {
                        UiHelpers.showError(
                            activity, "Video failed to load",
                            "postId=$postId videoId=$videoId\n\n${e.stackTraceToString().take(2500)}"
                        )
                    } else {
                        UiHelpers.toast(context, e.message ?: "Failed to load video")
                    }
                }
            }
        }.start()
    }

    private fun openPostById(context: Context, postId: String) {
        Thread {
            try {
                val post = RedditApi.fetchPostById(context, postId)
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    if (post == null) {
                        UiHelpers.toast(context, "Post not found")
                        return@post
                    }
                    if (post.isGallery) {
                        context.startActivity(AlbumListingActivity.intent(context, post = post))
                    } else {
                        context.startActivity(
                            CommentListingActivity.intent(
                                context,
                                subreddit = post.subreddit.ifEmpty { null },
                                postId = post.id,
                                commentId = null,
                                sort = null,
                                postJson = post
                            )
                        )
                    }
                }
            } catch (e: Exception) {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    UiHelpers.toast(context, e.message ?: "Failed to load post")
                }
            }
        }.start()
    }

    /** Starts the OAuth login flow (used by LinkDispatch for the redirect). */
    fun openOAuthCode(context: Context, code: String) {
        val intent = Intent(context, OAuthLoginActivity::class.java).apply {
            putExtra(OAuthLoginActivity.EXTRA_CODE, code)
            if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}

object PostSortLite {
    fun default(context: Context): String = Prefs.defaultPostSort(context).first
}
