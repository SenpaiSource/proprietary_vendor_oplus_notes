package com.oplus.notes.backup;

import android.content.Context;
import android.net.Uri;
import org.json.JSONObject;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

final class BackupArchiveUtil {
    static final String META_FILENAME = "backup_meta.json";
    private static final int BUFFER_SIZE = 16384;
    private static final long MAX_UNZIP_BYTES = 2L * 1024L * 1024L * 1024L;

    static final class ArchiveInfo {
        final String sourcePackage;
        final String appVersion;
        final int noteCount;
        final int recycledCount;
        final long timestampMs;
        final int entryCount;
        final boolean hasNoteData;

        ArchiveInfo(String sourcePackage, String appVersion, int noteCount, int recycledCount,
                    long timestampMs, int entryCount, boolean hasNoteData) {
            this.sourcePackage = sourcePackage;
            this.appVersion = appVersion;
            this.noteCount = noteCount;
            this.recycledCount = recycledCount;
            this.timestampMs = timestampMs;
            this.entryCount = entryCount;
            this.hasNoteData = hasNoteData;
        }
    }

    private BackupArchiveUtil() {
    }

    static long writeZipFromStage(Context context, Uri destUri, File noteDir,
                                  String packageName, String appVersion,
                                  int activeCount, int recycledCount)
            throws IOException {
        OutputStream rawOut = context.getContentResolver().openOutputStream(destUri, "wt");
        if (rawOut == null) {
            rawOut = context.getContentResolver().openOutputStream(destUri, "w");
        }
        if (rawOut == null) {
            throw new IOException("Could not open destination file for writing.");
        }
        long totalBytes = 0L;
        try (ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(rawOut))) {
            JSONObject meta = new JSONObject();
            try {
                meta.put("format", 1);
                meta.put("packageName", packageName);
                meta.put("appVersion", appVersion);
                meta.put("noteCount", activeCount);
                meta.put("recycledCount", recycledCount);
                if (activeCount >= 0 && recycledCount >= 0) {
                    meta.put("totalCount", activeCount + recycledCount);
                }
                meta.put("timestampMs", System.currentTimeMillis());
            } catch (Exception ignored) {
            }
            byte[] metaBytes = meta.toString().getBytes(StandardCharsets.UTF_8);
            zos.putNextEntry(new ZipEntry(META_FILENAME));
            zos.write(metaBytes);
            zos.closeEntry();
            totalBytes += metaBytes.length;

            byte[] buf = new byte[BUFFER_SIZE];
            totalBytes += addRecursive(zos, noteDir, "Note", buf);
            zos.finish();
        }
        return totalBytes;
    }

    private static long addRecursive(ZipOutputStream zos, File file, String entryPath, byte[] buf)
            throws IOException {
        long written = 0L;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    written += addRecursive(zos, child, entryPath + "/" + child.getName(), buf);
                }
            }
            return written;
        }
        zos.putNextEntry(new ZipEntry(entryPath));
        try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
            int n;
            while ((n = in.read(buf)) != -1) {
                zos.write(buf, 0, n);
                written += n;
            }
        }
        zos.closeEntry();
        return written;
    }

    static ArchiveInfo inspectArchive(Context context, Uri sourceUri) throws IOException {
        InputStream rawIn = context.getContentResolver().openInputStream(sourceUri);
        if (rawIn == null) {
            throw new IOException("Could not open backup archive.");
        }
        String pkg = "";
        String ver = "";
        int count = -1;
        int recycled = 0;
        long ts = 0L;
        int entries = 0;
        boolean hasData = false;
        try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(rawIn))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                String name = entry.getName();
                if (name == null || name.isEmpty() || entry.isDirectory()) {
                    continue;
                }
                entries++;
                if (META_FILENAME.equals(name)) {
                    String jsonText = readStreamUtf8(zis, 65536);
                    try {
                        JSONObject meta = new JSONObject(jsonText);
                        pkg = meta.optString("packageName", "");
                        ver = meta.optString("appVersion", "");
                        count = meta.optInt("noteCount", -1);
                        recycled = meta.optInt("recycledCount", 0);
                        ts = meta.optLong("timestampMs", 0L);
                    } catch (Exception ignored) {
                    }
                } else if (isRecognizedNoteEntry(name)) {
                    hasData = true;
                }
                zis.closeEntry();
            }
        }
        return new ArchiveInfo(pkg, ver, count, recycled, ts, entries, hasData);
    }

    static File extractArchiveToStage(Context context, Uri sourceUri, File stageDir)
            throws IOException {
        deleteRecursive(stageDir);
        File noteDir = new File(stageDir, "Note");
        if (!noteDir.mkdirs() && !noteDir.isDirectory()) {
            throw new IOException("Failed to create restore staging directory.");
        }
        InputStream rawIn = context.getContentResolver().openInputStream(sourceUri);
        if (rawIn == null) {
            throw new IOException("Could not open selected backup file.");
        }
        String canonicalStage = stageDir.getCanonicalPath() + File.separator;
        byte[] buf = new byte[BUFFER_SIZE];
        long totalOut = 0L;
        boolean sawNoteData = false;

        try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(rawIn))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                String name = entry.getName();
                if (name == null || name.isEmpty() || META_FILENAME.equals(name)) {
                    zis.closeEntry();
                    continue;
                }
                if (isRecognizedNoteEntry(name)) {
                    sawNoteData = true;
                }
                String rel = name.startsWith("Note/") ? name : ("Note/" + name);
                File target = new File(stageDir, rel);
                String canonicalTarget = target.getCanonicalPath();
                if (!canonicalTarget.startsWith(canonicalStage)) {
                    throw new IOException("Invalid path in backup archive: " + name);
                }
                if (entry.isDirectory()) {
                    if (!target.exists() && !target.mkdirs()) {
                        throw new IOException("Failed to create directory: " + rel);
                    }
                } else {
                    File parent = target.getParentFile();
                    if (parent != null && !parent.exists() && !parent.mkdirs()) {
                        throw new IOException("Failed to create parent directory for: " + rel);
                    }
                    try (OutputStream out = new BufferedOutputStream(new FileOutputStream(target))) {
                        int n;
                        while ((n = zis.read(buf)) != -1) {
                            totalOut += n;
                            if (totalOut > MAX_UNZIP_BYTES) {
                                throw new IOException("Backup archive exceeds safety size limit.");
                            }
                            out.write(buf, 0, n);
                        }
                    }
                }
                zis.closeEntry();
            }
        }
        if (!sawNoteData) {
            throw new IOException("This zip does not look like a Notes backup.");
        }
        return noteDir;
    }

    private static boolean isRecognizedNoteEntry(String rawName) {
        String name = rawName.startsWith("Note/") ? rawName.substring(5) : rawName;
        return name.equals("rich_note")
                || name.equals("folder")
                || name.equals("todo")
                || name.equals("files/file_backup.zip")
                || name.startsWith("paint_note/")
                || name.startsWith("share_preference/");
    }

    private static String readStreamUtf8(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[1024];
        int total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > maxBytes) {
                break;
            }
            out.write(buf, 0, n);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    static boolean deleteRecursive(File file) {
        if (file == null || !file.exists()) {
            return true;
        }
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursive(child);
                }
            }
        }
        return file.delete();
    }

    static String formatBytes(long bytes) {
        if (bytes < 1024L) {
            return bytes + " B";
        }
        if (bytes < 1024L * 1024L) {
            return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        }
        if (bytes < 1024L * 1024L * 1024L) {
            return String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0));
        }
        return String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0));
    }
}
