package com.pocketnt.app;

import android.hardware.usb.UsbDeviceConnection;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.Process;
import android.util.Log;

import java.io.Closeable;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Serializes USB Mass Storage Bulk-Only Transport (CBW/DATA/CSW) access to a physical USB optical
 * drive (e.g. CD/DVD/BD) using Android's public {@link UsbDeviceConnection#bulkTransfer} API, and
 * serves sector reads over an abstract {@link LocalServerSocket} to all Windows child processes.
 *
 * Wire protocol (little-endian, matching kernel/src/nt/optical_volume.cpp RemoteBlockDevice):
 *   Request (16 bytes):  u32 op (1=INFO, 2=READ_BLOCKS), u32 count, u64 lba
 *   INFO reply (24 B):   i32 status, u32 block_size, u64 block_count, u8 reserved[8]
 *   READ reply (8+N B):  i32 status, u32 bytes, u8 data[bytes]
 */
final class UsbOpticalBridge implements Closeable {
    private static final String TAG = Kernel.TAG;
    private static final int CBW_SIG = 0x43425355;  // "USBC"
    private static final int CSW_SIG = 0x53425355;  // "USBS"
    private static final int REQ_INFO = 1;
    private static final int REQ_READ_BLOCKS = 2;
    private static final int MAX_SECTORS_PER_REQ = 32;  // 64 KiB at 2048 B/sector
    private static final int TRANSFER_TIMEOUT_MS = 15000;

    private final UsbOptical.OpenDrive openDrive;
    private final String socketName;
    private final Object usbLock = new Object();
    private final byte[] cbw = new byte[31];
    private final byte[] csw = new byte[13];
    private final byte[] scratch = new byte[64 * 1024];

    private LocalServerSocket server;
    private Thread acceptThread;
    private volatile boolean running;
    private int nextTag = 1;
    private int blockSize = 2048;
    private long blockCount = 0;
    private boolean mediaReady = false;
    private boolean isOpticalDevice = false;
    private String label = "USB Optical";

    UsbOpticalBridge(UsbOptical.OpenDrive openDrive) {
        this.openDrive = openDrive;
        this.socketName = "pocketnt.usb." + Process.myPid() + "." + System.nanoTime();
    }

    String socketName() {
        return socketName;
    }

    String label() {
        return label;
    }

    boolean running() {
        return running;
    }

    boolean start() throws IOException {
        synchronized (usbLock) {
            probeMediaLocked();
            if (!isOpticalDevice) {
                openDrive.close();
                throw new IOException("Selected USB device is not an optical (CD/DVD/BD) drive");
            }
        }
        server = new LocalServerSocket(socketName);
        running = true;
        acceptThread = new Thread(this::acceptLoop, "pocketnt-usb-optical");
        acceptThread.start();
        Log.i(TAG, "USB optical bridge started on @" + socketName + " (" + label
                + ", blockSize=" + blockSize + ", blockCount=" + blockCount + ", ready=" + mediaReady + ")");
        return mediaReady;
    }

    private void acceptLoop() {
        while (running) {
            try {
                LocalSocket client = server.accept();
                if (!running) {
                    client.close();
                    break;
                }
                new Thread(() -> handleClient(client), "pocketnt-usb-client").start();
            } catch (IOException e) {
                if (running) Log.i(TAG, "USB optical accept ended: " + e.getMessage());
                break;
            }
        }
    }

