package com.pocketnt.app;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.system.ErrnoException;
import android.system.Os;
import android.util.Log;
import android.view.MotionEvent;

import java.io.ByteArrayOutputStream;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The app's end of the session host's socket (kernel/src/win32k/host.cpp describes the
 * protocol): the frame is shared memory the host composes into, told apart by dirty
 * rectangles; input, clipboard text and programs to start go back as lines.
 */
final class Link {
    /** What the host says; all of it on the link's thread. */
    interface Listener {
        /** A part of the frame changed, or the frame is new. */
        default void onFrame(Bitmap frame) { }

        /** Where the caret is, and the window it is in; empty when there is none. */
        default void onCaret(Rect caret, Rect window) { }

        /** Whether a finger that moves drags what is at this place, or scrolls. */
        default void onTouchKind(boolean drags, int x, int y) { }

        /** The pointer's shape, one of Windows' IDC_ numbers. */
        default void onPointerShape(int shape) { }

        /** Where the pointer is now, in Windows pixels; buttons: 1 left, 2 right, 4 middle. */
        default void onCursor(int x, int y, int buttons) { }

        /** Where a mouse can go, in Windows pixels: a program may keep it in. */
        default void onCursorClip(Rect clip) { }

        /** A game turns its view with the mouse, or no longer does. */
        default void onPointerHeld(boolean held) { }

        /** A view's window was closed, or minimized. */
        default void onWindowGone() { }

        default void onWindowMinimized() { }

        // For the desktop's link only.

        /** The keyboard selected by Windows, or the only keyboard available for Ctrl+Shift. */
        default void onKeyboardLayout(int klid, boolean only) { }

        /** A program lets a game controller shake: its number, the heavy motor and the light one, 0 to 255. */
        default void onRumble(int pad, int strong, int weak) { }

        default void onImage(String line) { }

        default void onClipboard(String text) { }

        /** A window is new, or has another title or state. */
        default void onWindow(long hwnd, boolean minimized, String program, String title) { }

        default void onWindowEnded(long hwnd) { }

        /** This window is in front now, 0 if none is; it may be one that has a view. */
        default void onFront(long hwnd, boolean hasView) { }

        default void onIcon(long hwnd, Bitmap icon) { }

        /** The shell is there: Start and the taskbar. */
        default void onShell() { }

        /** A program records sound. */
        default void onRecording() { }

        /** A program needs the screen to stay on, as for a video, or no more. */
        default void onStayAwake(boolean on) { }

        /** The user wants the app's menu, or a file, or a web address, opened or shared by an app. */
        default void onHandOver(String verb, String what) { }

        /** Windows was shut down, or is to start again. */
        default void onEnded(boolean restart) { }

        /** The session closed the connection without saying so. */
        default void onLost() { }
    }

    private final String name;
    private final Listener listener;
    private final long window;  // the one it shows alone, 0: the desktop
    private int dpi;  // desktop only, zero to keep the current DPI
    private int width, height;  // of the display, 0 while nobody sees it
    // Lines go out in order on one thread, so a drag never overtakes the tap before it.
    private final ExecutorService out = Executors.newSingleThreadExecutor();
    private volatile boolean open = true;
    private volatile boolean ended;
    private volatile LocalSocket socket;
    private final Object connected = new Object();

    private ByteBuffer raw;
    private IntBuffer shared;
    private boolean rgba;
    private int frameW, frameH;
    private volatile Bitmap frame;
    private final Bitmap[] ring = new Bitmap[3];
    private final Rect[] stale = {new Rect(), new Rect(), new Rect()};
    private int ringAt;
    private int stride;
    private int[] row = new int[0];
    private byte[] patchBytes = new byte[0];
    private ByteBuffer patchBuf;
    private Bitmap patch;
    private volatile int ahbFd = -1;
    private DirectFrame.Swapchain directSwap;
    private volatile Bitmap directFrame;
    private volatile Rect directRect;
    private volatile int directLeft, directRight;  // what its edges fill beside a window that is maximized

    Link(String name, long window, int width, int height, Listener listener) {
        this.name = name;
        this.window = window;
        this.width = width;
        this.height = height;
        this.listener = listener;
        new Thread(this::run, "pocketnt-link").start();
    }

    /** The display has another size now; 0, 0 when nobody sees it. */
    void size(int w, int h) {
        size(w, h, 0);
    }

    void size(int w, int h, int nextDpi) {
        synchronized (this) {
            if (w == width && h == height && dpi == nextDpi) return;
            dpi = nextDpi;
            width = w;
            height = h;
        }
        send(hello());
    }

