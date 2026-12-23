package com.robotmz.floatingbutton;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Movie;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Animatable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

/** Plays a GIF on the software canvas used by the overlay window. */
final class GifDrawable extends Drawable implements Animatable, Runnable {
    private static final long FRAME_MS = 16;
    private final Movie movie;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable tick = this::advance;
    private boolean running;
    private long startUptime;

    GifDrawable(Movie movie) {
        this.movie = movie;
    }

    @Override public void draw(Canvas canvas) {
        int movieWidth = movie.width();
        int movieHeight = movie.height();
        Rect bounds = getBounds();
        if (movieWidth <= 0 || movieHeight <= 0 || bounds.isEmpty()) return;

        long now = SystemClock.uptimeMillis();
        if (startUptime == 0) startUptime = now;
        int duration = movie.duration();
        if (duration < 1) duration = 1000;
        movie.setTime((int) ((now - startUptime) % duration));

        float scale = Math.min(bounds.width() / (float) movieWidth,
                bounds.height() / (float) movieHeight);
        canvas.save();
        canvas.translate(
                bounds.left + (bounds.width() - movieWidth * scale) / 2f,
                bounds.top + (bounds.height() - movieHeight * scale) / 2f);
        canvas.scale(scale, scale);
        movie.draw(canvas, 0, 0);
        canvas.restore();
    }

    private void advance() {
        if (!running) return;
        invalidateSelf();
        handler.postDelayed(tick, FRAME_MS);
    }

    @Override public void run() {
        advance();
    }

    @Override public void start() {
        if (running) return;
        running = true;
        startUptime = 0;
        handler.removeCallbacks(tick);
        handler.post(tick);
    }

    @Override public void stop() {
        if (!running) return;
        running = false;
        handler.removeCallbacks(tick);
    }

    @Override public boolean isRunning() {
        return running;
    }

    @Override public int getIntrinsicWidth() {
        return Math.max(movie.width(), 0);
    }

    @Override public int getIntrinsicHeight() {
        return Math.max(movie.height(), 0);
    }

    @Override public void setAlpha(int alpha) {}

    @Override public void setColorFilter(ColorFilter filter) {}

    @Override public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
