package com.roharui.kakaoemoji;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Movie;
import android.graphics.PixelFormat;
import android.graphics.drawable.Animatable;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.LruCache;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class PhotoGridAdapter extends BaseAdapter implements AutoCloseable {
    private record Key(String path, long size, long modified) {}

    private final Context context;
    private final int tileHeight;
    private final int tileColor;
    private final int stageColor;
    private final boolean animateGifs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService workers = Executors.newFixedThreadPool(2);
    private final Set<CancellationSignal> pending = new HashSet<>();
    private final LruCache<Key, Bitmap> cache;
    private final boolean ownsCache;
    private List<PhotoFiles.Entry> entries = Collections.emptyList();
    private String selectedPath;

    void markSelected(String path) {
        selectedPath = path;
        notifyDataSetChanged();
    }

    PhotoGridAdapter(GalleryActivity activity) {
        this(activity, 126, GalleryActivity.WHITE, GalleryActivity.PALE, true);
    }

    PhotoGridAdapter(Context context, int tileHeight, int tileColor, int stageColor,
                     boolean animateGifs) {
        this(context, tileHeight, tileColor, stageColor, animateGifs, null);
    }

    private PhotoGridAdapter(Context context, int tileHeight, int tileColor, int stageColor,
                             boolean animateGifs, LruCache<Key, Bitmap> sharedCache) {
        ownsCache = sharedCache == null;
        cache = ownsCache ? new LruCache<>(12 * 1024 * 1024) {
            @Override protected int sizeOf(Key key, Bitmap image) {
                return image.getAllocationByteCount();
            }
        } : sharedCache;
        this.context = context;
        this.tileHeight = tileHeight;
        this.tileColor = tileColor;
        this.stageColor = stageColor;
        this.animateGifs = animateGifs;
    }

    PhotoGridAdapter preview() {
        return new PhotoGridAdapter(context, tileHeight, tileColor, stageColor, false, cache);
    }

    private int dp(int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    void setEntries(List<PhotoFiles.Entry> entries) {
        cancelPending();
        this.entries = entries;
        notifyDataSetChanged();
    }

    @Override public int getCount() { return entries.size(); }

    @Override public PhotoFiles.Entry getItem(int position) { return entries.get(position); }

    @Override public long getItemId(int position) { return position; }

    @Override public View getView(int position, View convertView, ViewGroup parent) {
        Tile tile = convertView instanceof Tile ? (Tile) convertView : new Tile();
        tile.bind(getItem(position));
        return tile;
    }

    private final class Tile extends LinearLayout {
        final ImageView image;
        CancellationSignal request;
        PhotoFiles.Entry entry;
        boolean loaded;

        Tile() {
            super(context);
            setOrientation(VERTICAL);
            setLayoutParams(new AbsListView.LayoutParams(-1, dp(tileHeight)));
            setPadding(dp(3), dp(3), dp(3), dp(3));
            FrameLayout stage = new FrameLayout(context);
            stage.setBackgroundColor(stageColor);
            image = new ImageView(context);
            image.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            stage.addView(image, new FrameLayout.LayoutParams(-1, -1));
            addView(stage, new LinearLayout.LayoutParams(-1, 0, 1));
        }

        void bind(PhotoFiles.Entry item) {
            cancel();
            stopAnimation();
            image.setLayerType(View.LAYER_TYPE_NONE, null);
            entry = item;
            loaded = false;
            boolean selected = item.path().equals(selectedPath);
            setBackgroundColor(selected ? GalleryActivity.GREEN : tileColor);
            setSelected(selected);
            setContentDescription(item.name());
            image.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            image.setImageResource(R.drawable.ic_image);
            loadThumbnail();
        }

        private void loadThumbnail() {
            if (entry == null || loaded || request != null || workers.isShutdown()) return;
            PhotoFiles.Entry item = entry;
            Key key = new Key(item.path(), item.size(), item.modified());
            Bitmap bitmap = cache.get(key);
            boolean animate = animateGifs && "image/gif".equals(item.mime());
            if (bitmap != null) {
                show(bitmap);
                if (!animate) return;
            }
            CancellationSignal task = new CancellationSignal();
            pending.add(task);
            request = task;
            workers.execute(() -> {
                Bitmap result = null;
                Drawable animation = null;
                try {
                    if (animate) {
                        animation = loadGif(context, item.path(), dp(192), task);
                    }
                    if (animation == null && bitmap == null) result = loadImage(context, item.path(), dp(192), task);
                } catch (IOException | OperationCanceledException ignored) {
                    // Keep the image placeholder if the thumbnail is unavailable.
                }
                Bitmap thumbnail = result;
                Drawable gif = animation;
                main.post(() -> {
                    pending.remove(task);
                    if (request == task) request = null;
                    if (task.isCanceled()) return;
                    if (gif != null) {
                        loaded = true;
                        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
                        if (gif instanceof GifMovie) image.setLayerType(View.LAYER_TYPE_SOFTWARE, null);
                        image.setImageDrawable(gif);
                        updateAnimation();
                    } else if (thumbnail != null) {
                        cache.put(key, thumbnail);
                        show(thumbnail);
                    }
                });
            });
        }

        private void show(Bitmap thumbnail) {
            loaded = true;
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            image.setImageBitmap(thumbnail);
        }

        private void cancel() {
            if (request == null) return;
            request.cancel();
            pending.remove(request);
            request = null;
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            loadThumbnail();
            updateAnimation();
        }

        @Override protected void onDetachedFromWindow() {
            cancel();
            stopAnimation();
            super.onDetachedFromWindow();
        }

        @Override protected void onWindowVisibilityChanged(int visibility) {
            super.onWindowVisibilityChanged(visibility);
            updateAnimation();
        }

        private void updateAnimation() {
            if (image != null && image.getDrawable() instanceof Animatable animation) {
                if (isAttachedToWindow() && getWindowVisibility() == View.VISIBLE) animation.start();
                else animation.stop();
            }
        }

        private void stopAnimation() {
            if (image.getDrawable() instanceof Animatable animation) animation.stop();
        }
    }

    private static Drawable loadGif(Context context, String path, int maxSide, CancellationSignal cancel)
            throws IOException {
        File file = new PhotoFiles(context).image(path);
        cancel.throwIfCanceled();
        if (Build.VERSION.SDK_INT >= 28) {
            Drawable gif = ImageDecoder.decodeDrawable(ImageDecoder.createSource(file),
                    (decoder, info, source) -> setThumbnailSize(decoder, info, maxSide));
            if (gif instanceof AnimatedImageDrawable animated) {
                animated.setRepeatCount(AnimatedImageDrawable.REPEAT_INFINITE);
            }
            return gif;
        }
        Movie movie = Movie.decodeFile(file.getPath());
        return movie == null || movie.width() <= 0 || movie.height() <= 0 ? null : new GifMovie(movie);
    }

    @android.annotation.TargetApi(28)
    private static void setThumbnailSize(ImageDecoder decoder, ImageDecoder.ImageInfo info, int maxSide) {
        int width = info.getSize().getWidth();
        int height = info.getSize().getHeight();
        float scale = Math.min(1f, (float) maxSide / Math.max(width, height));
        decoder.setTargetSize(Math.max(1, Math.round(width * scale)),
                Math.max(1, Math.round(height * scale)));
    }

    private static final class GifMovie extends Drawable implements Animatable {
        private final Movie movie;
        private final Runnable redraw = this::invalidateSelf;
        private boolean running;
        private long started;

        GifMovie(Movie movie) { this.movie = movie; }
        @Override public int getIntrinsicWidth() { return movie.width(); }
        @Override public int getIntrinsicHeight() { return movie.height(); }
        @Override public void draw(Canvas canvas) {
            long now = SystemClock.uptimeMillis();
            if (running) movie.setTime((int) ((now - started) % Math.max(1, movie.duration())));
            int state = canvas.save();
            canvas.translate(getBounds().left, getBounds().top);
            canvas.scale((float) getBounds().width() / movie.width(), (float) getBounds().height() / movie.height());
            movie.draw(canvas, 0, 0);
            canvas.restoreToCount(state);
            if (running) scheduleSelf(redraw, now + 33);
        }
        @Override public void start() {
            if (running) return;
            started = SystemClock.uptimeMillis();
            running = true;
            invalidateSelf();
        }
        @Override public void stop() {
            running = false;
            unscheduleSelf(redraw);
        }
        @Override public boolean isRunning() { return running; }
        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter filter) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    static Bitmap loadImage(Context context, String path, int maxSide,
                            CancellationSignal cancellation) throws IOException {
        File file = new PhotoFiles(context).image(path);
        cancellation.throwIfCanceled();
        if (Build.VERSION.SDK_INT >= 28) {
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(file), (decoder, info, input) -> {
                setThumbnailSize(decoder, info, maxSide);
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            });
        }
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getPath(), options);
        options.inJustDecodeBounds = false;
        options.inSampleSize = 1;
        while (Math.max(options.outWidth, options.outHeight) / (long) options.inSampleSize > maxSide) {
            options.inSampleSize *= 2;
        }
        Bitmap image = BitmapFactory.decodeFile(file.getPath(), options);
        if (image == null) throw new IOException("사진을 읽을 수 없습니다.");
        return image;

    }

    private void cancelPending() {
        for (CancellationSignal task : pending) task.cancel();
        pending.clear();
    }

    @Override public void close() {
        cancelPending();
        workers.shutdownNow();
        if (ownsCache) cache.evictAll();
    }
}
