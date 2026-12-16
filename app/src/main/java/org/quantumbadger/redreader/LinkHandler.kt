package org.quantumbadger.redreader

import android.content.Context
import android.content.Intent
import org.json.JSONObject
import org.quantumbadger.redreader.activities.AlbumListingActivity
import org.quantumbadger.redreader.activities.CommentListingActivity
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
