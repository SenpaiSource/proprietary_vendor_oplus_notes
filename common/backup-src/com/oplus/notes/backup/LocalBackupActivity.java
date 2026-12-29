package com.oplus.notes.backup;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Native in-app Local Backup & Restore screen for OppoNote2.
 * Resolves Oplus Notes' COUI theme attributes and drawables dynamically by name
 * (zero hardcoded 0x7f resource IDs) so the exact same bytecode matches both
 * avalon (16.7.0) and audi (16.6.14).
 */
public final class LocalBackupActivity extends Activity {
    private static final int REQ_CREATE_BACKUP = 1001;
    private static final int REQ_OPEN_BACKUP = 1002;
    private static final String PREFS = "local_backup_prefs";
    private static final String KEY_LAST_TIME = "last_backup_time";
    private static final String KEY_LAST_SIZE = "last_backup_size";
    private static final String KEY_LAST_COUNT = "last_backup_count";

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private SharedPreferences prefs;

    private int colorBg;
    private int colorCard;
    private int colorDivider;
    private int colorAccent;
    private int colorTextPrimary;
    private int colorTextSecondary;
    private int colorStatusOk;
    private int colorStatusWarn;
    private int colorStatusError;
    private int colorBannerOkBg;
    private int colorBannerErrBg;
    private int colorStroke;
    private int colorOnAccent;
    private boolean isNight;

