package com.robotmz.floatingbutton;

import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.graphics.Movie;
import android.graphics.Matrix;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.Drawable;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;
import android.util.AtomicFile;
import android.util.Log;
import android.util.Size;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;

/** Keeps a small, alpha-preserving copy of the selected image in app storage. */
final class BallImageStore {
    /** First frame for layout, plus the playing drawable when the source is animated. */
    static final class Artwork {
        final Bitmap frame;
        final Drawable animated;

        private Artwork(Bitmap frame, Drawable animated) {
            this.frame = frame;
            this.animated = animated;
        }

        static Artwork still(Bitmap frame) {
            return new Artwork(frame, null);
        }
    }

    private static final String IMAGE_FILE = "floating-ball.png";
    private static final String ANIMATED_FILE = "floating-ball.anim";
    private static final int MAX_EDGE = 384;
    private static final int MAX_ANIMATED_BYTES = 8 * 1024 * 1024;
    private static final Object FILE_LOCK = new Object();

    private BallImageStore() {}

    static Artwork load(Context context) {
        synchronized (FILE_LOCK) {
            File animated = stored(context, ANIMATED_FILE);
            if (animated.isFile() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                try {
                    return decodeAnimated(animated);
                } catch (IOException ignored) {
                    return null;
                }
            }
            try (FileInputStream input = file(context, IMAGE_FILE).openRead()) {
                Bitmap frame = BitmapFactory.decodeStream(input);
                return frame == null ? null : Artwork.still(frame);
            } catch (IOException | SecurityException ignored) {
                return null;
            }
        }
    }

    static Artwork save(Context context, Uri uri) throws IOException {
        ContentResolver resolver = context.getContentResolver();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && mayBeAnimated(resolver, uri)) {
            Artwork animated = saveIfAnimated(context, resolver, uri);
            if (animated != null) return animated;
        }
        Bitmap image = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                ? decodeStill(resolver, uri)
                : decodeLegacy(resolver, uri);

