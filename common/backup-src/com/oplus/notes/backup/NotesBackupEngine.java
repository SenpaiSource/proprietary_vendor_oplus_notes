package com.oplus.notes.backup;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import android.util.Log;
import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Drives OppoNote2's own NotePluginService (BRPluginService Messenger protocol)
 * using all 13 built-in movers while staging files under cacheDir (NEVER filesDir,
 * because FileMover zips filesDir recursively).
 */
final class NotesBackupEngine {
    private static final String TAG = "NotesLocalBackup";
    private static final String PLUGIN_SERVICE =
            "com.oplus.migrate.backuprestore.plugin.NotePluginService";
    private static final Uri NOTE_PROVIDER_URI = Uri.parse("content://com.oneplus.provider.Note");

    private static final int METHOD_ID_LOAD = 0;
    private static final int METHOD_ID_RECEIVE_MSG = 2;
    private static final int METHOD_ID_UPDATE_PROGRESS = 3;
    private static final int METHOD_ID_ERROR = 4;
    private static final int METHOD_ID_PREPARE_BACKUP = 6;
    private static final int METHOD_ID_BACKUP = 7;
    private static final int METHOD_ID_RESTORE = 8;
    private static final int METHOD_ID_DESTROY = 12;

    private static final int ASYNC = 0;
    private static final int SYNC = 1;
    private static final int BR_TYPE_BACKUP = 0;
    private static final int BR_TYPE_RESTORE = 1;

    private static final String KEY_ARGS = "args";
    private static final String KEY_CONFIG = "config";
    private static final String KEY_INTENT = "intent";
    private static final String KEY_RETURN = "return";
    private static final String KEY_BR_TYPE = "br_type";
    private static final String KEY_BACKUP_ROOT = "backup_root_path";
    private static final String KEY_RESTORE_ROOT = "restore_root_path";
    private static final String KEY_LOG_LEVEL = "log_level";

    private static final String INTENT_GET_FD = "get_file_descriptor";
    private static final String INTENT_DELETE_FILE = "delete_file";
    private static final String EXTRA_FILE_PATH = "file_path";
    private static final String EXTRA_FILE_FLAG = "file_flag";
    private static final String EXTRA_FD = "file_descriptor";
    private static final String EXTRA_DELETE_PATH = "delete_file_path";

    private static final int BR_RESULT_SUCCESS = 1;
    private static final int BR_RESULT_FAILED = 2;
    private static final int BR_RESULT_CANCEL = 3;

    private static final long CONNECT_TIMEOUT_SEC = 15L;
    private static final long STEP_TIMEOUT_SEC = 300L;

    static final class NotesAppInfo {
        final String packageName;
        final String versionName;
        final boolean allowBackup;

        NotesAppInfo(String packageName, String versionName, boolean allowBackup) {
            this.packageName = packageName;
            this.versionName = versionName;
            this.allowBackup = allowBackup;
        }
    }

    static final class Result {
        final boolean success;
        final String message;
        final int noteCount;
        final long archiveBytes;

        Result(boolean success, String message, int noteCount, long archiveBytes) {
            this.success = success;
            this.message = message;
            this.noteCount = noteCount;
            this.archiveBytes = archiveBytes;
        }
    }

    interface ProgressCallback {
        void onProgress(int completed, int total, String stage);
    }

    private NotesBackupEngine() {
    }

    static NotesAppInfo getSelfInfo(Context context) {
        String pkg = context.getPackageName();
        String ver = "unknown";
        boolean allowBackup = false;
        try {
            PackageInfo info = context.getPackageManager().getPackageInfo(pkg, 0);
            if (info.versionName != null) {
                ver = info.versionName;
            }
            ApplicationInfo ai = info.applicationInfo;
            allowBackup = ai != null && (ai.flags & ApplicationInfo.FLAG_ALLOW_BACKUP) != 0;
        } catch (PackageManager.NameNotFoundException ignored) {
        }
        return new NotesAppInfo(pkg, ver, allowBackup);
    }

    static final class NoteCounts {
        final int active;
        final int recycled;

        NoteCounts(int active, int recycled) {
            this.active = active;
            this.recycled = recycled;
        }

        String formatShort() {
            if (active < 0) {
                return "—";
            }
            return String.valueOf(active);
        }

        String formatNotesPhrase() {
            if (active < 0) {
                return "";
            }
            String noun = (active == 1) ? "note" : "notes";
            if (recycled > 0) {
                return active + " " + noun + " (+" + recycled + " recently deleted)";
            }
            return active + " " + noun;
        }
    }