    private TextView noteCountView;
    private TextView lastBackupView;
    private TextView autoBackupView;
    private LinearLayout progressCard;
    private ProgressBar progressBar;
    private TextView progressText;
    private TextView resultBanner;
    private Button backupButton;
    private Button restoreButton;
    private boolean busy;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        resolveColors();
        configureSystemBars();
        setContentView(buildContentView());
        refreshStatus();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!busy) {
            refreshStatus();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        executor.shutdownNow();
    }

    private void resolveColors() {
        int uiMode = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        isNight = uiMode == Configuration.UI_MODE_NIGHT_YES;

        // Exact palette sampled from OppoNote2's Settings screen (real_notes_settings.png)
        // because COUI's raw theme attrs resolve to translucent/muted values in dark mode.
        colorBg = isNight ? 0xFF1B1B1B : 0xFFF6F6F6;
        colorCard = isNight ? 0xFF323232 : 0xFFFFFFFF;
        colorDivider = isNight ? 0xFF4A4A4A : 0xFFE8E8E8;
        colorTextPrimary = isNight ? 0xFFF5F5F5 : 0xFF1F1F1F;
        colorTextSecondary = isNight ? 0xFFA6A6A6 : 0xFF6B6B6B;
        colorAccent = 0xFFE5A100;
        colorOnAccent = 0xFF1B1B1B;

        colorStatusOk = isNight ? 0xFF5CD68D : 0xFF15803D;
        colorStatusWarn = isNight ? 0xFFF5B942 : 0xFFB45309;
        colorStatusError = isNight ? 0xFFF27474 : 0xFFC62828;
        colorBannerOkBg = isNight ? 0xFF22352A : 0xFFEAF7EF;
        colorBannerErrBg = isNight ? 0xFF3A2323 : 0xFFFDECEC;
        colorStroke = isNight ? 0xFF4E4E4E : 0xFFD8D8D8;
    }

    private void configureSystemBars() {
        Window window = getWindow();
        if (window == null) {
            return;
        }
        window.setDecorFitsSystemWindows(false);
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        View decor = window.getDecorView();
        decor.setBackgroundColor(colorBg);
        WindowInsetsController ctrl = window.getInsetsController();
        if (ctrl != null) {
            int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            ctrl.setSystemBarsAppearance(isNight ? 0 : mask, mask);
        }
    }

    private int dp(float val) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, val, getResources().getDisplayMetrics()));
    }

    private Drawable roundedRect(int fill, int strokeColor, int strokePx, float radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fill);
        gd.setCornerRadius(dp(radiusDp));
        if (strokePx > 0) {
            gd.setStroke(strokePx, strokeColor);
        }
        return gd;
    }

    private Drawable pillRipple(int fill, int strokeColor, int strokePx, int rippleColor) {
        Drawable content = roundedRect(fill, strokeColor, strokePx, 28f);
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), content, null);
    }

    private View buildContentView() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(colorBg);
        root.setForceDarkAllowed(false);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets bars = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });

        // Top COUI-style navigation bar
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(8), dp(4), dp(16), dp(4));
        topBar.setMinimumHeight(dp(56));

        ImageButton backBtn = new ImageButton(this);
        int backSize = dp(44);
        LinearLayout.LayoutParams backLp = new LinearLayout.LayoutParams(backSize, backSize);
        backBtn.setLayoutParams(backLp);
        backBtn.setPadding(dp(10), dp(10), dp(10), dp(10));
        backBtn.setContentDescription("Back");
        TypedValue rippleTv = new TypedValue();
        if (getTheme().resolveAttribute(
                android.R.attr.selectableItemBackgroundBorderless, rippleTv, true)) {
            backBtn.setBackgroundResource(rippleTv.resourceId);
        }
        int backResId = getResources().getIdentifier("coui_back_arrow", "drawable", getPackageName());
        if (backResId != 0) {
            Drawable d = getDrawable(backResId);
            if (d != null) {
                d = d.mutate();
                d.setTint(colorTextPrimary);
                backBtn.setImageDrawable(d);
            }
        } else {
            backBtn.setImageResource(android.R.drawable.ic_menu_revert);
        }
        backBtn.setOnClickListener(v -> finish());
        topBar.addView(backBtn);

        TextView barTitle = new TextView(this);
        barTitle.setText("Local backup & restore");
        barTitle.setTextColor(colorTextPrimary);
        barTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
        barTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout.LayoutParams barTitleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        barTitleLp.setMarginStart(dp(6));
        barTitle.setLayoutParams(barTitleLp);
        topBar.addView(barTitle);

        root.addView(topBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(colorBg);

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(12), dp(16), dp(28));

        // Category label
        TextView catLabel = new TextView(this);
        catLabel.setText("Backup status");
        catLabel.setTextColor(colorTextSecondary);
        catLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        catLabel.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout.LayoutParams catLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        catLp.setMarginStart(dp(12));
        catLp.bottomMargin = dp(8);
        catLabel.setLayoutParams(catLp);
        body.addView(catLabel);

        // COUI grouped status card
        LinearLayout statusCard = new LinearLayout(this);
        statusCard.setOrientation(LinearLayout.VERTICAL);
        statusCard.setBackground(roundedRect(colorCard, 0, 0, 18f));
        statusCard.setPadding(dp(16), 0, dp(16), 0);

        noteCountView = addRow(statusCard, "Saved notes", "—", colorTextSecondary, false);
        addDivider(statusCard);
        autoBackupView = addRow(statusCard, "Android Auto Backup", "—", colorTextSecondary, true);
        addDivider(statusCard);

        LinearLayout lastRow = new LinearLayout(this);
        lastRow.setOrientation(LinearLayout.VERTICAL);
        lastRow.setPadding(0, dp(14), 0, dp(14));
        TextView lastLabel = new TextView(this);
        lastLabel.setText("Last local backup");
        lastLabel.setTextColor(colorTextPrimary);
        lastLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        lastRow.addView(lastLabel);
        lastBackupView = new TextView(this);
        lastBackupView.setText("Never");
        lastBackupView.setTextColor(colorTextSecondary);
        lastBackupView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        LinearLayout.LayoutParams lastValLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lastValLp.topMargin = dp(3);
        lastRow.addView(lastBackupView, lastValLp);
        statusCard.addView(lastRow);

        body.addView(statusCard, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Primary action pill button
        backupButton = new Button(this);
        backupButton.setForceDarkAllowed(false);
        backupButton.setText("Back up notes");
        backupButton.setAllCaps(false);
        backupButton.setTextColor(colorOnAccent);
        backupButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        backupButton.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        backupButton.setStateListAnimator(null);
        backupButton.setBackground(pillRipple(colorAccent, 0, 0, 0x33000000));
        LinearLayout.LayoutParams backupLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        backupLp.topMargin = dp(24);
        backupButton.setOnClickListener(v -> launchCreateBackup());
        body.addView(backupButton, backupLp);

        // Secondary action pill button
        restoreButton = new Button(this);
        restoreButton.setForceDarkAllowed(false);
        restoreButton.setText("Restore from backup");
        restoreButton.setAllCaps(false);
        restoreButton.setTextColor(colorTextPrimary);
        restoreButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        restoreButton.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        restoreButton.setStateListAnimator(null);
        restoreButton.setBackground(pillRipple(
                colorCard, colorStroke, Math.max(1, dp(0.75f)),
                isNight ? 0x22FFFFFF : 0x1A000000));
        LinearLayout.LayoutParams restoreLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        restoreLp.topMargin = dp(12);
        restoreButton.setOnClickListener(v -> launchOpenBackup());
        body.addView(restoreButton, restoreLp);

        // Progress card
        progressCard = new LinearLayout(this);
        progressCard.setOrientation(LinearLayout.VERTICAL);
        progressCard.setBackground(roundedRect(colorCard, 0, 0, 16f));
        progressCard.setPadding(dp(16), dp(16), dp(16), dp(16));
        progressCard.setVisibility(View.GONE);
        LinearLayout.LayoutParams progCardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        progCardLp.topMargin = dp(20);

        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setIndeterminate(true);
        progressBar.setIndeterminateTintList(ColorStateList.valueOf(colorAccent));
        progressBar.setProgressTintList(ColorStateList.valueOf(colorAccent));
        progressCard.addView(progressBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        progressText = new TextView(this);
        progressText.setTextColor(colorTextSecondary);
        progressText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        LinearLayout.LayoutParams progTextLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        progTextLp.topMargin = dp(8);
        progressCard.addView(progressText, progTextLp);
        body.addView(progressCard, progCardLp);

        // Result banner
        resultBanner = new TextView(this);
        resultBanner.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        resultBanner.setPadding(dp(16), dp(14), dp(16), dp(14));
        resultBanner.setVisibility(View.GONE);
        LinearLayout.LayoutParams resLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        resLp.topMargin = dp(20);
        body.addView(resultBanner, resLp);

        // Spacer
        View spacer = new View(this);
        body.addView(spacer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Footnote
        TextView footnote = new TextView(this);
        footnote.setText("Uses the built-in Notes backup engine (notes, folders, to-dos, drawings, attachments, and preferences) saved as a single zip file. Locked notes rely on Android Keystore keys on this device. Per-note PDF, Word, and Markdown export are available inside each note.");
        footnote.setTextColor(colorTextSecondary);
        footnote.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        footnote.setLineSpacing(0f, 1.25f);
        LinearLayout.LayoutParams fnLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fnLp.setMargins(dp(4), dp(24), dp(4), 0);
        body.addView(footnote, fnLp);

        scroll.addView(body, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return root;
    }

    private TextView addRow(LinearLayout parent, String label, String initialVal,
                            int valColor, boolean boldVal) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(56));

        TextView tvLabel = new TextView(this);
        tvLabel.setText(label);
        tvLabel.setTextColor(colorTextPrimary);
        tvLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        row.addView(tvLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvVal = new TextView(this);
        tvVal.setText(initialVal);
        tvVal.setTextColor(valColor);
        tvVal.setTextSize(TypedValue.COMPLEX_UNIT_SP, boldVal ? 14f : 15f);
        if (boldVal) {
            tvVal.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        }
        row.addView(tvVal, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        parent.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return tvVal;
    }

    private void addDivider(LinearLayout parent) {
        View div = new View(this);
        div.setBackgroundColor(colorDivider);
        parent.addView(div, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.6f))));
    }

    private void refreshStatus() {
        NotesBackupEngine.NotesAppInfo app = NotesBackupEngine.getSelfInfo(this);
        if (app.allowBackup) {
            autoBackupView.setText("Enabled");
            autoBackupView.setTextColor(colorStatusOk);
        } else {
            autoBackupView.setText("Disabled");
            autoBackupView.setTextColor(colorStatusWarn);
        }
        backupButton.setEnabled(!busy);
        restoreButton.setEnabled(!busy);
        updateLastBackupLabel();

        executor.execute(() -> {
            NotesBackupEngine.NoteCounts counts =
                    NotesBackupEngine.queryNoteCounts(getApplicationContext());
            runOnUiThread(() -> noteCountView.setText(counts.formatShort()));
        });
    }

    private void updateLastBackupLabel() {
        long lastTs = prefs.getLong(KEY_LAST_TIME, 0L);
        if (lastTs <= 0L) {
            lastBackupView.setText("Never");
            return;
        }
        String when = new SimpleDateFormat("MMM d, yyyy · HH:mm", Locale.getDefault())
                .format(new Date(lastTs));
        long size = prefs.getLong(KEY_LAST_SIZE, 0L);
        if (size > 0L) {
            lastBackupView.setText(when + " (" + BackupArchiveUtil.formatBytes(size) + ")");
        } else {
            lastBackupView.setText(when);
        }
    }

    private void launchCreateBackup() {
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/zip");
        intent.putExtra(Intent.EXTRA_TITLE, "Notes_Backup_" + stamp + ".zip");
        startActivityForResult(intent, REQ_CREATE_BACKUP);
    }

    private void launchOpenBackup() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/zip");
        intent.putExtra(Intent.EXTRA_MIME_TYPES,
                new String[]{"application/zip", "application/x-zip-compressed", "application/octet-stream"});
        startActivityForResult(intent, REQ_OPEN_BACKUP);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        Uri uri = data.getData();
        if (requestCode == REQ_CREATE_BACKUP) {
            startBackup(uri);
        } else if (requestCode == REQ_OPEN_BACKUP) {
            inspectAndConfirmRestore(uri);
        }
    }

    private void setBusy(boolean active, String initialText) {
        busy = active;
        backupButton.setEnabled(!active);
        restoreButton.setEnabled(!active);
        backupButton.setAlpha(active ? 0.55f : 1f);
        restoreButton.setAlpha(active ? 0.55f : 1f);
        progressCard.setVisibility(active ? View.VISIBLE : View.GONE);
        if (active) {
            resultBanner.setVisibility(View.GONE);
            progressBar.setIndeterminate(true);
            progressText.setText(initialText);
        }
    }

    private void showResult(boolean success, String message) {
        resultBanner.setVisibility(View.VISIBLE);
        resultBanner.setText(message);
        resultBanner.setTextColor(success ? colorStatusOk : colorStatusError);
        resultBanner.setBackground(roundedRect(
                success ? colorBannerOkBg : colorBannerErrBg, 0, 0, 14f));
    }

    private void showConfirmDialog(String title, String message, Runnable onConfirm) {
        // Prefer OppoNote2's native COUIAlertDialogBuilder when available
        try {
            Class<?> cls = Class.forName("com.coui.appcompat.dialog.COUIAlertDialogBuilder");
            Constructor<?> ctor = cls.getConstructor(android.content.Context.class);
            Object builder = ctor.newInstance(this);
            cls.getMethod("setTitle", CharSequence.class).invoke(builder, title);
            cls.getMethod("setMessage", CharSequence.class).invoke(builder, message);
            DialogInterface.OnClickListener pos = (d, w) -> onConfirm.run();
            cls.getMethod("setPositiveButton", CharSequence.class, DialogInterface.OnClickListener.class)
                    .invoke(builder, "Restore", pos);
            cls.getMethod("setNegativeButton", CharSequence.class, DialogInterface.OnClickListener.class)
                    .invoke(builder, "Cancel", (DialogInterface.OnClickListener) null);
            Method show = cls.getMethod("show");
            show.invoke(builder);
            return;
        } catch (Throwable ignored) {
        }
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(message)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton("Restore", (d, w) -> onConfirm.run())
                .show();
    }

    private void startBackup(Uri destUri) {
        setBusy(true, "Preparing backup…");
        executor.execute(() -> {
            NotesBackupEngine.Result res = NotesBackupEngine.backupToUri(
                    getApplicationContext(),
                    destUri,
                    (done, total, stage) -> runOnUiThread(() -> {
                        progressBar.setIndeterminate(total <= 0);
                        if (total > 0) {
                            progressBar.setMax(total);
                            progressBar.setProgress(done);
                        }
                        progressText.setText(stage);
                    }));
            runOnUiThread(() -> {
                setBusy(false, "");
                if (res.success) {
                    prefs.edit()
                            .putLong(KEY_LAST_TIME, System.currentTimeMillis())
                            .putLong(KEY_LAST_SIZE, res.archiveBytes)
                            .putInt(KEY_LAST_COUNT, res.noteCount)
                            .apply();
                }
                showResult(res.success, res.message);
                refreshStatus();
            });
        });
    }

    private void inspectAndConfirmRestore(Uri sourceUri) {
        setBusy(true, "Reading backup archive…");
        executor.execute(() -> {
            try {
                BackupArchiveUtil.ArchiveInfo info =
                        BackupArchiveUtil.inspectArchive(getApplicationContext(), sourceUri);
                runOnUiThread(() -> {
                    setBusy(false, "");
                    if (!info.hasNoteData) {
                        showResult(false, "Selected file is not a valid Notes backup.");
                        return;
                    }
                    StringBuilder msg = new StringBuilder();
                    msg.append("Restore notes from this archive? Existing matching items will be merged or updated.\n\n");
                    if (info.noteCount >= 0) {
                        msg.append("Notes: ").append(info.noteCount);
                        if (info.recycledCount > 0) {
                            msg.append(" (+").append(info.recycledCount).append(" recently deleted)");
                        }
                        msg.append("\n");
                    }
                    if (!info.sourcePackage.isEmpty()) {
                        msg.append("Source: ").append(info.sourcePackage);
                        if (!info.appVersion.isEmpty()) {
                            msg.append(" v").append(info.appVersion);
                        }
                        msg.append("\n");
                    }
                    if (info.timestampMs > 0L) {
                        String dateStr = new SimpleDateFormat("MMM d, yyyy · HH:mm", Locale.getDefault())
                                .format(new Date(info.timestampMs));
                        msg.append("Created: ").append(dateStr).append("\n");
                    }
                    msg.append("Files: ").append(info.entryCount);

                    showConfirmDialog("Restore backup?", msg.toString().trim(),
                            () -> startRestore(sourceUri));
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    setBusy(false, "");
                    showResult(false, "Could not read backup: " + e.getMessage());
                });
            }
        });
    }

    private void startRestore(Uri sourceUri) {
        setBusy(true, "Preparing restore…");
        executor.execute(() -> {
            NotesBackupEngine.Result res = NotesBackupEngine.restoreFromUri(
                    getApplicationContext(),
                    sourceUri,
                    (done, total, stage) -> runOnUiThread(() -> {
                        progressBar.setIndeterminate(total <= 0);
                        if (total > 0) {
                            progressBar.setMax(total);
                            progressBar.setProgress(done);
                        }
                        progressText.setText(stage);
                    }));
            runOnUiThread(() -> {
                setBusy(false, "");
                showResult(res.success, res.message);
                refreshStatus();
            });
        });
    }
}
