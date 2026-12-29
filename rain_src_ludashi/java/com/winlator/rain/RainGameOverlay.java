package com.winlator.rain;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.winlator.cmod.ControlsEditorActivity;
import com.winlator.cmod.inputcontrols.ControlElement;
import com.winlator.cmod.inputcontrols.ControlsProfile;
import com.winlator.cmod.inputcontrols.GamepadState;
import com.winlator.cmod.inputcontrols.InputControlsManager;
import com.winlator.cmod.widget.FrameRating;
import com.winlator.cmod.widget.InputControlsView;
import com.winlator.cmod.widget.TouchpadView;
import com.winlator.cmod.widget.XServerRendererView;
import com.winlator.cmod.winhandler.WinHandler;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * In-game Rain Frontier overlay mounted inside Ludashi's XServerDisplayActivity (Client mode):
 * - Floating cyan ☰ button (auto-dims after 3s)
 * - Guild-Stone RainDashboardDrawer (identical to Launcher Dashboard)
 * - Auto-loads & shows bundled "Virtual Gamepad" (controls-3.icp)
 * - Smooth Free Camera (swipe anywhere on empty screen -> right analog stick via FakeInput/WinHandler)
 * - Live Fullscreen / 16:9 Fit, HUD, Opacity, Scale, Camera Sensitivity, Return to Launcher
 */
public final class RainGameOverlay implements RainDashboardDrawer.Host {
    private static final String TAG = "RainGameOverlay";
    private static final int VIRTUAL_GAMEPAD_ID = 3;
    public static final int REQ_IMPORT_LAYOUT = 9913;
    private static volatile boolean sessionActive = false;
    private volatile boolean editingControls = false;

    public static boolean isSessionActive() {
        return sessionActive;
    }

    public static void clearSessionActive() {
        sessionActive = false;
    }

    public interface Actions {
        void showVirtualGamepad(ControlsProfile profile);
        void hideVirtualGamepad();
        void returnToLauncher();
    }

    private final Activity activity;
    private final FrameLayout rootView;
    private final XServerRendererView renderer;
    private final TouchpadView touchpadView;
    private final InputControlsView inputControlsView;
    private final FrameRating frameRating;
    private final InputControlsManager inputControlsManager;
    private final SharedPreferences prefs;
    private final Actions actions;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final String rainRootDir;
    private final String gameFolder;
    private final String resolutionLabel;
    private final RainDeviceProfile autoProfile;

    private TextView menuFloatBtn;
    private TextView kbdFloatBtn;
    private RainDashboardDrawer drawer;
    private ControlsProfile gamepadProfile;
    private final Map<ControlElement, Float> baseScales = new HashMap<>();

    // Free camera swipe state (pure right-stick input injection — anti-cheat safe!)
    private boolean touchDragCam;
    private float camSens;
    private boolean invertY;
    private final int touchSlop;
    private int camPtr = -1;
    private float camDownX, camDownY, camLastX, camLastY;
    private boolean camMoved;
    private final Runnable camStopRun = this::stopFreeCamStick;

    // Auto-return to Launcher when client.exe exits (Quit, Language Switch, Options, Disconnect)
    // so users never get stuck on an empty Winlator desktop.
    private static final long WATCHDOG_INTERVAL_MS = 1500L;
    private static final int WATCHDOG_MISS_THRESHOLD = 2;
    private volatile boolean watchdogStopped = false;
    private volatile boolean seenClientExe = false;
    private int clientMissCount = 0;
    private final java.util.concurrent.ExecutorService watchdogExec =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    private final Runnable clientWatchdogRun = new Runnable() {
        @Override
        public void run() {
            if (watchdogStopped || !sessionActive || watchdogExec.isShutdown()) return;
            if (editingControls) {
                handler.postDelayed(clientWatchdogRun, WATCHDOG_INTERVAL_MS);
                return;
            }
            watchdogExec.execute(() -> {
                if (watchdogStopped || !sessionActive || editingControls) return;
                boolean alive = RainRuntimeSetup.isClientExeRunning();
                handler.post(() -> {
                    if (watchdogStopped || !sessionActive) return;
                    if (editingControls) {
                        handler.postDelayed(clientWatchdogRun, WATCHDOG_INTERVAL_MS);
                        return;
                    }
                    if (alive) {
                        seenClientExe = true;
                        clientMissCount = 0;
                    } else if (seenClientExe) {
                        clientMissCount++;
                        if (clientMissCount >= WATCHDOG_MISS_THRESHOLD) {
                            Log.i(TAG, "client.exe exited — returning cleanly to Launcher");
                            watchdogStopped = true;
                            clearSessionActive();
                            actions.returnToLauncher();
                            return;
                        }
                    }
                    handler.postDelayed(clientWatchdogRun, WATCHDOG_INTERVAL_MS);
                });
            });
        }
    };

