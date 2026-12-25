package dev.porthub.bridge;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * A game's save folder, as BridgeProvider lets PortHub read and replace it. Files are named by their path in the folder and
 * nothing outside it can be reached. New saves are checked before the first old one is touched, and either all of them are put
 * in place or none: what they replace is kept in [work] until then, so a cut-off change is undone before the game starts.
 */
public final class SaveStore {
    /** Each file crosses over as an open file, and an app can only have so many. */
    public static final int MOST_FILES = 500;
    /** Their names have to fit in one answer. */
    static final int MOST_LISTED = 2000;
    static final long MOST_BYTES = 1L << 30;
    private static final String PART = ".porthub-part";

    /** Throws when the saves can't be touched, such as when the game was opened meanwhile. */
    public interface Check { void run() throws IOException; }

    private final File root, work;

    /** [work]: a folder in the game app's own storage. */
    public SaveStore(File root, File work) throws IOException {
        this.root = root.getCanonicalFile();
        this.work = work;
    }

    /** The files by their path in the folder, or null when there are too many to be only saves. */
    public Map<String, File> list() throws IOException {
        try (Hold h = new Hold()) {
            undo();
            Map<String, File> found = new TreeMap<>();
            return add(root, "", found) ? found : null;
        }
    }

    private boolean add(File dir, String prefix, Map<String, File> found) throws IOException {
        File[] kids = dir.listFiles();
        if (kids == null) return true;
        for (File f : kids) {
            String path = prefix + f.getName();
            if (path.endsWith(PART) || !f.getCanonicalFile().equals(f)) continue; // a link
            if (f.isDirectory()) { if (!add(f, path + "/", found)) return false; }
            else if (f.isFile()) {
                found.put(path, f);
                if (found.size() > MOST_LISTED) return false;
            }
        }
        return true;
    }

    /** What tells one state of a file from another: its size and time. "-": there is none. */
    public static String stamp(File f) { return f.isFile() ? f.length() + ":" + f.lastModified() : "-"; }

    /** Copies [names] to [to], which are closed here. */
    public void read(String[] names, List<? extends OutputStream> to) throws IOException {
        try (Hold h = new Hold()) {
            undo();
            for (int i = 0; i < names.length; i++) {
                File f = file(names[i]);
                String before = stamp(f);
                try (InputStream in = new FileInputStream(f); OutputStream out = to.get(i)) { copy(in, out, null, MOST_BYTES); }
                if (!stamp(f).equals(before)) throw new IOException("The game is still saving");
            }
        }
    }

    /**
     * Puts new saves in place. [hashes]: their SHA-256; [times]: when they were made; [was]: the [stamp] of what each replaces,
     * so a save that changed since PortHub read it isn't lost. [free] is asked once more right before the first change.
     */
    public void replace(String[] names, List<? extends InputStream> files, String[] hashes, long[] times, String[] was, Check free) throws IOException {
        int n = names.length;
        if (n == 0 || n > MOST_FILES || files.size() != n || hashes.length != n || times.length != n || was.length != n) throw new IOException("Not a set of saves");
        try (Hold h = new Hold()) {
            undo();
            Set<String> seen = new HashSet<>();
            File[] targets = new File[n];
            for (int i = 0; i < n; i++) {
                targets[i] = file(names[i]);
                if (names[i].endsWith(PART) || names[i].indexOf('\n') >= 0 || targets[i].isDirectory() || !seen.add(names[i].toLowerCase(Locale.ROOT)))
                    throw new IOException("Not a save file");
            }
            File in = new File(work, "in"), old = new File(work, "old");
            try {
                if (!in.mkdirs() || !old.mkdirs()) throw new IOException("No room for the saves");
                long left = MOST_BYTES;
                for (int i = 0; i < n; i++) {
                    MessageDigest sha = sha256();
                    try (InputStream from = files.get(i); FileOutputStream to = new FileOutputStream(new File(in, "" + i))) {
                        left -= copy(from, to, sha, left);
                        to.getFD().sync();
                    }
                    if (!hex(sha.digest()).equals(hashes[i])) throw new IOException("A save arrived damaged");
                }
                StringBuilder journal = new StringBuilder();
                for (int i = 0; i < n; i++) {
                    if (!stamp(targets[i]).equals(was[i])) throw new IOException("The game's saves changed meanwhile");
                    boolean had = targets[i].isFile();
                    if (had) try (InputStream from = new FileInputStream(targets[i]); FileOutputStream to = new FileOutputStream(new File(old, "" + i))) {
                        copy(from, to, null, MOST_BYTES);
                        to.getFD().sync();
                    }
                    journal.append(had ? targets[i].lastModified() : -1).append('\t').append(names[i]).append('\n');
                }
                free.run();
                File draft = new File(work, "draft");
                try (FileOutputStream to = new FileOutputStream(draft)) {
                    to.write(journal.toString().getBytes(StandardCharsets.UTF_8));
                    to.getFD().sync();
                }
                move(draft, journal());
                for (int i = 0; i < n; i++) put(new File(in, "" + i), targets[i], times[i]);
                Files.delete(journal().toPath());
            } catch (IOException | RuntimeException e) {
                undo();
                throw e;
            } finally {
                if (!journal().exists()) clear();
            }
        }
    }

