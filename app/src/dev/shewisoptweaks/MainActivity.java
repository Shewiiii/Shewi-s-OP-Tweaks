package dev.shewisoptweaks;

import android.app.Activity;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.content.res.ColorStateList;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.ColorSpace;
import android.graphics.ImageDecoder;
import android.graphics.Outline;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputFilter;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.TextWatcher;
import android.text.method.LinkMovementMethod;
import android.text.style.ClickableSpan;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListAdapter;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;
import dev.shewisoptweaks.capsulekiller.LockScreenSettings;
import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.json.JSONException;
import org.json.JSONObject;

public final class MainActivity extends Activity {
    private static final int PICK_IMAGE = 1;
    private static final int REQUEST_REFRESH_RATE_OVERLAY = 2;
    private static final int SAMPLE_SIZE = 320;
    private static final int SECTION_TITLE_BOTTOM_DP = 16;
    private static final int SNAP_KEY_ACTION_CANCEL_GAP_DP = 16;
    private static final int SNAP_KEY_APP_ICON_SIZE_DP = 44;
    private static final int SNAP_KEY_APP_ROW_HEIGHT_DP = Math.max(60, SNAP_KEY_APP_ICON_SIZE_DP + 16);
    private static final String EDITOR_COLORS = "editorColors";
    private static final String[] LABELS = { "Primary", "Secondary", "Tertiary" };
    private static final ViewOutlineProvider ROUND_ICON_OUTLINE = new ViewOutlineProvider() {
        @Override
        public void getOutline(View view, Outline outline) {
            int diameter = Math.min(view.getWidth(), view.getHeight());
            int left = (view.getWidth() - diameter) / 2;
            int top = (view.getHeight() - diameter) / 2;
            outline.setOval(left, top, left + diameter, top + diameter);
        }
    };

    private final EditText[] fields = new EditText[LABELS.length];
    private final View[] swatches = new View[LABELS.length];
    private final List<Button> actions = new ArrayList<>();
    private final List<SystemUiSwitch> systemUiSwitches = new ArrayList<>();
    private final Map<SystemUiSettings.Mod, Boolean> systemUiSupported = new EnumMap<>(SystemUiSettings.Mod.class);
    private SharedPreferences drafts;
    private ScrollView scroll;
    private LinearLayout content;
    private TextView status;
    private Switch syncIcons;
    private Switch disableDiscover;
    private Switch enableShelf;
    private Switch framerateToggle;
    private boolean refreshUnlockEnabled;
    private boolean refreshUnlockBusy;
    private Switch refreshRateOverlay;
    private VolumeModule.State volumeState;
    private boolean volumeBusy;
    private Switch volumeWarning;
    private Switch volumeSteps;
    private LinearLayout volumeSliderRow;
    private SeekBar volumeSlider;
    private TextView volumeStepLabel;
    private SnapKeyControls snapKeyControls;
    private boolean snapKeyBusy;
    private final SharedPreferences.OnSharedPreferenceChangeListener overlayListener = (preferences,
            key) -> refreshOverlaySwitch();
    private Button pinButton;
    private boolean shelfUpdating;
    private boolean editorDirty;
    private boolean paletteApplying;
    private boolean paletteIsPinned;
    private boolean busy;
    private boolean paletteAppearanceChanged;
    private LinearLayout colorRows;
    private int surface;
    private int container;
    private int fieldBackground;
    private int foreground;
    private int supporting;
    private int outline;
    private int primary;
    private int onPrimary;

