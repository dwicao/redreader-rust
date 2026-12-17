package org.quantumbadger.redreader

import org.json.JSONArray
import org.json.JSONObject

/** Kotlin model objects mapped from the Rust-normalised JSON (see `models.rs`). */

data class GalleryItem(
    val mediaId: String,
    val caption: String,
    val outboundUrl: String,
    val url: String,
    /** Source dimensions (0 = unknown); used to pre-size thumbnails. */
    val width: Int = 0,
    val height: Int = 0
) {
    companion object {
        fun fromJson(o: JSONObject): GalleryItem = GalleryItem(
            mediaId = o.optString("mediaId"),
            caption = o.optString("caption"),
            outboundUrl = o.optString("outboundUrl"),
            url = o.optString("url"),
            width = o.optInt("width", 0),
            height = o.optInt("height", 0)
        )
    }
}

data class PreviewResolution(
    val url: String,
    val width: Int,
    val height: Int
)

data class RustPost(
    val id: String,
    val name: String,
    val title: String,
    val author: String,
    val subreddit: String,
    val domain: String,
    val url: String,
    val findUrl: String,
    val permalink: String,
    val selftext: String,
    val selftextHtml: String,
    val numComments: Int,
    val score: Long,
    val upvoteRatio: Double,
    val createdUtc: Double,
    val over18: Boolean,
    val spoiler: Boolean,
    val stickied: Boolean,
    val archived: Boolean,
    val hidden: Boolean,
    val saved: Boolean,
    val isSelf: Boolean,
    val isVideo: Boolean,
    val postHint: String,
    val likes: String, // "up" | "down" | "none"
    val editedUtc: Double,
    val linkFlairText: String,
    val authorFlairText: String,
    val thumbnail: String,
    val previewSource: String,
    val previewResolutions: List<String>,
    val previewResolutionDetails: List<PreviewResolution> = emptyList(),
    val mediaVideoUrl: String,
    val galleryItems: List<GalleryItem>,
    val distinguished: String,
    val suggestedSort: String,
    val removedByCategory: String,
    var isRead: Boolean = false,
    /** Sibling `DASH_audio.mp4` for Reddit videos ("" = no separate track). */
    val mediaAudioUrl: String = "",
    /** DASH manifest for Reddit videos ("" = not a Reddit-hosted video). */
    val mediaDashUrl: String = "",
    /** HD source computed by the Rust core at parse time (see util.full_image_url). */
    val fullImageUrl: String = "",
    /** Plain-text selftext precomputed by the Rust core at parse time. */
    val selftextPlain: String = "",
    val crosspostParent: String = "",
    val gilded: Int = 0
) {
    val isGallery: Boolean get() = galleryItems.isNotEmpty()

    val displayImageUrl: String
        get() = when {
            isGallery -> galleryItems.firstOrNull()?.url ?: ""
            // Preview source (full-size rendition) before the small Reddit
            // thumbnail: preferring the thumbnail made tapped grid images
            // open blurred in the fullscreen viewer.
            previewSource.isNotEmpty() -> previewSource
            thumbnail.isNotEmpty() -> thumbnail
            else -> ""
        }

    /** Serialize back to the normalized JSON shape [fromJson] reads
     *  (locally saved posts; `isRead` rides along for fidelity). */
    fun toJson(): JSONObject {
        val resolutions = JSONArray()
        previewResolutions.forEach { resolutions.put(it) }
        val details = JSONArray()
        previewResolutionDetails.forEach {
            details.put(JSONObject().put("url", it.url).put("width", it.width).put("height", it.height))
        }
        val gallery = JSONArray()
        galleryItems.forEach {
            gallery.put(
                JSONObject()
                    .put("mediaId", it.mediaId)
                    .put("caption", it.caption)
                    .put("outboundUrl", it.outboundUrl)
                    .put("url", it.url)
                    .put("width", it.width)
                    .put("height", it.height)
            )
        }
        return JSONObject()
            .put("kind", "post")
            .put("id", id)
            .put("name", name)
            .put("title", title)
            .put("author", author)
            .put("subreddit", subreddit)
            .put("domain", domain)
            .put("url", url)
            .put("findUrl", findUrl)
            .put("permalink", permalink)
            .put("selftext", selftext)
            .put("selftextHtml", selftextHtml)
            .put("selftextPlain", selftextPlain)
            .put("fullImageUrl", fullImageUrl)
            .put("numComments", numComments)
            .put("score", score)
            .put("upvoteRatio", upvoteRatio)
            .put("createdUtc", createdUtc)
            .put("over18", over18)
            .put("spoiler", spoiler)
            .put("stickied", stickied)
            .put("archived", archived)
            .put("hidden", hidden)
            .put("saved", saved)
            .put("isSelf", isSelf)
            .put("isVideo", isVideo)
            .put("postHint", postHint)
            .put("likes", likes)
            .put("editedUtc", editedUtc)
            .put("linkFlairText", linkFlairText)
            .put("authorFlairText", authorFlairText)
            .put("thumbnail", thumbnail)
            .put("thumbnailRaw", thumbnail)
            .put("previewSource", previewSource)
            .put("previewResolutions", resolutions)
            .put("previewResolutionDetails", details)
            .put("mediaVideoUrl", mediaVideoUrl)
            .put("mediaAudioUrl", mediaAudioUrl)
            .put("mediaDashUrl", mediaDashUrl)
            .put("galleryItems", gallery)
            .put("distinguished", distinguished)
            .put("suggestedSort", suggestedSort)
            .put("removedByCategory", removedByCategory)
            .put("crosspostParent", crosspostParent)
            .put("gilded", gilded)
            .put("isRead", isRead)
    }

    companion object {
        fun fromJson(o: JSONObject): RustPost {
            val gallery = mutableListOf<GalleryItem>()
            o.optJSONArray("galleryItems")?.let { arr ->
                for (i in 0 until arr.length()) gallery.add(GalleryItem.fromJson(arr.getJSONObject(i)))
            }
            val resolutions = mutableListOf<String>()
            o.optJSONArray("previewResolutions")?.let { arr ->
                for (i in 0 until arr.length()) resolutions.add(arr.optString(i))
            }
            val resolutionDetails = mutableListOf<PreviewResolution>()
            o.optJSONArray("previewResolutionDetails")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val url = item.optString("url")
                    if (url.isNotEmpty()) {
                        resolutionDetails.add(
                            PreviewResolution(
                                url = url,
                                width = item.optInt("width"),
                                height = item.optInt("height")
                            )
                        )
                    }
                }
            }
            return RustPost(
                id = o.optString("id"),
                name = o.optString("name"),
                title = o.optString("title"),
                author = o.optString("author"),
                subreddit = o.optString("subreddit"),
                domain = o.optString("domain"),
                url = o.optString("url"),
                findUrl = o.optString("findUrl"),
                permalink = o.optString("permalink"),
                selftext = o.optString("selftext"),
                selftextHtml = o.optString("selftextHtml"),
                numComments = o.optInt("numComments"),
                score = o.optLong("score"),
                upvoteRatio = o.optDouble("upvoteRatio", 0.0),
                createdUtc = o.optDouble("createdUtc", 0.0),
                over18 = o.optBoolean("over18"),
                spoiler = o.optBoolean("spoiler"),
                stickied = o.optBoolean("stickied"),
                archived = o.optBoolean("archived"),
                hidden = o.optBoolean("hidden"),
                saved = o.optBoolean("saved"),
                isSelf = o.optBoolean("isSelf"),
                isVideo = o.optBoolean("isVideo"),
                postHint = o.optString("postHint"),
                likes = o.optString("likes", "none"),
                editedUtc = o.optDouble("editedUtc", 0.0),
                linkFlairText = o.optString("linkFlairText"),
                authorFlairText = o.optString("authorFlairText"),
                thumbnail = o.optString("thumbnail"),
                previewSource = o.optString("previewSource"),
                fullImageUrl = o.optString("fullImageUrl"),
                selftextPlain = o.optString("selftextPlain"),
                previewResolutions = resolutions,
                previewResolutionDetails = resolutionDetails,
                mediaVideoUrl = o.optString("mediaVideoUrl"),
                mediaAudioUrl = o.optString("mediaAudioUrl"),
                mediaDashUrl = o.optString("mediaDashUrl"),
                galleryItems = gallery,
                distinguished = o.optString("distinguished"),
                suggestedSort = o.optString("suggestedSort"),
                removedByCategory = o.optString("removedByCategory"),
                crosspostParent = o.optString("crosspostParent"),
                gilded = o.optInt("gilded", 0),
                isRead = o.optBoolean("isRead", false)
            )
        }
    }
}

