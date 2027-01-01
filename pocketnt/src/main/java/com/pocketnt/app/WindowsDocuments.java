package com.pocketnt.app;

import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;
import android.system.ErrnoException;
import android.system.Os;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.Locale;

/**
 * Drive C: in Android's file manager, and wherever apps let the user choose a file. The user's own folders are a place of
 * their own there, beside the whole drive. What is in C:\Windows can be read, but not changed: one slip would break Windows.
 * A document is known by its path on the drive, "/" for the drive itself: Android cannot ask for one without a name.
 */
public final class WindowsDocuments extends DocumentsProvider {
    private static final String HOME = "Users/user", ALL = "/";
    private static final String[] ROOT = {Root.COLUMN_ROOT_ID, Root.COLUMN_TITLE, Root.COLUMN_SUMMARY, Root.COLUMN_ICON, Root.COLUMN_FLAGS,
            Root.COLUMN_DOCUMENT_ID, Root.COLUMN_AVAILABLE_BYTES};
    private static final String[] DOCUMENT = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_FLAGS, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED};

    /** Windows was installed or removed: file managers ask again for the places there are. */
    static void changed(Context ctx) {
        ctx.getContentResolver().notifyChange(DocumentsContract.buildRootsUri(authority(ctx)), null);
    }

    private static String authority(Context ctx) {
        return ctx.getPackageName() + ".documents";
    }

    private Context context() {
        Context ctx = getContext();
        if (ctx == null) throw new IllegalStateException();
        return ctx;
    }

    private File drive() {
        return new File(context().getFilesDir(), "rootfs");
    }

    private boolean installed() {
        return new File(drive(), "Windows/System32/ntdll.dll").isFile();
    }

    /** The file of a document. Nothing outside of the drive has one, nor what is reached through a link. */
    private File file(String id) throws FileNotFoundException {
        File drive = drive(), f = id.equals(ALL) ? drive : new File(drive, id);
        for (String part : id.split("/")) if (part.equals("..") || part.equals(".")) throw new FileNotFoundException(id);
        for (File k = f; !k.equals(drive); k = k.getParentFile())
            if (k == null || Files.isSymbolicLink(k.toPath())) throw new FileNotFoundException(id);
        if (!f.exists() || !id(f).equals(id)) throw new FileNotFoundException(id);  // also written in another way
        return f;
    }

    private String id(File f) {
        String base = drive().getPath();
        return f.getPath().equals(base) ? ALL : f.getPath().substring(base.length() + 1);
    }

    private static boolean ofWindows(String id) {
        String s = id.toLowerCase(Locale.ROOT);
        return s.equals("windows") || s.startsWith("windows/");
    }

    private File changeable(String id) throws FileNotFoundException {
        if (ofWindows(id)) throw new FileNotFoundException("Read only: " + id);
        return file(id);
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor queryRoots(String[] columns) {
        MatrixCursor c = new MatrixCursor(columns != null ? columns : ROOT);
        if (!installed()) return c;
        String name = context().getString(R.string.pnt_app_name);
        for (String id : new String[] {HOME, ALL}) {
            if (!new File(drive(), id).isDirectory()) continue;
            c.newRow().add(Root.COLUMN_ROOT_ID, id.equals(ALL) ? "c" : "home")
                    .add(Root.COLUMN_DOCUMENT_ID, id)
                    .add(Root.COLUMN_TITLE, name)
                    .add(Root.COLUMN_SUMMARY, id.equals(ALL) ? "C:\\" : "C:\\" + id.replace('/', '\\'))
                    .add(Root.COLUMN_ICON, R.drawable.pnt_ic_launcher)
                    .add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_CREATE | Root.FLAG_SUPPORTS_IS_CHILD | Root.FLAG_LOCAL_ONLY | Root.FLAG_SUPPORTS_SEARCH)
                    .add(Root.COLUMN_AVAILABLE_BYTES, drive().getUsableSpace());
        }
        return c;
    }

    private void add(MatrixCursor c, File f) {
        String id = id(f);
        boolean folder = f.isDirectory(), fixed = ofWindows(id) || id.equals(ALL) || id.equals("Users") || id.equals(HOME);
        int flags = 0;
        if (!ofWindows(id)) flags |= folder ? Document.FLAG_DIR_SUPPORTS_CREATE : Document.FLAG_SUPPORTS_WRITE;
        if (!fixed) flags |= Document.FLAG_SUPPORTS_DELETE | Document.FLAG_SUPPORTS_RENAME | Document.FLAG_SUPPORTS_MOVE;
        String type = folder ? Document.MIME_TYPE_DIR : WindowsFiles.typeOf(f.getName());
        if (type.startsWith("image/")) flags |= Document.FLAG_SUPPORTS_THUMBNAIL;
        c.newRow().add(Document.COLUMN_DOCUMENT_ID, id)
                .add(Document.COLUMN_DISPLAY_NAME, id.equals(ALL) ? "C:" : f.getName())
                .add(Document.COLUMN_MIME_TYPE, type)
                .add(Document.COLUMN_FLAGS, flags)
                .add(Document.COLUMN_SIZE, folder ? null : f.length())
                .add(Document.COLUMN_LAST_MODIFIED, f.lastModified());
    }

    @Override
    public Cursor queryDocument(String id, String[] columns) throws FileNotFoundException {
        MatrixCursor c = new MatrixCursor(columns != null ? columns : DOCUMENT);
        add(c, file(id));
        return c;
    }

    @Override
    public Cursor queryChildDocuments(String parent, String[] columns, String order) throws FileNotFoundException {
        MatrixCursor c = new MatrixCursor(columns != null ? columns : DOCUMENT);
        File[] files = file(parent).listFiles();
        if (files != null) for (File f : files) if (shown(f)) add(c, f);
        c.setNotificationUri(context().getContentResolver(), children(parent));
        return c;
    }

    private static boolean shown(File f) {
        if (Files.isSymbolicLink(f.toPath()) || f.getName().equalsIgnoreCase("desktop.ini")) return false;
        try {
            byte[] kept = Os.getxattr(f.getPath(), "user.nt.attributes");  // as the kernel keeps them
            return kept.length == 0 || (kept[0] & 2) == 0;  // not what Windows hides
        } catch (ErrnoException e) {
            return true;
        }
    }

    @Override
    public Cursor querySearchDocuments(String root, String query, String[] columns) throws FileNotFoundException {
        MatrixCursor c = new MatrixCursor(columns != null ? columns : DOCUMENT);
        String want = query.toLowerCase(Locale.ROOT);
        ArrayDeque<File> open = new ArrayDeque<>();
        open.add(file(root.equals("home") ? HOME : ALL));
        long until = System.currentTimeMillis() + 5000;
        while (!open.isEmpty() && c.getCount() < 200 && System.currentTimeMillis() < until) {
            File[] files = open.poll().listFiles();
            if (files == null) continue;
            for (File f : files) {
                if (!shown(f)) continue;
                if (f.getName().toLowerCase(Locale.ROOT).contains(want)) add(c, f);
                if (f.isDirectory() && !ofWindows(id(f))) open.add(f);
            }
        }
        return c;
    }

    @Override
    public String getDocumentType(String id) throws FileNotFoundException {
        File f = file(id);
        return f.isDirectory() ? Document.MIME_TYPE_DIR : WindowsFiles.typeOf(f.getName());
    }

    @Override
    public boolean isChildDocument(String parent, String id) {
        return parent.equals(ALL) || id.startsWith(parent + "/");
    }

    @Override
    public ParcelFileDescriptor openDocument(String id, String mode, CancellationSignal signal) throws FileNotFoundException {
        return ParcelFileDescriptor.open("r".equals(mode) ? file(id) : changeable(id), ParcelFileDescriptor.parseMode(mode));
    }

    @Override
    public android.content.res.AssetFileDescriptor openDocumentThumbnail(String id, android.graphics.Point size, CancellationSignal signal)
            throws FileNotFoundException {
        return new android.content.res.AssetFileDescriptor(openDocument(id, "r", signal), 0, android.content.res.AssetFileDescriptor.UNKNOWN_LENGTH);
    }

    /** A name Windows can have, and which nothing in the folder has yet, whatever the case of its letters. */
    static File free(File folder, String name, File but) {
        name = name.replaceAll("[\\x00-\\x1f<>:\"/\\\\|?*]", "_").replaceAll("[. ]+$", "");
        if (name.isEmpty()) name = "_";
        String[] there = folder.list();
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name, end = dot > 0 ? name.substring(dot) : "";
        for (int n = 1; ; n++) {
            String next = n == 1 ? name : stem + " (" + n + ")" + end;
            boolean taken = false;
            if (there != null) for (String s : there) taken |= s.equalsIgnoreCase(next) && (but == null || !s.equals(but.getName()));
            if (!taken) return new File(folder, next);
        }
    }

    private Uri children(String id) {
        return DocumentsContract.buildChildDocumentsUri(authority(context()), id);
    }

    private void told(File folder) {
        context().getContentResolver().notifyChange(children(id(folder)), null);
    }

    @Override
    public String createDocument(String parent, String type, String name) throws FileNotFoundException {
        File folder = changeable(parent), f = free(folder, name, null);
        try {
            if (Document.MIME_TYPE_DIR.equals(type) ? !f.mkdir() : !f.createNewFile()) throw new FileNotFoundException(name);
        } catch (IOException e) {
            throw new FileNotFoundException(name + ": " + e.getMessage());
        }
        told(folder);
        return id(f);
    }

    @Override
    public String renameDocument(String id, String name) throws FileNotFoundException {
        File f = own(id), to = free(f.getParentFile(), name, f);
        if (!f.renameTo(to)) throw new FileNotFoundException(name);
        told(f.getParentFile());
        return id(to);
    }

    @Override
    public String moveDocument(String id, String from, String parent) throws FileNotFoundException {
        File f = own(id), folder = changeable(parent), to = free(folder, f.getName(), null);
        try {
            Files.move(f.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new FileNotFoundException(e.getMessage());
        }
        told(f.getParentFile());
        told(folder);
        return id(to);
    }

    /** What may be renamed, moved and deleted: not the drive itself and the folders the user's own are in. */
    private File own(String id) throws FileNotFoundException {
        if (id.equals(ALL) || id.equals("Users") || id.equals(HOME)) throw new FileNotFoundException("Stays: " + id);
        return changeable(id);
    }

    @Override
    public void deleteDocument(String id) throws FileNotFoundException {
        File f = own(id);
        Kernel.deleteTree(f);
        told(f.getParentFile());
        if (f.exists()) throw new FileNotFoundException(id);
        revokeDocumentPermission(id);
    }
}