    static NoteCounts queryNoteCounts(Context context) {
        try (Cursor c = context.getContentResolver().query(
                NOTE_PROVIDER_URI,
                new String[]{"recycle_time", "deleted"},
                "deleted = 0",
                null,
                null)) {
            if (c != null) {
                int active = 0;
                int recycled = 0;
                int recycleIdx = c.getColumnIndex("recycle_time");
                while (c.moveToNext()) {
                    long recycleTime = recycleIdx >= 0 ? c.getLong(recycleIdx) : 0L;
                    if (recycleTime > 0L) {
                        recycled++;
                    } else {
                        active++;
                    }
                }
                return new NoteCounts(active, recycled);
            }
        } catch (Throwable t) {
            Log.w(TAG, "queryNoteCounts failed: " + t.getMessage());
        }
        // Fallback to provider's total count if schema query fails
        try {
            Bundle res = context.getContentResolver().call(
                    NOTE_PROVIDER_URI, "METHOD_BACKUP_COUNT", null, null);
            if (res != null) {
                return new NoteCounts(res.getInt("KEY_BACKUP_COUNT", 0), 0);
            }
        } catch (Throwable t) {
            Log.w(TAG, "METHOD_BACKUP_COUNT failed: " + t.getMessage());
        }
        return new NoteCounts(-1, 0);
    }

    static Result backupToUri(Context context, Uri destUri, ProgressCallback cb) {
        NotesAppInfo app = getSelfInfo(context);
        NoteCounts counts = queryNoteCounts(context);
        // MUST use cacheDir — FileMover zips getFilesDir() recursively!
        File stageDir = new File(context.getCacheDir(), "br_stage_backup");
        BackupArchiveUtil.deleteRecursive(stageDir);
        File noteDir = new File(stageDir, "Note");
        if (!noteDir.mkdirs() && !noteDir.isDirectory()) {
            return new Result(false, "Could not create staging directory.", counts.active, 0L);
        }
        try {
            cb.onProgress(0, 13, "Preparing backup…");
            SessionResult sr = runPluginSession(
                    context, app.packageName, stageDir, BR_TYPE_BACKUP, cb);
            if (!sr.ok) {
                File richNote = new File(noteDir, "rich_note");
                if (sr.resultCode == BR_RESULT_FAILED && richNote.exists() && richNote.length() > 0
                        && sr.failReason == 0 && !sr.sawErrorEvent) {
                    Log.w(TAG, "Ignoring stale static BR_RESULT_FAILED; rich_note written OK");
                } else {
                    return new Result(false, sr.describeError("Backup failed"), counts.active, 0L);
                }
            }
            cb.onProgress(13, 13, "Saving backup archive…");
            long bytes = BackupArchiveUtil.writeZipFromStage(
                    context, destUri, noteDir, app.packageName, app.versionName,
                    counts.active, counts.recycled);
            String msg = counts.active >= 0
                    ? ("Backed up " + counts.formatNotesPhrase()
                            + " (" + BackupArchiveUtil.formatBytes(bytes) + ").")
                    : ("Backup saved (" + BackupArchiveUtil.formatBytes(bytes) + ").");
            return new Result(true, msg, counts.active, bytes);
        } catch (Throwable t) {
            Log.e(TAG, "backupToUri failed", t);
            return new Result(false, "Backup error: " + t.getMessage(), counts.active, 0L);
        } finally {
            BackupArchiveUtil.deleteRecursive(stageDir);
        }
    }

    static Result restoreFromUri(Context context, Uri sourceUri, ProgressCallback cb) {
        NotesAppInfo app = getSelfInfo(context);
        // MUST use cacheDir — never extract inside filesDir!
        File stageDir = new File(context.getCacheDir(), "br_stage_restore");
        try {
            cb.onProgress(0, 13, "Extracting backup archive…");
            BackupArchiveUtil.extractArchiveToStage(context, sourceUri, stageDir);
            cb.onProgress(0, 13, "Starting restore…");
            SessionResult sr = runPluginSession(
                    context, app.packageName, stageDir, BR_TYPE_RESTORE, cb);
            if (!sr.ok) {
                return new Result(false, sr.describeError("Restore failed"), -1, 0L);
            }
            NoteCounts updated = queryNoteCounts(context);
            String msg = updated.active >= 0
                    ? ("Restore complete. You now have " + updated.formatNotesPhrase() + ".")
                    : "Restore complete.";
            return new Result(true, msg, updated.active, 0L);
        } catch (Throwable t) {
            Log.e(TAG, "restoreFromUri failed", t);
            return new Result(false, "Restore error: " + t.getMessage(), -1, 0L);
        } finally {
            BackupArchiveUtil.deleteRecursive(stageDir);
        }
    }