        synchronized (FILE_LOCK) {
            AtomicFile destination = file(context, IMAGE_FILE);
            FileOutputStream output = destination.startWrite();
            boolean committed = false;
            try {
                // PNG retains transparent pixels from the decoded image.
                if (!image.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                    throw new IOException("Cannot encode floating ball image");
                }
                destination.finishWrite(output);
                committed = true;
            } finally {
                if (!committed) destination.failWrite(output);
            }
            file(context, ANIMATED_FILE).delete();
        }
        return Artwork.still(image);
    }

    static void reset(Context context) throws IOException {
        synchronized (FILE_LOCK) {
            AtomicFile still = file(context, IMAGE_FILE);
            AtomicFile animated = file(context, ANIMATED_FILE);
            still.delete();
            animated.delete();
            if (still.getBaseFile().exists() || animated.getBaseFile().exists()) {
                throw new IOException("Cannot remove floating ball image");
            }
        }
    }

    private static Artwork saveIfAnimated(Context context, ContentResolver resolver, Uri uri)
            throws IOException {
        Drawable probe = ImageDecoder.decodeDrawable(ImageDecoder.createSource(resolver, uri),
                scaler(false));
        if (!(probe instanceof AnimatedImageDrawable)) return null;
        ((AnimatedImageDrawable) probe).stop();
        byte[] encoded = readLimited(resolver, uri, MAX_ANIMATED_BYTES);
        synchronized (FILE_LOCK) {
            AtomicFile destination = file(context, ANIMATED_FILE);
            FileOutputStream output = destination.startWrite();
            boolean committed = false;
            try {
                output.write(encoded);
                destination.finishWrite(output);
                committed = true;
            } finally {
                if (!committed) destination.failWrite(output);
            }
            file(context, IMAGE_FILE).delete();
            return decodeAnimated(destination.getBaseFile());
        }
    }

    private static Artwork decodeAnimated(File encoded) throws IOException {
        if (isGif(encoded)) return decodeGif(encoded);
        Bitmap frame = ImageDecoder.decodeBitmap(ImageDecoder.createSource(encoded), scaler(true));
        Drawable movie = ImageDecoder.decodeDrawable(ImageDecoder.createSource(encoded),
                scaler(false));
        if (!(movie instanceof AnimatedImageDrawable) || frame == null) {
            throw new IOException("Cannot decode animated image");
        }
        ((AnimatedImageDrawable) movie).setRepeatCount(AnimatedImageDrawable.REPEAT_INFINITE);
        return new Artwork(frame, movie);
    }

    private static Artwork decodeGif(File encoded) throws IOException {
        Movie movie = Movie.decodeFile(encoded.getAbsolutePath());
        if (movie == null || movie.width() <= 0 || movie.height() <= 0) {
            throw new IOException("Cannot decode GIF");
        }
        Log.i("FloatingButton", "gif " + movie.width() + "x" + movie.height()
                + " duration=" + movie.duration());
        Bitmap frame = ImageDecoder.decodeBitmap(ImageDecoder.createSource(encoded), scaler(true));
        if (frame == null) throw new IOException("Cannot decode GIF");
        return new Artwork(frame, new GifDrawable(movie));
    }

    private static boolean isGif(File encoded) throws IOException {
        try (InputStream input = new FileInputStream(encoded)) {
            byte[] magic = new byte[3];
            return input.read(magic) == 3
                    && magic[0] == 'G' && magic[1] == 'I' && magic[2] == 'F';
        }
    }

    private static Bitmap decodeStill(ContentResolver resolver, Uri uri) throws IOException {
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri), scaler(true));
    }

    private static ImageDecoder.OnHeaderDecodedListener scaler(boolean software) {
        return (decoder, info, source) -> {
            if (software) decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            Size size = info.getSize();
            int width = size.getWidth();
            int height = size.getHeight();
            int edge = Math.max(width, height);
            if (edge > MAX_EDGE) {
                decoder.setTargetSize(fitEdge(width, edge), fitEdge(height, edge));
            }
        };
    }

    private static boolean mayBeAnimated(ContentResolver resolver, Uri uri) throws IOException {
        String type = resolver.getType(uri);
        if ("image/gif".equals(type) || "image/webp".equals(type)) return true;
        try (InputStream input = resolver.openInputStream(uri)) {
            if (input == null) return false;
            byte[] magic = new byte[12];
            int read = input.read(magic);
            if (read >= 6 && magic[0] == 'G' && magic[1] == 'I' && magic[2] == 'F') return true;
            return read >= 12
                    && magic[0] == 'R' && magic[1] == 'I' && magic[2] == 'F' && magic[3] == 'F'
                    && magic[8] == 'W' && magic[9] == 'E' && magic[10] == 'B' && magic[11] == 'P';
        }
    }

    private static byte[] readLimited(ContentResolver resolver, Uri uri, int maxBytes)
            throws IOException {
        try (InputStream input = resolver.openInputStream(uri)) {
            if (input == null) throw new IOException("Cannot open image");
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int total = 0;
            int read;
            while ((read = input.read(buffer)) >= 0) {
                total += read;
                if (total > maxBytes) throw new IOException("动图不能超过 8MB");
                output.write(buffer, 0, read);
            }
            if (total == 0) throw new IOException("Cannot read image");
            return output.toByteArray();
        }
    }

    private static AtomicFile file(Context context, String name) {
        return new AtomicFile(stored(context, name));
    }

    private static File stored(Context context, String name) {
        return new File(context.getFilesDir(), name);
    }

    private static int fitEdge(int dimension, int sourceEdge) {
        return Math.max(1, (int) Math.round((double) dimension * MAX_EDGE / sourceEdge));
    }

    private static Bitmap decodeLegacy(ContentResolver resolver, Uri uri) throws IOException {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        try (InputStream input = resolver.openInputStream(uri)) {
            BitmapFactory.decodeStream(input, null, options);
        }
        if (options.outWidth <= 0 || options.outHeight <= 0) {
            throw new IOException("Unsupported or unreadable image");
        }
        String mimeType = options.outMimeType;
        int edge = Math.max(options.outWidth, options.outHeight);
        options.inJustDecodeBounds = false;
        options.inPreferredConfig = Bitmap.Config.ARGB_8888;
        options.inSampleSize = 1;
        while (edge / options.inSampleSize >= 2 * MAX_EDGE) {
            options.inSampleSize *= 2;
        }

        Bitmap image;
        try (InputStream input = resolver.openInputStream(uri)) {
            image = BitmapFactory.decodeStream(input, null, options);
        }
        if (image == null) throw new IOException("Cannot decode floating ball image");

        int width = image.getWidth();
        int height = image.getHeight();
        edge = Math.max(width, height);
        if (edge > MAX_EDGE) {
            image = Bitmap.createScaledBitmap(image, fitEdge(width, edge), fitEdge(height, edge), true);
        }
        if ("image/jpeg".equals(mimeType)) {
            image = orientLegacyJpeg(resolver, uri, image);
        }
        return image;
    }

    private static Bitmap orientLegacyJpeg(ContentResolver resolver, Uri uri, Bitmap image) {
        int orientation;
        try (InputStream input = resolver.openInputStream(uri)) {
            if (input == null) return image;
            orientation = new ExifInterface(input).getAttributeInt(ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL);
        } catch (IOException ignored) {
            return image;
        }

        Matrix transform = new Matrix();
        switch (orientation) {
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL:
                transform.setScale(-1, 1);
                break;
            case ExifInterface.ORIENTATION_ROTATE_180:
                transform.setRotate(180);
                break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL:
                transform.setScale(1, -1);
                break;
            case ExifInterface.ORIENTATION_TRANSPOSE:
                transform.setRotate(90);
                transform.postScale(-1, 1);
                break;
            case ExifInterface.ORIENTATION_ROTATE_90:
                transform.setRotate(90);
                break;
            case ExifInterface.ORIENTATION_TRANSVERSE:
                transform.setRotate(270);
                transform.postScale(-1, 1);
                break;
            case ExifInterface.ORIENTATION_ROTATE_270:
                transform.setRotate(270);
                break;
            default:
                return image;
        }
        return Bitmap.createBitmap(image, 0, 0, image.getWidth(), image.getHeight(), transform, true);
    }
}