    @Override
    public void onCreate(Bundle saved) {
        super.onCreate(saved);
        drafts = getSharedPreferences("palette", MODE_PRIVATE);
        RefreshRateOverlayService.preferences(this).registerOnSharedPreferenceChangeListener(overlayListener);

        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            var bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            var keyboard = insets.getInsets(WindowInsets.Type.ime());
            view.setPadding(bars.left, bars.top, bars.right, Math.max(bars.bottom, keyboard.bottom));
            return insets;
        });
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);

        setContentView(scroll);
        String[] savedColors = saved == null ? null : saved.getStringArray(EDITOR_COLORS);
        renderContent(savedColors);
        RefreshRateOverlayService.restore(this);
        checkSystemUiSupport();
        showCurrentMode();
        importPreviousPalette();
    }

    private void renderContent(String[] savedColors) {
        boolean dark = (getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        surface = systemRole("surface", dark);
        container = systemRole("surface_container_low", dark);
        fieldBackground = systemRole("surface_container_high", dark);
        foreground = systemRole("on_surface", dark);
        supporting = systemRole("on_surface_variant", dark);
        outline = systemRole("outline_variant", dark);
        primary = systemRole("primary", dark);
        onPrimary = systemRole("on_primary", dark);

        actions.clear();
        systemUiSwitches.clear();
        scroll.setBackgroundColor(surface);
        scroll.removeAllViews();
        var center = new FrameLayout(this);
        content = column();
        content.setPadding(dp(20), dp(20), dp(20), dp(24));
        content.setFocusableInTouchMode(true);
        int width = Math.min(dp(560), getResources().getDisplayMetrics().widthPixels);
        center.addView(content, new FrameLayout.LayoutParams(width, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        scroll.addView(center);

        var titleRow = new LinearLayout(this);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.setPadding(0, dp(4), 0, dp(20));
        content.addView(titleRow);

        var appIcon = new ImageView(this);
        appIcon.setImageDrawable(getApplicationInfo().loadIcon(getPackageManager()));
        appIcon.setScaleType(ImageView.ScaleType.CENTER_CROP);
        appIcon.setClipToOutline(true);
        appIcon.setOutlineProvider(ROUND_ICON_OUTLINE);
        appIcon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        var iconLayout = new LinearLayout.LayoutParams(dp(40), dp(40));
        iconLayout.setMarginEnd(dp(12));
        titleRow.addView(appIcon, iconLayout);

        var title = text(getApplicationInfo().loadLabel(getPackageManager()).toString(), 20, foreground);
        title.setAccessibilityHeading(true);
        titleRow.addView(title);

        heading("Custom Material You");
        var wallpaper = new LinearLayout(this);
        content.addView(wallpaper);
        addButton(wallpaper, button("Auto (native)", () -> changeMode("automatic"), false), false);
        pinButton = button(palettePinned() ? "Pinned" : "Pin current", () -> changeMode("pin"), false);
        setPinButton(palettePinned());
        addButton(wallpaper, pinButton, true);

        // heading("Custom palette");
        colorRows = column();
        colorRows.setBackground(shape(container, 22));
        colorRows.setPadding(dp(12), dp(6), dp(12), dp(6));

        var colorRowsLayout = new LinearLayout.LayoutParams(-1, -2);
        colorRowsLayout.topMargin = dp(12); // Remove this if heading added back
        content.addView(colorRows, colorRowsLayout);

        for (int i = 0; i < fields.length; i++) {
            addColorField(i, savedColors == null ? PaletteColors.hex(systemAccent(i)) : savedColors[i]);
        }
        editorDirty = savedColors != null;

        var applyLayout = new LinearLayout.LayoutParams(-1, -2);
        applyLayout.topMargin = dp(12);
        content.addView(button("Select image", this::openImagePicker, false), applyLayout);

        if (ColorOsAccent.hasOplusConfiguration()) {
            syncIcons = settingsSwitch("Match ColorOS Settings icons");
            syncIcons.setPadding(dp(4), 0, dp(4), 0);
            syncIcons.setChecked(drafts.getBoolean("syncIcons", false));
            syncIcons.setOnCheckedChangeListener(
                    (view, checked) -> drafts.edit().putBoolean("syncIcons", checked).apply());
            content.addView(syncIcons);
        }

        var filledLayout = new LinearLayout.LayoutParams(-1, -2);
        filledLayout.topMargin = dp(8);
        content.addView(button("Apply custom palette", this::applyCustom, true), filledLayout);

        status = text("", 14, supporting);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setPadding(dp(2), dp(12), 0, 0);
        content.addView(status);
        addLockScreenSection();
        addNotificationsSection();
        addActiveAppsSection();
        addShelfSection();
        addFramerateSection();
        addVolumeSection();
        addSnapKeySection();
        addCreditFooter();
        showShelfMode(ShelfSettings.currentMode(getContentResolver()));
    }

    private void addCreditFooter() {
        String credit = "Art by Alu";
        var footer = text(credit, 12, supporting);
        footer.setGravity(Gravity.CENTER);
        footer.setPadding(0, dp(20), 0, dp(8));

        var styled = new SpannableString(credit);
        styled.setSpan(new ClickableSpan() {
            @Override
            public void onClick(View view) {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW,
                            Uri.parse("https://www.pixiv.net/en/artworks/147625300")));
                } catch (ActivityNotFoundException failure) {
                    Toast.makeText(MainActivity.this, "No app can open this link.", Toast.LENGTH_SHORT).show();
                }
            }

            @Override
            public void updateDrawState(TextPaint paint) {
                paint.setColor(primary);
                paint.setUnderlineText(false);
            }
        }, "Art by ".length(), styled.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        footer.setText(styled);
        footer.setMovementMethod(LinkMovementMethod.getInstance());
        content.addView(footer);
    }

    @Override
    public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        paletteAppearanceChanged = true;
        if (!busy) {
            refreshPaletteAppearance();
        }
    }

    private void refreshPaletteAppearance() {
        paletteAppearanceChanged = false;
        int scrollY = scroll.getScrollY();
        String previousStatus = status.getText().toString();
        renderContent(editorDirty ? editorColors() : null);
        setStatus(previousStatus);
        if (scrollY > 0) {
            content.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override
                public void onLayoutChange(View view, int left, int top, int right, int bottom,
                        int oldLeft, int oldTop, int oldRight, int oldBottom) {
                    view.removeOnLayoutChangeListener(this);
                    scroll.post(() -> scroll.scrollTo(0, scrollY));
                }
            });
        }
    }

    private void addLockScreenSection() {
        var card = settingsCard("Capsule Killer");
        addSystemUiSwitch(card, "Swipe down to expand notifications", LockScreenSettings.KEY,
                "Prevents entirely notifications from hiding in a small capsule at the bottom when swiping down on the lockscreen, and restores the epxand behavior. System UI scope in Vector required.",
                SystemUiSettings.Mod.PILL_KILLER);
    }

    private void addNotificationsSection() {
        var card = settingsCard("Notifications Mod");
        addSystemUiSwitch(card, "Keep notifications alive on the lockscreen",
                SystemUiSettings.KEEP_LOCKSCREEN_NOTIFICATIONS_KEY,
                "System UI scope in Vector required.",
                SystemUiSettings.Mod.NOTIFICATIONS);
        addSystemUiSwitch(card, "Add notification history shortcut",
                SystemUiSettings.NOTIFICATION_HISTORY_SHORTCUT_KEY,
                "Adds a button in the split notifications tray. System UI scope in Vector required.",
                SystemUiSettings.Mod.NOTIFICATION_HISTORY);
    }

    private void addActiveAppsSection() {
        var card = settingsCard("Active Apps Mod");
        addSystemUiSwitch(card, "Add Active Apps shortcut", SystemUiSettings.ACTIVE_APPS_KEY,
                "Adds a button in the split notifications tray. System UI scope in Vector required.",
                SystemUiSettings.Mod.ACTIVE_APPS);
    }

    private void addFramerateSection() {
        var card = settingsCard("Framerate Unlocker");
        int rate = RefreshModule.supportedRate(this);
        String label = rate > 0 ? "Unlock " + rate + "Hz system-wide" : "Unlock maximum refresh rate system-wide";
        String description = rate > 0
                ? "Seamlessly unlocks framerate while preserving native LTPO. Reboot required to patch AppSwitchBoost."
                : "No supported display mode above 120 Hz was found.";

        framerateToggle = settingsSwitch(label);
        framerateToggle.setEnabled(rate > 0 && !refreshUnlockBusy);
        framerateToggle.setChecked(refreshUnlockEnabled);
        framerateToggle.setOnClickListener(view -> updateRefreshUnlock(framerateToggle.isChecked()));
        card.addView(framerateToggle);
        card.addView(text(description, 14, supporting));

        var patches = styledButton("Active patches", this::showActivePatches, false);
        var patchesLayout = new LinearLayout.LayoutParams(-1, -2);
        patchesLayout.topMargin = dp(12);
        patchesLayout.bottomMargin = dp(0);
        card.addView(patches, patchesLayout);

        if (RefreshRateOverlayService.supportedPhone()) {
            refreshRateOverlay = settingsSwitch("Display refresh rate");
            refreshOverlaySwitch();
            refreshRateOverlay.setOnClickListener(view -> updateOverlaySwitch());
            card.addView(refreshRateOverlay);
            card.addView(text("Shows the panel's actual refresh rate. Android's native overlay can stay at "
                    + "max refresh rate even when LTPO lowers the panel rate. "
                    + "~ marks the Android display mode when the panel rate is not available.", 14, supporting));
        }
    }

    private void addVolumeSection() {
        var card = settingsCard("Volume Mod");
        volumeWarning = settingsSwitch("Disable high volume warning");
        volumeSteps = settingsSwitch("Custom volume steps");
        card.addView(volumeWarning);
        card.addView(text("Reboot to apply.", 14, supporting));
        card.addView(volumeSteps);

        volumeSliderRow = column();
        volumeStepLabel = text("", 14, supporting);
        volumeSliderRow.addView(volumeStepLabel);

        volumeSlider = new VolumeStepSlider(this, primary, outline);
        volumeSlider.setMin(VolumeModule.MIN_STEPS);
        volumeSlider.setMax(VolumeModule.MAX_STEPS);
        volumeSlider.setContentDescription("Media volume steps");
        volumeSliderRow.addView(volumeSlider, new LinearLayout.LayoutParams(-1, dp(48)));
        card.addView(volumeSliderRow);
        card.addView(text("Reboot to apply.", 14, supporting));

        volumeWarning.setOnClickListener(
                view -> updateVolumeMod(new VolumeModule.State(volumeWarning.isChecked(), volumeState.steps())));
        volumeSteps.setOnClickListener(view -> updateVolumeMod(new VolumeModule.State(
                volumeState.bypassWarning(), volumeSteps.isChecked() ? rememberedVolumeSteps() : 0)));
        volumeSlider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            private boolean dragging;

            @Override
            public void onProgressChanged(SeekBar slider, int steps, boolean fromUser) {
                volumeStepLabel.setText(steps + " media volume steps");
                if (fromUser) {
                    slider.performHapticFeedback(HapticFeedbackConstants.SEGMENT_FREQUENT_TICK);
                    if (!dragging) {
                        changeVolumeSteps(steps);
                    }
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar slider) {
                dragging = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar slider) {
                dragging = false;
                changeVolumeSteps(slider.getProgress());
            }
        });

        refreshVolumeSection();
        if (volumeState == null && !volumeBusy) {
            updateVolumeMod(null);
        }
    }

    private int rememberedVolumeSteps() {
        int steps = drafts.getInt("mediaVolumeSteps", VolumeModule.DEFAULT_STEPS);
        return Math.max(VolumeModule.MIN_STEPS, Math.min(steps, VolumeModule.MAX_STEPS));
    }

    private void changeVolumeSteps(int steps) {
        if (volumeState != null && volumeState.steps() != 0 && volumeState.steps() != steps) {
            updateVolumeMod(new VolumeModule.State(volumeState.bypassWarning(), steps));
        }
    }

    private void refreshVolumeSection() {
        boolean available = volumeState != null && !volumeBusy;
        boolean custom = volumeState != null && volumeState.steps() != 0;
        volumeWarning.setChecked(volumeState != null && volumeState.bypassWarning());
        volumeSteps.setChecked(custom);
        volumeSliderRow.setVisibility(custom ? View.VISIBLE : View.GONE);
        if (custom) {
            volumeSlider.setProgress(volumeState.steps());
            volumeStepLabel.setText(volumeState.steps() + " media volume steps");
        }
        volumeWarning.setEnabled(available);
        volumeSteps.setEnabled(available);
        volumeSlider.setEnabled(available);
    }

    private void updateVolumeMod(VolumeModule.State target) {
        if (volumeBusy) {
            return;
        }
        volumeBusy = true;
        volumeWarning.setEnabled(false);
        volumeSteps.setEnabled(false);
        volumeSlider.setEnabled(false);

        new Thread(() -> {
            try {
                var state = VolumeModule.request(this, target);
                runOnUiThread(() -> finishVolumeUpdate(state, null));
            } catch (Exception failure) {
                Log.w("VolumeMod", "Could not apply volume settings", failure);
                runOnUiThread(() -> finishVolumeUpdate(volumeState, target == null ? null : message(failure)));
            }
        }, "volume-module").start();
    }

    private void finishVolumeUpdate(VolumeModule.State state, String error) {
        if (isDestroyed()) {
            return;
        }
        volumeBusy = false;
        volumeState = state;
        if (state != null && state.steps() != 0) {
            drafts.edit().putInt("mediaVolumeSteps", state.steps()).apply();
        }
        refreshVolumeSection();
        if (error != null) {
            Toast.makeText(this, error, Toast.LENGTH_LONG).show();
        }
    }

    private void addSnapKeySection() {
        if (!ColorOsAccent.hasOplusConfiguration()) {
            return;
        }

        var card = settingsCard("Custom Snap Key");
        var toggle = settingsSwitch("Customize Snap Key presses");
        card.addView(toggle);
        card.addView(text(
                "Holding the key still uses your system shortcut. System Framework scope in Vector required. Reboot to apply.",
                14, supporting));

        var options = column();
        var single = addSnapKeyRow(options, "Single press", () -> chooseSnapAction(false));
        var doublePress = addSnapKeyRow(options, "Double press", () -> chooseSnapAction(true));
        card.addView(options);
        snapKeyControls = new SnapKeyControls(toggle, options, single, doublePress);
        toggle.setOnClickListener(view -> {
            var current = SnapKeySettings.read(this);
            updateSnapKey(new SnapKeySettings.Config(toggle.isChecked(), current.single(), current.doublePress()));
        });
        refreshSnapKey();
    }

    private record SnapKeyControls(Switch toggle, LinearLayout options, TextView single, TextView doublePress) {
    }

    private TextView addSnapKeyRow(LinearLayout options, String label, Runnable click) {
        var row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        var layout = new LinearLayout.LayoutParams(-1, -2);
        layout.topMargin = dp(8);
        options.addView(row, layout);
        row.addView(text(label, 14, foreground), new LinearLayout.LayoutParams(0, -2, 1));
        var action = text("", 14, primary);
        action.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        action.setMinHeight(dp(48));
        action.setPaddingRelative(dp(8), 0, dp(8), 0);
        action.setFocusable(true);
        action.setOnClickListener(view -> click.run());
        row.addView(action, new LinearLayout.LayoutParams(0, -2, 1));
        return action;
    }

    private void refreshSnapKey() {
        var controls = snapKeyControls;
        var state = SnapKeySettings.read(this);
        controls.toggle().setChecked(state.enabled());
        controls.toggle().setEnabled(!snapKeyBusy);
        controls.options().setVisibility(state.enabled() ? View.VISIBLE : View.GONE);
        updateSnapKeyAction(controls.single(), "Single press", state.single());
        updateSnapKeyAction(controls.doublePress(), "Double press", state.doublePress());
    }

    private void updateSnapKeyAction(TextView value, String gesture, SnapKeySettings.Action action) {
        String title = action.type().label;
        if (action.component() != null) {
            try {
                var packages = getPackageManager();
                title = packages.getActivityInfo(action.component(), 0).loadLabel(packages).toString();
            } catch (PackageManager.NameNotFoundException failure) {
                title = "App unavailable";
            }
        }
        value.setText(title);
        value.setContentDescription(gesture + ", " + title);
        value.setEnabled(!snapKeyBusy);
    }

    private void chooseSnapAction(boolean doublePress) {
        String title = doublePress ? "Double press" : "Single press";
        var types = SnapKeySettings.Type.values();
        var labels = new String[types.length];
        for (int i = 0; i < types.length; i++) {
            labels[i] = types[i].label;
        }
        var choices = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, labels);
        showSnapKeyChoices(title, choices, false, index -> {
            var type = types[index];
            if (type == SnapKeySettings.Type.APP) {
                chooseSnapApp(doublePress);
            } else {
                saveSnapAction(doublePress, new SnapKeySettings.Action(type, null));
            }
        });
    }

    private void chooseSnapApp(boolean doublePress) {
        var packages = getPackageManager();
        var launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        var apps = new ArrayList<>(packages.queryIntentActivities(launcher, 0));
        apps.sort(new ResolveInfo.DisplayNameComparator(packages));
        var choices = new ArrayAdapter<>(this, android.R.layout.activity_list_item, android.R.id.text1, apps) {
            @Override
            public View getView(int position, View recycled, ViewGroup parent) {
                View row = super.getView(position, recycled, parent);
                var icon = row.<ImageView>findViewById(android.R.id.icon);
                var label = row.<TextView>findViewById(android.R.id.text1);
                if (recycled == null) {
                    row.setMinimumHeight(dp(SNAP_KEY_APP_ROW_HEIGHT_DP));
                    if (row instanceof LinearLayout entry) {
                        entry.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                    }
                    if (label.getLayoutParams() instanceof LinearLayout.LayoutParams labelLayout) {
                        labelLayout.gravity = Gravity.CENTER_VERTICAL;
                        label.setLayoutParams(labelLayout);
                    }
                    int size = dp(SNAP_KEY_APP_ICON_SIZE_DP);
                    var layout = icon.getLayoutParams();
                    layout.width = size;
                    layout.height = size;
                    icon.setLayoutParams(layout);
                    icon.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    icon.setOutlineProvider(ROUND_ICON_OUTLINE);
                    icon.setClipToOutline(true);
                }

                ResolveInfo app = getItem(position);
                icon.setImageDrawable(app.loadIcon(packages));
                label.setText(app.loadLabel(packages));
                return row;
            }
        };
        showSnapKeyChoices("Open an app", choices, true, index -> {
            var app = apps.get(index).activityInfo;
            saveSnapAction(doublePress, new SnapKeySettings.Action(SnapKeySettings.Type.APP,
                    new ComponentName(app.packageName, app.name)));
        });
    }

    private void showSnapKeyChoices(String title, ListAdapter choices, boolean appPicker,
            java.util.function.IntConsumer select) {
        var dialog = new Dialog(this);
        var panel = column();
        panel.setPadding(dp(20), dp(20), dp(20), dp(16));
        var heading = text(title, 22, foreground);
        heading.setAccessibilityHeading(true);
        panel.addView(heading);

        var list = new ListView(this);
        list.setAdapter(choices);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setOnItemClickListener((parent, view, index, id) -> {
            dialog.dismiss();
            select.accept(index);
        });
        var display = getResources().getDisplayMetrics();
        var listLayout = new LinearLayout.LayoutParams(-1, -2);
        var cancel = styledButton("Cancel", dialog::dismiss, false);
        if (appPicker) {
            int maxListHeight = Math.max(dp(SNAP_KEY_APP_ROW_HEIGHT_DP),
                    Math.min(display.heightPixels * 7 / 10, display.heightPixels - dp(144)));
            listLayout.height = Math.min(dp(SNAP_KEY_APP_ROW_HEIGHT_DP * Math.max(1, choices.getCount()) + 8),
                    maxListHeight);
        } else {
            // Let the action list measure its rows and shrink if the dialog has less room
            listLayout.weight = 1f;
            var cancelLayout = (LinearLayout.LayoutParams) cancel.getLayoutParams();
            cancelLayout.topMargin = dp(SNAP_KEY_ACTION_CANCEL_GAP_DP);
        }
        listLayout.topMargin = dp(8);
        panel.addView(list, listLayout);
        panel.addView(cancel);

        dialog.setContentView(panel);
        dialog.show();
        var window = dialog.getWindow();
        window.setBackgroundDrawable(shape(container, 28));
        window.setLayout(Math.min(dp(appPicker ? 480 : 420), display.widthPixels - dp(32)), -2);
    }

    private void saveSnapAction(boolean doublePress, SnapKeySettings.Action action) {
        var current = SnapKeySettings.read(this);
        updateSnapKey(new SnapKeySettings.Config(current.enabled(),
                doublePress ? current.single() : action, doublePress ? action : current.doublePress()));
    }

    private void updateSnapKey(SnapKeySettings.Config target) {
        snapKeyBusy = true;
        refreshSnapKey();
        new Thread(() -> {
            String error = null;
            try {
                SnapKeySettings.write(this, target);
            } catch (IOException | InterruptedException failure) {
                error = message(failure);
            }
            String result = error;
            runOnUiThread(() -> {
                if (isDestroyed()) {
                    return;
                }
                snapKeyBusy = false;
                refreshSnapKey();
                if (result != null) {
                    Toast.makeText(this, result, Toast.LENGTH_LONG).show();
                }
            });
        }, "snap-key-setting").start();
    }

    private void showActivePatches() {
        var dialog = new Dialog(this);
        var scroll = new ScrollView(this);
        var panel = column();
        panel.setPadding(dp(20), dp(20), dp(20), dp(16));
        scroll.addView(panel);
        dialog.setContentView(scroll);

        var title = text("Active patches", 22, foreground);
        title.setAccessibilityHeading(true);
        var titleLayout = new LinearLayout.LayoutParams(-1, -2);
        titleLayout.bottomMargin = dp(12);
        panel.addView(title, titleLayout);

        var worker = patchRow(panel, "Refresh worker");
        var mvt = patchRow(panel, "MVT Patch");
        var transitions = patchRow(panel, "AppSwitchBoost overwrite");
        var recents = patchRow(panel, "LauncherBooster overwrite");

        var closeLayout = new LinearLayout.LayoutParams(-1, -2);
        closeLayout.topMargin = dp(12);
        panel.addView(styledButton("Close", dialog::dismiss, false), closeLayout);
        dialog.show();
        var window = dialog.getWindow();
        window.setBackgroundDrawable(shape(container, 28));
        window.setLayout(Math.min(dp(420), getResources().getDisplayMetrics().widthPixels - dp(32)), -2);

        new Thread(() -> {
            RefreshModule.PatchStatus status;
            try {
                status = RefreshModule.patchStatus(this);
            } catch (Exception failure) {
                Log.w("FramerateUnlocker", "Could not read the active patches", failure);
                var fail = RefreshModule.PatchState.FAIL;
                status = new RefreshModule.PatchStatus(fail, fail, fail, fail);
            }
            var result = status;
            runOnUiThread(() -> {
                if (dialog.isShowing() && !isDestroyed()) {
                    showPatchState(worker, result.worker());
                    showPatchState(mvt, result.mvt());
                    showPatchState(transitions, result.transitions());
                    showPatchState(recents, result.recents());
                }
            });
        }, "refresh-active-patches").start();
    }

    private TextView patchRow(LinearLayout panel, String label) {
        var row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(44));
        panel.addView(row, new LinearLayout.LayoutParams(-1, -2));
        row.addView(text(label, 15, foreground), new LinearLayout.LayoutParams(0, -2, 1));
        var badge = text("", 13, foreground);
        badge.setGravity(Gravity.CENTER);
        badge.setMinimumWidth(dp(68));
        badge.setPadding(dp(10), dp(4), dp(10), dp(4));
        var badgeLayout = new LinearLayout.LayoutParams(-2, -2);
        badgeLayout.setMarginStart(dp(8));
        row.addView(badge, badgeLayout);
        showPatchState(badge, RefreshModule.PatchState.PENDING);
        return badge;
    }

    private void showPatchState(TextView badge, RefreshModule.PatchState state) {
        boolean darkSurface = Color.luminance(container) < 0.4f;
        int light = switch (state) {
            case OK -> 0xffc7ecc2;
            case PENDING -> 0xffffe39e;
            case FAIL -> 0xffffc5be;
        };
        int dark = switch (state) {
            case OK -> 0xff254429;
            case PENDING -> 0xff513b09;
            case FAIL -> 0xff572a28;
        };
        badge.setText(switch (state) {
            case OK -> "OK";
            case PENDING -> "Pending";
            case FAIL -> "Fail";
        });
        badge.setTextColor(darkSurface ? light : dark);
        badge.setBackground(shape(darkSurface ? dark : light, 16));
    }

    private void updateOverlaySwitch() {
        if (refreshRateOverlay.isChecked() && !Settings.canDrawOverlays(this)) {
            refreshOverlaySwitch();
            try {
                var permission = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                startActivityForResult(permission, REQUEST_REFRESH_RATE_OVERLAY);
            } catch (ActivityNotFoundException failure) {
                Toast.makeText(this, "Open Androidâ€™s display over other apps settings.", Toast.LENGTH_LONG).show();
            }
            return;
        }
        setRefreshOverlayEnabled(refreshRateOverlay.isChecked());
    }

    private void setRefreshOverlayEnabled(boolean enabled) {
        try {
            RefreshRateOverlayService.setEnabled(this, enabled);
        } catch (RuntimeException failure) {
            Toast.makeText(this, "Could not start the refresh-rate overlay.", Toast.LENGTH_LONG).show();
        }
        refreshOverlaySwitch();
    }

    private void refreshOverlaySwitch() {
        if (refreshRateOverlay != null) {
            refreshRateOverlay.setChecked(Settings.canDrawOverlays(this) && RefreshRateOverlayService.enabled(this));
        }
    }

    private void updateRefreshUnlock(Boolean target) {
        if (refreshUnlockBusy) {
            return;
        }

        int rate = RefreshModule.supportedRate(this);
        refreshUnlockBusy = true;
        framerateToggle.setEnabled(false);
        new Thread(() -> {
            try {
                String action = target == null ? "status" : target ? "enable" : "disable";
                boolean enabled = RefreshModule.request(this, action, rate);
                runOnUiThread(() -> finishRefreshUnlock(enabled, null));
            } catch (Exception failure) {
                Log.w("FramerateUnlocker", "Could not update the refresh worker", failure);
                runOnUiThread(() -> finishRefreshUnlock(refreshUnlockEnabled,
                        target == null ? null : message(failure)));
            }
        }, "refresh-module").start();
    }

    private void finishRefreshUnlock(boolean enabled, String notice) {
        if (isDestroyed()) {
            return;
        }

        refreshUnlockBusy = false;
        refreshUnlockEnabled = enabled;
        framerateToggle.setChecked(enabled);
        framerateToggle.setEnabled(RefreshModule.supportedRate(this) > 0);
        if (notice != null) {
            Toast.makeText(this, notice, Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onDestroy() {
        RefreshRateOverlayService.preferences(this).unregisterOnSharedPreferenceChangeListener(overlayListener);
        super.onDestroy();
    }

    private void addShelfSection() {
        var card = settingsCard("Shelf Mod");
        disableDiscover = settingsSwitch("Disable Google Discover");
        enableShelf = settingsSwitch("Replace by OnePlus Shelf");
        card.addView(disableDiscover);
        card.addView(enableShelf);

        disableDiscover.setOnClickListener(view -> updateShelfMode(disableDiscover.isChecked()
                ? ShelfSettings.Mode.DISABLED
                : ShelfSettings.Mode.DISCOVER));
        enableShelf.setOnClickListener(view -> updateShelfMode(enableShelf.isChecked()
                ? ShelfSettings.Mode.SHELF
                : ShelfSettings.Mode.DISABLED));
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshOverlaySwitch();
        if (RefreshModule.supportedRate(this) > 0) {
            updateRefreshUnlock(null);
        }
        if (!editorDirty && !paletteApplying) {
            var active = new String[fields.length];
            for (int i = 0; i < active.length; i++) {
                active[i] = PaletteColors.hex(systemAccent(i));
            }
            showEditorColors(active);
        }
        if (!shelfUpdating) {
            showShelfMode(ShelfSettings.currentMode(getContentResolver()));
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (editorDirty && !paletteApplying) {
            outState.putStringArray(EDITOR_COLORS, editorColors());
        }
    }

    private String[] editorColors() {
        var colors = new String[fields.length];
        for (int i = 0; i < colors.length; i++) {
            colors[i] = fields[i].getText().toString();
        }
        return colors;
    }

    private void updateShelfMode(ShelfSettings.Mode mode) {
        shelfUpdating = true;
        showShelfMode(mode);
        new Thread(() -> {
            String error = null;
            try {
                ShelfSettings.apply(getContentResolver(), mode);
            } catch (Exception failure) {
                error = message(failure);
            }

            var actual = ShelfSettings.currentMode(getContentResolver());
            String result = error;
            runOnUiThread(() -> {
                if (!isDestroyed()) {
                    shelfUpdating = false;
                    showShelfMode(actual);
                }
                if (result != null) {
                    Toast.makeText(getApplicationContext(), result, Toast.LENGTH_LONG).show();
                }
            });
        }, "shelf-setting").start();
    }

    private void showShelfMode(ShelfSettings.Mode mode) {
        boolean discoverDisabled = mode != ShelfSettings.Mode.DISCOVER;
        disableDiscover.setChecked(discoverDisabled);
        disableDiscover.setEnabled(!shelfUpdating);
        enableShelf.setChecked(mode == ShelfSettings.Mode.SHELF);
        enableShelf.setEnabled(!shelfUpdating && discoverDisabled);
        enableShelf.setAlpha(discoverDisabled ? 1f : 0.45f);
    }

    private LinearLayout settingsCard(String title) {
        heading(title);
        var card = column();
        card.setBackground(shape(container, 22));
        card.setPadding(dp(12), dp(4), dp(12), dp(12));
        content.addView(card);
        return card;
    }

    private Switch settingsSwitch(String label) {
        var toggle = new Switch(this);
        toggle.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        toggle.setIncludeFontPadding(false);
        toggle.setText(label);
        toggle.setTextColor(foreground);
        toggle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        toggle.setMinHeight(dp(52));
        return toggle;
    }

    private record SystemUiSwitch(Switch toggle, TextView description, String key, String help,
            SystemUiSettings.Mod mod) {
    }

    private void addSystemUiSwitch(LinearLayout card, String label, String key, String help,
            SystemUiSettings.Mod mod) {
        var toggle = settingsSwitch(label);
        var description = text("", 14, supporting);
        var binding = new SystemUiSwitch(toggle, description, key, help, mod);
        systemUiSwitches.add(binding);
        refreshSystemUiSwitch(binding);

        toggle.setOnClickListener(view -> updateSystemUiSwitch(toggle, key));
        card.addView(toggle);
        card.addView(description);
    }

    private void checkSystemUiSupport() {
        var mods = SystemUiSettings.Mod.values();
        if (systemUiSupported.size() == mods.length) {
            return;
        }

        new Thread(() -> {
            var supported = new EnumMap<SystemUiSettings.Mod, Boolean>(SystemUiSettings.Mod.class);
            for (var mod : mods) {
                supported.put(mod, SystemUiSettings.supportsMod(this, mod));
            }
            runOnUiThread(() -> {
                if (!isDestroyed()) {
                    systemUiSupported.putAll(supported);
                    Log.i("ShewiCompat", "System UI: " + supported);
                    systemUiSwitches.forEach(this::refreshSystemUiSwitch);
                }
            });
        }, "system-ui-compatibility").start();
    }

    private void refreshSystemUiSwitch(SystemUiSwitch binding) {
        Boolean result = systemUiSupported.get(binding.mod());
        boolean supported = Boolean.TRUE.equals(result);
        binding.toggle().setChecked(supported && SystemUiSettings.isEnabled(this, binding.key()));
        binding.toggle().setEnabled(supported);
        binding.description().setText(result == null
                ? "Checking System UI compatibility…"
                : supported ? binding.help() : "This tweak requires a compatible System UI build.");
    }

    private void updateSystemUiSwitch(Switch toggle, String key) {
        boolean enabled = toggle.isChecked();
        toggle.setEnabled(false);
        new Thread(() -> {
            String error = null;
            try {
                RootPalette.runCommand("/system/bin/settings put global " + key
                        + (enabled ? " 1" : " 0"));
                if (SystemUiSettings.isEnabled(this, key) != enabled) {
                    error = "Could not save this System UI setting.";
                }
            } catch (Exception failure) {
                error = message(failure);
            }

            String result = error;
            runOnUiThread(() -> {
                if (!isDestroyed()) {
                    toggle.setChecked(SystemUiSettings.isEnabled(this, key));
                    toggle.setEnabled(true);
                }
                if (result != null) {
                    Toast.makeText(getApplicationContext(), result, Toast.LENGTH_LONG).show();
                }
            });
        }, "system-ui-setting").start();
    }

    private int systemRole(String role, boolean dark) {
        String name = "system_" + role + (dark ? "_dark" : "_light");
        return getColor(getResources().getIdentifier(name, "color", "android"));
    }

    private TextView text(String value, int size, int color) {
        var view = new TextView(this);
        view.setText(value);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        view.setTextColor(color);
        return view;
    }

    private void heading(String title) {
        var heading = text(title, 14, primary);
        heading.setTypeface(android.graphics.Typeface.create("sans-serif-medium", 0));
        heading.setAccessibilityHeading(true);
        heading.setPadding(dp(2), dp(14), 0, dp(SECTION_TITLE_BOTTOM_DP));
        content.addView(heading);
    }

    private void importPreviousPalette() {
        if (drafts.getBoolean("importedPreviousPalette", false)) {
            return;
        }

        try {
            getPackageManager().getPackageInfo(
                    PaletteCommand.PREVIOUS_PACKAGE, PackageManager.PackageInfoFlags.of(0));
        } catch (PackageManager.NameNotFoundException noPreviousInstall) {
            return;
        }

        setBusy(true, "Importing palette settings…");
        new Thread(() -> {
            try {
                var previous = new JSONObject(RootPalette.run(this, "import"));
                runOnUiThread(() -> applyImportedPreferences(previous));
            } catch (Exception failure) {
                runOnUiThread(() -> setBusy(false, "Palette import failed. " + message(failure)));
            }
        }, "palette-import").start();
    }

    private void applyImportedPreferences(JSONObject previous) {
        if (isDestroyed()) {
            return;
        }

        var saved = drafts.edit().putBoolean("importedPreviousPalette", true);
        if (previous.has("syncIcons")) {
            boolean checked = previous.optBoolean("syncIcons");
            saved.putBoolean("syncIcons", checked);
            if (syncIcons != null) {
                syncIcons.setChecked(checked);
            }
        }
        saved.apply();
        setBusy(false, "Palette settings imported");
    }

    private void addColorField(int index, String initial) {
        var row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(58));

        var label = text(LABELS[index], 16, foreground);
        row.addView(label, new LinearLayout.LayoutParams(0, -2, 1));

        EditText field = hexField();
        field.setId(View.generateViewId());
        label.setLabelFor(field.getId());
        row.addView(field, new LinearLayout.LayoutParams(dp(112), dp(48)));
        fields[index] = field;

        var swatch = new View(this);
        swatch.setContentDescription("Pick " + LABELS[index].toLowerCase(java.util.Locale.ROOT) + " color");
        swatch.setFocusable(true);
        swatch.setOnClickListener(view -> pickColor(index));
        var swatchLayout = new LinearLayout.LayoutParams(dp(48), dp(48));
        swatchLayout.setMarginStart(dp(10));
        row.addView(swatch, swatchLayout);
        swatches[index] = swatch;

        onEdit(field, value -> {
            editorDirty = true;
            try {
                int color = PaletteColors.parse(value);
                setSwatch(swatch, color);
            } catch (IllegalArgumentException incomplete) {
                setSwatch(swatch, Color.TRANSPARENT);
            }
        });

        field.setText(initial);
        colorRows.addView(row);
    }

    private int systemAccent(int index) {
        String name = PaletteCommand.EDITOR_ACCENTS.get(index);
        int resource = getResources().getIdentifier(name, "color", "android");
        return resource == 0 ? PaletteColors.DEFAULTS[index] : getColor(resource);
    }

    private void pickColor(int index) {
        int initial;
        try {
            initial = PaletteColors.parse(fields[index].getText().toString());
        } catch (IllegalArgumentException incomplete) {
            initial = systemAccent(index);
        }

        var dialog = new Dialog(this);
        var scroll = new ScrollView(this);
        var editor = column();
        editor.setPadding(dp(20), dp(20), dp(20), dp(16));
        editor.setFocusableInTouchMode(true);
        scroll.addView(editor);
        dialog.setContentView(scroll);

        var title = text(LABELS[index] + " color", 22, foreground);
        title.setAccessibilityHeading(true);
        editor.addView(title);

        var sample = new LinearLayout(this);
        sample.setGravity(Gravity.CENTER_VERTICAL);
        var sampleLayout = new LinearLayout.LayoutParams(-1, -2);
        sampleLayout.topMargin = dp(12);
        editor.addView(sample, sampleLayout);

        var preview = new View(this);
        sample.addView(preview, new LinearLayout.LayoutParams(dp(48), dp(48)));
        var hex = hexField();
        hex.setContentDescription("Hex color");
        var hexLayout = new LinearLayout.LayoutParams(0, dp(48), 1);
        hexLayout.setMarginStart(dp(12));
        sample.addView(hex, hexLayout);
        hex.setText(PaletteColors.hex(initial));
        setSwatch(preview, initial);

        boolean[] updating = { false };
        var picker = new ColorPickerView(this, initial, color -> {
            updating[0] = true;
            setSwatch(preview, color);
            hex.setText(PaletteColors.hex(color));
            updating[0] = false;
        });
        var pickerLayout = new LinearLayout.LayoutParams(-1, dp(200));
        pickerLayout.topMargin = dp(10);
        editor.addView(picker, pickerLayout);

        onEdit(hex, value -> {
            if (updating[0]) {
                return;
            }
            try {
                int color = PaletteColors.parse(value);
                picker.setColor(color);
                setSwatch(preview, color);
            } catch (IllegalArgumentException incomplete) {
                setSwatch(preview, Color.TRANSPARENT);
            }
        });

        var buttons = new LinearLayout(this);
        editor.addView(buttons);
        addButton(buttons, styledButton("Cancel", dialog::dismiss, false), false);
        addButton(buttons, styledButton("Use color", () -> {
            try {
                fields[index].setText(PaletteColors.hex(PaletteColors.parse(hex.getText().toString())));
                dialog.dismiss();
            } catch (IllegalArgumentException error) {
                hex.setError(error.getMessage());
            }
        }, true), true);

        dialog.show();
        var window = dialog.getWindow();
        window.setBackgroundDrawable(shape(container, 28));
        window.setLayout(Math.min(dp(420), getResources().getDisplayMetrics().widthPixels - dp(32)), -2);
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        editor.requestFocus();
    }

    private EditText hexField() {
        var field = new EditText(this);
        field.setSingleLine(true);
        field.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        field.setTextColor(foreground);
        field.setHintTextColor(supporting);
        field.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
                | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setTypeface(android.graphics.Typeface.MONOSPACE);
        field.setFilters(new InputFilter[] { new InputFilter.LengthFilter(7) });
        field.setHint("#RRGGBB");
        field.setPadding(dp(10), 0, dp(10), 0);
        field.setBackground(shape(fieldBackground, 12));
        return field;
    }

    private static void onEdit(EditText field, java.util.function.Consumer<String> edit) {
        field.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence value, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence value, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable value) {
                edit.accept(value.toString());
            }
        });
    }

    private void setSwatch(View view, int color) {
        var background = shape(color, 14);
        background.setStroke(dp(1), outline);
        view.setBackground(background);
    }

    private void openImagePicker() {
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("image/*");
        try {
            startActivityForResult(picker, PICK_IMAGE);
        } catch (android.content.ActivityNotFoundException missingProvider) {
            setStatus("The Android file picker is unavailable.");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent result) {
        super.onActivityResult(requestCode, resultCode, result);
        if (requestCode == REQUEST_REFRESH_RATE_OVERLAY) {
            if (Settings.canDrawOverlays(this)) {
                setRefreshOverlayEnabled(true);
            }
            return;
        }
        if (requestCode != PICK_IMAGE || resultCode != RESULT_OK || result == null || result.getData() == null) {
            return;
        }

        Uri uri = result.getData();
        setBusy(true, "Reading image…");
        new Thread(() -> {
            try {
                int[] colors = extract(uri);
                runOnUiThread(() -> {
                    if (isDestroyed()) {
                        return;
                    }
                    for (int i = 0; i < fields.length; i++) {
                        fields[i].setText(PaletteColors.hex(colors[i]));
                    }
                    setBusy(false, "Palette filled from image");
                });
            } catch (IOException | RuntimeException error) {
                runOnUiThread(() -> setBusy(false, "Could not read the image. " + message(error)));
            }
        }, "palette-image").start();
    }

    private int[] extract(Uri uri) throws IOException {
        var source = ImageDecoder.createSource(getContentResolver(), uri);
        Bitmap bitmap = ImageDecoder.decodeBitmap(source, (decoder, info, ignored) -> {
            int width = info.getSize().getWidth();
            int height = info.getSize().getHeight();
            double scale = Math.min(1, (double) SAMPLE_SIZE / Math.max(width, height));
            decoder.setTargetSize(Math.max(1, (int) Math.round(width * scale)),
                    Math.max(1, (int) Math.round(height * scale)));
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB));
        });

        try {
            int[] pixels = new int[bitmap.getWidth() * bitmap.getHeight()];
            bitmap.getPixels(pixels, 0, bitmap.getWidth(), 0, 0, bitmap.getWidth(), bitmap.getHeight());
            return PaletteColors.fromPixels(pixels);
        } finally {
            bitmap.recycle();
        }
    }

    private void showCurrentMode() {
        String json = Settings.Secure.getString(getContentResolver(), PaletteCommand.SETTING);
        if (json == null) {
            setPinButton(false);
            return;
        }

        try {
            JSONObject theme = new JSONObject(json);
            if ("preset".equals(theme.optString(PaletteCommand.SOURCE))) {
                String seed = theme.optString(PaletteCommand.PALETTE).replaceFirst("(?i)^#?ff(?=[0-9a-f]{6}$)", "");
                setPinButton(true);
                setStatus("Pinned palette" + (seed.matches("(?i)[0-9a-f]{6}") ? " #" + seed : ""));
            } else {
                setPinButton(false);
                setStatus("Following wallpaper");
            }
        } catch (JSONException ignored) {
            setPinButton(false);
            setStatus("");
        }
    }

    private boolean palettePinned() {
        String json = Settings.Secure.getString(getContentResolver(), PaletteCommand.SETTING);
        if (json == null) {
            return false;
        }
        try {
            return "preset".equals(new JSONObject(json).optString(PaletteCommand.SOURCE));
        } catch (JSONException ignored) {
            return false;
        }
    }

    private void setPinButton(boolean pinned) {
        paletteIsPinned = pinned;
        if (pinButton != null) {
            pinButton.setText(pinned ? "Pinned" : "Pin current");
            pinButton.setEnabled(!busy && !pinned);
            pinButton.setAlpha(busy || pinned ? 0.55f : 1f);
        }
    }

    private void applyCustom() {
        String[] args = { "custom", "", "", "" };
        boolean valid = true;
        for (int i = 0; i < fields.length; i++) {
            try {
                args[i + 1] = PaletteColors.hex(PaletteColors.parse(fields[i].getText().toString()));
            } catch (IllegalArgumentException incomplete) {
                fields[i].setError(incomplete.getMessage());
                valid = false;
            }
        }
        if (valid) {
            if (syncIcons != null && syncIcons.isChecked()) {
                args = java.util.Arrays.copyOf(args, 5);
                args[4] = "sync-icons";
            }
            changeMode(args);
        }
    }

    private void changeMode(String... args) {
        paletteApplying = true;
        setBusy(true, "Applying palette…");
        new Thread(() -> {
            try {
                var result = new JSONObject(RootPalette.run(this, args));
                if (!args[0].equals("automatic")) {
                    PaletteBootReceiver.watch(this);
                }
                var values = result.optJSONArray("colors");
                String[] colors = values == null ? null : new String[fields.length];
                if (colors != null) {
                    for (int i = 0; i < colors.length; i++) {
                        colors[i] = values.getString(i);
                    }
                }
                runOnUiThread(() -> finishMode(result.optString("message"), colors));
            } catch (Exception error) {
                runOnUiThread(() -> finishMode(message(error), null));
            }
        }, "palette-apply").start();
    }

    private void finishMode(String status, String[] colors) {
        paletteApplying = false;
        if (isDestroyed()) {
            Toast.makeText(getApplicationContext(), status, Toast.LENGTH_SHORT).show();
            return;
        }
        if (colors != null) {
            showEditorColors(colors);
        }
        setPinButton(palettePinned());
        setBusy(false, status);
    }

    private void showEditorColors(String[] colors) {
        for (int i = 0; i < fields.length; i++) {
            if (!colors[i].contentEquals(fields[i].getText())) {
                fields[i].setText(colors[i]);
            }
        }
        editorDirty = false;
    }

    private static String message(Exception error) {
        return error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
    }

    private void setBusy(boolean busy, String message) {
        if (isDestroyed()) {
            return;
        }

        this.busy = busy;
        for (Button button : actions) {
            boolean pinnedButton = button == pinButton && paletteIsPinned;
            button.setEnabled(!busy && !pinnedButton);
            button.setAlpha(busy || pinnedButton ? 0.55f : 1f);
        }
        if (syncIcons != null) {
            syncIcons.setEnabled(!busy);
        }
        for (int i = 0; i < fields.length; i++) {
            fields[i].setEnabled(!busy);
            swatches[i].setEnabled(!busy);
        }
        setStatus(message);
        if (!busy && paletteAppearanceChanged) {
            refreshPaletteAppearance();
        }
    }

    private void setStatus(String message) {
        status.setText(message);
    }

    private Button button(String text, Runnable click, boolean filled) {
        Button button = styledButton(text, click, filled);
        actions.add(button);
        return button;
    }

    private Button styledButton(String text, Runnable click, boolean filled) {
        var button = new Button(this);
        button.setText(text);
        button.setAllCaps(false);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        button.setTextColor(filled ? onPrimary : primary);
        button.setStateListAnimator(null);
        button.setMinimumHeight(dp(48));
        button.setMinHeight(dp(48));
        button.setPadding(dp(14), dp(4), dp(14), dp(4));
        int tint = filled ? onPrimary : primary;
        var background = shape(filled ? primary : fieldBackground, 26);
        button.setBackground(new RippleDrawable(
                ColorStateList.valueOf((tint & 0x00ffffff) | 0x29000000), background, null));
        button.setOnClickListener(view -> click.run());
        button.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, -2));
        return button;
    }

    private void addButton(LinearLayout row, Button button, boolean gap) {
        var lp = new LinearLayout.LayoutParams(0, -2, 1);
        if (gap) {
            lp.setMarginStart(dp(8));
        }
        row.addView(button, lp);
    }

    private GradientDrawable shape(int color, int radius) {
        var shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private LinearLayout column() {
        var layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