    private synchronized String hello() {
        return (window == 0 ? "z " : "v " + window + " ") + width + " " + height + (dpi > 0 ? " " + dpi : "");
    }

    // Only the desktop link may stop the private process group of its
    // own child. Never signal a group inherited from the Android app.
    boolean signalGroup(boolean stop) {
        LocalSocket s = socket;
        if (window != 0 || s == null || !open) return false;
        try {
            android.net.Credentials host = s.getPeerCredentials();
            int pid = host.getPid();
            if (pid <= 1 || host.getUid() != android.os.Process.myUid()) return false;
            try (java.io.BufferedReader in = new java.io.BufferedReader(new java.io.FileReader("/proc/" + pid + "/stat"))) {
                String stat = in.readLine();
                if (stat == null) return false;
                String[] fields = stat.substring(stat.lastIndexOf(')') + 2).split(" ", 4);
                if (fields.length < 4 || Integer.parseInt(fields[1]) != android.os.Process.myPid()
                        || Integer.parseInt(fields[2]) != pid) return false;
            }
            Os.kill(-pid, stop ? android.system.OsConstants.SIGSTOP : android.system.OsConstants.SIGCONT);
            return true;
        } catch (IOException | ErrnoException | RuntimeException e) {
            Log.w(Kernel.TAG, "session group", e);
            return false;
        }
    }

    /** Windows was shut down, and said so. */
    boolean ended() {
        return ended;
    }

    /** What the display shows, null before there is anything. */
    Bitmap frame() {
        return frame;
    }

    /** Draws that frame where it is on the desktop, of which one pixel is sx by sy large and begins at x, y. */
    void drawDirect(Canvas canvas, float x, float y, float sx, float sy, Paint paint) {
        Bitmap b = directFrame;
        Rect r = directRect;
        if (b == null || r == null || r.isEmpty()) return;
        float left = x + r.left * sx, top = y + r.top * sy, right = x + r.right * sx, bottom = y + r.bottom * sy;
        int w = b.getWidth(), h = b.getHeight();
        if (directLeft > 0) canvas.drawBitmap(b, new Rect(0, 0, 1, h), new RectF(left - directLeft * sx, top, left, bottom), paint);
        if (directRight > 0) canvas.drawBitmap(b, new Rect(w - 1, 0, w, h), new RectF(right, top, right + directRight * sx, bottom), paint);
        canvas.drawBitmap(b, null, new RectF(left, top, right, bottom), paint);
    }

    private void closeDirect() {
        directFrame = null;
        directRect = null;
        DirectFrame.Swapchain old = directSwap;
        directSwap = null;
        if (old != null) old.close();
        int fd = ahbFd;
        ahbFd = -1;
        if (fd >= 0) DirectFrame.close(fd);
    }

    void close() {
        open = false;
        LocalSocket s = socket;
        try {
            if (s != null) s.close();
        } catch (IOException ignored) {
        }
        synchronized (connected) {
            connected.notifyAll();
        }
        out.shutdownNow();
    }

    private void run() {
        while (open) {
            LocalSocket s = new LocalSocket(LocalSocket.SOCKET_STREAM);
            try {
                s.connect(new LocalSocketAddress(name, LocalSocketAddress.Namespace.ABSTRACT));
                s.getOutputStream().write(("F 1\n" + hello() + "\ng\n").getBytes(StandardCharsets.UTF_8));
                if (DirectFrame.available()) ahbFd = DirectFrame.connect(name, window);
                synchronized (connected) {
                    socket = s;
                    connected.notifyAll();
                }
                read(s);
            } catch (IOException | RuntimeException e) {
                if (socket != null) Log.i(Kernel.TAG, "link: " + e);
            }
            closeDirect();
            boolean lost = socket != null && open && !ended;
            socket = null;
            if (lost) listener.onLost();
            try {
                s.close();
                Thread.sleep(50);  // the host is still starting, or has just ended
            } catch (IOException | InterruptedException ignored) {
            }
        }
    }

    private void read(LocalSocket s) throws IOException {
        InputStream in = s.getInputStream();
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        FileDescriptor fd = null;
        for (int n; open && (n = in.read(buf)) > 0; ) {
            FileDescriptor[] got = s.getAncillaryFileDescriptors();
            if (got != null && got.length > 0) fd = got[0];
            for (int i = 0; i < n; i++) {
                if (buf[i] != '\n') {
                    line.write(buf[i]);
                    continue;
                }
                String text = line.toString(StandardCharsets.UTF_8.name());
                line.reset();
                if (text.startsWith("f ")) {
                    map(text, fd);
                    fd = null;
                } else {
                    take(text);
                }
            }
        }
    }

