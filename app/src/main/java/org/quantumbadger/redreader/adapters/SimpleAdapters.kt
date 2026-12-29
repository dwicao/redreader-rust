package org.quantumbadger.redreader.adapters

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import org.quantumbadger.redreader.ImageLoader
import org.quantumbadger.redreader.R
import org.quantumbadger.redreader.RustMessage
import org.quantumbadger.redreader.RustSubreddit
import org.quantumbadger.redreader.UiHelpers

class MessageAdapter(
    var messages: List<RustMessage>,
    private val onClick: (RustMessage) -> Unit,
    private val onLongClick: (RustMessage, View) -> Unit
) : RecyclerView.Adapter<MessageAdapter.Holder>() {

    inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val subject: TextView = view.findViewById(R.id.subject)
        val meta: TextView = view.findViewById(R.id.meta)
        val preview: TextView = view.findViewById(R.id.preview)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_message, parent, false))

    override fun getItemCount(): Int = messages.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val msg = messages[position]
        holder.subject.text = buildString {
            if (msg.newMsg) append("● ")
            append(msg.subject.ifEmpty { "(no subject)" })
        }
        holder.meta.text = buildString {
            append("u/").append(msg.author)
            append(" -> u/").append(msg.dest)
            append(" • ").append(UiHelpers.timeAgoShort(msg.createdUtc))
            if (msg.subredditNamePrefixed.isNotEmpty()) append(" • ").append(msg.subredditNamePrefixed)
        }
        holder.preview.text = msg.body.take(300)
        holder.itemView.setOnClickListener { onClick(msg) }
        holder.itemView.setOnLongClickListener {
            onLongClick(msg, holder.itemView)
            true
        }
    }
}

class SubredditAdapter(
    var subreddits: List<RustSubreddit>,
    private val onClick: (RustSubreddit) -> Unit,
    private val onLongClick: ((RustSubreddit, View) -> Unit)? = null
) : RecyclerView.Adapter<SubredditAdapter.Holder>() {

    inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val icon: ImageView = view.findViewById(R.id.icon)
        val name: TextView = view.findViewById(R.id.name)
        val meta: TextView = view.findViewById(R.id.meta)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_subreddit, parent, false))

    override fun getItemCount(): Int = subreddits.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val sub = subreddits[position]
        val context = holder.itemView.context
        holder.name.text = sub.displayNamePrefixed.ifEmpty { "r/${sub.displayName}" }
        holder.meta.text = buildString {
            if (sub.subscribers > 0) {
                append(UiHelpers.scoreText(sub.subscribers)).append(" subscribers")
            }
            if (sub.publicDescription.isNotEmpty()) {
                if (isNotEmpty()) append(" • ")
                append(sub.publicDescription)
            }
        }
        if (sub.iconUrl.isNotEmpty()) {
            ImageLoader.load(context, sub.iconUrl, holder.icon)
        } else {
            holder.icon.setImageBitmap(null)
        }
        holder.itemView.setOnClickListener { onClick(sub) }
        if (onLongClick != null) {
            holder.itemView.setOnLongClickListener {
                onLongClick.invoke(sub, holder.itemView)
                true
            }
        }
    }
}

class AlbumAdapter(
    var urls: List<String>,
    private val subtitle: String,
    private val onClick: (Int) -> Unit
) : RecyclerView.Adapter<AlbumAdapter.Holder>() {

    inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val image: ImageView = view.findViewById(R.id.album_image)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_album, parent, false))

    override fun getItemCount(): Int = urls.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val context = holder.itemView.context
        ImageLoader.load(context, urls[position], holder.image)
        holder.image.contentDescription = subtitle
        holder.itemView.setOnClickListener { onClick(position) }
    }
}
