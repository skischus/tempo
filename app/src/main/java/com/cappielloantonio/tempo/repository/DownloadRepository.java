package com.cappielloantonio.tempo.repository;

import androidx.lifecycle.LiveData;

import com.cappielloantonio.tempo.database.AppDatabase;
import com.cappielloantonio.tempo.database.dao.DownloadDao;
import com.cappielloantonio.tempo.model.Download;

import java.util.List;
import java.util.concurrent.Executor;

public class DownloadRepository {
    private final DownloadDao downloadDao = AppDatabase.getInstance().downloadDao();
    // Serialize inserts and completion events, including large playlist downloads.
    private final Executor writes = AppDatabase.getInstance().getTransactionExecutor();

    public LiveData<List<Download>> getLiveDownload() {
        return downloadDao.getAll();
    }

    public Download getDownload(String id) {
        Download download = null;

        GetDownloadThreadSafe getDownloadThreadSafe = new GetDownloadThreadSafe(downloadDao, id);
        Thread thread = new Thread(getDownloadThreadSafe);
        thread.start();

        try {
            thread.join();
            download = getDownloadThreadSafe.getDownload();
        } catch (InterruptedException e) {
            e.printStackTrace();
        }

        return download;
    }

    private static class GetDownloadThreadSafe implements Runnable {
        private final DownloadDao downloadDao;
        private final String id;
        private Download download;

        public GetDownloadThreadSafe(DownloadDao downloadDao, String id) {
            this.downloadDao = downloadDao;
            this.id = id;
        }

        @Override
        public void run() {
            download = downloadDao.getOne(id);
        }

        public Download getDownload() {
            return download;
        }
    }

    public void insert(Download download) {
        writes.execute(() -> downloadDao.insert(download));
    }

    public void update(String id) {
        writes.execute(() -> downloadDao.update(id));
    }

    public void insertAll(List<Download> downloads) {
        writes.execute(() -> downloadDao.insertAll(downloads));
    }

    public void deleteAll() {
        writes.execute(downloadDao::deleteAll);
    }

    public void delete(String id) {
        writes.execute(() -> downloadDao.delete(id));
    }
}
