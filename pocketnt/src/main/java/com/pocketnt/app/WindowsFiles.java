package com.pocketnt.app;

import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.Locale;

/**
 * Files on both sides. Other apps get single files of the Windows drives as content:// addresses, each only by a
 * grant that goes with an intent; what they give to Windows is found on drive D: (the whole Downloads folder, or
 * Download/PocketNT/Shared when the narrower scope is chosen), or copied to the Downloads folder of Windows.
 */
public final class WindowsFiles extends ContentProvider {

    static final String PREF_DRIVE_SCOPE = "drive_d_scope";
    static final String SCOPE_DOWNLOADS = "download";
    static final String SCOPE_SHARED = "shared";

    static File storage() {
        return Environment.getExternalStorageDirectory();
    }

    /** The dedicated shared folder, used when the narrower drive D: scope is chosen. */
    static File shared(Context ctx) {
        return new File(storage(), "Download/PocketNT/Shared");
    }

    /** The directory Windows sees as drive D:, according to the saved scope (Downloads by default). */
    static File driveD(Context ctx) {
        String scope = ctx.getSharedPreferences("app", Context.MODE_PRIVATE).getString(PREF_DRIVE_SCOPE, SCOPE_DOWNLOADS);
        return SCOPE_SHARED.equals(scope) ? shared(ctx) : new File(storage(), Environment.DIRECTORY_DOWNLOADS);
    }

    private static File root(Context ctx) {
        return new File(ctx.getFilesDir(), "rootfs");
    }

    // ---- from Windows ----

    /** What opens or shares a file or a web address; the path is one of Android's. */
    static Intent intent(Context ctx, String verb, String what) throws IOException {
        boolean share = verb.equals("share");
        Intent i = new Intent(share ? Intent.ACTION_SEND : Intent.ACTION_VIEW);
        if (what.startsWith("http://") || what.startsWith("https://")) {
            if (share) i.setType("text/plain").putExtra(Intent.EXTRA_TEXT, what);
            else i.setData(Uri.parse(what));
            return i;
        }
        if (what.startsWith("mailto:")) return new Intent(Intent.ACTION_SENDTO, Uri.parse(what));
        File f = new File(what).getCanonicalFile();
        if (!f.isFile()) throw new IOException(ctx.getString(R.string.pnt_file_folder, f.getName()));
        Uri uri = address(ctx, f);
        String type = typeOf(f.getName());
        if (share) i.setType(type).putExtra(Intent.EXTRA_STREAM, uri).setClipData(
                android.content.ClipData.newRawUri(f.getName(), uri));
        else i.setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        return i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
    }

    private static Uri address(Context ctx, File f) throws IOException {
        for (String drive : new String[] {"c", "d"}) {
            String base = (drive.equals("c") ? root(ctx) : driveD(ctx)).getCanonicalPath() + "/";
            if (!f.getPath().startsWith(base)) continue;
            Uri.Builder b = new Uri.Builder().scheme(ContentResolver.SCHEME_CONTENT).authority(ctx.getPackageName() + ".files").appendPath(drive);
            for (String part : f.getPath().substring(base.length()).split("/")) b.appendPath(part);
            return b.build();
        }
        throw new IOException(ctx.getString(R.string.pnt_file_elsewhere, f));
    }

    private File file(Uri uri) throws FileNotFoundException {
        String path = uri.getPath();
        Context ctx = getContext();
        if (path == null || ctx == null || path.length() < 4) throw new FileNotFoundException(String.valueOf(uri));
        if (path.matches("/clip/clip-?[0-9]+\\.png")) return new File(ctx.getCacheDir(), path.substring(6));
        File base = path.startsWith("/c/") ? root(ctx) : path.startsWith("/d/") ? driveD(ctx) : null;
        if (base == null) throw new FileNotFoundException(path);
        try {
            File f = new File(base, path.substring(3)).getCanonicalFile();
            if (!f.getPath().startsWith(base.getCanonicalPath() + "/")) throw new FileNotFoundException(path);
            return f;
        } catch (IOException e) {
            throw new FileNotFoundException(path);
        }
    }