    private static int[] numbers(String line) {
        String[] f = line.substring(2).split(" ");
        int[] v = new int[f.length];
        for (int i = 0; i < f.length; i++) v[i] = Integer.parseInt(f[i]);
        return v;
    }

    private void map(String line, FileDescriptor fd) throws IOException {
        if (fd == null) throw new IOException("no frame descriptor");
        int[] v = numbers(line);  // width, height, bytes a row, where the pixels start[, 1 if RGBA]
        try (FileInputStream f = new FileInputStream(fd)) {
            Buffer all = f.getChannel().map(FileChannel.MapMode.READ_ONLY, 0, v[3] + (long) v[2] * v[1]);
            all.position(v[3]);
            raw = ((ByteBuffer) all).slice().order(ByteOrder.LITTLE_ENDIAN);
            shared = raw.asIntBuffer();
        } finally {
            try {
                Os.close(fd);
            } catch (ErrnoException ignored) {
            }
        }
        frameW = v[0];
        frameH = v[1];
        stride = v[2] / 4;
        rgba = v.length >= 5 && v[4] != 0;
        // What is in the memory can be of another size still. All of it is drawn next, and shown then.
        for (int i = 0; i < ring.length; i++) {
            ring[i] = blank(frameW, frameH);
            stale[i].setEmpty();
        }
        ringAt = 0;
        frame = ring[0];
    }

    private static Bitmap blank(int w, int h) {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        b.setHasAlpha(false);
        return b;
    }

    private void take(String line) {
        if (line.equals("e")) listener.onWindowGone();
        if (line.equals("m")) listener.onWindowMinimized();
        if (line.length() < 2) return;
        switch (line.charAt(0)) {
            case 'L': {
                int[] v = numbers(line);
                listener.onKeyboardLayout(v[0], v[1] != 0);
                break;
            }
            case 'd': {
                int[] v = numbers(line);
                copy(v[0], v[1], v[2], v[3]);
                break;
            }
            case 'H': {
                int[] v = numbers(line);
                if (v.length >= 4 && ahbFd >= 0) {
                    DirectFrame.Swapchain sw = DirectFrame.receive(ahbFd, v[0], v[3]);
                    if (sw != null) {
                        DirectFrame.Swapchain prev = directSwap;
                        directFrame = null;
                        directRect = null;
                        directSwap = sw;
                        if (prev != null) prev.close();
                    }
                }
                break;
            }
            case 'D': {
                int[] v = numbers(line);
                if (v.length < 6 || v[0] == 0) {
                    directFrame = null;
                    directRect = null;
                    if (frame != null) listener.onFrame(frame);
                } else if (directSwap != null && directSwap.id == v[0] && v[1] >= 0 && v[1] < directSwap.bitmaps.length) {
                    directFrame = directSwap.bitmaps[v[1]];
                    directRect = new Rect(v[2], v[3], v[2] + v[4], v[3] + v[5]);
                    directLeft = v.length > 7 ? v[6] : 0;
                    directRight = v.length > 7 ? v[7] : 0;
                    if (frame != null) listener.onFrame(frame);
                }
                break;
            }
            case 'i': {
                int[] v = numbers(line);
                listener.onCaret(new Rect(v[0], v[1], v[0] + v[2], v[1] + v[3]),
                        new Rect(v[4], v[5], v[4] + v[6], v[5] + v[7]));
                break;
            }
            case 'g': {
                int[] v = numbers(line);
                listener.onTouchKind(v[0] == 2, v[1], v[2]);
                break;
            }
            case 'j': {
                int[] v = numbers(line);
                listener.onRumble(v[0], v[1], v[2]);
                break;
            }
            case 'q':
                listener.onPointerShape(numbers(line)[0]);
                break;
            case 'c': {
                int[] v = numbers(line);
                listener.onCursor(v[0], v[1], v[2]);
                break;
            }
            case 'm':
                listener.onPointerHeld(numbers(line)[0] != 0);
                break;
            case 'k': {
                int[] v = numbers(line);
                listener.onCursorClip(new Rect(v[0], v[1], v[2], v[3]));
                break;
            }
            case 'l': {
                String[] f = line.split("\t", 3);
                int[] v = numbers(f[0]);
                listener.onWindow(v[0], v[1] != 0, f[1], f[2]);
                break;
            }
            case '-':
                listener.onWindowEnded(numbers(line)[0]);
                break;
            case 'w':
            case 'u':
                listener.onFront(numbers(line)[0], line.charAt(0) == 'u');
                break;
            case 'o': {
                String[] f = line.split(" ");
                int size = Integer.parseInt(f[2]);
                int[] px = new int[size * size];
                for (int i = 0; i < px.length; i++) px[i] = Integer.parseUnsignedInt(f[3].substring(i * 8, i * 8 + 8), 16);
                listener.onIcon(Long.parseLong(f[1]), Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888));
                break;
            }
            case 'a':
                listener.onRecording();
                break;
            case 'y':
                listener.onStayAwake(numbers(line)[0] != 0);
                break;
            case 'h':
                listener.onShell();
                break;
            case 's': {
                int space = line.indexOf(' ', 2);
                if (space > 0) listener.onHandOver(line.substring(2, space), line.substring(space + 1));
                break;
            }
            case 'x':
                ended = true;
                listener.onEnded(numbers(line)[0] != 0);
                break;
            case 'I':
                listener.onImage(line);
                break;
            case 'p':
                listener.onClipboard(unescape(line.substring(2)));
                break;
            default:
        }
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final List<Bitmap> DRAWN = new ArrayList<>();  // what Android has not taken the pixels of yet

