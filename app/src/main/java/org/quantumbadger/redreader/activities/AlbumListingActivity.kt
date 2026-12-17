package org.quantumbadger.redreader.activities

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ProgressBar
import androidx.appcompat.widget.Toolbar
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.quantumbadger.redreader.BaseActivity
import org.quantumbadger.redreader.R
import org.quantumbadger.redreader.RedditApi
import org.quantumbadger.redreader.RustPost
import org.quantumbadger.redreader.UiHelpers
import org.quantumbadger.redreader.adapters.AlbumAdapter

/**
 * Gallery grid (port of AlbumListingActivity). Gallery items are resolved
 * by the Rust core (`media_metadata` -> direct i.redd.it urls).
 */
class AlbumListingActivity : BaseActivity() {

    private lateinit var list: RecyclerView
    private lateinit var progress: ProgressBar

    private var galleryId: String = ""
    private var postId: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_album)
        galleryId = intent.getStringExtra(EXTRA_GALLERY_ID).orEmpty()
        postId = intent.getStringExtra(EXTRA_POST_ID).orEmpty()

        val toolbar: Toolbar = findViewById(R.id.toolbar)
        setSupportActionBar(toolbar)
        styleActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = "Gallery"

        list = findViewById(R.id.list)
        progress = findViewById(R.id.progress)
        list.layoutManager = GridLayoutManager(this, 2)
        list.adapter = AlbumAdapter(emptyList(), "") { }
        list.setHasFixedSize(true)
        load()
    }

    private fun load() {
        progress.visibility = View.VISIBLE
        apiCall(
            block = {
                when {
                    galleryId.isNotEmpty() -> RedditApi.fetchGallery(this, galleryId, fresh = true)
                    postId.isNotEmpty() -> RedditApi.fetchPostById(this, postId)
                    else -> null
                }
            },
            ui = { post ->
                progress.visibility = View.GONE
                if (post == null || post.galleryItems.isEmpty()) {
                    UiHelpers.toast(this, "Gallery is empty or unavailable")
                    return@apiCall
                }
                supportActionBar?.title = post.title
                val urls = post.galleryItems.map { it.url }
                list.adapter = AlbumAdapter(urls, post.title) { index ->
                    // Sliding viewer with the full list, starting at the tap.
                    startActivity(
                        ImageViewActivity.galleryIntent(this, urls, index, post.title)
                    )
                }
            },
            onError = { e ->
                progress.visibility = View.GONE
                UiHelpers.showError(this, "Gallery", e.message ?: "Failed to load gallery")
            }
        )
    }

    companion object {
        const val EXTRA_GALLERY_ID = "galleryId"
        const val EXTRA_POST_ID = "postId"

        fun intent(context: Context, galleryId: String? = null, post: RustPost? = null): Intent =
            Intent(context, AlbumListingActivity::class.java).apply {
                if (!galleryId.isNullOrEmpty()) putExtra(EXTRA_GALLERY_ID, galleryId)
                if (post != null) putExtra(EXTRA_POST_ID, post.id)
            }
    }
}