    private final Runnable dimTriggerRun = () -> {
        if (drawer == null || !drawer.isOpen()) {
            if (menuFloatBtn != null) menuFloatBtn.animate().alpha(0.38f).setDuration(400).start();
            if (kbdFloatBtn != null) kbdFloatBtn.animate().alpha(0.38f).setDuration(400).start();
        }
    };

    public RainGameOverlay(Activity activity, FrameLayout rootView,
                           XServerRendererView renderer, TouchpadView touchpadView,
                           InputControlsView inputControlsView, FrameRating frameRating,
                           InputControlsManager inputControlsManager,
                           Intent intent, Actions actions) {
        this.activity = activity;
        this.rootView = rootView;
        this.renderer = renderer;
        this.touchpadView = touchpadView;
        this.inputControlsView = inputControlsView;
        this.frameRating = frameRating;
        this.inputControlsManager = inputControlsManager;
        this.actions = actions;
        this.prefs = activity.getSharedPreferences(RainDashboardDrawer.PREFS_NAME, Context.MODE_PRIVATE);
        this.rainRootDir = intent.getStringExtra("rain_root_dir");
        String execPath = intent.getStringExtra("exec_path");
        this.gameFolder = execPath != null ? new File(execPath).getParent() : null;
        this.resolutionLabel = intent.getStringExtra("rain_res_label") != null
                ? intent.getStringExtra("rain_res_label") : "1280x720";
        this.autoProfile = RainDeviceProfile.detect(activity);
        this.touchSlop = Math.max(8, ViewConfiguration.get(activity).getScaledTouchSlop());

        mount(intent);
    }

    private void mount(Intent intent) {
        sessionActive = true;
        float d = activity.getResources().getDisplayMetrics().density;

        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
            try {
                activity.getWindow().setSustainedPerformanceMode(true);
            } catch (Throwable ignored) {}
        }

        if (renderer != null) {
            renderer.setCursorVisible(false);
        }

        // Respect Dashboard Aspect Ratio (16:9 Fit default = false!)
        boolean fs = intent.getBooleanExtra("rain_fullscreen",
                prefs.getBoolean(RainDashboardDrawer.KEY_FULLSCREEN, false));
        applyFullscreenState(fs);

        applyHudSettings(
                prefs.getBoolean(RainDashboardDrawer.KEY_HUD_ENABLED, false),
                prefs.getBoolean(RainDashboardDrawer.KEY_HUD_FPS, false),
                prefs.getBoolean(RainDashboardDrawer.KEY_HUD_CPU, false),
                prefs.getBoolean(RainDashboardDrawer.KEY_HUD_RAM, false),
                prefs.getBoolean(RainDashboardDrawer.KEY_HUD_BAT, false));

        if (touchpadView != null) {
            touchpadView.setSimTouchScreen(true);
            touchpadView.setEnabled(true);
            touchpadView.setPointerButtonLeftEnabled(true);
            touchpadView.setPointerButtonRightEnabled(true);
        }

        touchDragCam = prefs.getBoolean(RainDashboardDrawer.KEY_TOUCH_DRAG_CAM, true);
        camSens = prefs.getInt(RainDashboardDrawer.KEY_CAM_SENS, 10) / 10f;
        invertY = prefs.getBoolean(RainDashboardDrawer.KEY_INVERT_Y, false);

