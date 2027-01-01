package com.pocketnt.app;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import android.os.ProxyFileDescriptorCallback;
import android.os.storage.StorageManager;
import android.system.ErrnoException;
import android.system.OsConstants;
import android.util.Log;

import java.io.Closeable;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BooleanSupplier;

/** An image on Microsoft's server as if it were a file here: only what is read of it is downloaded. */
final class RemoteImage implements Closeable {
    private static final int PIECE = 1 << 20, KEPT = 64, AHEAD = 6;

    final ParcelFileDescriptor file;
    volatile boolean gone;  // the server does not have it any more
    volatile boolean lost;  // the connection did not come back

    /** So many tries, with some seconds in between, for each piece. */
    private static final int TRIES = 300;

    private final WindowsImage image;
    private final BooleanSupplier wanted;
    private final Runnable broken;
    private final HandlerThread thread = new HandlerThread("pocketnt-image");
    private final ExecutorService loaders = Executors.newFixedThreadPool(AHEAD);
    // Used by one thread alone, that of the callback.
    private final Map<Long, Future<byte[]>> pieces = new LinkedHashMap<Long, Future<byte[]>>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Long, Future<byte[]>> e) {
            return size() > KEPT;
        }
    };

    /** `broken` hears that nothing comes at the moment, maybe more than once. */
    RemoteImage(Context ctx, WindowsImage image, BooleanSupplier wanted, Runnable broken) throws IOException {
        this.image = image;
        this.wanted = wanted;
        this.broken = broken;
        thread.start();
        try {
            file = ctx.getSystemService(StorageManager.class).openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY,
                    new ProxyFileDescriptorCallback() {
                        @Override public long onGetSize() {
                            return image.size;
                        }
                        @Override public int onRead(long at, int size, byte[] to) throws ErrnoException {
                            return read(at, size, to);
                        }
                        @Override public void onRelease() { }
                    }, new Handler(thread.getLooper()));
        } catch (IOException | RuntimeException e) {
            stop();
            throw e;
        }
    }

    private int read(long at, int size, byte[] to) throws ErrnoException {
        int done = 0;
        size = (int) Math.min(size, image.size - at);
        while (done < size) {
            long n = (at + done) / PIECE;
            int from = (int) ((at + done) % PIECE);
            byte[] b = piece(n);
            int some = Math.min(size - done, b.length - from);
            System.arraycopy(b, from, to, done, some);
            done += some;
        }
        return done;
    }

    private Future<byte[]> ask(long n) {
        Future<byte[]> f = pieces.get(n);
        if (f == null) pieces.put(n, f = loaders.submit(() -> load(n)));
        return f;
    }

    private byte[] piece(long n) throws ErrnoException {
        Future<byte[]> f = ask(n);
        for (long k = n + 1; k < n + AHEAD && k * PIECE < image.size; k++) ask(k);
        try {
            return f.get();
        } catch (ExecutionException | InterruptedException | RuntimeException e) {
            pieces.remove(n);
            throw new ErrnoException("read", OsConstants.EIO);
        }
    }

    private byte[] load(long n) throws IOException, InterruptedException {
        long at = n * PIECE;
        for (int tries = 0; ; tries++) {
            if (!wanted.getAsBoolean()) throw new InterruptedException();
            try {
                return image.piece(at, (int) Math.min(PIECE, image.size - at));
            } catch (WindowsImage.Gone e) {
                gone = true;
                throw e;
            } catch (IOException e) {
                Log.i(Kernel.TAG, "image: " + e);
                if (tries == 3) broken.run();
                if (tries == TRIES) {
                    lost = true;
                    throw e;
                }
                Thread.sleep(3000);
            }
        }
    }

    private void stop() {
        loaders.shutdownNow();
        thread.quitSafely();
    }

    @Override
    public void close() throws IOException {
        file.close();
        stop();
    }
}