data class RustComment(
    val id: String,
    val name: String,
    val author: String,
    val subreddit: String,
    val body: String,
    val bodyHtml: String,
    val score: Long,
    val createdUtc: Double,
    val likes: String,
    val editedUtc: Double,
    val depth: Int,
    val saved: Boolean,
    val stickied: Boolean,
    val distinguished: String,
    val collapsedReason: String,
    val linkId: String,
    val parentId: String,
    val context: String,
    val over18: Boolean,
    val authorFlairText: String,
    val newMsg: Boolean,
    var collapsed: Boolean = false
) {
    companion object {
        fun fromJson(o: JSONObject): RustComment = RustComment(
            id = o.optString("id"),
            name = o.optString("name"),
            author = o.optString("author"),
            subreddit = o.optString("subreddit"),
            body = o.optString("body"),
            bodyHtml = o.optString("bodyHtml"),
            score = o.optLong("score"),
            createdUtc = o.optDouble("createdUtc", 0.0),
            likes = o.optString("likes", "none"),
            editedUtc = o.optDouble("editedUtc", 0.0),
            depth = o.optInt("depth"),
            saved = o.optBoolean("saved"),
            stickied = o.optBoolean("stickied"),
            distinguished = o.optString("distinguished"),
            collapsedReason = o.optString("collapsedReason"),
            linkId = o.optString("linkId"),
            parentId = o.optString("parentId"),
            context = o.optString("context"),
            over18 = o.optBoolean("over18"),
            authorFlairText = o.optString("authorFlairText"),
            newMsg = o.optBoolean("newMsg")
        )
    }
}

