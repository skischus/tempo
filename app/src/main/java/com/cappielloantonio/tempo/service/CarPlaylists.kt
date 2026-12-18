package com.cappielloantonio.tempo.service

import android.net.Uri
import com.cappielloantonio.tempo.database.AppDatabase
import com.cappielloantonio.tempo.model.Download
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.LibraryResult
import com.cappielloantonio.tempo.App
import com.cappielloantonio.tempo.R
import com.cappielloantonio.tempo.subsonic.base.ApiResponse
import com.cappielloantonio.tempo.subsonic.models.Child
import com.cappielloantonio.tempo.util.MappingUtil
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import retrofit2.Call
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Android Auto does not page onGetChildren. Use small folders and lightweight rows. */
internal object CarPlaylists {
    private const val ROOT = "[playlistID]"
    private const val SONG = "[carSong]"
    private const val LIMIT = 50
    private val worker = Executors.newFixedThreadPool(3)
    private val timer = Executors.newSingleThreadScheduledExecutor()

    private fun row(id: String, title: String, song: Boolean = false, artist: String? = null): MediaItem {
        val metadata = MediaMetadata.Builder().setTitle(title).setArtist(artist)
            .setIsBrowsable(!song).setIsPlayable(song)
            .setMediaType(if (song) MediaMetadata.MEDIA_TYPE_MUSIC else MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS)
            .build()
        return MediaItem.Builder().setMediaId(id).setMediaMetadata(metadata).build()
    }

    private fun <T> load(fallback: () -> T, block: (AtomicReference<Call<ApiResponse>?>) -> T): ListenableFuture<T> {
        val result = SettableFuture.create<T>()
        val pending = AtomicReference<Call<ApiResponse>?>(null)
        val deadline = timer.schedule({
            if (!result.isDone) result.set(fallback())
        }, 10, TimeUnit.SECONDS)
        result.addListener({
            deadline.cancel(false)
            pending.getAndSet(null)?.cancel()
        }, { it.run() })
        worker.execute {
            if (!result.isDone) {
                try {
                    result.set(block(pending))
                } catch (_: Exception) {
                    result.set(fallback())
                }
            }
        }
        return result
    }

    private fun response(id: String?, pending: AtomicReference<Call<ApiResponse>?>): ApiResponse {
        val client = App.getSubsonicClientInstance(false).getPlaylistClient()
        val call = if (id == null) client.getPlaylists() else client.getPlaylist(id)
        call.timeout().timeout(9, TimeUnit.SECONDS)
        pending.set(call)
        val reply = call.execute()
        pending.compareAndSet(call, null)
        check(reply.isSuccessful)
        return checkNotNull(reply.body()).also {
            check(it.subsonicResponse.error == null && it.subsonicResponse.status != "failed")
        }
    }

    private fun downloaded(): List<Download> = AppDatabase.getInstance().downloadDao().forCar()

    private fun localRows(): List<MediaItem> {
        val downloads = downloaded()
        val rows = mutableListOf<MediaItem>()
        if (downloads.isNotEmpty()) {
            rows.add(row("$ROOT-1/local", App.getContext().getString(R.string.car_all_downloads)))
            downloads.filter { !it.playlistId.isNullOrBlank() }.distinctBy { it.playlistId }
                .sortedBy { it.playlistName }.forEach {
                    rows.add(row("$ROOT-1/local:" + Uri.encode(it.playlistId),
                        it.playlistName?.take(128) ?: it.playlistId.orEmpty()))
                }
        }
        rows.add(row("$ROOT-1/", App.getContext().getString(R.string.car_online)))
        return rows
    }

    private fun tracks(id: String, pending: AtomicReference<Call<ApiResponse>?>): List<Child> =
        if (id == "local" || id.startsWith("local:")) {
            if (id == "local") downloaded() else downloaded().filter { it.playlistId == id.substringAfter(':') }
        } else checkNotNull(response(id.removePrefix("server:"), pending).subsonicResponse.playlist).entries.orEmpty()
            .filter { !it?.id.isNullOrBlank() }

    fun children(parent: String): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
        val request = parent.removePrefix(ROOT).removePrefix("retry/")
        val start = request.substringBefore('/').toIntOrNull() ?: -1
        val encoded = request.substringAfter('/', "")
        val id = if (request.isNotEmpty() && !request.contains('/')) "server:" + Uri.encode(request) else encoded
        fun result(rows: List<MediaItem>): LibraryResult<ImmutableList<MediaItem>> =
            LibraryResult.ofItemList(ImmutableList.copyOf(rows), null)
        return load({
            val retry = if (parent.startsWith(ROOT + "retry/")) ROOT + request else ROOT + "retry/" + request
            result(listOf(row(retry, App.getContext().getString(R.string.car_playlist_retry))))
        }) { call ->
            if (request.isEmpty()) return@load result(localRows())
            val entries = if (id.isEmpty()) checkNotNull(response(null, call).subsonicResponse.playlists)
                .playlists.orEmpty().filter { !it?.id.isNullOrBlank() } else emptyList()
            val songs = if (id.isEmpty()) emptyList() else tracks(Uri.decode(id), call)
            val count = if (id.isEmpty()) entries.size else songs.size
            val rows = when {
                count > LIMIT && start < 0 -> (0 until count step LIMIT).map { first ->
                    val end = minOf(first + LIMIT, count)
                    val title = if (id.isEmpty()) entries[first].name else songs[first].title
                    row("$ROOT$first/$id", "${first + 1}–$end · ${title.orEmpty().take(64)}")
                }
                else -> {
                    val first = maxOf(0, start)
                    (first until minOf(first + LIMIT, count)).map { index ->
                        if (id.isEmpty()) {
                            val list = entries[index]
                            row("$ROOT-1/server:${Uri.encode(list.id)}", list.name?.take(128) ?: list.id)
                        } else {
                            val track = songs[index]
                            row("$SONG$index/$id/${Uri.encode(track.id)}", track.title?.take(128) ?: track.id,
                                true, track.artist?.take(128))
                        }
                    }
                }
            }
            result(rows)
        }
    }

    // Resolve only the chosen queue, without sending stream URLs or artwork through the car browser.
    fun playback(items: List<MediaItem>): ListenableFuture<List<MediaItem>>? {
        val item = items.singleOrNull() ?: return null
        if (!item.mediaId.startsWith(SONG)) return null
        return load({ emptyList<MediaItem>() }) { call ->
            val fields = item.mediaId.removePrefix(SONG).split('/', limit = 3)
            val songs = tracks(Uri.decode(fields[1]), call)
            val trackId = Uri.decode(fields[2])
            val from = fields[0].toInt().takeIf { songs.getOrNull(it)?.id == trackId }
                ?: songs.indexOfFirst { it.id == trackId }
            check(from >= 0)
            // The list already holds the stored URI, so no database query per song is needed.
            songs.subList(from, songs.size).map { track ->
                if (track is Download && !track.downloadUri.isNullOrBlank()) {
                    MappingUtil.mapMediaItemAt(track, com.cappielloantonio.tempo.util.DownloadFolder.localUri(track.id) ?: Uri.parse(track.downloadUri!!))
                } else MappingUtil.mapMediaItem(track)
            }
        }
    }
}