    /**
     * Draws a frame in a view's onDraw. Android takes the pixels only after onDraw, before the main thread does anything
     * else: they stay as they are until then, or half of the next frame would be seen.
     */
    static void draw(Canvas canvas, Bitmap frame, RectF to, Paint paint) {
        synchronized (DRAWN) {
            DRAWN.add(frame);
        }
        Message taken = Message.obtain(MAIN, () -> {
            synchronized (DRAWN) {
                DRAWN.remove(frame);
                DRAWN.notifyAll();
            }
        });
        taken.setAsynchronous(true);  // the next frame does not hold it up
        MAIN.sendMessage(taken);
        canvas.drawBitmap(frame, null, to, paint);
    }

    /** Copies a part of the shared frame into a free bitmap of the triple-buffered ring, and shows it. */
    private void copy(int x, int y, int w, int h) {
        if (raw == null || frame == null || w <= 0 || h <= 0) return;
        final boolean fullRgba = rgba && stride == frameW
                && ((x == 0 && y == 0 && w == frameW && h == frameH) || (long) w * h * 2 >= (long) frameW * frameH);
        Rect changed = fullRgba ? new Rect(0, 0, frameW, frameH) : new Rect(x, y, x + w, y + h);
        if (!fullRgba) {
            if (rgba) {
                int rowBytes = w * 4, needed = rowBytes * h;
                if (patchBytes.length < needed) {
                    patchBytes = new byte[needed];
                    patchBuf = ByteBuffer.wrap(patchBytes);
                }
                int strideBytes = stride * 4;
                for (int j = 0; j < h; j++) {
                    ((Buffer) raw).position((y + j) * strideBytes + x * 4);
                    raw.get(patchBytes, j * rowBytes, rowBytes);
                }
            } else {
                int needed = w * h;
                if (row.length < needed) row = new int[needed];
                for (int j = 0; j < h; j++) {
                    ((Buffer) shared).position((y + j) * stride + x);
                    shared.get(row, j * w, w);
                }
            }
            send("g");  // the host waits for it before it draws the next picture into the same memory
        }
        int nextIdx;
        synchronized (DRAWN) {
            int first = (ringAt + 1) % ring.length;
            int second = (ringAt + 2) % ring.length;
            nextIdx = DRAWN.contains(ring[first]) && !DRAWN.contains(ring[second]) ? second : first;
            try {
                while (DRAWN.contains(ring[nextIdx])) DRAWN.wait();
            } catch (InterruptedException e) {
                if (fullRgba) send("g");
                return;
            }
            Bitmap target = ring[nextIdx];
            if (fullRgba) {
                ((Buffer) raw).clear();
                ((Buffer) raw).limit(frameW * frameH * 4);
                target.copyPixelsFromBuffer(raw);
                ((Buffer) raw).clear();
                send("g");
            } else {
                Rect missing = stale[nextIdx];
                if (!missing.isEmpty() && !changed.contains(missing)) {
                    Canvas rest = new Canvas(target);
                    rest.clipRect(missing);
                    rest.clipOutRect(changed);
                    rest.drawBitmap(frame, 0, 0, null);
                }
                if (rgba) {
                    int needed = w * h * 4;
                    if (patch == null || patch.getAllocationByteCount() < needed) {
                        patch = blank(w, h);
                    } else if (patch.getWidth() != w || patch.getHeight() != h) {
                        patch.reconfigure(w, h, Bitmap.Config.ARGB_8888);
                        patch.setHasAlpha(false);
                    }
                    ((Buffer) patchBuf).position(0);
                    ((Buffer) patchBuf).limit(needed);
                    patch.copyPixelsFromBuffer(patchBuf);
                    new Canvas(target).drawBitmap(patch, x, y, null);
                } else {
                    target.setPixels(row, 0, w, x, y, w, h);
                }
            }
            stale[nextIdx].setEmpty();
            for (int i = 0; i < ring.length; i++) {
                if (i != nextIdx) stale[i].union(changed);
            }
            ringAt = nextIdx;
            frame = target;
        }
        listener.onFrame(frame);
    }

