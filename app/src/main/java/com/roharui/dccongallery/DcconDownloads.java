package com.roharui.dccongallery;

import android.content.Context;
import android.database.sqlite.SQLiteException;
import android.os.Handler;
import android.os.Looper;
import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

final class DcconDownloads {
    static final int QUEUED = -1;

    interface Listener {
        void downloadChanged(String id);
        void catalogueChanged(String id, boolean installed);
        void packOrderChanged();
        void failed(String message);
    }

    private static DcconDownloads instance;

    static synchronized DcconDownloads get(Context context) {
        if (instance == null) instance = new DcconDownloads(context.getApplicationContext());
        return instance;
    }

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService packs = Executors.newSingleThreadExecutor();
    private final ExecutorService catalogueEdits = Executors.newSingleThreadExecutor();
    private final Map<String, Integer> progress = new HashMap<>();
    private final Set<Listener> listeners = new HashSet<>();

    private DcconDownloads(Context context) {
        this.context = context;
    }

    // Queue status and UI listeners belong to the main thread. Only file and network work goes to packs.
    void addListener(Listener listener) { listeners.add(listener); }
    void removeListener(Listener listener) { listeners.remove(listener); }
    Integer progress(String id) { return progress.get(id); }

    void enqueue(String id) {
        if (progress.containsKey(id)) return;
        update(id, QUEUED);
        packs.execute(() -> {
            main.post(() -> update(id, 0));
            try {
                DcconDownload.save(new PhotoFiles(context), id, count -> main.post(() -> update(id, count)));
                main.post(() -> finish(id, null));
            } catch (IOException | SQLiteException error) {
                String details = error instanceof IOException ? error.getMessage() : null;
                String message = details == null ? context.getString(R.string.dccon_download_failed) : details;
                main.post(() -> finish(id, message));
            }
        });
    }

    void removePack(String id, Runnable finished) {
        // Deleting and installing packs share a worker, separate from gallery reads and clipboard actions.
        packs.execute(() -> {
            try {
                boolean cleanedUp = DcconDownload.remove(new PhotoFiles(context), id);
                main.post(() -> {
                    finished.run();
                    listeners.forEach(listener -> listener.catalogueChanged(id, false));
                    if (!cleanedUp) report(context.getString(R.string.dccon_delete_cleanup_failed));
                });
            } catch (IOException | SQLiteException error) {
                main.post(() -> {
                    finished.run();
                    report(context.getString(R.string.dccon_delete_failed));
                });
            }
        });
    }

    void savePackOrder(List<String> order, Consumer<Boolean> finished) {
        catalogueEdits.execute(() -> {
            try {
                new PhotoFiles(context).setPackOrder(order);
                main.post(() -> {
                    finished.accept(true);
                    listeners.forEach(Listener::packOrderChanged);
                });
            } catch (SQLiteException error) {
                main.post(() -> {
                    finished.accept(false);
                    report(context.getString(R.string.dccon_order_failed));
                });
            }
        });
    }

    private void update(String id, int count) {
        progress.put(id, count);
        listeners.forEach(listener -> listener.downloadChanged(id));
    }

    private void finish(String id, String error) {
        progress.remove(id);
        if (error == null) listeners.forEach(listener -> listener.catalogueChanged(id, true));
        else report(error);
        listeners.forEach(listener -> listener.downloadChanged(id));
    }

    private void report(String message) {
        listeners.forEach(listener -> listener.failed(message));
    }
}
