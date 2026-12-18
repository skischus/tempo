package com.cappielloantonio.tempo.service

import android.net.Uri
import com.cappielloantonio.tempo.model.OfflineLibrary
import com.cappielloantonio.tempo.repository.OfflineRepository
import com.cappielloantonio.tempo.util.ServerReachability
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
    const val DOWNLOADS = "[downloads]"
    private const val ROOT = "[playlistID]"
    const val FAVORITES = "$ROOT-1/favorites"
    private const val LISTS = "$ROOT-1/lists"
    private const val SONG = "[carSong]"
    private const val LIMIT = 50
    private val localWorker = Executors.newFixedThreadPool(2)
    private val worker = Executors.newFixedThreadPool(3)
    private val timer = Executors.newSingleThreadScheduledExecutor()

    private fun row(id: String, title: String, song: Boolean = false, artist: String? = null): MediaItem {
        val metadata = MediaMetadata.Builder().setTitle(title).setArtist(artist)
            .setIsBrowsable(!song).setIsPlayable(song)
            .setMediaType(if (song) MediaMetadata.MEDIA_TYPE_MUSIC else MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS)
            .build()
        return MediaItem.Builder().setMediaId(id).setMediaMetadata(metadata).build()
    }

    private fun <T> load(local: Boolean, fallback: () -> T, block: (AtomicReference<Call<ApiResponse>?>) -> T): ListenableFuture<T> {
        val result = SettableFuture.create<T>()
        val pending = AtomicReference<Call<ApiResponse>?>(null)
        val deadline = timer.schedule({
            if (!result.isDone) result.set(fallback())
        }, 10, TimeUnit.SECONDS)
        result.addListener({
            deadline.cancel(false)
            pending.getAndSet(null)?.cancel()
        }, { it.run() })
        (if (local) localWorker else worker).execute {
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

    private fun title(res: Int) = App.getContext().getString(res)

    private fun menu() = listOf(
        row(LISTS, title(R.string.offline_library_playlists)),
        row(FAVORITES, title(R.string.offline_library_favorites)),
        row("$ROOT-1/albums", title(R.string.offline_library_albums)),
        row("$ROOT-1/artists", title(R.string.offline_library_artists)),
        row("$ROOT-1/local", title(R.string.offline_library_tracks))
    )

    private fun tracks(id: String, pending: AtomicReference<Call<ApiResponse>?>): List<Child> =
        if (id.startsWith("server:")) {
            check(!ServerReachability.manual())
            checkNotNull(response(id.removePrefix("server:"), pending).subsonicResponse.playlist)
                .entries.orEmpty().filter { !it?.id.isNullOrBlank() }
        } else OfflineRepository.read().songs(id)

    private fun result(rows: List<MediaItem>): LibraryResult<ImmutableList<MediaItem>> =
        LibraryResult.ofItemList(ImmutableList.copyOf(rows), null)

    private fun song(id: String, index: Int, track: Child) =
        row("$SONG$index/$id/${Uri.encode(track.id)}", track.title?.take(128) ?: track.id,
            true, track.artist?.take(128))

    private fun groups(id: String): List<MediaItem> {
        val library = OfflineRepository.read()
        fun folders(type: String, items: List<OfflineLibrary.Group>) = items.map {
            row("$ROOT-1/$type:" + Uri.encode(it.key), it.label.take(128) + " · " + it.tracks.size)
        }
        return when (id) {
            "artists" -> folders("artist", library.artists)
            "albums" -> folders("album", library.albums)
            "lists" -> folders("local", library.playlists)
            else -> buildList {
                if (library.tracks.isNotEmpty()) add(row("$ROOT-1/local", title(R.string.car_all_downloads)))
                addAll(folders("local", library.playlists))
                if (!ServerReachability.manual()) add(row("$ROOT-1/", title(R.string.car_online)))
            }
        }
    }

    fun children(parent: String): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
        if (parent == DOWNLOADS) return com.google.common.util.concurrent.Futures.immediateFuture(result(menu()))
        val request = parent.removePrefix(ROOT).removePrefix("retry/")
        val start = request.substringBefore('/').toIntOrNull() ?: -1
        val id = when {
            request.isEmpty() -> "overview"
            !request.contains('/') -> "server:" + Uri.encode(request)
            else -> request.substringAfter('/')
        }
        val local = id.isNotEmpty() && !id.startsWith("server:")
        return load(local, {
            val retry = if (parent.startsWith(ROOT + "retry/")) ROOT + request else ROOT + "retry/" + request
            result(listOf(row(retry, title(R.string.car_playlist_retry)), row(DOWNLOADS, title(R.string.offline_library_downloads))))
        }) { call ->
            val folders = when (id) {
                "overview", "lists", "artists", "albums" -> groups(id)
                "" -> {
                    check(!ServerReachability.manual())
                    checkNotNull(response(null, call).subsonicResponse.playlists)
                        .playlists.orEmpty().filter { !it?.id.isNullOrBlank() }.map {
                            row("$ROOT-1/server:${Uri.encode(it.id)}", it.name?.take(128) ?: it.id)
                        }
                }
                else -> null
            }
            val songs = if (folders == null) tracks(Uri.decode(id), call) else emptyList()
            val count = folders?.size ?: songs.size
            val rows = if (count > LIMIT && start < 0) {
                (0 until count step LIMIT).map { first ->
                    val end = minOf(first + LIMIT, count)
                    val label = if (folders != null) folders[first].mediaMetadata.title?.toString() else songs[first].title
                    row("$ROOT$first/$id", "${first + 1}–$end · ${label.orEmpty().take(64)}")
                }
            } else {
                val first = maxOf(0, start).coerceAtMost(count)
                (first until minOf(first + LIMIT, count)).map { index ->
                    folders?.get(index) ?: song(id, index, songs[index])
                }
            }
            result(rows)
        }
    }

    fun search(query: String): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
        load(true, { result(emptyList()) }) {
            val id = "search:" + Uri.encode(query)
            result(OfflineRepository.read().search(query).take(LIMIT).mapIndexed { index, track ->
                song(id, index, track)
            })
        }

    // Some original online providers leave their futures unresolved on connection errors.
    fun bounded(source: ListenableFuture<LibraryResult<ImmutableList<MediaItem>>>, query: String? = null):
            ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
        val target = SettableFuture.create<LibraryResult<ImmutableList<MediaItem>>>()
        fun fallback() {
            if (query == null) target.set(result(menu())) else target.setFuture(search(query))
        }
        val deadline = timer.schedule({ fallback() }, 6, TimeUnit.SECONDS)
        source.addListener({
            deadline.cancel(false)
            if (!target.isDone) {
                val response = runCatching { source.get() }.getOrNull()
                if (response?.value == null) fallback() else target.set(response)
            }
        }, { it.run() })
        return target
    }

    // Resolve only the chosen queue, without sending stream URLs or artwork through the car browser.
    fun playback(items: List<MediaItem>): ListenableFuture<List<MediaItem>>? {
        val item = items.singleOrNull() ?: return null
        if (!item.mediaId.startsWith(SONG)) return null
        val fields = item.mediaId.removePrefix(SONG).split('/', limit = 3)
        if (fields.size != 3) return com.google.common.util.concurrent.Futures.immediateFuture(emptyList())
        return load(!fields[1].startsWith("server:"), { emptyList<MediaItem>() }) { call ->
            val songs = tracks(Uri.decode(fields[1]), call)
            val trackId = Uri.decode(fields[2])
            val from = fields[0].toInt().takeIf { songs.getOrNull(it)?.id == trackId }
                ?: songs.indexOfFirst { it.id == trackId }
            check(from >= 0)
            songs.subList(from, songs.size).map { MappingUtil.mapMediaItem(it) }
        }
    }
}