    static String typeOf(String name) {
        int dot = name.lastIndexOf('.');
        String type = dot < 0 ? null : MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(name.substring(dot + 1).toLowerCase(Locale.ROOT));
        return type != null ? type : "application/octet-stream";
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (uri.getPath() != null && !uri.getPath().matches("/[cd]/.*") && !"r".equals(mode))
            throw new FileNotFoundException("Read only");
        return ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.parseMode(mode));
    }

    @Override
    public String getType(Uri uri) {
        return typeOf(String.valueOf(uri.getLastPathSegment()));
    }

    @Override
    public Cursor query(Uri uri, String[] columns, String selection, String[] args, String order) {
        if (columns == null) columns = new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor c = new MatrixCursor(columns, 1);
        try {
            File f = file(uri);
            MatrixCursor.RowBuilder row = c.newRow();
            for (String column : columns) {
                if (OpenableColumns.DISPLAY_NAME.equals(column)) row.add(f.getName());
                else if (OpenableColumns.SIZE.equals(column)) row.add(f.length());
                else row.add(null);
            }
        } catch (FileNotFoundException ignored) {
        }
        return c;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int delete(Uri uri, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }

    // ---- to Windows ----

    static String nameOf(Context ctx, Uri uri) {
        String name = null;
        if (ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())) {
            try (Cursor c = ctx.getContentResolver().query(uri, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (c != null && c.moveToFirst()) name = c.getString(0);
            } catch (RuntimeException ignored) {
                // some apps' providers do not answer this
            }
        }
        if (name == null) name = uri.getLastPathSegment();
        if (name == null) name = "file";
        // Only the last part, without what Windows does not allow in names.
        name = name.substring(name.lastIndexOf('/') + 1).replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").replaceAll("[. ]+$", "");
        return name.isEmpty() ? "file" : name;
    }

    /**
     * The Windows path of a file another app gave: its own on drive D: if Windows has that, else that of a copy.
     */
    static String bring(Context ctx, Uri uri, boolean driveD) throws IOException {
        File there = driveD ? path(ctx, uri) : null;
        if (there != null) {
            File drive = driveD(ctx).getCanonicalFile();
            return "D:\\" + there.getPath().substring(drive.getPath().length() + 1).replace('/', '\\');
        }
        File dir = new File(root(ctx), "Users/user/Downloads");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("mkdir " + dir);
        File to = WindowsDocuments.free(dir, nameOf(ctx, uri), null);
        try (InputStream in = ctx.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException(ctx.getString(R.string.pnt_file_unreadable));
            Files.copy(in, to.toPath());
        } catch (SecurityException e) {
            throw new IOException(ctx.getString(R.string.pnt_file_unreadable));
        }
        return "C:\\Users\\user\\Downloads\\" + to.getName();
    }

    /** Where a file is on the shared storage, if it is there and may be read. */
    private static File path(Context ctx, Uri uri) {
        String path = null;
        try {
            if (ContentResolver.SCHEME_FILE.equals(uri.getScheme())) {
                path = uri.getPath();
            } else if ("com.android.externalstorage.documents".equals(uri.getAuthority())
                    && DocumentsContract.isDocumentUri(ctx, uri)) {
                String id = DocumentsContract.getDocumentId(uri);
                if (id.startsWith("primary:")) path = storage() + "/" + id.substring(8);
            } else {
                try (Cursor c = ctx.getContentResolver().query(uri, new String[] {MediaStore.MediaColumns.DATA}, null, null, null)) {
                    if (c != null && c.moveToFirst()) path = c.getString(0);
                }
            }
            if (path == null) return null;
            File f = new File(path).getCanonicalFile();
            File drive = driveD(ctx).getCanonicalFile();
            return f.getPath().startsWith(drive.getPath() + "/") && f.isFile() && f.canRead() ? f : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Whether opening it can do no more than show it. Anything else is only opened after a question. */
    static boolean harmless(String name) {
        int dot = name.lastIndexOf('.');
        switch (dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT)) {
            case "txt": case "log": case "ini": case "csv": case "md": case "json": case "xml":
            case "png": case "jpg": case "jpeg": case "gif": case "bmp": case "webp": case "tif": case "tiff": case "ico":
            case "wav": case "mp3": case "mp4": case "zip": case "pdf": case "rtf":
                return true;
            default:
                return false;
        }
    }
}
