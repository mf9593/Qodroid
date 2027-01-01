package com.pocketnt.app;

import android.content.Context;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;

/**
 * The newest version of a program for ARM64. The lists of Scoop, a package manager for Windows, have the address of the file at
 * its maker's and its SHA-256, and are kept up to date by many people and a robot, so that nobody has to do it here. What
 * this app knows itself is taken where the lists cannot be reached or say something else than expected.
 */
final class Newest {
    /** The program's id, its place in Scoop's lists, and how an address of its maker begins: no other is taken. */
    private static final String[][] LISTED = {
        {"7zip", "Main", "7zip", "https://github.com/ip7z/7zip/releases/download/"},
        {"vlc", "Extras", "vlc", "https://download.videolan.org/"},
        {"notepadpp", "Extras", "notepadplusplus", "https://github.com/notepad-plus-plus/notepad-plus-plus/releases/download/"},
        {"everything", "Extras", "everything", "https://www.voidtools.com/"},
    };

    /** The second is for networks that do not reach the first. */
    private static final String[] LISTS = {
        "https://raw.githubusercontent.com/ScoopInstaller/%s/master/bucket/%s.json",
        "https://cdn.jsdelivr.net/gh/ScoopInstaller/%s@master/bucket/%s.json",
    };

    private Newest() { }

    /** Where it is downloaded from, for the user. */
    static String host(String id, String known) {
        String[] listed = listed(id);
        return (listed != null ? listed[3] : known).split("/")[2];
    }

    /** Downloads a program, the newest if that is known. Not for the main thread. */
    static void get(Context ctx, String id, String known, String knownSha256, File to, Download.Progress progress) throws IOException {
        String[] newest = find(id, known);
        if (newest != null && !newest[0].equals(known)) {
            boolean[] cancelled = {false};
            try {
                Download.get(ctx, newest[0], newest[1], to, (done, all) -> !(cancelled[0] = !progress.at(done, all)));
                return;
            } catch (IOException e) {
                if (cancelled[0]) throw e;
            }
        }
        Download.get(ctx, known, knownSha256, to, progress);
    }

    /** Address and SHA-256, null if they are not known. */
    static String[] find(String id, String known) {
        String[] listed = listed(id);
        if (listed == null) return null;
        for (String list : LISTS) {
            try {
                return read(Updates.read(String.format(list, listed[1], listed[2])), listed[3], known.substring(known.lastIndexOf('.')));
            } catch (IOException e) {
                // the other one
            } catch (JSONException e) {
                return null;
            }
        }
        return null;
    }

    /** Only a file of the maker, of the kind that get.cmd can install. */
    static String[] read(String json, String maker, String kind) throws JSONException {
        JSONObject file = new JSONObject(json).getJSONObject("architecture").getJSONObject("arm64");
        String address = file.getString("url"), sha256 = file.getString("hash");
        boolean good = address.startsWith(maker) && !address.contains("..") && address.endsWith(kind) && sha256.matches("[0-9a-f]{64}");
        return good ? new String[] {address, sha256} : null;
    }

    private static String[] listed(String id) {
        for (String[] one : LISTED) if (one[0].equals(id)) return one;
        return null;
    }
}
