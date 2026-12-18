package com.cappielloantonio.tempo.database.dao;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import androidx.room.Transaction;

import com.cappielloantonio.tempo.model.Download;
import com.cappielloantonio.tempo.model.OfflineEntry;

import java.util.List;

@Dao
public interface DownloadDao {
    @Query("SELECT * FROM download WHERE download_state = 1 ORDER BY artist, album, disc_number, track ASC")
    LiveData<List<Download>> getAll();

    @Query("SELECT * FROM download WHERE download_state = 1 ORDER BY rowid ASC")
    List<Download> forCar();

    @Query("SELECT * FROM download WHERE download_state = 1 ORDER BY rowid ASC")
    LiveData<List<Download>> observeDownloads();

    @Query("SELECT * FROM offline_entry WHERE server = :server ORDER BY playlist, position")
    List<OfflineEntry> entries(String server);

    @Query("SELECT * FROM offline_entry WHERE server = :server ORDER BY playlist, position")
    LiveData<List<OfflineEntry>> observeEntries(String server);

    @Query("DELETE FROM offline_entry WHERE server = :server AND playlist = :playlist")
    void clearPlaylist(String server, String playlist);

    @Insert
    void insertEntries(List<OfflineEntry> entries);

    @Transaction
    default void savePlaylist(String server, String playlist, List<OfflineEntry> entries) {
        clearPlaylist(server, playlist);
        insertEntries(entries);
    }

    @Query("UPDATE download SET starred = :starred WHERE id = :id")
    void setStarred(String id, Long starred);

    @Query("SELECT * FROM download WHERE id = :id")
    Download getOne(String id);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void insert(Download download);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void insertAll(List<Download> downloads);

    @Query("UPDATE download SET download_state = 1 WHERE id = :id")
    void update(String id);

    @Query("DELETE FROM download WHERE id = :id")
    void delete(String id);

    @Query("DELETE FROM download")
    void deleteTracks();

    @Query("DELETE FROM offline_entry")
    void deleteEntries();

    @Transaction
    default void deleteAll() {
        deleteEntries();
        deleteTracks();
    }
}
