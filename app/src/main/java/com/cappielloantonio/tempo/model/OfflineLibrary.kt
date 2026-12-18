package com.cappielloantonio.tempo.model

/** A snapshot built only from completed downloads. No server or UI state is needed. */
class OfflineLibrary(downloads: List<Download>, private val entries: List<OfflineEntry>) {
    data class Group(val key: String, val label: String, val tracks: List<Download>)

    val tracks = downloads.filter { it.downloadState == 1 }.sortedWith(
        compareBy({ it.artist }, { it.album }, { it.discNumber }, { it.track }, { it.title }, { it.id })
    )
    val favorites by lazy { tracks.filter { it.starred != null } }

    val playlists by lazy {
        val byId = tracks.associateBy { it.id }
        val indexed = entries.groupBy { it.playlist }
        val groups = indexed.mapNotNull { (id, rows) ->
            val songs = rows.sortedBy { it.position }.mapNotNull { byId[it.song] }
            if (songs.isEmpty()) null else Group(id, rows.first().name, songs)
        }
        // Older versions only kept the last playlist on each download.
        val legacy = downloads.filter { it.downloadState == 1 && !it.playlistId.isNullOrBlank() }
            .groupBy { it.playlistId!! }.filterKeys { it !in indexed }
            .map { (id, songs) -> Group(id, songs.first().playlistName ?: id, songs) }
        (groups + legacy).sortedBy { it.label.lowercase() }
    }

    val albums by lazy {
        tracks.groupBy { it.albumId ?: (it.artist.orEmpty() + "/" + it.album.orEmpty()) }
            .map { (id, songs) ->
                val first = songs.first()
                val label = listOfNotNull(first.album, first.artist).joinToString(" · ").ifBlank { id }
                Group(id, label, songs.sortedWith(compareBy({ it.discNumber }, { it.track })))
            }.sortedBy { it.label.lowercase() }
    }

    val artists by lazy {
        tracks.groupBy { it.artistId ?: it.artist.orEmpty() }.map { (id, songs) ->
            Group(id, songs.first().artist ?: id.ifBlank { "–" }, songs)
        }.sortedBy { it.label.lowercase() }
    }

    fun search(query: String): List<Download> {
        val terms = query.trim().split(Regex("\\s+"))
        return tracks.filter { track ->
            terms.all { term -> listOf(track.title, track.artist, track.album).any {
                it?.contains(term, ignoreCase = true) == true
            } }
        }
    }

    fun songs(key: String): List<Download> {
        val id = key.substringAfter(':')
        return when (key.substringBefore(':')) {
            "local" -> if (key == "local") tracks else playlists.find { it.key == id }?.tracks.orEmpty()
            "favorites" -> favorites
            "album" -> albums.find { it.key == id }?.tracks.orEmpty()
            "artist" -> artists.find { it.key == id }?.tracks.orEmpty()
            "search" -> search(id)
            else -> emptyList()
        }
    }
}
