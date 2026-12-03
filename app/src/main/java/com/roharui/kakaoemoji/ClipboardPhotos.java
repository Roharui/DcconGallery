package com.roharui.kakaoemoji;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.FileOutputStream;
import java.util.UUID;

public final class ClipboardPhotos extends ContentProvider {
    private static File directory(Context context) {
        return new File(context.getCacheDir(), "clipboard-photos");
    }

    static Uri original(Context context, PhotoFiles.Entry entry) {
        int slash = entry.path().indexOf('/');
        return new Uri.Builder().scheme("content").authority(context.getPackageName() + ".clipboard")
                .appendPath("original").appendPath(entry.path().substring(0, slash))
                .appendPath(entry.path().substring(slash + 1)).build();
    }

    static Uri copyPair(Context context, PhotoFiles.Entry first, PhotoFiles.Entry second) throws IOException {
        PhotoFiles photos = new PhotoFiles(context);
        boolean leftGif = "image/gif".equals(first.mime());
        boolean rightGif = "image/gif".equals(second.mime());
        if (leftGif || rightGif) {
            File target = target(context, "webp");
            try {
                GifPair.write(photos.image(first.path()), leftGif, photos.image(second.path()), rightGif, target);
                return uri(context, target);
            } catch (IOException error) {
                target.delete();
                throw error;
            }
        }
        Bitmap left = null;
        Bitmap right = null;
        Bitmap combined = null;
        File target = target(context, "png");
        try {
            left = decode(photos.image(first.path()));
            right = decode(photos.image(second.path()));
            int height = Math.max(left.getHeight(), right.getHeight());
            combined = Bitmap.createBitmap(left.getWidth() + right.getWidth(), height, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(combined);
            canvas.drawBitmap(left, 0, (height - left.getHeight()) / 2f, null);
            canvas.drawBitmap(right, left.getWidth(), (height - right.getHeight()) / 2f, null);
            try (FileOutputStream output = new FileOutputStream(target)) {
                if (!combined.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                    throw new IOException("합친 사진을 저장할 수 없습니다.");
                }
            }
            return uri(context, target);
        } catch (IOException error) {
            target.delete();
            throw error;
        } finally {
            if (combined != null) combined.recycle();
            if (right != null) right.recycle();
            if (left != null) left.recycle();
        }
    }

    static Bitmap decode(File file) throws IOException {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getPath(), options);
        options.inJustDecodeBounds = false;
        options.inSampleSize = 1;
        while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > 1536) {
            options.inSampleSize *= 2;
        }
        Bitmap photo = BitmapFactory.decodeFile(file.getPath(), options);
        if (photo == null) throw new IOException("사진을 읽을 수 없습니다.");
        return photo;
    }

    private static File target(Context context, String extension) throws IOException {
        File directory = directory(context);
        if (!directory.mkdirs() && !directory.isDirectory()) throw new IOException("캐시 폴더를 열 수 없습니다.");
        File[] files = directory.listFiles();
        long cutoff = System.currentTimeMillis() - 86_400_000L;
        if (files != null) for (File file : files) {
            if (file.lastModified() < cutoff) file.delete();
        }
        return new File(directory, UUID.randomUUID() + "." + extension);
    }

    private static Uri uri(Context context, File file) {
        return new Uri.Builder().scheme("content").authority(context.getPackageName() + ".clipboard")
                .appendPath(file.getName()).build();
    }

    private File file(Uri uri) throws FileNotFoundException {
        java.util.List<String> segments = uri.getPathSegments();
        if (segments.size() == 3 && "original".equals(segments.get(0))) {
            try {
                return new PhotoFiles(getContext()).image(segments.get(1) + "/" + segments.get(2));
            } catch (IOException error) {
                throw new FileNotFoundException(error.getMessage());
            }
        }
        String name = uri.getLastPathSegment();
        if (uri.getPathSegments().size() != 1 || name == null
                || !name.matches("[a-f0-9-]{36}\\.[a-z0-9]{1,8}")) {
            throw new IllegalArgumentException("Invalid photo URI");
        }
        return new File(directory(getContext()), name);
    }

    @Override public boolean onCreate() { return true; }

    @Override public String getType(Uri uri) {
        String name;
        try {
            name = file(uri).getName();
        } catch (FileNotFoundException error) {
            return null;
        }
        String type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(name.lastIndexOf('.') + 1));
        return type == null ? "image/*" : type;
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
        File photo;
        try {
            photo = file(uri);
        } catch (FileNotFoundException error) {
            return null;
        }
        MatrixCursor cursor = new MatrixCursor(projection == null
                ? new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE} : projection);
        if (photo.isFile()) {
            MatrixCursor.RowBuilder row = cursor.newRow();
            for (String column : cursor.getColumnNames()) {
                switch (column) {
                    case OpenableColumns.DISPLAY_NAME -> row.add(photo.getName());
                    case OpenableColumns.SIZE -> row.add(photo.length());
                    default -> row.add(null);
                }
            }
        }
        return cursor;
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) throw new FileNotFoundException("읽기 전용 사진입니다.");
        return ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }
    @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
}