    private static final class SessionResult {
        final boolean ok;
        final int resultCode;
        final int failReason;
        final String failDescription;
        final boolean sawErrorEvent;
        final int completed;
        final int maxCount;

        SessionResult(boolean ok, int resultCode, int failReason, String failDescription,
                      boolean sawErrorEvent, int completed, int maxCount) {
            this.ok = ok;
            this.resultCode = resultCode;
            this.failReason = failReason;
            this.failDescription = failDescription;
            this.sawErrorEvent = sawErrorEvent;
            this.completed = completed;
            this.maxCount = maxCount;
        }

        String describeError(String fallback) {
            if (resultCode == BR_RESULT_CANCEL) {
                return fallback + " (cancelled).";
            }
            if (failReason != 0) {
                return fallback + " (code " + failReason + mapErrorCode(failReason) + ").";
            }
            if (failDescription != null && !failDescription.isEmpty()) {
                return fallback + ": " + failDescription;
            }
            return fallback + ".";
        }
    }

    private static String mapErrorCode(int code) {
        switch (code) {
            case 100: return ": failed to create directory";
            case 101: return ": failed to unzip attachments";
            case 102: return ": failed to zip attachments";
            case 103:
            case 104:
            case 105: return ": to-do mover error";
            case 106:
            case 107:
            case 108:
            case 109: return ": folder mover error";
            case 110:
            case 111:
            case 112: return ": skin mover error";
            case 113:
            case 114:
            case 115:
            case 116:
            case 117: return ": preferences mover error";
            case 118: return ": data source info mover error";
            case 119:
            case 120: return ": locked folder mover error";
            case 121:
            case 122:
            case 123:
            case 124:
            case 125: return ": rich note mover error";
            case 126:
            case 127:
            case 128: return ": paragraph style mover error";
            default:
                if (code >= 131 && code <= 146) {
                    return ": paint note mover error";
                }
                return "";
        }
    }

