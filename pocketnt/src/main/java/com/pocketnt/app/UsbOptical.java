package com.pocketnt.app;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;

import java.io.Closeable;
import java.util.ArrayList;
import java.util.List;

/**
 * Android USB Host helper for discovering external USB optical drives (CD/DVD/BD) without root
 * and opening a raw file descriptor via {@link UsbManager}, similar to termux-usb.
 */
final class UsbOptical {
    static final String ACTION_PERMISSION = "com.pocketnt.app.USB_OPTICAL_PERMISSION";

    // USB Mass Storage subclass codes used by optical/ATAPI/SCSI drives.
    private static final int SUBCLASS_ATAPI_MMC = 0x02;
    private static final int SUBCLASS_SFF_8070I = 0x05;
    private static final int SUBCLASS_SCSI = 0x06;
    private static final int PROTOCOL_BULK_ONLY = 0x50;

    static final class Drive {
        final UsbDevice device;
        final UsbInterface iface;
        final UsbEndpoint bulkIn;
        final UsbEndpoint bulkOut;

        Drive(UsbDevice device, UsbInterface iface, UsbEndpoint bulkIn, UsbEndpoint bulkOut) {
            this.device = device;
            this.iface = iface;
            this.bulkIn = bulkIn;
            this.bulkOut = bulkOut;
        }

        String summary() {
            return String.format("%04x:%04x (%s)", device.getVendorId(), device.getProductId(), device.getProductName());
        }
    }

    static final class OpenDrive implements Closeable {
        final Drive drive;
        final UsbDeviceConnection connection;

        OpenDrive(Drive drive, UsbDeviceConnection connection) {
            this.drive = drive;
            this.connection = connection;
        }

        int fd() {
            return connection.getFileDescriptor();
        }

        @Override
        public void close() {
            try {
                connection.releaseInterface(drive.iface);
            } catch (RuntimeException ignored) {
            }
            connection.close();
        }
    }

    private UsbOptical() {
    }

    private static boolean isOpticalSubclass(int subclass) {
        return subclass == SUBCLASS_ATAPI_MMC || subclass == SUBCLASS_SFF_8070I || subclass == SUBCLASS_SCSI;
    }

    /** Finds connected USB Mass Storage devices exposing a Bulk-Only Transport optical/SCSI interface. */
    static List<Drive> findDrives(Context context) {
        List<Drive> found = new ArrayList<>();
        UsbManager usb = (UsbManager) context.getSystemService(Context.USB_SERVICE);
        if (usb == null) return found;
        for (UsbDevice dev : usb.getDeviceList().values()) {
            for (int i = 0; i < dev.getInterfaceCount(); i++) {
                UsbInterface iface = dev.getInterface(i);
                if (iface.getInterfaceClass() != UsbConstants.USB_CLASS_MASS_STORAGE) continue;
                if (!isOpticalSubclass(iface.getInterfaceSubclass())) continue;
                if (iface.getInterfaceProtocol() != PROTOCOL_BULK_ONLY) continue;
                UsbEndpoint in = null, out = null;
                for (int e = 0; e < iface.getEndpointCount(); e++) {
                    UsbEndpoint ep = iface.getEndpoint(e);
                    if (ep.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK) continue;
                    if (ep.getDirection() == UsbConstants.USB_DIR_IN && in == null) in = ep;
                    if (ep.getDirection() == UsbConstants.USB_DIR_OUT && out == null) out = ep;
                }
                if (in != null && out != null) {
                    found.add(new Drive(dev, iface, in, out));
                    break;
                }
            }
        }
        return found;
    }

    static boolean hasPermission(Context context, Drive drive) {
        UsbManager usb = (UsbManager) context.getSystemService(Context.USB_SERVICE);
        return usb != null && usb.hasPermission(drive.device);
    }

    static void requestPermission(Context context, Drive drive) {
        UsbManager usb = (UsbManager) context.getSystemService(Context.USB_SERVICE);
        if (usb == null) return;
        Intent intent = new Intent(ACTION_PERMISSION).setPackage(context.getPackageName());
        PendingIntent pi = PendingIntent.getBroadcast(context, drive.device.getDeviceId(), intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
        usb.requestPermission(drive.device, pi);
    }

    /** Opens a permitted drive and claims its Bulk-Only Transport interface. Caller must close the result. */
    static OpenDrive open(Context context, Drive drive) {
        UsbManager usb = (UsbManager) context.getSystemService(Context.USB_SERVICE);
        if (usb == null || !usb.hasPermission(drive.device)) return null;
        UsbDeviceConnection conn = usb.openDevice(drive.device);
        if (conn == null) return null;
        if (!conn.claimInterface(drive.iface, true)) {
            conn.close();
            return null;
        }
        return new OpenDrive(drive, conn);
    }
}
