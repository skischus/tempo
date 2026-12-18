package com.cappielloantonio.tempo.model;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class OfflineLibraryTest {
    private static Download song(String id, int track) {
        Download song = new Download(id);
        song.setTitle("Song " + id);
        song.setArtist("Grün");
        song.setArtistId("artist");
        song.setAlbumId("album");
        song.setAlbum("Sonne");
        song.setDownloadState(1);
        song.setTrack(track);
        return song;
    }

    private final Download a = song("a", 2);
    private final Download b = song("b", 1);

    private OfflineEntry entry(String key, int index, Download track) {
        return new OfflineEntry("server", key, index, "Playlist " + key, track.getId());
    }

    @Test public void sharedSongsKeepPositionsAndRepetitions() {
        OfflineLibrary library = new OfflineLibrary(Arrays.asList(a, b), Arrays.asList(
                entry("x/y:z", 2, a), entry("x/y:z", 0, a), entry("x/y:z", 1, b), entry("2", 0, a)));
        assertEquals(Arrays.asList(a, b, a), library.songs("local:x/y:z"));
        assertEquals(Collections.singletonList(a), library.songs("local:2"));
        assertEquals(2, library.songs("local").size());
    }

    @Test public void skipsRemovedAndIncompleteDownloads() {
        b.setDownloadState(0);
        OfflineLibrary library = new OfflineLibrary(Arrays.asList(a, b), Arrays.asList(
                entry("mix", 0, b), entry("mix", 1, a), entry("deleted", 0, song("gone", 3))));
        assertEquals(Collections.singletonList(a), library.songs("local:mix"));
        assertEquals(1, library.getPlaylists().size());
        assertTrue(library.songs("local:deleted").isEmpty());
    }

    @Test public void retainsOldMembershipUntilAPlaylistGetsRefreshed() {
        a.setPlaylistId("legacy");
        a.setPlaylistName("Road trip");
        List<Download> songs = Arrays.asList(a, b);
        OfflineLibrary old = new OfflineLibrary(songs, Collections.emptyList());
        assertEquals("Road trip", old.getPlaylists().get(0).getLabel());
        assertEquals(Collections.singletonList(a), old.songs("local:legacy"));
        OfflineLibrary updated = new OfflineLibrary(songs, Collections.singletonList(entry("legacy", 0, b)));
        assertEquals(Collections.singletonList(b), updated.songs("local:legacy"));
    }

    @Test public void favoritesArtistsAlbumsAndSearchAllUseLocalTracks() {
        a.setStarred(new Date(1));
        OfflineLibrary library = new OfflineLibrary(Arrays.asList(a, b), Collections.emptyList());
        assertEquals(Collections.singletonList(a), library.songs("favorites"));
        assertEquals(Arrays.asList(b, a), library.songs("album:album"));
        assertEquals(Arrays.asList(b, a), library.songs("artist:artist"));
        assertEquals(Collections.singletonList(b), library.songs("search: GRÜN  Sonne b"));
        assertTrue(library.songs("search:nothing").isEmpty());
    }
}
