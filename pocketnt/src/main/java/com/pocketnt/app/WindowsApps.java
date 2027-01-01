package com.pocketnt.app;

import android.content.Context;
import android.graphics.Bitmap;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * The programs that are installed in Windows. Windows' own shell knows them, with their names and icons, so
 * pntshell.exe writes them down (shell/programs.cpp, list_for_android). The list is there while Windows does not run.
 */
final class WindowsApps {
    static final class App {
        /** What to open, a shortcut mostly, and the program that shows its window then. */
        final String path, target, name;
        final Bitmap icon;  // null without one
        final int pinned;   // its place among those pinned in Start, from 1; 0: it is not

        App(String path, String target, String name, Bitmap icon, int pinned) {
            this.path = path;
            this.target = target;
            this.name = name;
            this.icon = icon;
            this.pinned = pinned;
        }
    }

    static File file(Context ctx) {
        return new File(ctx.getFilesDir(), "rootfs/ProgramData/PocketNT/programs.txt");
    }

    /** Takes a moment, for the icons. Empty when there is no list yet, or one of another version. */
    static List<App> read(File f) {
        List<App> all = new ArrayList<>();
        try (BufferedReader in = Files.newBufferedReader(f.toPath(), StandardCharsets.UTF_8)) {
            if (!"1".equals(in.readLine())) return all;
            for (String line; (line = in.readLine()) != null; ) {
                String[] v = line.split("\t", -1);
                if (v.length >= 4) all.add(new App(v[0], v[1], v[2], icon(v[3]), v.length > 4 && v[4].matches("[0-9]{1,4}") ? Integer.parseInt(v[4]) : 0));
            }
        } catch (IOException e) {
            all.clear();
        }
        return all;
    }

    /** "<size> <hex>", as in Link. */
    private static Bitmap icon(String s) {
        int space = s.indexOf(' ');
        try {
            int size = Integer.parseInt(s.substring(0, Math.max(0, space)));
            if (size <= 0 || size > 256 || s.length() != space + 1 + size * size * 8) return null;
            int[] px = new int[size * size];
            for (int i = 0, at = space + 1; i < px.length; i++, at += 8) px[i] = Integer.parseUnsignedInt(s, at, at + 8, 16);
            return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private WindowsApps() { }
}
