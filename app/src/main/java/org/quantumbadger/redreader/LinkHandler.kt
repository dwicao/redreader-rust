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

/**
 * Opens a URL the way the original `LinkHandler` does: Reddit URLs are
 * classified by the Rust core (`url.parse`, port of `RedditURLParser`) and
 * routed to in-app screens; everything else goes to the browser.
 */
object LinkHandler {

    fun open(context: Context, url: String) {
        val parsed = RustCore.call("url.parse", JSONObject().put("url", url))
        val type = parsed.optString("type")
        fun optString(key: String): String? =
            parsed.optString(key).takeIf { it.isNotEmpty() && it != "null" }

        when (type) {
            "external", "unknown" -> UiHelpers.openExternal(context, url)
            "subreddit_listing" -> {
                val subreddit = optString("subreddit")
                val feed = optString("feed")
                val intent = if (subreddit.isNullOrEmpty()) {
                    PostListingActivity.frontpageIntent(context, PostSortLite.default(context))
                } else {
                    PostListingActivity.subredditIntent(
                        context, subreddit,
                        optString("sort") ?: "hot",
                        optString("timeFilter") ?: ""
                    )
                }
                context.startActivity(intent)
            }
            "post_comments" -> context.startActivity(
                CommentListingActivity.intent(
                    context,
                    subreddit = optString("subreddit"),
                    postId = optString("postId") ?: return,
                    commentId = optString("commentId"),
                    sort = optString("sort"),
                    postJson = null
                )
            )
            "post_id" -> openPostById(context, optString("postId") ?: return)
            "video_player" -> openVideoPlayer(
                context,
                optString("postId") ?: return,
                optString("videoId") ?: ""
            )
            "gallery" -> context.startActivity(
                AlbumListingActivity.intent(context, galleryId = optString("galleryId") ?: return)
            )
            "search" -> context.startActivity(
                PostListingActivity.searchIntent(
                    context,
                    query = optString("query") ?: "",
                    subreddit = optString("subreddit"),
                    sort = optString("sort") ?: "relevance"
                )
            )
            "user_post_listing" -> context.startActivity(
                PostListingActivity.userIntent(context, "user_posts", optString("username") ?: return, optString("sort") ?: "new")
            )
            "user_comment_listing" -> context.startActivity(
                PostListingActivity.userIntent(context, "user_comments", optString("username") ?: return, optString("sort") ?: "new")
            )
            "user_overview_listing", "user_profile" -> context.startActivity(
                PostListingActivity.userIntent(context, "user_overview", optString("username") ?: return, optString("sort") ?: "new")
            )
            "user_special_listing" -> {
                val tab = optString("tab") ?: "saved"
                val kind = when (tab) {
                    "hidden" -> "user_hidden"
                    "upvoted" -> "user_upvoted"
                    "downvoted" -> "user_downvoted"
                    else -> "user_saved"
                }
                context.startActivity(
                    PostListingActivity.userIntent(context, kind, optString("username") ?: return, optString("sort") ?: "new")
                )
            }
            "multireddit_listing" -> context.startActivity(
                PostListingActivity.multiredditIntent(
                    context,
                    username = optString("username") ?: return,
                    multiName = optString("multiName") ?: return,
                    sort = optString("sort") ?: "hot"
                )
            )
            "subreddit_about" -> context.startActivity(
                SubredditAboutActivity.intent(context, optString("subreddit") ?: return)
            )
            "compose_message" -> context.startActivity(
                PMSendActivity.intent(
                    context,
                    to = optString("to") ?: "",
                    subject = optString("subject") ?: "",
                    message = optString("message") ?: ""
                )
            )
            else -> UiHelpers.openExternal(context, url)
        }
    }

    /**
     * Comment-embedded video (`/link/<postId>/video/<videoId>/player`):
     * fetch the post for its authoritative DASH manifest and play it in
     * the viewer; fall back to deriving the manifest URL from the slug.
     */
    private fun openVideoPlayer(context: Context, postId: String, videoId: String) {
        Thread {
            val main = android.os.Handler(android.os.Looper.getMainLooper())
            try {
                val post = RedditApi.fetchPostById(context, postId)
                main.post {
                    val dash = post?.mediaDashUrl?.takeIf { it.isNotEmpty() }
                        ?: derivedDashUrl(videoId)
                    if (post != null && dash.isNotEmpty()) {
                        context.startActivity(
                            ImageViewActivity.intent(context, post.findUrl, post.title, dash)
                        )
                    } else {
                        UiHelpers.toast(context, "Video not available")
                    }
                }
            } catch (e: Exception) {
                CrashLog.log("LinkHandler", "video_player fetch failed postId=$postId videoId=$videoId", e)
                main.post {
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

    private fun derivedDashUrl(videoId: String): String =
        if (videoId.isNotEmpty()) "https://v.redd.it/$videoId/DASHPlaylist.mpd" else ""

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