        gamepadProfile = findVirtualGamepadProfile();
        boolean padVis = prefs.getBoolean(RainDashboardDrawer.KEY_PAD_VISIBLE, true);
        boolean autoHide = prefs.getBoolean(RainDashboardDrawer.KEY_AUTO_HIDE_PAD, false);
        boolean padHaptics = prefs.getBoolean(RainDashboardDrawer.KEY_PAD_HAPTICS, true);
        androidx.preference.PreferenceManager.getDefaultSharedPreferences(activity)
                .edit().putBoolean("touchscreen_haptics_enabled", padHaptics).apply();
        int opacityPct = prefs.getInt(RainDashboardDrawer.KEY_PAD_OPACITY, 45);
        int scalePct = prefs.getInt(RainDashboardDrawer.KEY_PAD_SCALE, 100);
        applyVirtualPadSettings(padVis, autoHide, opacityPct, scalePct);

        drawer = new RainDashboardDrawer(activity, rootView, prefs, this);

        menuFloatBtn = new TextView(activity);
        menuFloatBtn.setText("\u2630");
        menuFloatBtn.setTextColor(0xFF27C7E8);
        menuFloatBtn.setShadowLayer(4f, 0f, 0f, 0xFF003B3B);
        menuFloatBtn.setTextSize(15.5f);
        menuFloatBtn.setTypeface(null, Typeface.BOLD);
        menuFloatBtn.setGravity(Gravity.CENTER);
        menuFloatBtn.setIncludeFontPadding(false);
        menuFloatBtn.setPadding(0, 0, 0, 0);
        menuFloatBtn.setElevation(12f * d);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xDC1B1816);
        bg.setCornerRadius(16f * d);
        menuFloatBtn.setBackground(bg);
        menuFloatBtn.setOnClickListener(v -> {
            wakeMenuTrigger();
            drawer.toggle();
        });
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                Math.round(44 * d), Math.round(34 * d), Gravity.TOP | Gravity.END);
        lp.topMargin = Math.round(12 * d);
        lp.rightMargin = Math.round(18 * d);
        rootView.addView(menuFloatBtn, lp);

        kbdFloatBtn = new TextView(activity);
        kbdFloatBtn.setText("\u2328");
        kbdFloatBtn.setTextColor(0xFFE5E5E5);
        kbdFloatBtn.setShadowLayer(4f, 0f, 0f, 0xFF000000);
        kbdFloatBtn.setTextSize(15f);
        kbdFloatBtn.setTypeface(null, Typeface.BOLD);
        kbdFloatBtn.setGravity(Gravity.CENTER);
        kbdFloatBtn.setIncludeFontPadding(false);
        kbdFloatBtn.setPadding(0, 0, 0, 0);
        kbdFloatBtn.setElevation(12f * d);
        GradientDrawable kbg = new GradientDrawable();
        kbg.setColor(0xDC1B1816);
        kbg.setCornerRadius(16f * d);
        kbdFloatBtn.setBackground(kbg);
        kbdFloatBtn.setOnClickListener(v -> {
            wakeMenuTrigger();
            toggleKeyboardWithDelay(0L);
        });
        FrameLayout.LayoutParams klp = new FrameLayout.LayoutParams(
                Math.round(44 * d), Math.round(34 * d), Gravity.TOP | Gravity.END);
        klp.topMargin = Math.round(12 * d);
        klp.rightMargin = Math.round(70 * d);
        rootView.addView(kbdFloatBtn, klp);
        wakeMenuTrigger();
        watchdogStopped = false;
        seenClientExe = false;
        clientMissCount = 0;
        handler.postDelayed(clientWatchdogRun, 5000L);

        Log.i(TAG, "Mounted (Ludashi): fs=" + fs
                + " padProfile=" + (gamepadProfile != null ? gamepadProfile.getName() : "none")
                + " padVis=" + padVis + " freeCam=" + touchDragCam + " sens=" + camSens);
    }

    private void applyFullscreenState(boolean wantFs) {
        if (renderer != null && renderer.isFullscreen() != wantFs) {
            renderer.toggleFullscreen();
        }
        if (touchpadView != null) touchpadView.requestLayout();
    }

    public boolean handleUnhandledTouch(MotionEvent event) {
        if (!touchDragCam || gamepadProfile == null || inputControlsView == null) return false;
        if (drawer != null && drawer.isOpen()) return false;

        int actionMasked = event.getActionMasked();
        int actionIndex = event.getActionIndex();
        int pointerId = event.getPointerId(actionIndex);

        switch (actionMasked) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN:
                if (camPtr < 0) {
                    camPtr = pointerId;
                    camDownX = camLastX = event.getX(actionIndex);
                    camDownY = camLastY = event.getY(actionIndex);
                    camMoved = false;
                }
                return false;
            case MotionEvent.ACTION_MOVE: {
                if (camPtr < 0) return false;
                int idx = event.findPointerIndex(camPtr);
                if (idx < 0) return false;
                float x = event.getX(idx);
                float y = event.getY(idx);
                if (!camMoved) {
                    float dist = (float) Math.hypot(x - camDownX, y - camDownY);
                    if (dist <= touchSlop) return false;
                    camMoved = true;
                    camLastX = x;
                    camLastY = y;
                    cancelPendingTouchpadTap();
                    if (renderer != null) renderer.setCursorVisible(false);
                    return true;
                }
                float invD = 1f / Math.max(1f, activity.getResources().getDisplayMetrics().density);
                float dxDp = (x - camLastX) * invD;
                float dyDp = (y - camLastY) * invD;
                camLastX = x;
                camLastY = y;

                float absX = Math.abs(dxDp);
                float absY = Math.abs(dyDp);
                float gain = 0.095f * camSens;
                float rx = 0f;
                float ry = 0f;
                if (absX > 0.4f) {
                    float magX = clamp(0.32f + absX * gain, 0.32f, 1f);
                    rx = dxDp > 0 ? magX : -magX;
                }
                if (absY > 0.4f) {
                    float sdy = invertY ? -dyDp : dyDp;
                    float magY = clamp(0.32f + absY * gain, 0.32f, 1f);
                    ry = sdy > 0 ? magY : -magY;
                }
                if (rx != 0f || ry != 0f) {
                    setRightStick(rx, ry);
                    handler.removeCallbacks(camStopRun);
                    handler.postDelayed(camStopRun, 160L);
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
            case MotionEvent.ACTION_CANCEL:
                if (pointerId == camPtr || actionMasked == MotionEvent.ACTION_CANCEL) {
                    boolean wasDrag = camMoved;
                    camPtr = -1;
                    camMoved = false;
                    handler.removeCallbacks(camStopRun);
                    if (wasDrag) {
                        stopFreeCamStick();
                        return true;
                    }
                }
                return false;
        }
        return false;
    }

    private void cancelPendingTouchpadTap() {
        if (touchpadView == null) return;
        long now = android.os.SystemClock.uptimeMillis();
        MotionEvent cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0);
        try {
            touchpadView.onTouchEvent(cancel);
        } finally {
            cancel.recycle();
        }
    }

    private void setRightStick(float rx, float ry) {
        if (gamepadProfile == null || inputControlsView == null) return;
        GamepadState state = gamepadProfile.getGamepadState();
        state.thumbRX = rx;
        state.thumbRY = ry;
        if (inputControlsView.getXServer() != null) {
            WinHandler wh = inputControlsView.getXServer().getWinHandler();
            if (wh != null) wh.sendGamepadState();
        }
    }

    private void stopFreeCamStick() {
        setRightStick(0f, 0f);
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private void wakeMenuTrigger() {
        handler.removeCallbacks(dimTriggerRun);
        if (menuFloatBtn != null) menuFloatBtn.animate().alpha(1f).setDuration(150).start();
        if (kbdFloatBtn != null) kbdFloatBtn.animate().alpha(1f).setDuration(150).start();
        handler.postDelayed(dimTriggerRun, 3000L);
    }

    private void toggleKeyboardWithDelay(long delayMs) {
        Runnable run = () -> {
            try {
                if (renderer != null) renderer.requestFocus();
                else if (touchpadView != null) touchpadView.requestFocus();
                android.view.inputmethod.InputMethodManager imm =
                        (android.view.inputmethod.InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) {
                    imm.toggleSoftInput(android.view.inputmethod.InputMethodManager.SHOW_FORCED, 0);
                }
            } catch (Throwable t) {
                Log.w(TAG, "toggleKeyboard failed: " + t.getMessage());
            }
        };
        if (delayMs > 0L) handler.postDelayed(run, delayMs);
        else run.run();
    }

    public boolean onBackPressed() {
        if (drawer == null) return false;
        wakeMenuTrigger();
        if (drawer.isOpen()) drawer.close();
        else drawer.open();
        return true;
    }

    public void onControlsEdited() {
        editingControls = false;
        inputControlsManager.loadProfiles(true);
        baseScales.clear();
        gamepadProfile = findVirtualGamepadProfile();
        applyVirtualPadSettings(
                prefs.getBoolean(RainDashboardDrawer.KEY_PAD_VISIBLE, true),
                prefs.getBoolean(RainDashboardDrawer.KEY_AUTO_HIDE_PAD, false),
                prefs.getInt(RainDashboardDrawer.KEY_PAD_OPACITY, 45),
                prefs.getInt(RainDashboardDrawer.KEY_PAD_SCALE, 100));
    }

    public void onLayoutFilePicked(Intent data) {
        if (data == null || data.getData() == null || inputControlsManager == null) return;
        android.net.Uri uri = data.getData();
        try (java.io.InputStream is = activity.getContentResolver().openInputStream(uri)) {
            if (is == null) throw new java.io.IOException("Cannot open file");
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) != -1) bos.write(buf, 0, n);
            org.json.JSONObject json = new org.json.JSONObject(bos.toString("UTF-8"));
            inputControlsManager.loadProfiles(true);
            ControlsProfile imported = inputControlsManager.importProfile(json);
            if (imported != null) {
                prefs.edit().putInt(RainDashboardDrawer.KEY_PAD_PROFILE_ID, imported.id).apply();
                onPadProfileChanged(imported.id);
                Toast.makeText(activity, "Layout imported: " + imported.getName(), Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(activity, "Invalid .icp layout file", Toast.LENGTH_SHORT).show();
            }
        } catch (Throwable t) {
            Toast.makeText(activity, "Import failed: " + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    public void destroy() {
        watchdogStopped = true;
        sessionActive = false;
        handler.removeCallbacks(clientWatchdogRun);
        handler.removeCallbacks(dimTriggerRun);
        handler.removeCallbacks(camStopRun);
        watchdogExec.shutdownNow();
    }

    private ControlsProfile findVirtualGamepadProfile() {
        if (inputControlsManager == null) return null;
        int prefId = prefs.getInt(RainDashboardDrawer.KEY_PAD_PROFILE_ID, VIRTUAL_GAMEPAD_ID);
        ControlsProfile p = inputControlsManager.getProfile(prefId);
        if (p != null) return p;
        p = inputControlsManager.getProfile(VIRTUAL_GAMEPAD_ID);
        if (p != null) return p;
        ArrayList<ControlsProfile> list = inputControlsManager.getProfiles(true);
        for (ControlsProfile cp : list) {
            if (cp.getName() != null && cp.getName().toLowerCase().contains("gamepad")) return cp;
        }
        return list.isEmpty() ? null : list.get(0);
    }

    private void applyHudSettings(boolean enabled, boolean fps, boolean cpu, boolean ram, boolean bat) {
        if (frameRating == null) return;
        boolean anyMetric = fps || cpu || ram || bat;
        frameRating.setMetrics(fps, cpu, ram, bat);
        if (!enabled || !anyMetric) {
            frameRating.removeCallbacks(frameRating);
            frameRating.disableByUser(false);
            frameRating.setVisibility(View.GONE);
            frameRating.post(() -> {
                if (!frameRating.isUserEnabled()) frameRating.setVisibility(View.GONE);
            });
        } else {
            frameRating.enableByUser();
        }
    }

    private void applyVirtualPadSettings(boolean visible, boolean autoHideBt, int opacityPct, int scalePct) {
        if (inputControlsView == null) return;
        boolean hasHwPad = autoHideBt && (RainDashboardDrawer.findConnectedGamepad() != null);
        boolean shouldShow = visible && !hasHwPad && gamepadProfile != null;

        float op = Math.max(0.20f, Math.min(0.90f, opacityPct / 100f));
        inputControlsView.setOverlayOpacity(op);

        if (shouldShow) {
            actions.showVirtualGamepad(gamepadProfile);
            if (touchpadView != null) {
                touchpadView.setSimTouchScreen(true);
                touchpadView.setEnabled(true);
                touchpadView.setPointerButtonLeftEnabled(true);
                touchpadView.setPointerButtonRightEnabled(true);
            }
            inputControlsView.post(() -> {
                if (!gamepadProfile.isElementsLoaded()) gamepadProfile.loadElements(inputControlsView);
                List<ControlElement> elems = gamepadProfile.getElements();
                float mult = Math.max(0.70f, Math.min(1.30f, scalePct / 100f));
                for (ControlElement e : elems) {
                    Float base = baseScales.get(e);
                    if (base == null) {
                        base = e.getScale();
                        baseScales.put(e, base);
                    }
                    e.setScale(base * mult);
                }
                inputControlsView.invalidate();
            });
        } else {
            actions.hideVirtualGamepad();
        }
    }

    // ─── RainDashboardDrawer.Host ───

    @Override public boolean isInGame() { return true; }
    @Override public RainDeviceProfile getAutoProfile() { return autoProfile; }
    @Override public String getRainRootDir() { return rainRootDir; }
    @Override public String getGameFolder() { return gameFolder; }
    @Override public String getGameResolutionLabel() { return resolutionLabel; }

    @Override
    public String getRendererLabel() {
        if (autoProfile == null) return "Auto";
        String drv = prefs.getString(RainDashboardDrawer.KEY_DRIVER, "auto");
        boolean safe = prefs.getBoolean(RainDashboardDrawer.KEY_SAFE_MODE, false);
        return autoProfile.getRendererLabel(drv, safe);
    }

    @Override
    public void onFullscreenChanged(boolean fullscreen) {
        applyFullscreenState(fullscreen);
    }

    @Override
    public void onHudSettingsChanged(boolean enabled, boolean fps, boolean cpu, boolean ram, boolean bat) {
        applyHudSettings(enabled, fps, cpu, ram, bat);
    }

    @Override
    public void onVirtualPadSettingsChanged(boolean visible, boolean autoHideBt, int opacityPct, int scalePct) {
        applyVirtualPadSettings(visible, autoHideBt, opacityPct, scalePct);
    }

    @Override
    public void onCameraSettingsChanged(boolean dragCam, int sensTenths, boolean invertY) {
        this.touchDragCam = dragCam;
        this.camSens = Math.max(3, Math.min(30, sensTenths)) / 10f;
        this.invertY = invertY;
        if (!dragCam) stopFreeCamStick();
    }

    @Override
    public void openImportLauncherExe() {
        Toast.makeText(activity, "Return to Launcher to import or update .exe", Toast.LENGTH_SHORT).show();
    }

    @Override
    public void openImportCustomDriver() {
        Toast.makeText(activity, "Return to Launcher to import a custom GPU driver (.zip)", Toast.LENGTH_SHORT).show();
    }

    @Override
    public void openImportLayout() {
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/json", "application/octet-stream", "*/*"});
            activity.startActivityForResult(intent, REQ_IMPORT_LAYOUT);
        } catch (Throwable t) {
            Toast.makeText(activity, "Cannot open file picker: " + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onPadProfileChanged(int profileId) {
        if (inputControlsManager == null) return;
        inputControlsManager.loadProfiles(true);
        baseScales.clear();
        gamepadProfile = inputControlsManager.getProfile(profileId);
        if (gamepadProfile == null) gamepadProfile = findVirtualGamepadProfile();
        applyVirtualPadSettings(
                prefs.getBoolean(RainDashboardDrawer.KEY_PAD_VISIBLE, true),
                prefs.getBoolean(RainDashboardDrawer.KEY_AUTO_HIDE_PAD, false),
                prefs.getInt(RainDashboardDrawer.KEY_PAD_OPACITY, 45),
                prefs.getInt(RainDashboardDrawer.KEY_PAD_SCALE, 100));
    }

    @Override
    public void toggleKeyboard() {
        toggleKeyboardWithDelay(220L);
    }

    @Override
    public void openRestartApp() {
        actions.returnToLauncher();
    }

    @Override
    public void requestReturnToLauncher(boolean force) {
        actions.returnToLauncher();
    }

    @Override
    public void openControlsEditor() {
        try {
            ControlsProfile p = gamepadProfile != null ? gamepadProfile : findVirtualGamepadProfile();
            Intent i = new Intent(activity, ControlsEditorActivity.class);
            if (p != null) i.putExtra("profile_id", p.id);
            editingControls = true;
            activity.startActivityForResult(i, 9912);
        } catch (Throwable t) {
            editingControls = false;
            Toast.makeText(activity, "Cannot open layout editor: " + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }
}
