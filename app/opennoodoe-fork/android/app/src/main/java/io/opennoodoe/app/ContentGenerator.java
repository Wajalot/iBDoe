package io.opennoodoe.app;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Path;

import java.io.ByteArrayOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/** Prepares the 480x480 round JPEG used as navigation map (same limits as the stock app: max 40,960 bytes). */
public final class ContentGenerator {
    private ContentGenerator() {}

    public static final class GeneratedFile {
        public final byte[] data;
        public final byte[] md5;
        public final String name;

        GeneratedFile(byte[] data, String extension) {
            this.data = data;
            this.md5 = md5(data);
            this.name = hex(md5) + extension;
        }

        private GeneratedFile(byte[] data, byte[] expectedMd5, String targetName) {
            this.data = data.clone();
            this.md5 = expectedMd5.clone();
            this.name = targetName;
        }

        public static GeneratedFile verified(byte[] data, byte[] expectedMd5, String targetName) {
            byte[] actual = md5(data);
            if (!java.util.Arrays.equals(actual, expectedMd5)) {
                throw new IllegalArgumentException("MD5 mismatch for " + targetName);
            }
            return new GeneratedFile(data, expectedMd5, targetName == null ? "" : targetName);
        }

        public static GeneratedFile raw(byte[] data) {
            return new GeneratedFile(data, md5(data), "");
        }

        static GeneratedFile manifestIdentified(byte[] data, byte[] manifestMd5,
                String targetName) {
            return new GeneratedFile(data, manifestMd5, targetName);
        }
    }

    public static byte[] md5(byte[] data) {
        try {
            return MessageDigest.getInstance("MD5").digest(data);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public static String hex(byte[] data) {
        StringBuilder result = new StringBuilder(data.length * 2);
        for (byte value : data) {
            result.append(String.format(Locale.US, "%02x", value & 0xFF));
        }
        return result.toString();
    }

    public static GeneratedFile navigationMap(Bitmap source) {
        return navigationMap(source, 70);
    }

    /** Same, starting the JPEG search at `startQuality` (lower = smaller file = faster upload). */
    public static GeneratedFile navigationMap(Bitmap source, int startQuality) {
        Bitmap square = centerCrop(source, 480, 480);
        Bitmap round = Bitmap.createBitmap(480, 480, Bitmap.Config.RGB_565);
        Canvas canvas = new Canvas(round);
        canvas.drawColor(Color.BLACK);
        Path circle = new Path();
        circle.addCircle(240, 240, 240, Path.Direction.CW);
        canvas.clipPath(circle);
        canvas.drawBitmap(square, 0, 0, null);
        byte[] data = jpegUnder(round, io.opennoodoe.app.protocol.ProductCommandPolicy.NAV_MAX_FILE_BYTES, startQuality);
        square.recycle();
        round.recycle();
        if (data.length > io.opennoodoe.app.protocol.ProductCommandPolicy.NAV_MAX_FILE_BYTES) {
            throw new IllegalStateException("map image does not fit in "
                    + io.opennoodoe.app.protocol.ProductCommandPolicy.NAV_MAX_FILE_BYTES + " bytes");
        }
        return new GeneratedFile(data, ".jpg");
    }

    /**
     * Synthetic test card: solid colour, white border and a big label, so a video can tell which protocol field the
     * display draws where. round = 480x480 circle (transparent outside when png). Sizes follow the stock app:
     * maps/summary 480x480, junction 265x265, current road 251x77, next road 265x92.
     */
    public static GeneratedFile labelCard(int width, int height, int background, String text, boolean round,
            boolean png) {
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        canvas.drawColor(png ? Color.TRANSPARENT : Color.BLACK);
        int flags = png ? 0 : android.graphics.Paint.ANTI_ALIAS_FLAG; // PNG: flat colours compress far better
        android.graphics.Paint fill = new android.graphics.Paint(flags);
        fill.setColor(background);
        android.graphics.Paint border = new android.graphics.Paint(flags);
        border.setColor(Color.WHITE);
        border.setStyle(android.graphics.Paint.Style.STROKE);
        border.setStrokeWidth(Math.max(3, Math.min(width, height) / 30f));
        if (round) {
            float r = Math.min(width, height) / 2f;
            canvas.drawCircle(width / 2f, height / 2f, r, fill);
            canvas.drawCircle(width / 2f, height / 2f, r - border.getStrokeWidth(), border);
        } else {
            canvas.drawRect(0, 0, width, height, fill);
            float s = border.getStrokeWidth() / 2f;
            canvas.drawRect(s, s, width - s, height - s, border);
        }
        android.graphics.Paint label = new android.graphics.Paint(flags);
        label.setColor(Color.WHITE);
        label.setFakeBoldText(true);
        label.setTextAlign(android.graphics.Paint.Align.CENTER);
        String[] lines = text.split("\n");
        float size = height / (lines.length + 1.2f);
        float maxWidth = width * (round ? 0.75f : 0.9f);
        for (String line : lines) {
            label.setTextSize(size);
            while (label.measureText(line) > maxWidth && size > 8) {
                size -= 2;
                label.setTextSize(size);
            }
        }
        label.setTextSize(size);
        float lineHeight = size * 1.1f;
        float y = height / 2f - lineHeight * (lines.length - 1) / 2f + size * 0.35f;
        for (String line : lines) {
            canvas.drawText(line, width / 2f, y, label);
            y += lineHeight;
        }
        byte[] data;
        if (png) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                throw new IllegalStateException("PNG compression failed");
            }
            data = output.toByteArray();
        } else {
            Bitmap rgb = bitmap.copy(Bitmap.Config.RGB_565, false);
            data = jpegUnder(rgb, io.opennoodoe.app.protocol.ProductCommandPolicy.NAV_MAX_FILE_BYTES);
            rgb.recycle();
        }
        bitmap.recycle();
        if (data.length > io.opennoodoe.app.protocol.ProductCommandPolicy.NAV_MAX_FILE_BYTES) {
            throw new IllegalStateException("test card does not fit in 40960 bytes: " + text);
        }
        return new GeneratedFile(data, png ? ".png" : ".jpg");
    }

