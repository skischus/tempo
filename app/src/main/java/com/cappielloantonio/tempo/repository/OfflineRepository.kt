package com.cappielloantonio.tempo.repository

import androidx.lifecycle.LiveData
import androidx.lifecycle.MediatorLiveData
import com.cappielloantonio.tempo.database.AppDatabase
import com.cappielloantonio.tempo.model.Download
import com.cappielloantonio.tempo.model.OfflineEntry
import com.cappielloantonio.tempo.model.OfflineLibrary
import com.cappielloantonio.tempo.util.Preferences

object OfflineRepository {
    private val db get() = AppDatabase.getInstance()
    private val dao get() = db.downloadDao()
    private val server get() = Preferences.getServerId().orEmpty()

    fun read(): OfflineLibrary = OfflineLibrary(dao.forCar(), dao.entries(server))

    @JvmStatic fun observe(): LiveData<OfflineLibrary> {
        val downloads = dao.observeDownloads()
        val entries = dao.observeEntries(server)
        val library = MediatorLiveData<OfflineLibrary>()
        fun refresh() {
            val rows = downloads.value ?: return
            val order = entries.value ?: return
            db.transactionExecutor.execute { library.postValue(OfflineLibrary(rows, order)) }
        }
        library.addSource(downloads) { refresh() }
        library.addSource(entries) { refresh() }
        return library
    }

    @JvmStatic fun savePlaylist(songs: List<Download>) {
        val first = songs.firstOrNull() ?: return
        val id = first.playlistId?.takeIf { it.isNotBlank() } ?: return
        val name = first.playlistName ?: id
        val account = server
        val entries = songs.mapIndexed { index, song -> OfflineEntry(account, id, index, name, song.id) }
        db.transactionExecutor.execute { dao.savePlaylist(account, id, entries) }
    }
}
