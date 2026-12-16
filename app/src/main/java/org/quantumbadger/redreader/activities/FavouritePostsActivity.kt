package org.quantumbadger.redreader.activities

import org.json.JSONObject
import org.quantumbadger.redreader.Prefs

/** The logged-in user's saved posts (port of FavouritePostsActivity). */
class FavouritePostsActivity : ListingActivity() {

    override fun returnShowsUp(): Boolean = true

    override fun sortMenuEnabled(): Boolean = false

    override fun defaultTitle(): String = "Saved posts"

    override fun buildListingArgs(after: String, count: Int): JSONObject =
        JSONObject()
            .put("kind", "saved")
            .put("after", after)
            .put("count", count)
            .put("limit", Prefs.postCount())
}
