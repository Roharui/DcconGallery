package com.roharui.dccongallery;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.net.Uri;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.List;

final class PhotoFiles {
    static final String FAVORITES = "@favorites";
    private static final String DIRECTORY = "vnd.android.document/directory";
    private static final String NAME_ORDER = "name COLLATE NOCASE, path";
    private static final String PACK_ORDER = "tab_order IS NULL, tab_order, " + NAME_ORDER;
    private static final String PACKS = "parent = '' AND mime = ?";
    private final Context context;
    private final Catalogue catalogue;

    record Entry(String path, String name, String mime, long size, long modified) {
        boolean directory() { return DIRECTORY.equals(mime); }
    }

    record Pack(String path, String name, String coverPath) {}

    record Neighbors(List<Entry> previous, List<Entry> next) {
        static final Neighbors EMPTY = new Neighbors(Collections.emptyList(), Collections.emptyList());
    }

    Neighbors neighbors(List<Entry> tabs, String path) {
        for (int i = 0; i < tabs.size(); i++) {
            if (tabs.get(i).path().equals(path)) {
                return new Neighbors(preview(tabs, i - 1), preview(tabs, i + 1));
            }
        }
        return Neighbors.EMPTY;
    }

    private List<Entry> preview(List<Entry> tabs, int index) {
        if (index < 0 || index >= tabs.size()) return Collections.emptyList();
        return list(tabs.get(index).path());
    }

    static Entry favoritesFolder() {
        return new Entry(FAVORITES, "즐겨찾기", DIRECTORY, 0, 0);
    }

    PhotoFiles(Context context) {
        this.context = context.getApplicationContext();
        catalogue = new Catalogue(this.context);
    }

    static Uri catalogueUri(Context context) {
        return Uri.parse("content://" + context.getPackageName() + ".clipboard/catalogue");
    }

    private void notifyCatalogueChanged() {
        context.getContentResolver().notifyChange(catalogueUri(context), null, 0);
    }

    List<Entry> list(String parent) {
        boolean favorites = FAVORITES.equals(parent);
        String order = favorites ? "taps DESC, last_tap DESC, path"
                : parent.isEmpty() ? PACK_ORDER : NAME_ORDER;
        List<Entry> entries = new ArrayList<>();
        try (SQLiteDatabase db = catalogue.getReadableDatabase();
             Cursor rows = db.query("photos", null, favorites ? "parent <> '' AND taps > 0" : "parent = ?",
                     favorites ? null : new String[]{parent}, null, null,
                     order)) {
            while (rows.moveToNext()) {
                entries.add(new Entry(rows.getString(0), rows.getString(2), rows.getString(3),
                        rows.getLong(4), rows.getLong(5)));
            }
        }
        return entries;
    }

    List<Pack> listPacks() {
        List<Pack> packs = new ArrayList<>();
        String query = "SELECT path, name, (SELECT image.path FROM photos AS image "
                + "WHERE image.parent = photos.path ORDER BY " + NAME_ORDER + " LIMIT 1) "
                + "FROM photos WHERE " + PACKS + " ORDER BY " + PACK_ORDER;
        try (SQLiteDatabase db = catalogue.getReadableDatabase();
             Cursor rows = db.rawQuery(query, new String[]{DIRECTORY})) {
            while (rows.moveToNext()) {
                packs.add(new Pack(rows.getString(0), rows.getString(1), rows.getString(2)));
            }
        }
        return packs;
    }