    /** Undoes a change that was cut off. Call before the game reads its saves; waits for one that's still going on. */
    public void recover() throws IOException {
        if (!work.isDirectory()) return;
        try (Hold h = new Hold()) { undo(); }
    }

    private File journal() { return new File(work, "journal"); }

    private void undo() throws IOException {
        if (journal().isFile()) {
            List<String> lines = new ArrayList<>();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(journal()), StandardCharsets.UTF_8))) {
                for (String line; (line = r.readLine()) != null; ) lines.add(line);
            }
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                int tab = line.indexOf('\t');
                long time = Long.parseLong(line.substring(0, tab));
                File target = file(line.substring(tab + 1));
                if (time >= 0) put(new File(new File(work, "old"), "" + i), target, time);
                // Its folder may never have been made. Android gives an error when a file has that name, and the rest still has to be undone.
                if (!target.getParentFile().isDirectory()) continue;
                if (time < 0) Files.deleteIfExists(target.toPath());
                Files.deleteIfExists(new File(target.getPath() + PART).toPath());
            }
            Files.delete(journal().toPath());
        }
        clear();
    }

    private void clear() {
        for (String dir : new String[] { "in", "old" }) {
            File[] kids = new File(work, dir).listFiles();
            if (kids != null) for (File k : kids) k.delete();
            new File(work, dir).delete();
        }
        new File(work, "draft").delete();
    }

    /** The file called [name], which has to be a plain path below the folder, without links out of it. */
    private File file(String name) throws IOException {
        if (name == null || name.isEmpty() || name.length() > 400 || name.indexOf('\\') >= 0 || name.indexOf('\0') >= 0) throw new IOException("Not a save file");
        for (String part : name.split("/", -1)) if (part.isEmpty() || part.equals(".") || part.equals("..")) throw new IOException("Not a save file");
        File f = new File(root, name);
        if (!f.getCanonicalPath().startsWith(root.getPath() + File.separator)) throw new IOException("Not a save file");
        return f;
    }

    private static void put(File from, File to, long time) throws IOException {
        File dir = to.getParentFile();
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Can't write to the save folder");
        File part = new File(to.getPath() + PART);
        try (InputStream in = new FileInputStream(from); FileOutputStream out = new FileOutputStream(part)) {
            copy(in, out, null, MOST_BYTES);
            out.getFD().sync();
        }
        if (time > 0) part.setLastModified(time);
        move(part, to);
    }

    private static void move(File from, File to) throws IOException { Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING); }

    private static long copy(InputStream in, OutputStream out, MessageDigest sha, long most) throws IOException {
        byte[] buf = new byte[1 << 16];
        long total = 0;
        for (int n; (n = in.read(buf)) > 0; ) {
            if ((total += n) > most) throw new IOException("These saves are too big");
            if (sha != null) sha.update(buf, 0, n);
            out.write(buf, 0, n);
        }
        return total;
    }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    private static String hex(byte[] bytes) {
        StringBuilder s = new StringBuilder();
        for (byte b : bytes) s.append(String.format("%02x", b));
        return s.toString();
    }

    /** One at a time, also between the bridge's process and the game's. */
    private final class Hold implements AutoCloseable {
        private final RandomAccessFile file;
        private final FileLock lock;
        Hold() throws IOException {
            if (!work.isDirectory() && !work.mkdirs()) throw new IOException("No room for the saves");
            file = new RandomAccessFile(new File(work, "lock"), "rw");
            FileLock got = null;
            // Within one process a second try throws instead of waiting.
            for (int i = 0; got == null; i++) {
                try { got = file.getChannel().lock(); } catch (java.nio.channels.OverlappingFileLockException e) {
                    if (i == 200) { file.close(); throw new IOException("The saves are in use"); }
                    try { Thread.sleep(50); } catch (InterruptedException x) { Thread.currentThread().interrupt(); file.close(); throw new IOException("Interrupted"); }
                }
            }
            lock = got;
        }
        @Override public void close() throws IOException { lock.release(); file.close(); }
    }
}