    /** Plain JPEG (no round clip) of a small picture, e.g. the 265x265 junction image of page 1. */
    public static GeneratedFile plainJpeg(Bitmap source) {
        Bitmap rgb = source.copy(Bitmap.Config.RGB_565, false);
        byte[] data = jpegUnder(rgb, io.opennoodoe.app.protocol.ProductCommandPolicy.NAV_MAX_FILE_BYTES, 70);
        rgb.recycle();
        return new GeneratedFile(data, ".jpg");
    }

    /** PNG (keeps transparency) of a small picture; must fit the display's 40,960-byte limit. */
    public static GeneratedFile plainPng(Bitmap source) {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        if (!source.compress(Bitmap.CompressFormat.PNG, 100, output)) throw new IllegalStateException("PNG compression failed");
        byte[] data = output.toByteArray();
        if (data.length > io.opennoodoe.app.protocol.ProductCommandPolicy.NAV_MAX_FILE_BYTES) {
            throw new IllegalStateException("PNG does not fit in 40960 bytes: " + data.length);
        }
        return new GeneratedFile(data, ".png");
    }

    /** JPEG of a small picture at a fixed quality (no search), to compare quality levels on the display. */
    public static GeneratedFile jpegAt(Bitmap source, int quality) {
        Bitmap rgb = source.copy(Bitmap.Config.RGB_565, false);
        byte[] data = jpeg(rgb, quality);
        rgb.recycle();
        return new GeneratedFile(data, ".jpg");
    }

    private static Bitmap centerCrop(Bitmap source, int width, int height) {
        float scale = Math.max(width / (float) source.getWidth(), height / (float) source.getHeight());
        int scaledWidth = Math.round(source.getWidth() * scale);
        int scaledHeight = Math.round(source.getHeight() * scale);
        Bitmap scaled = Bitmap.createScaledBitmap(source, scaledWidth, scaledHeight, true);
        Bitmap result = Bitmap.createBitmap(scaled,
                (scaledWidth - width) / 2, (scaledHeight - height) / 2, width, height);
        Bitmap rgb565 = result.copy(Bitmap.Config.RGB_565, false);
        if (scaled != source && scaled != result) {
            scaled.recycle();
        }
        if (result != source) {
            result.recycle();
        }
        return rgb565;
    }

    private static byte[] jpegUnder(Bitmap bitmap, int maximum) {
        return jpegUnder(bitmap, maximum, 70);
    }

    private static byte[] jpegUnder(Bitmap bitmap, int maximum, int startQuality) {
        for (int quality = startQuality; quality >= 20; quality -= 5) {
            byte[] data = jpeg(bitmap, quality);
            if (data.length <= maximum) {
                return data;
            }
        }
        return jpeg(bitmap, 15);
    }

    private static byte[] jpeg(Bitmap bitmap, int quality) {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output)) {
            throw new IllegalStateException("JPEG compression failed");
        }
        return output.toByteArray();
    }
}
