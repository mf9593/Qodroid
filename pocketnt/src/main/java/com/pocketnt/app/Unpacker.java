package com.pocketnt.app;

import android.content.Context;
import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** libpntsetup.so (setup/ in the repository), which reads Windows' image. */
final class Unpacker {
    private Unpacker() { }

    /**
     * Runs it with the image as its standard input, and returns the lines it wrote that `each` does not get. `wanted` gets the
     * process, and is asked once more if it fails: without it, that is the user's doing.
     */
    static List<String> run(Context ctx, ParcelFileDescriptor image, Predicate<Process> wanted, Consumer<String> each, String... args)
            throws IOException, InterruptedException {
        List<String> cmd = new ArrayList<>();
        cmd.add(new File(ctx.getApplicationInfo().nativeLibraryDir, "libpntsetup.so").getAbsolutePath());
        cmd.addAll(Arrays.asList(args));
        Process p;
        // The file may be opened by this process only: it hands the descriptor on.
        synchronized (Unpacker.class) {
            try {
                Os.dup2(image.getFileDescriptor(), 0);
                try {
                    p = new ProcessBuilder(cmd).redirectInput(ProcessBuilder.Redirect.INHERIT).redirectErrorStream(true).start();
                } finally {
                    FileDescriptor none = Os.open("/dev/null", OsConstants.O_RDONLY, 0);
                    Os.dup2(none, 0);
                    Os.close(none);
                }
            } catch (ErrnoException e) {
                throw new IOException(ctx.getString(R.string.pnt_error_open) + " " + e.getMessage());
            }
        }
        if (!wanted.test(p)) p.destroy();
        List<String> lines = new ArrayList<>();
        String error = null;
        try (BufferedReader in = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            for (String line; (line = in.readLine()) != null; ) {
                if (line.startsWith("error ")) error = line.substring(6);
                else if (each != null) each.accept(line);
                else lines.add(line);
            }
        } catch (IOException e) {
            if (wanted.test(p)) throw e;
        }
        int code = p.waitFor();
        if (!wanted.test(p)) throw new InterruptedException();
        if (error != null) throw new IOException(error);
        if (code != 0) throw new IOException("Unpacking ended with code " + code + ".");
        return lines;
    }
}
