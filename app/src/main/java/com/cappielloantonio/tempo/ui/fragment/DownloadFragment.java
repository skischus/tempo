package com.cappielloantonio.tempo.ui.fragment;

import android.content.ComponentName;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.PopupMenu;
import android.widget.EditText;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaBrowser;
import androidx.media3.session.SessionToken;
import androidx.navigation.Navigation;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.cappielloantonio.tempo.R;
import com.cappielloantonio.tempo.databinding.FragmentDownloadBinding;
import com.cappielloantonio.tempo.interfaces.ClickCallback;
import com.cappielloantonio.tempo.model.DownloadStack;
import com.cappielloantonio.tempo.model.OfflineLibrary;
import com.cappielloantonio.tempo.repository.OfflineRepository;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.cappielloantonio.tempo.service.MediaManager;
import com.cappielloantonio.tempo.service.MediaService;
import com.cappielloantonio.tempo.subsonic.models.Child;
import com.cappielloantonio.tempo.ui.activity.MainActivity;
import com.cappielloantonio.tempo.ui.adapter.DownloadHorizontalAdapter;
import com.cappielloantonio.tempo.util.Constants;
import com.cappielloantonio.tempo.util.Preferences;
import com.cappielloantonio.tempo.viewmodel.DownloadViewModel;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.common.util.concurrent.ListenableFuture;

import java.util.Collections;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

@UnstableApi
public class DownloadFragment extends Fragment implements ClickCallback {
    private static final String TAG = "DownloadFragment";

    private FragmentDownloadBinding bind;
    private MainActivity activity;
    private DownloadViewModel downloadViewModel;

    private DownloadHorizontalAdapter downloadHorizontalAdapter;
    private OfflineLibrary library;
    private OnBackPressedCallback back;
    private static final String COLLECTION = "offline_collection";

    private ListenableFuture<MediaBrowser> mediaBrowserListenableFuture;

    private MaterialToolbar materialToolbar;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        activity = (MainActivity) getActivity();

        bind = FragmentDownloadBinding.inflate(inflater, container, false);
        View view = bind.getRoot();
        downloadViewModel = new ViewModelProvider(requireActivity()).get(DownloadViewModel.class);