    private static SessionResult runPluginSession(
            Context context,
            String targetPkg,
            File stageDir,
            int brType,
            ProgressCallback cb) throws Exception {

        final String canonicalStagePrefix = stageDir.getCanonicalPath() + File.separator;
        final String stageRoot = stageDir.getAbsolutePath();
        final boolean isBackup = (brType == BR_TYPE_BACKUP);

        HandlerThread hostThread = new HandlerThread("notes_br_host");
        hostThread.start();
        Looper hostLooper = hostThread.getLooper();

        final AtomicReference<Messenger> serviceRef = new AtomicReference<>();
        final AtomicReference<CountDownLatch> pendingLatch = new AtomicReference<>();
        final AtomicReference<Integer> pendingWhat = new AtomicReference<>(-1);
        final AtomicReference<Bundle> pendingReply = new AtomicReference<>();
        final boolean[] sawError = {false};
        final int[] maxCount = {13};
        // Keep recently handed-off PFDs open while in-process Messenger delivers them
        // (no Binder fd duplication occurs for in-process services).
        final Deque<ParcelFileDescriptor> recentPfds = new ArrayDeque<>();

        final Messenger hostMessenger = new Messenger(new Handler(hostLooper) {
            @Override
            public void handleMessage(Message msg) {
                Bundle outer = (msg.obj instanceof Bundle) ? (Bundle) msg.obj : null;
                switch (msg.what) {
                    case METHOD_ID_RECEIVE_MSG: {
                        if (outer != null) {
                            Intent intent = outer.getParcelable(KEY_ARGS, Intent.class);
                            if (intent != null) {
                                handlePluginIntent(
                                        intent, canonicalStagePrefix, serviceRef.get(),
                                        this, recentPfds);
                            }
                        }
                        break;
                    }
                    case METHOD_ID_UPDATE_PROGRESS: {
                        if (outer != null) {
                            Bundle prog = outer.getBundle(KEY_ARGS);
                            if (prog != null) {
                                int done = prog.getInt("completed_count", 0);
                                int max = prog.getInt("max_count", maxCount[0]);
                                if (max > 0) {
                                    maxCount[0] = max;
                                }
                                String label = isBackup
                                        ? ("Backing up (" + done + "/" + maxCount[0] + ")…")
                                        : ("Restoring (" + done + "/" + maxCount[0] + ")…");
                                cb.onProgress(done, maxCount[0], label);
                            }
                        }
                        break;
                    }
                    case METHOD_ID_ERROR: {
                        sawError[0] = true;
                        Log.w(TAG, "Plugin error callback: " + outer);
                        break;
                    }
                    default: {
                        if (msg.what == pendingWhat.get()) {
                            pendingReply.set(outer);
                            CountDownLatch latch = pendingLatch.get();
                            if (latch != null) {
                                latch.countDown();
                            }
                        }
                        break;
                    }
                }
            }
        });

        CountDownLatch bindLatch = new CountDownLatch(1);
        ServiceConnection conn = new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, IBinder service) {
                serviceRef.set(new Messenger(service));
                bindLatch.countDown();
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
                serviceRef.set(null);
                CountDownLatch latch = pendingLatch.get();
                if (latch != null) {
                    latch.countDown();
                }
            }
        };

        Intent bindIntent = new Intent();
        bindIntent.setComponent(new ComponentName(targetPkg, PLUGIN_SERVICE));
        boolean bound = context.bindService(bindIntent, conn, Context.BIND_AUTO_CREATE);
        if (!bound) {
            hostThread.quitSafely();
            return new SessionResult(false, BR_RESULT_FAILED, 0,
                    "Failed to bind NotePluginService", true, 0, 0);
        }

        try {
            if (!bindLatch.await(CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)
                    || serviceRef.get() == null) {
                return new SessionResult(false, BR_RESULT_FAILED, 0,
                        "Timed out connecting to Notes backup service", true, 0, 0);
            }

            Bundle config = new Bundle();
            config.putInt(KEY_BR_TYPE, brType);
            config.putString(KEY_BACKUP_ROOT, stageRoot);
            config.putString(KEY_RESTORE_ROOT, stageRoot);
            config.putInt(KEY_LOG_LEVEL, 3);

            Bundle loadArgs = new Bundle();
            loadArgs.putInt(KEY_BR_TYPE, brType);
            loadArgs.putBundle(KEY_CONFIG, config);
            Bundle loadReply = sendSync(serviceRef.get(), hostMessenger,
                    METHOD_ID_LOAD, loadArgs, pendingWhat, pendingLatch, pendingReply);
            if (loadReply == null || loadReply.getBundle(KEY_RETURN) == null) {
                return new SessionResult(false, BR_RESULT_FAILED, 0,
                        "Notes backup plugin failed to initialize", true, 0, 0);
            }

            Bundle prepArgs = new Bundle();
            prepArgs.putBundle(KEY_CONFIG, config);
            Bundle prepReply = sendSync(serviceRef.get(), hostMessenger,
                    METHOD_ID_PREPARE_BACKUP, prepArgs, pendingWhat, pendingLatch, pendingReply);
            if (prepReply != null) {
                Bundle ret = prepReply.getBundle(KEY_RETURN);
                if (ret != null) {
                    int m = ret.getInt("max_count", 13);
                    if (m > 0) {
                        maxCount[0] = m;
                    }
                }
            }

            cb.onProgress(0, maxCount[0], isBackup ? "Backing up notes…" : "Restoring notes…");
            int execWhat = isBackup ? METHOD_ID_BACKUP : METHOD_ID_RESTORE;
            sendSync(serviceRef.get(), hostMessenger,
                    execWhat, new Bundle(), pendingWhat, pendingLatch, pendingReply);

            Bundle destroyReply = sendSync(serviceRef.get(), hostMessenger,
                    METHOD_ID_DESTROY, new Bundle(), pendingWhat, pendingLatch, pendingReply);
            Bundle ret = destroyReply != null ? destroyReply.getBundle(KEY_RETURN) : null;
            if (ret == null) {
                return new SessionResult(false, BR_RESULT_FAILED, 0,
                        "No result returned from Notes backup plugin", true, 0, maxCount[0]);
            }
            int brResult = ret.getInt("br_result", BR_RESULT_FAILED);
            int failReason = ret.getInt("fail_reason", 0);
            String failDesc = ret.getString("fail_description", "");
            int completed = ret.getInt("completed_count", 0);
            int total = ret.getInt("max_count", maxCount[0]);
            return new SessionResult(
                    brResult == BR_RESULT_SUCCESS,
                    brResult, failReason, failDesc, sawError[0], completed, total);
        } finally {
            try {
                context.unbindService(conn);
            } catch (Throwable ignored) {
            }
            hostThread.quitSafely();
            synchronized (recentPfds) {
                while (!recentPfds.isEmpty()) {
                    try {
                        recentPfds.removeFirst().close();
                    } catch (IOException ignored) {
                    }
                }
            }
        }
    }

    private static Bundle sendSync(
            Messenger service,
            Messenger replyTo,
            int what,
            Bundle args,
            AtomicReference<Integer> pendingWhat,
            AtomicReference<CountDownLatch> pendingLatch,
            AtomicReference<Bundle> pendingReply) throws RemoteException, InterruptedException {
        pendingReply.set(null);
        pendingWhat.set(what);
        CountDownLatch latch = new CountDownLatch(1);
        pendingLatch.set(latch);

        Bundle outer = new Bundle();
        outer.putBundle(KEY_ARGS, args);
        Message msg = Message.obtain(null, what, SYNC, 0, outer);
        msg.replyTo = replyTo;
        service.send(msg);

        if (!latch.await(STEP_TIMEOUT_SEC, TimeUnit.SECONDS)) {
            throw new InterruptedException("Timed out waiting for Notes plugin step " + what);
        }
        return pendingReply.get();
    }

    private static void handlePluginIntent(
            Intent intent,
            String canonicalStagePrefix,
            Messenger service,
            Handler hostHandler,
            Deque<ParcelFileDescriptor> recentPfds) {
        String action = intent.getAction();
        if (INTENT_GET_FD.equals(action)) {
            String path = intent.getStringExtra(EXTRA_FILE_PATH);
            int flag = intent.getIntExtra(
                    EXTRA_FILE_FLAG,
                    ParcelFileDescriptor.MODE_READ_WRITE | ParcelFileDescriptor.MODE_CREATE);
            ParcelFileDescriptor pfd = null;
            boolean handedOff = false;
            try {
                if (path != null) {
                    File file = new File(path);
                    String canonical = file.getCanonicalPath();
                    if (canonical.startsWith(canonicalStagePrefix)) {
                        File parent = file.getParentFile();
                        if (parent != null && !parent.exists()) {
                            parent.mkdirs();
                        }
                        int mode = flag;
                        if (mode == 0) {
                            mode = ParcelFileDescriptor.MODE_READ_WRITE
                                    | ParcelFileDescriptor.MODE_CREATE;
                        }
                        pfd = ParcelFileDescriptor.open(file, mode);
                    } else {
                        Log.w(TAG, "Blocked out-of-stage FD request: " + path);
                    }
                }
                if (service != null) {
                    if (pfd != null) {
                        synchronized (recentPfds) {
                            while (recentPfds.size() >= 16) {
                                try {
                                    recentPfds.removeFirst().close();
                                } catch (IOException ignored) {
                                }
                            }
                            recentPfds.addLast(pfd);
                        }
                        handedOff = true;
                    }
                    Intent replyIntent = new Intent(INTENT_GET_FD);
                    replyIntent.putExtra(EXTRA_FILE_PATH, path);
                    if (pfd != null) {
                        replyIntent.putExtra(EXTRA_FD, pfd);
                    }
                    Bundle inner = new Bundle();
                    inner.putParcelable(KEY_INTENT, replyIntent);
                    Bundle outer = new Bundle();
                    outer.putBundle(KEY_ARGS, inner);
                    // Must use ASYNC (0) so BRPluginService handles it on mAsyncThread
                    // instead of deadlocking mSyncThread.
                    Message reply = Message.obtain(null, METHOD_ID_RECEIVE_MSG, ASYNC, 0, outer);
                    reply.replyTo = new Messenger(hostHandler);
                    service.send(reply);
                }
            } catch (IOException | RemoteException e) {
                Log.e(TAG, "handlePluginIntent GET_FD failed for " + path, e);
            } finally {
                if (pfd != null && !handedOff) {
                    try {
                        pfd.close();
                    } catch (IOException ignored) {
                    }
                }
            }
        } else if (INTENT_DELETE_FILE.equals(action)) {
            String delPath = intent.getStringExtra(EXTRA_DELETE_PATH);
            if (delPath != null) {
                try {
                    File file = new File(delPath);
                    if (file.getCanonicalPath().startsWith(canonicalStagePrefix)) {
                        BackupArchiveUtil.deleteRecursive(file);
                    }
                } catch (IOException e) {
                    Log.w(TAG, "delete_file error: " + e.getMessage());
                }
            }
        }
    }
}