    private int buttonsTold;

    /** For reports of clicks that come more than once (#625): each change of the buttons, and the event of Android that brought it. */
    private void noteButtons(int buttons, String from) {
        if (buttons == buttonsTold) return;
        buttonsTold = buttons;
        Log.i(Kernel.TAG, "mouse buttons " + buttons + " from " + from);
    }

    static String nameOf(MotionEvent e) {
        return "device " + e.getDeviceId() + ", source " + Integer.toHexString(e.getSource()) + ", action " + e.getActionMasked() + ", tool "
                + e.getToolType(0);
    }

    /** What brings the next button: an event of Android, or the mouse on the screen. */
    String cause = "the screen";

    void pointer(int x, int y, int buttons) {
        noteButtons(buttons, cause);
        send("m " + x + " " + y + " " + buttons);
    }

    /** A mouse that says how far it went, which is more than the pointer does at the edge of the screen. */
    void pointer(int x, int y, int buttons, int dx, int dy) {
        noteButtons(buttons, cause);
        send("m " + x + " " + y + " " + buttons + " " + dx + " " + dy);
    }

    void click(int x, int y, int button) {
        pointer(x, y, 0);
        pointer(x, y, button);
        pointer(x, y, 0);
    }

    void wheel(int delta) {
        send("w " + delta);
    }

    /** The wheel sideways; positive is to the right. */
    void wheelSideways(int delta) {
        send("h " + delta);
    }

    /** The user is here now. */
    void focus() {
        send("f");
    }

    void askForIcon(long hwnd) {
        send("o " + hwnd);
    }

    void closeWindow(long hwnd) {
        send("x " + hwnd);
    }

    void key(int vk, boolean down) {
        send("k " + vk + " " + (down ? 1 : 0));
    }

    /** A key of a keyboard, and what it types there: Windows may have another layout. */
    void key(int vk, boolean down, int types) {
        send("k " + vk + " " + (down ? 1 : 0) + (types != 0 ? " " + types : ""));
    }

    void press(int vk) {
        key(vk, true);
        key(vk, false);
    }

    void text(String s) {
        send("t " + s.replace("\n", ""));
    }

    /** The phone has another network now, or a VPN has come or gone. */
    void networkChanged(long network) {
        send("N " + network);
    }

    void battery(int state) {
        send("B " + state);
    }

    /** What a game controller has pressed, see Gamepads. */
    void gamepad(String line) {
        send(line);
    }

    void image(String line) {
        send(line);
    }

    void clipboard(String s) {
        send("p " + s.replace("\\", "\\\\").replace("\r", "").replace("\n", "\\n"));
    }

    /** Starts another program on the same desktop. */
    void start(String program) {
        send("r\t" + program);
    }

    private static String unescape(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) c = s.charAt(++i) == 'n' ? '\n' : s.charAt(i);
            b.append(c);
        }
        return b.toString();
    }

    private void send(String line) {
        if (!open) return;
        out.execute(() -> {
            try {
                synchronized (connected) {
                    while (open && socket == null) connected.wait();
                }
                LocalSocket s = socket;
                if (s == null) return;
                OutputStream o = s.getOutputStream();
                o.write((line + "\n").getBytes(StandardCharsets.UTF_8));
            } catch (IOException e) {
                Log.i(Kernel.TAG, "link: " + e);
            } catch (InterruptedException ignored) {
            }
        });
    }

    static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] b = new byte[4096];
        int r;
        while ((r = in.read(b)) > 0) out.write(b, 0, r);
        return out.toString(StandardCharsets.UTF_8.name());
    }
}
