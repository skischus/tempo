package com.cappielloantonio.tempo.model

import androidx.room.Entity

/** One row per position, independent of the lifetime of the downloaded audio. */
@Entity(tableName = "offline_entry", primaryKeys = ["server", "playlist", "position"])
data class OfflineEntry(
    val server: String,
    val playlist: String,
    val position: Int,
    val name: String,
    val song: String
)
