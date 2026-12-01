package com.roharui.kakaoemoji;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

final class PhotoFiles {
    static final String FAVORITES = "@favorites";
    private static final String DIRECTORY = "vnd.android.document/directory";
    private final Context context;
    private final Catalogue catalogue;

    record Entry(String path, String name, String mime, long size, long modified) {
        boolean directory() { return DIRECTORY.equals(mime); }
    }

    static Entry favoritesFolder() {
        return new Entry(FAVORITES, "즐겨찾기", DIRECTORY, 0, 0);
    }

    PhotoFiles(Context context) {
        this.context = context.getApplicationContext();
        catalogue = new Catalogue(this.context);
    }

    List<Entry> list(String parent) {
        boolean favorites = FAVORITES.equals(parent);
        List<Entry> entries = new ArrayList<>();
        try (SQLiteDatabase db = catalogue.getReadableDatabase();
             Cursor rows = db.query("photos", null, favorites ? "parent <> '' AND taps > 0" : "parent = ?",
                     favorites ? null : new String[]{parent}, null, null,
                     favorites ? "taps DESC, last_tap DESC, path" : "name COLLATE NOCASE, path")) {
            while (rows.moveToNext()) {
                entries.add(new Entry(rows.getString(0), rows.getString(2), rows.getString(3),
                        rows.getLong(4), rows.getLong(5)));
            }
        }
        return entries;
    }

    void clearFavorites() {
        try (SQLiteDatabase db = catalogue.getWritableDatabase()) {
            db.execSQL("UPDATE photos SET taps = 0, last_tap = 0 WHERE taps <> 0 OR last_tap <> 0");
        }
    }

    void recordTap(String path) {
        try (SQLiteDatabase db = catalogue.getWritableDatabase()) {
            db.execSQL("UPDATE photos SET taps = taps + 1, last_tap = ? WHERE path = ? AND parent <> ''",
                    new Object[]{System.currentTimeMillis(), path});
        }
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
                for (Entry entry : entries) insert(db, id, entry);
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        }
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
        Catalogue(Context context) { super(context, "dccon.db", null, 2); }

        @Override public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE photos (path TEXT PRIMARY KEY, parent TEXT NOT NULL, "
                    + "name TEXT NOT NULL, mime TEXT NOT NULL, size INTEGER NOT NULL, modified INTEGER NOT NULL, "
                    + "taps INTEGER NOT NULL DEFAULT 0, last_tap INTEGER NOT NULL DEFAULT 0)");
            db.execSQL("CREATE INDEX photos_parent ON photos(parent)");
        }

        @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
            if (oldVersion < 2) {
                db.execSQL("ALTER TABLE photos ADD COLUMN taps INTEGER NOT NULL DEFAULT 0");
                db.execSQL("ALTER TABLE photos ADD COLUMN last_tap INTEGER NOT NULL DEFAULT 0");
            }
        }
    }
}