    void setPackOrder(List<String> requested) {
        try (SQLiteDatabase db = catalogue.getWritableDatabase()) {
            db.beginTransaction();
            try {
                Set<String> installed = new LinkedHashSet<>();
                try (Cursor rows = db.query("photos", new String[]{"path"}, PACKS,
                        new String[]{DIRECTORY}, null, null, PACK_ORDER)) {
                    while (rows.moveToNext()) installed.add(rows.getString(0));
                }
                Set<String> ordered = new LinkedHashSet<>(requested);
                ordered.retainAll(installed);
                // A pack installed during a drag follows the packs the user arranged.
                ordered.addAll(installed);

                ContentValues rank = new ContentValues();
                int index = 0;
                for (String id : ordered) {
                    rank.put("tab_order", index++);
                    db.update("photos", rank, "path = ?", new String[]{id});
                }
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        }
        notifyCatalogueChanged();
    }

    void clearFavorites() {
        try (SQLiteDatabase db = catalogue.getWritableDatabase()) {
            db.execSQL("UPDATE photos SET taps = 0, last_tap = 0 WHERE taps <> 0 OR last_tap <> 0");
        }
        notifyCatalogueChanged();
    }

    void recordTap(String path, String pairedPath) {
        try (SQLiteDatabase db = catalogue.getWritableDatabase()) {
            db.execSQL("UPDATE photos SET taps = taps + 1, last_tap = ? WHERE path IN (?, ?) AND parent <> ''",
                    new Object[]{System.currentTimeMillis(), path, pairedPath});
        }
        notifyCatalogueChanged();
    }

    File image(String path) throws IOException {
        if (!path.matches("[1-9][0-9]{0,11}/[0-9]{3}\\.(png|jpg|gif|webp)")) {
            throw new IOException("사진 경로가 올바르지 않습니다.");
        }
        File file = new File(new File(context.getFilesDir(), "dccon"), path);
        if (!file.isFile()) throw new IOException("저장된 사진을 찾을 수 없습니다.");
        return file;
    }

    boolean contains(String id) {
        try (SQLiteDatabase db = catalogue.getReadableDatabase();
             Cursor rows = db.query("photos", new String[]{"path"}, "path = ?", new String[]{id},
                     null, null, null)) {
            return rows.moveToFirst();
        }
    }

    File packDirectory(String id) {
        return new File(new File(context.getFilesDir(), "dccon"), id);
    }

    void savePack(String id, String title, List<Entry> entries) {
        try (SQLiteDatabase db = catalogue.getWritableDatabase()) {
            db.beginTransaction();
            try {
                insert(db, "", new Entry(id, title, DIRECTORY, 0, System.currentTimeMillis()));
                db.execSQL("UPDATE photos SET tab_order = (SELECT MAX(tab_order) + 1 FROM photos WHERE parent = '') "
                        + "WHERE path = ?", new Object[]{id});
                for (Entry entry : entries) insert(db, id, entry);
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        }
        notifyCatalogueChanged();
    }

    boolean deletePack(String id) {
        try (SQLiteDatabase db = catalogue.getWritableDatabase()) {
            db.delete("photos", "parent = ? OR (path = ? AND parent = '' AND mime = ?)",
                    new String[]{id, id, DIRECTORY});
        }

        // The catalogue is authoritative. An incomplete cleanup cannot leave a partially installed pack.
        File folder = packDirectory(id);
        boolean removed = true;
        try {
            if (Files.isDirectory(folder.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                File[] children = folder.listFiles();
                if (children != null) for (File child : children) {
                    try {
                        Files.deleteIfExists(child.toPath());
                    } catch (IOException error) {
                        removed = false;
                    }
                }
            }
            Files.deleteIfExists(folder.toPath());
        } catch (IOException error) {
            removed = false;
        }
        notifyCatalogueChanged();
        return removed;
    }

    private static void insert(SQLiteDatabase db, String parent, Entry entry) {
        ContentValues values = new ContentValues();
        values.put("path", entry.path());
        values.put("parent", parent);
        values.put("name", entry.name());
        values.put("mime", entry.mime());
        values.put("size", entry.size());
        values.put("modified", entry.modified());
        db.insertOrThrow("photos", null, values);
    }

    private static final class Catalogue extends SQLiteOpenHelper {
        Catalogue(Context context) { super(context, "dccon.db", null, 3); }

        @Override public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE IF NOT EXISTS photos (path TEXT PRIMARY KEY, parent TEXT NOT NULL, "
                    + "name TEXT NOT NULL, mime TEXT NOT NULL, size INTEGER NOT NULL, modified INTEGER NOT NULL, "
                    + "taps INTEGER NOT NULL DEFAULT 0, last_tap INTEGER NOT NULL DEFAULT 0, tab_order INTEGER)");
            db.execSQL("CREATE INDEX IF NOT EXISTS photos_parent ON photos(parent)");
        }

        @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
            // Another catalogue connection may have migrated the database while this one waited.
            int version = Math.max(oldVersion, db.getVersion());
            if (version < 2) {
                db.execSQL("ALTER TABLE photos ADD COLUMN taps INTEGER NOT NULL DEFAULT 0");
                db.execSQL("ALTER TABLE photos ADD COLUMN last_tap INTEGER NOT NULL DEFAULT 0");
            }
            if (version < 3) db.execSQL("ALTER TABLE photos ADD COLUMN tab_order INTEGER");
        }
    }
}