    private void handleClient(LocalSocket client) {
        try (LocalSocket s = client) {
            // Only accept connections from our own Android UID.
            if (s.getPeerCredentials().getUid() != Process.myUid()) {
                Log.w(TAG, "USB optical bridge rejected unauthorized peer uid=" + s.getPeerCredentials().getUid());
                return;
            }
            DataInputStream in = new DataInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();
            byte[] reqBytes = new byte[16];
            ByteBuffer reqBuf = ByteBuffer.wrap(reqBytes).order(ByteOrder.LITTLE_ENDIAN);
            byte[] infoReply = new byte[24];
            ByteBuffer infoBuf = ByteBuffer.wrap(infoReply).order(ByteOrder.LITTLE_ENDIAN);
            byte[] readReply = new byte[8];
            ByteBuffer readBuf = ByteBuffer.wrap(readReply).order(ByteOrder.LITTLE_ENDIAN);
            byte[] clientData = new byte[scratch.length];

            while (running) {
                try {
                    in.readFully(reqBytes);
                } catch (IOException e) {
                    break;
                }
                reqBuf.position(0);
                int op = reqBuf.getInt();
                int count = reqBuf.getInt();
                long lba = reqBuf.getLong();

                if (op == REQ_INFO) {
                    synchronized (usbLock) {
                        if (!mediaReady) probeMediaLocked();
                        infoBuf.position(0);
                        infoBuf.putInt(mediaReady ? 0 : -1);
                        infoBuf.putInt(blockSize);
                        infoBuf.putLong(blockCount);
                        infoBuf.putLong(0L);
                    }
                    out.write(infoReply);
                    out.flush();
                } else if (op == REQ_READ_BLOCKS) {
                    int maxCount = Math.max(0, Math.min(count, MAX_SECTORS_PER_REQ));
                    int byteCount = maxCount * blockSize;
                    boolean ok = false;
                    if (maxCount > 0 && byteCount <= clientData.length && lba >= 0) {
                        synchronized (usbLock) {
                            ok = mediaReady && read10Locked(lba, maxCount, clientData, byteCount);
                        }
                    }
                    readBuf.position(0);
                    readBuf.putInt(ok ? 0 : -1);
                    readBuf.putInt(ok ? byteCount : 0);
                    out.write(readReply);
                    if (ok && byteCount > 0) out.write(clientData, 0, byteCount);
                    out.flush();
                } else {
                    break;
                }
            }
        } catch (IOException e) {
            if (running) Log.i(TAG, "USB optical client disconnected: " + e.getMessage());
        }
    }

