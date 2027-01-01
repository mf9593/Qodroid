package com.pocketnt.app;

import android.content.Context;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

/** 7-Zip inside Windows, for whatever has to unpack something there. It is fetched when it is needed and not there. */
final class SevenZip {
    static final String ADDRESS = "https://www.7-zip.org/a/7z2606-arm64.exe";
    static final String SHA256 = "036a00d478ef81f4b4b85fb37b0f934d558341f3f51aa7d36d2a26454740e625";
    static final String FILE = "7zip.exe", EXE = "7-Zip/7z.exe";

    private SevenZip() { }

    static boolean there(File root) {
        return new File(root, "Program Files/" + EXE).isFile();
    }

    /** Where downloads for Windows go, with get.cmd, which installs them. */
    static File folder(Context ctx, File root) throws IOException {
        File folder = new File(root, "ProgramData/PocketNT");
        folder.mkdirs();
        try (InputStream in = ctx.getResources().openRawResource(R.raw.get)) {
            Files.copy(in, new File(folder, "get.cmd").toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        return folder;
    }

    /**
     * What a line for cmd.exe has to begin with so that 7-Zip is there for the rest of it: nothing, or its installation. Then
     * this has downloaded it, so not for the main thread.
     */
    static String first(Context ctx, File root, Download.Progress progress) throws IOException {
        if (there(root)) return "";
        Newest.get(ctx, "7zip", ADDRESS, SHA256, new File(folder(ctx, root), FILE), progress);
        return install("7zip") + " & ";
    }

    static String install(String name) {
        return "C:\\ProgramData\\PocketNT\\get.cmd " + name;
    }
}