data class RustMore(
    val id: String,
    val name: String,
    val parentId: String,
    val depth: Int,
    val count: Int,
    val children: List<String>
) {
    companion object {
        fun fromJson(o: JSONObject): RustMore {
            val children = mutableListOf<String>()
            o.optJSONArray("children")?.let { arr ->
                for (i in 0 until arr.length()) children.add(arr.optString(i))
            }
            return RustMore(
                id = o.optString("id"),
                name = o.optString("name"),
                parentId = o.optString("parentId"),
                depth = o.optInt("depth"),
                count = o.optInt("count"),
                children = children
            )
        }
    }
}

data class RustMessage(
    val id: String,
    val name: String,
    val author: String,
    val dest: String,
    val body: String,
    val bodyHtml: String,
    val subject: String,
    val createdUtc: Double,
    val firstMessageName: String,
    val parentId: String,
    val wasComment: Boolean,
    val newMsg: Boolean,
    val context: String,
    val subreddit: String,
    val subredditNamePrefixed: String
) {
    companion object {
        fun fromJson(o: JSONObject): RustMessage = RustMessage(
            id = o.optString("id"),
            name = o.optString("name"),
            author = o.optString("author"),
            dest = o.optString("dest"),
            body = o.optString("body"),
            bodyHtml = o.optString("bodyHtml"),
            subject = o.optString("subject"),
            createdUtc = o.optDouble("createdUtc", 0.0),
            firstMessageName = o.optString("firstMessageName"),
            parentId = o.optString("parentId"),
            wasComment = o.optBoolean("wasComment"),
            newMsg = o.optBoolean("newMsg"),
            context = o.optString("context"),
            subreddit = o.optString("subreddit"),
            subredditNamePrefixed = o.optString("subredditNamePrefixed")
        )
    }
}

data class RustSubreddit(
    val id: String,
    val name: String,
    val displayName: String,
    val displayNamePrefixed: String,
    val title: String,
    val subscribers: Long,
    val accountsActive: Long,
    val publicDescription: String,
    val descriptionHtml: String,
    val iconImg: String,
    val communityIcon: String,
    val over18: Boolean,
    val subscriber: Boolean,
    val moderator: Boolean,
    val createdUtc: Double,
    val url: String,
    val submitText: String
) {
    val iconUrl: String get() = communityIcon.ifEmpty { iconImg }

    companion object {
        fun fromJson(o: JSONObject): RustSubreddit = RustSubreddit(
            id = o.optString("id"),
            name = o.optString("name"),
            displayName = o.optString("displayName"),
            displayNamePrefixed = o.optString("displayNamePrefixed"),
            title = o.optString("title"),
            subscribers = o.optLong("subscribers"),
            accountsActive = o.optLong("accountsActive"),
            publicDescription = o.optString("publicDescription"),
            descriptionHtml = o.optString("descriptionHtml"),
            iconImg = o.optString("iconImg"),
            communityIcon = o.optString("communityIcon"),
            over18 = o.optBoolean("over18"),
            subscriber = o.optBoolean("subscriber"),
            moderator = o.optBoolean("moderator"),
            createdUtc = o.optDouble("createdUtc", 0.0),
            url = o.optString("url"),
            submitText = o.optString("submitText")
        )
    }
}

/** A parsed listing: pagination cursors plus the normalised items. */
class ParsedListing(
    val after: String,
    /** Raw Rust-normalised items array (for Rust-side filtering). */
    val itemsJson: JSONArray,
    val posts: List<RustPost>,
    val comments: List<RustComment>,
    val messages: List<RustMessage>,
    val subreddits: List<RustSubreddit>,
    val mores: List<RustMore>,
    /** Comments and mores interleaved in tree order (comment listings). */
    val commentRows: List<Any>
)

fun parseListingJson(json: JSONObject): ParsedListing {
    val posts = mutableListOf<RustPost>()
    val comments = mutableListOf<RustComment>()
    val messages = mutableListOf<RustMessage>()
    val subreddits = mutableListOf<RustSubreddit>()
    val mores = mutableListOf<RustMore>()
    val rows = mutableListOf<Any>()
    val items: JSONArray = json.optJSONArray("items") ?: JSONArray()
    for (i in 0 until items.length()) {
        val item = items.optJSONObject(i) ?: continue
        when (item.optString("kind")) {
            "post" -> posts.add(RustPost.fromJson(item))
            "comment" -> {
                val c = RustComment.fromJson(item)
                comments.add(c)
                rows.add(c)
            }
            "message" -> messages.add(RustMessage.fromJson(item))
            "subreddit" -> subreddits.add(RustSubreddit.fromJson(item))
            "more" -> {
                val m = RustMore.fromJson(item)
                mores.add(m)
                rows.add(m)
            }
        }
    }
    return ParsedListing(
        after = json.optString("after"),
        itemsJson = items,
        posts = posts,
        comments = comments,
        messages = messages,
        subreddits = subreddits,
        mores = mores,
        commentRows = rows
    )
}