    private void probeMediaLocked() {
        isOpticalDevice = false;
        byte[] inq = new byte[36];
        if (!scsiCommandLocked(new byte[] {0x12, 0, 0, 0, 36, 0}, inq, inq.length, 5000)) {
            mediaReady = false;
            return;
        }
        int deviceType = inq[0] & 0x1F;
        if (deviceType != 5) {
            // Only accept MMC CD/DVD/BD optical drives (peripheral device type 5); never claim USB sticks/HDDs.
            Log.w(TAG, "Refusing non-optical USB mass storage device (INQUIRY type=" + deviceType + ")");
            mediaReady = false;
            return;
        }
        isOpticalDevice = true;
        String vendor = new String(inq, 8, 8, StandardCharsets.US_ASCII).trim();
        String product = new String(inq, 16, 16, StandardCharsets.US_ASCII).trim();
        if (!vendor.isEmpty() || !product.isEmpty()) label = (vendor + " " + product).trim();
        // Optical discs often report UNIT ATTENTION / NOT READY while spinning up.
        boolean ready = false;
        byte[] sense = new byte[18];
        for (int attempt = 0; attempt < 5; attempt++) {
            if (scsiCommandLocked(new byte[] {0x00, 0, 0, 0, 0, 0}, null, 0, 5000)) {
                ready = true;
                break;
            }
            scsiCommandLocked(new byte[] {0x03, 0, 0, 0, 18, 0}, sense, sense.length, 5000);
            try {
                Thread.sleep(250);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        if (!ready) {
            mediaReady = false;
            return;
        }
        byte[] cap = new byte[8];
        if (scsiCommandLocked(new byte[] {0x25, 0, 0, 0, 0, 0, 0, 0, 0, 0}, cap, cap.length, 5000)) {
            ByteBuffer bb = ByteBuffer.wrap(cap).order(ByteOrder.BIG_ENDIAN);
            long lastLba = bb.getInt() & 0xFFFFFFFFL;
            int blkSize = bb.getInt();
            if (blkSize >= 512 && blkSize <= 65536 && (blkSize & (blkSize - 1)) == 0) {
                blockSize = blkSize;
                blockCount = lastLba + 1L;
                mediaReady = true;
                return;
            }
        }
        mediaReady = false;
    }

    private boolean read10Locked(long lba, int count, byte[] out, int totalBytes) {
        if (lba < 0 || lba > 0xFFFFFFFFL || count <= 0 || count > 0xFFFF) return false;
        byte[] cdb = new byte[10];
        cdb[0] = 0x28;  // READ(10)
        cdb[2] = (byte) (lba >>> 24);
        cdb[3] = (byte) (lba >>> 16);
        cdb[4] = (byte) (lba >>> 8);
        cdb[5] = (byte) lba;
        cdb[7] = (byte) (count >>> 8);
        cdb[8] = (byte) count;
        return scsiCommandLocked(cdb, out, totalBytes, TRANSFER_TIMEOUT_MS);
    }

    // USB Mass Storage Bulk-Only Transport error recovery: reset interface and clear halted endpoints
    // so subsequent SCSI commands never read stale data or CSW replies from a failed transfer.
    private void recoverBulkOnlyLocked() {
        UsbDeviceConnection conn = openDrive.connection;
        int ifaceId = openDrive.drive.iface.getId();
        conn.controlTransfer(0x21, 0xFF, 0, ifaceId, null, 0, 2000);
        conn.controlTransfer(0x02, 0x01, 0, openDrive.drive.bulkIn.getAddress(), null, 0, 2000);
        conn.controlTransfer(0x02, 0x01, 0, openDrive.drive.bulkOut.getAddress(), null, 0, 2000);
    }

    private boolean scsiCommandLocked(byte[] cdb, byte[] dataIn, int dataLen, int timeoutMs) {
        UsbDeviceConnection conn = openDrive.connection;
        int tag = nextTag++;
        if (nextTag == 0) nextTag = 1;

        ByteBuffer cbwBuf = ByteBuffer.wrap(cbw).order(ByteOrder.LITTLE_ENDIAN);
        cbwBuf.putInt(CBW_SIG);
        cbwBuf.putInt(tag);
        cbwBuf.putInt(dataLen);
        cbwBuf.put((byte) (dataLen > 0 ? 0x80 : 0x00));
        cbwBuf.put((byte) 0);  // LUN 0
        cbwBuf.put((byte) cdb.length);
        for (int i = 0; i < 16; i++) cbwBuf.put(i < cdb.length ? cdb[i] : 0);

        int sent = conn.bulkTransfer(openDrive.drive.bulkOut, cbw, cbw.length, timeoutMs);
        if (sent != cbw.length) {
            recoverBulkOnlyLocked();
            return false;
        }

        if (dataIn != null && dataLen > 0) {
            int offset = 0;
            while (offset < dataLen) {
                int chunk = Math.min(dataLen - offset, 16384);
                int got = conn.bulkTransfer(openDrive.drive.bulkIn, dataIn, offset, chunk, timeoutMs);
                if (got < 0) {
                    recoverBulkOnlyLocked();
                    return false;
                }
                if (got == 0) break;
                offset += got;
                if (got < chunk) break;
            }
        }

        int cswGot = conn.bulkTransfer(openDrive.drive.bulkIn, csw, csw.length, timeoutMs);
        if (cswGot != csw.length) {
            // Clear halted IN endpoint and retry reading CSW once before full BOT reset.
            conn.controlTransfer(0x02, 0x01, 0, openDrive.drive.bulkIn.getAddress(), null, 0, 2000);
            cswGot = conn.bulkTransfer(openDrive.drive.bulkIn, csw, csw.length, 2000);
            if (cswGot != csw.length) {
                recoverBulkOnlyLocked();
                return false;
            }
        }
        ByteBuffer cswBuf = ByteBuffer.wrap(csw).order(ByteOrder.LITTLE_ENDIAN);
        int sig = cswBuf.getInt();
        int respTag = cswBuf.getInt();
        cswBuf.getInt();  // residue
        int status = cswBuf.get() & 0xFF;
        if (sig != CSW_SIG || respTag != tag) {
            recoverBulkOnlyLocked();
            return false;
        }
        return status == 0;
    }

    @Override
    public void close() {
        running = false;
        try {
            if (server != null) server.close();
        } catch (IOException ignored) {
        }
        synchronized (usbLock) {
            openDrive.close();
        }
    }
}
