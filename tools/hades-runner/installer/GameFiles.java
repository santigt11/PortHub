package dev.porthub.hadesprobe;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.Arrays;

// Only the signed APK inventory supplies paths and expected SHA-256 values.
// The Steam download is read-only. Never replace the player's Users directory.
public final class GameFiles {
    public interface Source { InputStream open(String name) throws IOException; }
    public interface Progress { void update(int item, int count, long bytes, long total); }

    public static void importAll(File dir, InputStream inventory, Source source, Progress progress) throws Exception {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(inventory))) {
            int count = in.readInt();
            if (count < 1 || count > 100000) throw new IOException("Invalid file count");
            long total = in.readLong(), bytes = 0;
            if (total < 0) throw new IOException("Invalid download size");
            byte[] sha = new byte[32];
            byte[] buffer = new byte[1 << 20];
            for (int i = 0; i < count; i++) {
                String name = in.readUTF(), dest = in.readUTF();
                long length = in.readLong();
                in.readFully(sha);
                if (length < 0 || length > total - bytes || !(name.equals(dest) && dest.startsWith("Content/") ||
                    name.equals("x64Vk/" + dest) && (dest.equals("Hades.exe") ||
                    dest.equals("EngineWin64sv.dll") || dest.equals("bink2w64.dll"))))
                    throw new IOException("Unexpected game file");
                for (String part : dest.split("/", -1))
                    if (part.isEmpty() || part.equals(".") || part.equals("..") || part.contains("\\"))
                        throw new IOException("Invalid path");
                File target = new File(dir, dest);
                if (!target.getCanonicalFile().equals(target.getAbsoluteFile()))
                    throw new IOException("Unexpected file link");
                if (!target.isFile() || target.length() != length ||
                    !Arrays.equals(sha, digest(new FileInputStream(target), null, length, buffer))) {
                    Files.createDirectories(target.getParentFile().toPath());
                    File temp = File.createTempFile("stage", ".tmp", target.getParentFile());
                    try {
                        byte[] actual = digest(source.open(name), temp, length, buffer);
                        if (!Arrays.equals(sha, actual)) throw new IOException("Download changed. Run Set up again.");
                        Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
                                StandardCopyOption.REPLACE_EXISTING);
                    } finally {
                        temp.delete();
                    }
                }
                bytes += length;
                progress.update(i + 1, count, bytes, total);
            }
            if (bytes != total) throw new IOException("Incorrect download size");
            if (in.read() != -1) throw new IOException("Unexpected data after inventory");
        }
    }

    private static byte[] digest(InputStream input, File temp, long length, byte[] buf) throws Exception {
        try (InputStream in = input; OutputStream out = temp == null ? null : new FileOutputStream(temp)) {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            int n;
            while ((n = in.read(buf)) != -1) {
                length -= n;
                if (length < 0) throw new IOException("File larger than expected");
                sha.update(buf, 0, n);
                if (out != null) out.write(buf, 0, n);
            }
            if (length != 0) throw new EOFException("Incomplete file");
            return sha.digest();
        }
    }
}
