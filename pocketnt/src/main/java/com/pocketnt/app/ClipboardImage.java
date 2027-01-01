package com.pocketnt.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.net.Uri;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** A bounded, opaque CF_DIB on the session's line protocol. Never decode on the UI thread. */
final class ClipboardImage {
    private static final int MAX = 12 * 1024 * 1024;  // three million pixels, as in kernel/src/win32k/clipboard.cpp
    private static final String HEX = "0123456789abcdef";

    static String pack(int w, int h, int[] pixels) {
        ByteBuffer b = ByteBuffer.allocate(40 + w * h * 4).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(40).putInt(w).putInt(h).putShort((short) 1).putShort((short) 32);
        b.position(40);
        for (int y = h - 1; y >= 0; y--)
            for (int x = 0; x < w; x++) b.putInt(pixels[y * w + x] & 0xffffff);
        StringBuilder s = new StringBuilder(2 + b.capacity() * 2).append("I ");
        for (byte v : b.array()) s.append(HEX.charAt((v & 255) >> 4)).append(HEX.charAt(v & 15));
        return s.toString();
    }

    static int[] unpack(String line, int[] size) throws IOException {
        if (!line.startsWith("I ") || line.length() < 82 || line.length() > 82 + MAX * 2 || line.length() % 2 != 0)
            throw new IOException("Invalid DIB length");
        byte[] data = new byte[(line.length() - 2) / 2];
        for (int i = 0; i < data.length; i++) {
            int hi = HEX.indexOf(line.charAt(2 + i * 2)), lo = HEX.indexOf(line.charAt(3 + i * 2));
            if (hi < 0 || lo < 0) throw new IOException("Invalid DIB encoding");
            data[i] = (byte) (hi * 16 + lo);
        }
        ByteBuffer b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        int w = b.getInt(4), signed = b.getInt(8), h = Math.abs(signed), bits = b.getShort(14);
        if (b.getInt(0) != 40 || b.getShort(12) != 1 || b.getInt(16) != 0 || (bits != 24 && bits != 32)
                || w <= 0 || h <= 0 || w > 4096 || h > 4096) throw new IOException("Unsupported DIB");
        int stride = (w * (bits / 8) + 3) & ~3;
        if (data.length != 40 + stride * h) throw new IOException("Truncated DIB");
        size[0] = w;
        size[1] = h;
        int[] pixels = new int[w * h];
        for (int y = 0; y < h; y++) {
            int row = 40 + (signed < 0 ? y : h - y - 1) * stride;
            for (int x = 0; x < w; x++) {
                int i = row + x * (bits / 8);
                pixels[y * w + x] = 0xff000000 | (data[i] & 255) | ((data[i + 1] & 255) << 8) | ((data[i + 2] & 255) << 16);
            }
        }
        return pixels;
    }

    static String read(Context ctx, Uri uri) throws IOException {
        ImageDecoder.Source src = ImageDecoder.createSource(ctx.getContentResolver(), uri);
        Bitmap bitmap = ImageDecoder.decodeBitmap(src, (decoder, info, source) -> {
            int w = info.getSize().getWidth(), h = info.getSize().getHeight();
            double fit = Math.min(Math.sqrt(MAX / 4.0 / ((double) w * h)), Math.min(4096.0 / w, 4096.0 / h));
            if (fit < 1) decoder.setTargetSize(Math.max(1, (int) (w * fit)), Math.max(1, (int) (h * fit)));
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
        });
        int w = bitmap.getWidth(), h = bitmap.getHeight();
        int[] pixels = new int[w * h];
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h);
        bitmap.recycle();
        return pack(w, h, pixels);
    }

    static Uri write(Context ctx, String line) throws IOException {
        int[] size = new int[2];
        int[] pixels = unpack(line, size);
        File[] old = ctx.getCacheDir().listFiles((dir, name) -> name.matches("clip-?[0-9]+\\.png"));
        if (old != null && old.length >= 4) {
            java.util.Arrays.sort(old, java.util.Comparator.comparingLong(File::lastModified));
            for (int i = 0; i <= old.length - 4; i++) old[i].delete();
        }
        File file = File.createTempFile("clip", ".png", ctx.getCacheDir());
        try (FileOutputStream out = new FileOutputStream(file)) {
            Bitmap b = Bitmap.createBitmap(pixels, size[0], size[1], Bitmap.Config.ARGB_8888);
            if (!b.compress(Bitmap.CompressFormat.PNG, 100, out)) throw new IOException("Cannot encode PNG");
            b.recycle();
        } catch (IOException e) {
            file.delete();
            throw e;
        }
        return new Uri.Builder().scheme("content").authority(ctx.getPackageName() + ".files")
                .appendPath("clip").appendPath(file.getName()).build();
    }
}