        return view;
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        initAppBar();
        initDownloadedView();
    }

    @Override
    public void onStart() {
        super.onStart();

        initializeMediaBrowser();
        activity.setBottomNavigationBarVisibility(true);
        activity.setBottomSheetVisibility(true);
    }

    @Override
    public void onStop() {
        releaseMediaBrowser();
        super.onStop();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        library = null;
        bind = null;
    }

    private void initAppBar() {
        materialToolbar = bind.getRoot().findViewById(R.id.toolbar);

        activity.setSupportActionBar(materialToolbar);
        Objects.requireNonNull(materialToolbar.getOverflowIcon()).setTint(requireContext().getResources().getColor(R.color.titleTextColor, null));
    }

    private void initDownloadedView() {
        bind.downloadedRecyclerView.setHasFixedSize(true);

        downloadHorizontalAdapter = new DownloadHorizontalAdapter(this);
        bind.downloadedRecyclerView.setAdapter(downloadHorizontalAdapter);

        bind.downloadedRecyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));
        back = new OnBackPressedCallback(false) {
            @Override
            public void handleOnBackPressed() {
                downloadViewModel.popViewStack();
            }
        };
        requireActivity().getOnBackPressedDispatcher().addCallback(getViewLifecycleOwner(), back);
        downloadViewModel.getViewStack().observe(getViewLifecycleOwner(), stack -> render());
        OfflineRepository.observe().observe(getViewLifecycleOwner(), value -> {
            library = value;
            render();
        });

        bind.downloadedGroupByImageView.setOnClickListener(v -> showPopupMenu(v, R.menu.download_popup_menu));
        bind.downloadedGoBackImageView.setOnClickListener(v -> downloadViewModel.popViewStack());
        bind.offlinePlaylists.setOnClickListener(v -> choosePlaylist());
        bind.offlineFavorites.setOnClickListener(v -> openCollection("favorites"));
        bind.offlineSearch.setOnClickListener(v -> searchDownloads());
        bind.offlineTracks.setOnClickListener(v -> showGroup(Constants.DOWNLOAD_TYPE_TRACK));
        bind.offlineAlbums.setOnClickListener(v -> showGroup(Constants.DOWNLOAD_TYPE_ALBUM));
        bind.offlineArtists.setOnClickListener(v -> showGroup(Constants.DOWNLOAD_TYPE_ARTIST));
        setupShuffleButton();
    }

    private void showGroup(String key) {
        downloadViewModel.initViewStack(new DownloadStack(key, null));
    }

    private void openCollection(String key) {
        showGroup(Constants.DOWNLOAD_TYPE_TRACK);
        downloadViewModel.pushViewStack(new DownloadStack(COLLECTION, key));
    }

    private void choosePlaylist() {
        List<OfflineLibrary.Group> groups = library.getPlaylists();
        if (groups.isEmpty()) {
            Toast.makeText(requireContext(), R.string.offline_library_no_lists, Toast.LENGTH_SHORT).show();
            return;
        }
        String[] labels = groups.stream().map(group ->
                group.getLabel() + "  ·  " + group.getTracks().size()).toArray(String[]::new);
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.offline_library_playlists)
                .setItems(labels, (dialog, index) -> openCollection("local:" + groups.get(index).getKey()))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void searchDownloads() {
        EditText query = new EditText(requireContext());
        query.setSingleLine();
        query.setHint(R.string.offline_library_query);
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.offline_library_search)
                .setView(query)
                .setPositiveButton(android.R.string.search_go, (dialog, which) -> {
                    String text = query.getText().toString().trim();
                    if (!text.isEmpty()) openCollection("search:" + text);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void render() {
        if (library == null || bind == null) return;
        List<DownloadStack> stack = downloadViewModel.getViewStack().getValue();
        if (stack == null || stack.isEmpty()) return;
        back.setEnabled(stack.size() > 1);
        boolean empty = library.getTracks().isEmpty();
        bind.loadingProgressBar.setVisibility(View.GONE);
        bind.emptyDownloadLayout.setVisibility(empty ? View.VISIBLE : View.GONE);
        bind.fragmentDownloadNestedScrollView.setVisibility(empty ? View.GONE : View.VISIBLE);
        bind.downloadDownloadedSector.setVisibility(empty ? View.GONE : View.VISIBLE);
        bind.downloadedGoBackImageView.setVisibility(back.isEnabled() ? View.VISIBLE : View.GONE);
        DownloadStack level = stack.get(stack.size() - 1);
        String key = level.getView();
        String title = getString(R.string.download_title_section);
        if (COLLECTION.equals(level.getId()) && key != null) {
            if (key.startsWith("local:")) {
                title = library.getPlaylists().stream()
                        .filter(group -> group.getKey().equals(key.substring(6)))
                        .map(OfflineLibrary.Group::getLabel).findFirst()
                        .orElse(getString(R.string.offline_library_playlists));
            } else if (key.startsWith("search:")) {
                title = key.substring(7);
            } else {
                title = getString(R.string.offline_library_favorites);
            }
            downloadHorizontalAdapter.setItems(Constants.DOWNLOAD_TYPE_TRACK,
                    Constants.DOWNLOAD_TYPE_TRACK, null, new ArrayList<>(library.songs(key)));
        } else {
            String view = Constants.DOWNLOAD_TYPE_ARTIST.equals(level.getId())
                    ? Constants.DOWNLOAD_TYPE_ALBUM : Constants.DOWNLOAD_TYPE_TRACK;
            downloadHorizontalAdapter.setItems(view, level.getId(), key, new ArrayList<>(library.getTracks()));
        }
        bind.downloadedTextViewRefreshable.setText(title);
        boolean hasTracks = downloadHorizontalAdapter.getItemCount() > 0;
        bind.shuffleDownloadedTextViewClickable.setEnabled(hasTracks);
        bind.shuffleDownloadedTextViewClickable.setText(hasTracks
                ? R.string.download_shuffle_all_subtitle : R.string.offline_library_empty);
    }

    private void setupShuffleButton() {
        bind.shuffleDownloadedTextViewClickable.setOnClickListener(view -> {
            List<Child> songs = downloadHorizontalAdapter.getShuffling();

            if (songs != null && !songs.isEmpty()) {
                Collections.shuffle(songs);
                MediaManager.startQueue(mediaBrowserListenableFuture, songs, 0);
                activity.setBottomSheetInPeek(true);
            }
        });
    }

    private void showPopupMenu(View view, int menuResource) {
        PopupMenu popup = new PopupMenu(requireContext(), view);
        popup.getMenuInflater().inflate(menuResource, popup.getMenu());

        popup.setOnMenuItemClickListener(menuItem -> {
            if (menuItem.getItemId() == R.id.menu_download_group_by_track) {
                downloadViewModel.initViewStack(new DownloadStack(Constants.DOWNLOAD_TYPE_TRACK, null));
                Preferences.setDefaultDownloadViewType(Constants.DOWNLOAD_TYPE_TRACK);
                return true;
            } else if (menuItem.getItemId() == R.id.menu_download_group_by_album) {
                downloadViewModel.initViewStack(new DownloadStack(Constants.DOWNLOAD_TYPE_ALBUM, null));
                Preferences.setDefaultDownloadViewType(Constants.DOWNLOAD_TYPE_ALBUM);
                return true;
            } else if (menuItem.getItemId() == R.id.menu_download_group_by_artist) {
                downloadViewModel.initViewStack(new DownloadStack(Constants.DOWNLOAD_TYPE_ARTIST, null));
                Preferences.setDefaultDownloadViewType(Constants.DOWNLOAD_TYPE_ARTIST);
                return true;
            } else if (menuItem.getItemId() == R.id.menu_download_group_by_genre) {
                downloadViewModel.initViewStack(new DownloadStack(Constants.DOWNLOAD_TYPE_GENRE, null));
                Preferences.setDefaultDownloadViewType(Constants.DOWNLOAD_TYPE_GENRE);
                return true;
            } else if (menuItem.getItemId() == R.id.menu_download_group_by_year) {
                downloadViewModel.initViewStack(new DownloadStack(Constants.DOWNLOAD_TYPE_YEAR, null));
                Preferences.setDefaultDownloadViewType(Constants.DOWNLOAD_TYPE_YEAR);
                return true;
            }

            return false;
        });

        popup.show();
    }

    private void initializeMediaBrowser() {
        mediaBrowserListenableFuture = new MediaBrowser.Builder(requireContext(), new SessionToken(requireContext(), new ComponentName(requireContext(), MediaService.class))).buildAsync();
    }

    private void releaseMediaBrowser() {
        MediaBrowser.releaseFuture(mediaBrowserListenableFuture);
    }

    @Override
    public void onYearClick(Bundle bundle) {
        downloadViewModel.pushViewStack(new DownloadStack(Constants.DOWNLOAD_TYPE_YEAR, bundle.getString(Constants.DOWNLOAD_TYPE_YEAR)));
    }

    @Override
    public void onGenreClick(Bundle bundle) {
        downloadViewModel.pushViewStack(new DownloadStack(Constants.DOWNLOAD_TYPE_GENRE, bundle.getString(Constants.DOWNLOAD_TYPE_GENRE)));
    }

    @Override
    public void onArtistClick(Bundle bundle) {
        downloadViewModel.pushViewStack(new DownloadStack(Constants.DOWNLOAD_TYPE_ARTIST, bundle.getString(Constants.DOWNLOAD_TYPE_ARTIST)));
    }

    @Override
    public void onAlbumClick(Bundle bundle) {
        downloadViewModel.pushViewStack(new DownloadStack(Constants.DOWNLOAD_TYPE_ALBUM, bundle.getString(Constants.DOWNLOAD_TYPE_ALBUM)));
    }

    @Override
    public void onMediaClick(Bundle bundle) {
        MediaManager.startQueue(mediaBrowserListenableFuture, bundle.getParcelableArrayList(Constants.TRACKS_OBJECT), bundle.getInt(Constants.ITEM_POSITION));
        activity.setBottomSheetInPeek(true);
    }

    @Override
    public void onMediaLongClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.songBottomSheetDialog, bundle);
    }

    @Override
    public void onDownloadGroupLongClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.downloadBottomSheetDialog, bundle);
    }
}
