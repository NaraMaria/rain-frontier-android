package com.winlator.rain;

import android.Manifest;
import android.app.Dialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.webkit.ConsoleMessage;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.winlator.ControlsEditorActivity;
import com.winlator.XServerDisplayActivity;
import com.winlator.box64.Box64Preset;
import com.winlator.container.Container;
import com.winlator.container.ContainerManager;
import com.winlator.container.DXWrappers;
import com.winlator.container.GraphicsDrivers;
import com.winlator.core.AppUtils;
import com.winlator.core.TarCompressorUtils;
import com.winlator.inputcontrols.ControlsProfile;
import com.winlator.inputcontrols.InputControlsManager;
import com.winlator.widget.FrameRating;
import com.winlator.xenvironment.RootFS;
import com.winlator.xenvironment.RootFSInstaller;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.GZIPOutputStream;

/**
 * Native Android entry activity for Rain Frontier.
 *   1. Splash screen while runtime assets initialize.
 *   2. Native Android Rain Launcher (WebView + libnode.so + libzmq.so + Dashboard).
 *      - Top-right menu trigger visible across Launcher screens.
 *      - Bottom-left "Import .exe" / "Update .exe" pill with background update check.
 *   3. Start Game -> syncs config.bin display/font settings and launches
 *      XServerDisplayActivity with virtual gamepad and Dashboard overlay.
 */
public class RainLauncherActivity extends AppCompatActivity implements RainDashboardDrawer.Host {
    private static final String TAG = "RainLauncher";
    private static final String LAUNCHER_EXE_URL = "https://cdn.rain-server.com/launcher/latest";
    private static final String RAIN_DISCORD_INVITE = "https://discord.com/invite/TcpkpUpeGw";
    private static final int LAUNCHER_PORT = 18950;
    private static final int REQ_STORAGE = 101;
    private static final int REQ_FILE_CHOOSER = 102;
    private static final int REQ_IMPORT_EXE = 103;
    private static final String KEY_LAUNCHER_EXE_SIG = "launcher_exe_sig";

    static {
        try { System.loadLibrary("c++_shared"); } catch (Throwable ignored) {}
        try {
            System.loadLibrary("node");
            System.loadLibrary("rainlauncher");
        } catch (Throwable t) {
            Log.e(TAG, "Native launcher load failed: " + t.getMessage(), t);
        }
    }

    private native int nativeStartLauncher(
            String filesDir, String nativeDir, String gameDir, int port, boolean lowRam);

    private native String nativeExtractLauncherExe(String exePath, String launcherDir);

    private final Handler handler = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;
    private FrameLayout rootLayout;
    private WebView webView;
    private Button settingsBtn;
    private Button launcherImportBtn;
    private ProgressBar progressBar;
    private RainDashboardDrawer drawer;
    private ValueCallback<Uri[]> webFileCallback;
    private volatile boolean launcherBooted = false;
    private volatile boolean launchingGame = false;
    private volatile boolean rootfsReady = false;
    private volatile boolean importingExe = false;
    private volatile boolean launcherHasExeUpdate = false;
    private volatile String latestRemoteExeSig = "";
    private RainDeviceProfile autoProfile;
    private String gameFolderPath;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        applyFullscreen();

        prefs = getSharedPreferences(RainDashboardDrawer.PREFS_NAME, MODE_PRIVATE);
        gameFolderPath = resolveInitialGameFolder();

        buildLoadingView();
        if (hasStoragePermission()) {
            beginBootstrap();
        } else {
            requestStoragePermission();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyFullscreen();
        launchingGame = false;
        if (launcherBooted && webView != null) {
            webView.onResume();
        } else if (hasStoragePermission() && !launcherBooted) {
            beginBootstrap();
        }
    }

    @Override
    protected void onPause() {
        if (webView != null) {
            webView.onPause();
        }
        super.onPause();
    }

    @Override
    public void onBackPressed() {
        if (drawer != null && drawer.isOpen()) {
            drawer.close();
            return;
        }
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
            return;
        }
        super.onBackPressed();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) applyFullscreen();
    }

    private void applyFullscreen() {
        View decor = getWindow().getDecorView();
        decor.setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN);
    }

    /** Clean splash screen: ONLY "RAIN FRONTIER" + progress bar (zero setup/emulator text). */
    private void buildLoadingView() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackgroundColor(0xFF14181E);
        int pad = dp(32);
        box.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("RAIN FRONTIER");
        title.setTextColor(0xFFF3F6FA);
        title.setTextSize(24f);
        title.setLetterSpacing(0.14f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.CENTER);
        box.addView(title);

        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setIndeterminate(true);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(dp(260), dp(10));
        plp.topMargin = dp(18);
        box.addView(progressBar, plp);

        setContentView(box);
    }

    private void updateLoadingProgress(int progress) {
        handler.post(() -> {
            if (progressBar != null) {
                if (progress < 0) {
                    progressBar.setIndeterminate(true);
                } else {
                    progressBar.setIndeterminate(false);
                    progressBar.setProgress(Math.max(0, Math.min(100, progress)));
                }
            }
        });
    }

    private boolean hasStoragePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return Environment.isExternalStorageManager();
        }
        return ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void requestStoragePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                startActivity(i);
                return;
            } catch (Exception ignored) {
                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                return;
            }
        }
        ActivityCompat.requestPermissions(this,
                new String[]{Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE},
                REQ_STORAGE);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_STORAGE && hasStoragePermission()) {
            beginBootstrap();
        }
    }

    private String resolveInitialGameFolder() {
        File ext = Environment.getExternalStorageDirectory();
        String[] candidates = {
                new File(ext, "Download/Rain Frontier/Client").getAbsolutePath(),
                new File(ext, "Rain Frontier/Client").getAbsolutePath()
        };
        for (String c : candidates) {
            if (new File(c, "client.exe").isFile() && new File(c, "client.dll").isFile()) {
                return c;
            }
        }
        return new File(ext, "Rain Frontier/Client").getAbsolutePath();
    }

    private boolean hasLauncherPaks() {
        String root = getRainRootDir();
        if (root == null) return false;
        File ldir = new File(root, "Launcher");
        return new File(ldir, "pi.pak").isFile()
                && new File(ldir, "ei.pak").isFile()
                && new File(ldir, "ps.pak").isFile();
    }

    // ─── RainDashboardDrawer.Host ───

    @Override public boolean isInGame() { return false; }
    @Override public String getGameFolder() { return gameFolderPath; }
    @Override public RainDeviceProfile getAutoProfile() { return autoProfile; }

    @Override
    public String getRainRootDir() {
        if (gameFolderPath == null) return null;
        File parent = new File(gameFolderPath).getParentFile();
        return parent != null ? parent.getAbsolutePath() : gameFolderPath;
    }

    @Override
    public String getGameResolutionLabel() {
        RainConfigBridge cfg = RainConfigBridge.read(gameFolderPath);
        boolean lowRam = prefs.getBoolean(RainDashboardDrawer.KEY_LOW_RAM, false);
        int[] res = resolveTargetResolution(cfg, lowRam);
        String mode = cfg.screenMode == 1 ? "Fullscreen" : cfg.screenMode == 2 ? "Borderless" : "Windowed";
        return res[0] + "x" + res[1] + " (" + mode + ")";
    }

    @Override
    public String getRendererLabel() {
        if (autoProfile == null) return "Auto";
        String drv = prefs.getString(RainDashboardDrawer.KEY_DRIVER, "auto");
        boolean safe = prefs.getBoolean(RainDashboardDrawer.KEY_SAFE_MODE, false);
        return autoProfile.getRendererLabel(drv, safe);
    }

    @Override public void onFullscreenChanged(boolean fullscreen) {}
    @Override public void onHudSettingsChanged(boolean e, boolean f, boolean c, boolean r, boolean b) {}
    @Override public void onVirtualPadSettingsChanged(boolean v, boolean a, int o, int s) {}
    @Override public void onCameraSettingsChanged(boolean d, int s, boolean i) {}
    @Override public void requestReturnToLauncher(boolean force) {}

    @Override
    public void openControlsEditor() {
        try {
            InputControlsManager mgr = new InputControlsManager(this);
            ControlsProfile p = mgr.getProfile(3);
            Intent i = new Intent(this, ControlsEditorActivity.class);
            if (p != null) i.putExtra("profile_id", p.id);
            startActivity(i);
        } catch (Throwable t) {
            Toast.makeText(this, "Cannot open layout editor: " + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void openRestartApp() {
        Intent i = new Intent(this, RainLauncherActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        startActivity(i);
        finish();
        Runtime.getRuntime().exit(0);
    }

    private void beginBootstrap() {
        if (launcherBooted) return;
        launcherBooted = true;
        Executors.newSingleThreadExecutor().execute(() -> {
            try {
                autoProfile = RainDeviceProfile.detect(this);

                RootFS rootFS = RootFS.find(this);
                if (!rootFS.isValid() || rootFS.getVersion() < RootFSInstaller.LATEST_VERSION) {
                    updateLoadingProgress(0);
                    extractRootFS(rootFS);
                }
                rootfsReady = rootFS.isValid();

                prepareLauncherAssets();

                boolean lowRam = prefs.getBoolean(RainDashboardDrawer.KEY_LOW_RAM, false)
                        || (autoProfile != null && autoProfile.totalRamMb <= 4400);
                int rc = nativeStartLauncher(
                        getFilesDir().getAbsolutePath(),
                        getApplicationInfo().nativeLibraryDir,
                        gameFolderPath,
                        LAUNCHER_PORT,
                        lowRam);
                Log.i(TAG, "nativeStartLauncher rc=" + rc + " lowRam=" + lowRam);

                handler.post(() -> {
                    mountLauncherWebView();
                    checkLauncherExeUpdateAsync();
                });
            } catch (Throwable t) {
                Log.e(TAG, "Bootstrap failed: " + t.getMessage(), t);
                handler.post(() -> Toast.makeText(this, "Startup error: " + t.getMessage(), Toast.LENGTH_LONG).show());
            }
        });
    }

    private void extractRootFS(RootFS rootFS) {
        File rootDir = rootFS.getRootDir();
        if (!rootDir.exists()) rootDir.mkdirs();
        long contentLength = com.winlator.core.FileUtils.getSize(this, RootFSInstaller.FILENAME);
        AtomicLong total = new AtomicLong();
        boolean ok = TarCompressorUtils.extract(
                TarCompressorUtils.Type.ZSTD, this, RootFSInstaller.FILENAME, rootDir, (file, size) -> {
                    if (size > 0 && contentLength > 0) {
                        int pct = (int) (((float) total.addAndGet(size) / contentLength) * 100f);
                        updateLoadingProgress(pct);
                    }
                    return file;
                });
        if (ok) {
            rootFS.createRFSVersionFile(RootFSInstaller.LATEST_VERSION);
            Log.i(TAG, "Runtime extraction completed (v" + RootFSInstaller.LATEST_VERSION + ")");
        } else {
            Log.e(TAG, "Runtime extraction failed");
        }
    }

    private void prepareLauncherAssets() throws IOException {
        SharedPreferences cache = getSharedPreferences("rain_launcher_assets", MODE_PRIVATE);
        File apk = new File(getApplicationInfo().sourceDir);
        String stamp = apk.getAbsolutePath() + ":" + apk.lastModified() + ":" + apk.length();
        File dst = new File(getFilesDir(), "launcher");
        if (stamp.equals(cache.getString("stamp", ""))
                && new File(dst, "webview_bridge.js").length() > 0
                && new File(dst, "main_process.js").length() > 0
                && new File(dst, "renderer/index.html").length() > 0
                && new File(dst, "client_files.json.gz").length() > 0) {
            return;
        }
        copyAssetDir("launcher", dst);
        File gz = new File(dst, "client_files.json.gz");
        File plain = new File(dst, "client_files.json");
        if (gz.length() == 0 && plain.length() > 0) {
            try (InputStream in = new java.io.FileInputStream(plain);
                 GZIPOutputStream out = new GZIPOutputStream(new FileOutputStream(gz))) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            Log.i(TAG, "Restored client_files.json.gz (" + gz.length() + " bytes)");
        }
        cache.edit().putString("stamp", stamp).apply();
    }

    private void copyAssetDir(String assetPath, File dstDir) throws IOException {
        String[] entries = getAssets().list(assetPath);
        if (entries == null || entries.length == 0) {
            File parent = dstDir.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            try (InputStream in = getAssets().open(assetPath);
                 OutputStream out = new FileOutputStream(dstDir)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            return;
        }
        if (!dstDir.exists()) dstDir.mkdirs();
        for (String name : entries) {
            copyAssetDir(assetPath + "/" + name, new File(dstDir, name));
        }
    }

    private void mountLauncherWebView() {
        rootLayout = new FrameLayout(this);
        rootLayout.setBackgroundColor(0xFF181E23);

        webView = new WebView(this);
        webView.setBackgroundColor(0xFF181E23);
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setAllowFileAccess(true);
        ws.setAllowContentAccess(true);
        ws.setUseWideViewPort(true);
        ws.setLoadWithOverviewMode(true);
        ws.setSupportMultipleWindows(true);
        webView.addJavascriptInterface(new LauncherJsBridge(), "AndroidLauncher");
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage cm) {
                Log.i(TAG, "JS[" + cm.lineNumber() + "] " + cm.message());
                return true;
            }

            @Override
            public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture,
                                          android.os.Message resultMsg) {
                WebView.HitTestResult hit = view.getHitTestResult();
                if (hit != null && hit.getExtra() != null && !hit.getExtra().isEmpty()) {
                    openExternalUrl(Uri.parse(hit.getExtra()));
                    return false;
                }
                WebView tmp = new WebView(RainLauncherActivity.this);
                final boolean[] destroyed = {false};
                Runnable cleanupTmp = () -> {
                    if (!destroyed[0]) {
                        destroyed[0] = true;
                        try { tmp.destroy(); } catch (Throwable ignored) {}
                    }
                };
                tmp.setWebViewClient(new WebViewClient() {
                    @Override
                    public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                        Uri u = req != null ? req.getUrl() : null;
                        if (u != null) openExternalUrl(u);
                        cleanupTmp.run();
                        return true;
                    }
                });
                handler.postDelayed(cleanupTmp, 3000L);
                WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
                transport.setWebView(tmp);
                resultMsg.sendToTarget();
                return true;
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> cb, FileChooserParams params) {
                if (webFileCallback != null) webFileCallback.onReceiveValue(null);
                webFileCallback = cb;
                try {
                    Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.setType("image/*");
                    startActivityForResult(Intent.createChooser(i, "Select Image"), REQ_FILE_CHOOSER);
                    return true;
                } catch (Exception e) {
                    webFileCallback = null;
                    return false;
                }
            }
        });
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                Uri u = req != null ? req.getUrl() : null;
                if (u == null) return true;
                if ("http".equalsIgnoreCase(u.getScheme())
                        && ("127.0.0.1".equals(u.getHost()) || "localhost".equals(u.getHost()))
                        && u.getPort() == LAUNCHER_PORT) {
                    return false;
                }
                openExternalUrl(u);
                return true;
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest req, WebResourceError err) {
                Log.w(TAG, "WebView error: " + req.getUrl() + " -> " + err.getDescription());
            }
        });
        rootLayout.addView(webView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        drawer = new RainDashboardDrawer(this, rootLayout, prefs, this);

        // Top-right Dashboard menu trigger button
        settingsBtn = new Button(this);
        settingsBtn.setText("\u2630");
        settingsBtn.setTextColor(0xFFF3F3F3);
        settingsBtn.setTextSize(15.5f);
        settingsBtn.setIncludeFontPadding(false);
        settingsBtn.setPadding(0, 0, 0, 0);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xCC14171D);
        bg.setCornerRadius(dp(14));
        settingsBtn.setBackground(bg);
        settingsBtn.setElevation(dp(8));
        settingsBtn.setOnClickListener(v -> drawer.toggle());
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(44), dp(34), Gravity.TOP | Gravity.END);
        lp.setMargins(0, dp(10), dp(18), 0);
        rootLayout.addView(settingsBtn, lp);

        // Bottom-left "Import .exe" / "Update .exe" pill
        float d = getResources().getDisplayMetrics().density;
        launcherImportBtn = RainDashboardDrawer.makeStaticRainPillBtn(
                this, d, hasLauncherPaks() ? "Update .exe" : "Import .exe", true);
        launcherImportBtn.setTextSize(11.5f);
        launcherImportBtn.setPadding(dp(14), dp(7), dp(14), dp(7));
        launcherImportBtn.setElevation(dp(8));
        launcherImportBtn.setOnClickListener(v -> openImportLauncherExe());
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.START);
        ilp.setMargins(dp(18), 0, 0, dp(12));
        rootLayout.addView(launcherImportBtn, ilp);

        // Safe-area cutout adjustment for top-right ☰ & bottom-left pill
        rootLayout.setOnApplyWindowInsetsListener((v, insets) -> {
            int st = 0, sr = 0, sl = 0, sb = 0;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && insets.getDisplayCutout() != null) {
                st = insets.getDisplayCutout().getSafeInsetTop();
                sr = insets.getDisplayCutout().getSafeInsetRight();
                sl = insets.getDisplayCutout().getSafeInsetLeft();
                sb = insets.getDisplayCutout().getSafeInsetBottom();
            }
            FrameLayout.LayoutParams slp = (FrameLayout.LayoutParams) settingsBtn.getLayoutParams();
            slp.topMargin = dp(10) + st;
            slp.rightMargin = dp(18) + sr;
            settingsBtn.setLayoutParams(slp);

            FrameLayout.LayoutParams blp = (FrameLayout.LayoutParams) launcherImportBtn.getLayoutParams();
            blp.leftMargin = dp(18) + sl;
            blp.bottomMargin = dp(12) + sb;
            launcherImportBtn.setLayoutParams(blp);
            return insets;
        });

        setContentView(rootLayout);
        pollAndLoadLauncher(0);
    }

    private void openExternalUrl(Uri u) {
        if (u == null) return;
        String scheme = u.getScheme();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) return;
        String host = u.getHost() != null ? u.getHost().toLowerCase(Locale.ENGLISH) : "";
        Uri target = host.equals("auth.rain-server.com")
                ? Uri.parse(RAIN_DISCORD_INVITE)
                : u;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, target));
        } catch (Exception ignored) {}
    }

    /** Background HEAD check for launcher installer (.exe) updates. */
    private void saveCurrentRemoteExeSigAsync() {
        Executors.newSingleThreadExecutor().execute(() -> {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(LAUNCHER_EXE_URL).openConnection();
                conn.setRequestMethod("HEAD");
                conn.setInstanceFollowRedirects(true);
                conn.setConnectTimeout(3500);
                conn.setReadTimeout(3500);
                int code = conn.getResponseCode();
                if (code >= 200 && code < 400) {
                    String etag = conn.getHeaderField("ETag");
                    String len = conn.getHeaderField("Content-Length");
                    String sig = (etag != null ? etag : "") + "|" + (len != null ? len : "");
                    if (!sig.equals("|")) {
                        latestRemoteExeSig = sig;
                        prefs.edit().putString(KEY_LAUNCHER_EXE_SIG, sig).apply();
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }

    private void checkLauncherExeUpdateAsync() {
        if (!hasLauncherPaks()) return;
        Executors.newSingleThreadExecutor().execute(() -> {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(LAUNCHER_EXE_URL).openConnection();
                conn.setRequestMethod("HEAD");
                conn.setInstanceFollowRedirects(true);
                conn.setConnectTimeout(3500);
                conn.setReadTimeout(3500);
                int code = conn.getResponseCode();
                if (code >= 200 && code < 400) {
                    String etag = conn.getHeaderField("ETag");
                    String len = conn.getHeaderField("Content-Length");
                    String sig = (etag != null ? etag : "") + "|" + (len != null ? len : "");
                    if (!sig.equals("|")) latestRemoteExeSig = sig;
                    String saved = prefs.getString(KEY_LAUNCHER_EXE_SIG, "");
                    if (!sig.equals("|") && !saved.isEmpty() && !saved.equals(sig)) {
                        launcherHasExeUpdate = true;
                        handler.post(() -> {
                            if (launcherImportBtn != null) {
                                launcherImportBtn.setText("Update .exe (New!)");
                                launcherImportBtn.setTextColor(0xFFFDE047);
                                launcherImportBtn.setVisibility(View.VISIBLE);
                            }
                        });
                    } else if (saved.isEmpty() && !sig.equals("|")) {
                        prefs.edit().putString(KEY_LAUNCHER_EXE_SIG, sig).apply();
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }

    private void pollAndLoadLauncher(int attempt) {
        if (isFinishing() || isDestroyed()) return;
        Executors.newSingleThreadExecutor().execute(() -> {
            boolean ready = false;
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL("http://127.0.0.1:" + LAUNCHER_PORT + "/").openConnection();
                conn.setConnectTimeout(400);
                conn.setReadTimeout(400);
                ready = conn.getResponseCode() >= 200 && conn.getResponseCode() < 500;
            } catch (Exception ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
            boolean ok = ready;
            handler.post(() -> {
                if (ok && webView != null) {
                    webView.loadUrl("http://127.0.0.1:" + LAUNCHER_PORT + "/");
                } else if (attempt < 80) {
                    handler.postDelayed(() -> pollAndLoadLauncher(attempt + 1), 150);
                } else {
                    Toast.makeText(this, "Launcher server timed out", Toast.LENGTH_LONG).show();
                }
            });
        });
    }

    @Override
    public void openImportLauncherExe() {
        float d = getResources().getDisplayMetrics().density;
        File ldir = new File(getRainRootDir(), "Launcher");
        boolean hasPak = hasLauncherPaks();
        boolean hasExtUi = new File(ldir, "android_renderer/index.html").isFile();

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(Math.round(24 * d), Math.round(20 * d), Math.round(24 * d), Math.round(20 * d));

        TextView p1 = new TextView(this);
        p1.setText("Import / Update Rain Launcher (.exe)");
        p1.setTextColor(0xFFF3F3F3);
        p1.setTextSize(15.5f);
        p1.setTypeface(null, Typeface.BOLD);
        p1.setGravity(Gravity.CENTER);
        card.addView(p1);

        TextView p2 = new TextView(this);
        p2.setText(".pak status: " + (hasPak ? "Ready" : "Missing")
                + "  |  UI: " + (hasExtUi ? "External (.exe)" : "Bundled APK"));
        p2.setTextColor(hasPak ? 0xFF4ADE80 : 0xFFE5E5E5);
        p2.setTextSize(13f);
        p2.setGravity(Gravity.CENTER);
        p2.setPadding(0, Math.round(12 * d), 0, Math.round(18 * d));
        card.addView(p2);

        final Dialog[] dlgRef = new Dialog[1];
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        blp.setMargins(Math.round(4 * d), 0, Math.round(4 * d), 0);

        Button bClose = RainDashboardDrawer.makeStaticRainPillBtn(this, d, "Close", false);
        bClose.setOnClickListener(v -> { if (dlgRef[0] != null) dlgRef[0].dismiss(); });
        row.addView(bClose, blp);

        Button bDl = RainDashboardDrawer.makeStaticRainPillBtn(this, d, "Download .exe", true);
        bDl.setOnClickListener(v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(LAUNCHER_EXE_URL)));
            } catch (Exception ignored) {}
        });
        row.addView(bDl, blp);

        Button bPick = RainDashboardDrawer.makeStaticRainPillBtn(this, d, "Select .exe", true);
        bPick.setOnClickListener(v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            startActivityForResult(intent, REQ_IMPORT_EXE);
        });
        row.addView(bPick, blp);

        card.addView(row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        dlgRef[0] = RainDashboardDrawer.buildRainStoneDialog(this, card, true, true);
        dlgRef[0].show();
    }

    private void importLauncherExe(Uri uri) {
        if (uri == null || importingExe) return;
        importingExe = true;
        float d = getResources().getDisplayMetrics().density;

        LinearLayout progCard = new LinearLayout(this);
        progCard.setOrientation(LinearLayout.VERTICAL);
        progCard.setGravity(Gravity.CENTER_HORIZONTAL);
        progCard.setPadding(Math.round(24 * d), Math.round(22 * d), Math.round(24 * d), Math.round(22 * d));
        TextView progTitle = new TextView(this);
        progTitle.setText("Extracting Rain Launcher Installer...");
        progTitle.setTextColor(0xFFF3F3F3);
        progTitle.setTextSize(15f);
        progTitle.setGravity(Gravity.CENTER);
        progCard.addView(progTitle);
        ProgressBar pb = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        pb.setIndeterminate(true);
        LinearLayout.LayoutParams pblp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(10));
        pblp.topMargin = dp(14);
        progCard.addView(pb, pblp);
        Dialog progDlg = RainDashboardDrawer.buildRainStoneDialog(this, progCard, false, false);
        progDlg.show();

        Executors.newSingleThreadExecutor().execute(() -> {
            File tmpExe = new File(getCacheDir(), "rain_setup_import.exe");
            File outDir = new File(getRainRootDir(), "Launcher");
            outDir.mkdirs();
            File asarFile = new File(outDir, "resources/app.asar");
            String prevAsarSig = sha256File(asarFile);
            String res;
            int uiFiles = 0;
            boolean asarChanged = false;
            boolean completeAssets = false;
            try {
                if (getCacheDir().getUsableSpace() < 250L * 1024L * 1024L) {
                    throw new IOException("Need at least 250 MB free cache space");
                }
                try (InputStream in = getContentResolver().openInputStream(uri);
                     OutputStream out = new FileOutputStream(tmpExe)) {
                    if (in == null) throw new IOException("Cannot read selected file");
                    byte[] buf = new byte[32768];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
                res = nativeExtractLauncherExe(tmpExe.getAbsolutePath(), outDir.getAbsolutePath());

                // Atomic ASAR renderer directory swap
                File asar = new File(outDir, "resources/app.asar");
                if (asar.isFile()) {
                    String nextAsarSig = sha256File(asar);
                    asarChanged = !nextAsarSig.isEmpty() && !nextAsarSig.equals(prevAsarSig);
                    File tmpRend = new File(outDir, "android_renderer.tmp");
                    File bakRend = new File(outDir, "android_renderer.bak");
                    File curRend = new File(outDir, "android_renderer");
                    deleteRecursive(tmpRend);
                    uiFiles = extractAsarRenderer(asar, tmpRend);
                    if (uiFiles > 0 && new File(tmpRend, "index.html").isFile()) {
                        deleteRecursive(bakRend);
                        if (curRend.exists()) curRend.renameTo(bakRend);
                        if (tmpRend.renameTo(curRend)) deleteRecursive(bakRend);
                        else if (bakRend.exists()) bakRend.renameTo(curRend);
                    }
                }
                completeAssets = hasLauncherPaks() && asar.isFile();
            } catch (Throwable t) {
                res = "ERR:" + t.getMessage();
            } finally {
                //noinspection ResultOfMethodCallIgnored
                tmpExe.delete();
                importingExe = false;
            }
            final String msg = res;
            final boolean didChangeAsar = asarChanged;
            final boolean isComplete = completeAssets;
            handler.post(() -> {
                try { progDlg.dismiss(); } catch (Throwable ignored) {}
                boolean ok = msg != null && msg.startsWith("OK:") && isComplete;
                if (ok && (didChangeAsar || !launcherHasExeUpdate)) {
                    launcherHasExeUpdate = false;
                    if (!latestRemoteExeSig.isEmpty()) {
                        prefs.edit().putString(KEY_LAUNCHER_EXE_SIG, latestRemoteExeSig).apply();
                    } else {
                        saveCurrentRemoteExeSigAsync();
                    }
                    if (launcherImportBtn != null) {
                        launcherImportBtn.setText(hasLauncherPaks() ? "Update .exe" : "Import .exe");
                        launcherImportBtn.setTextColor(0xFF27C7E8);
                    }
                }
                LinearLayout doneCard = new LinearLayout(this);
                doneCard.setOrientation(LinearLayout.VERTICAL);
                doneCard.setGravity(Gravity.CENTER_HORIZONTAL);
                doneCard.setPadding(Math.round(24 * d), Math.round(20 * d), Math.round(24 * d), Math.round(18 * d));
                TextView dt = new TextView(this);
                dt.setText(ok
                        ? "Extraction complete."
                        : ("Import failed: " + msg));
                dt.setTextColor(ok ? 0xFF4ADE80 : 0xFFFCA5A5);
                dt.setTextSize(14f);
                dt.setGravity(Gravity.CENTER);
                doneCard.addView(dt);
                TextView sub = new TextView(this);
                sub.setText(ok ? "Restart the app to use the updated launcher." : "Please pick the official Rain Launcher setup .exe.");
                sub.setTextColor(0xFFE5E5E5);
                sub.setTextSize(12.5f);
                sub.setGravity(Gravity.CENTER);
                sub.setPadding(0, dp(8), 0, dp(16));
                doneCard.addView(sub);

                Dialog doneDlg = RainDashboardDrawer.buildRainStoneDialog(this, doneCard, true, false);
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                        dp(130), LinearLayout.LayoutParams.WRAP_CONTENT);
                blp.setMargins(dp(6), 0, dp(6), 0);
                Button bClose = RainDashboardDrawer.makeStaticRainPillBtn(this, d, "Close", !ok);
                bClose.setOnClickListener(v -> doneDlg.dismiss());
                row.addView(bClose, blp);
                if (ok) {
                    Button bRestart = RainDashboardDrawer.makeStaticRainPillBtn(this, d, "Restart", true);
                    bRestart.setOnClickListener(v -> { doneDlg.dismiss(); openRestartApp(); });
                    row.addView(bRestart, blp);
                }
                doneCard.addView(row);
                doneDlg.show();
            });
        });
    }

    private static String sha256File(File f) {
        if (f == null || !f.isFile()) return "";
        try (InputStream in = new java.io.FileInputStream(f)) {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[32768];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            byte[] dig = md.digest();
            StringBuilder sb = new StringBuilder(dig.length * 2 + 16);
            sb.append(f.length()).append(':');
            for (byte b : dig) sb.append(String.format(Locale.US, "%02x", b & 0xFF));
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    private static int readLe32(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8)
                | ((b[off + 2] & 0xFF) << 16) | ((b[off + 3] & 0xFF) << 24);
    }

    private int extractAsarRenderer(File asarFile, File outDir) throws Exception {
        try (RandomAccessFile raf = new RandomAccessFile(asarFile, "r")) {
            byte[] hdr16 = new byte[16];
            raf.readFully(hdr16);
            int pickleLen = readLe32(hdr16, 0);
            int hdrSize = readLe32(hdr16, 4);
            int jsonLen = readLe32(hdr16, 12);
            if (pickleLen != 4 || jsonLen <= 0 || jsonLen > 16 * 1024 * 1024 || hdrSize < jsonLen) {
                throw new IOException("Invalid app.asar header");
            }
            byte[] jsonBytes = new byte[jsonLen];
            raf.readFully(jsonBytes);
            JSONObject root = new JSONObject(new String(jsonBytes, "UTF-8"));
            JSONObject files = root.optJSONObject("files");
            JSONObject outObj = files != null ? files.optJSONObject("out") : null;
            JSONObject outFiles = outObj != null ? outObj.optJSONObject("files") : null;
            JSONObject rendObj = outFiles != null ? outFiles.optJSONObject("renderer") : null;
            JSONObject rendFiles = rendObj != null ? rendObj.optJSONObject("files") : null;
            if (rendFiles == null) return 0;
            long baseOff = 8L + (hdrSize & 0xFFFFFFFFL);
            return extractAsarNode(raf, baseOff, rendFiles, outDir, new byte[32768]);
        }
    }

    private int extractAsarNode(RandomAccessFile raf, long baseOff, JSONObject dirFiles,
                                File outDir, byte[] buf) throws Exception {
        outDir.mkdirs();
        int count = 0;
        Iterator<String> it = dirFiles.keys();
        while (it.hasNext()) {
            String name = it.next();
            if (name.contains("..") || name.contains("/") || name.contains("\\")) continue;
            JSONObject entry = dirFiles.optJSONObject(name);
            if (entry == null) continue;
            JSONObject sub = entry.optJSONObject("files");
            if (sub != null) {
                count += extractAsarNode(raf, baseOff, sub, new File(outDir, name), buf);
            } else if (!entry.optBoolean("unpacked", false) && entry.has("offset")) {
                long off = Long.parseLong(entry.getString("offset"));
                long sz = entry.optLong("size", 0L);
                long fileLen = raf.length();
                if (off < 0 || sz < 0 || baseOff + off < 0 || baseOff + off + sz > fileLen) {
                    throw new IOException("Out-of-bounds ASAR entry: " + name);
                }
                raf.seek(baseOff + off);
                try (FileOutputStream fos = new FileOutputStream(new File(outDir, name))) {
                    long rem = sz;
                    while (rem > 0) {
                        int got = raf.read(buf, 0, (int) Math.min(buf.length, rem));
                        if (got < 0) break;
                        fos.write(buf, 0, got);
                        rem -= got;
                    }
                }
                count++;
            }
        }
        return count;
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] list = f.listFiles();
            if (list != null) for (File c : list) deleteRecursive(c);
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FILE_CHOOSER && webFileCallback != null) {
            Uri[] res = (resultCode == RESULT_OK && data != null && data.getData() != null)
                    ? new Uri[]{data.getData()} : null;
            webFileCallback.onReceiveValue(res);
            webFileCallback = null;
        } else if (requestCode == REQ_IMPORT_EXE && resultCode == RESULT_OK && data != null && data.getData() != null) {
            importLauncherExe(data.getData());
        }
    }

    private final class LauncherJsBridge {
        @JavascriptInterface public String splashInsets() { return "{\"l\":0,\"t\":0,\"r\":0,\"b\":0}"; }

        @JavascriptInterface public void setSplashVisible(boolean active) {
            handler.post(() -> {
                if (settingsBtn != null) settingsBtn.setVisibility(active ? View.INVISIBLE : View.VISIBLE);
                if (launcherImportBtn != null && active) launcherImportBtn.setVisibility(View.INVISIBLE);
            });
        }

        @JavascriptInterface public void markGameStart(long ageMs) {
            Log.i(TAG, "Start Game clicked ageMs=" + ageMs);
        }

        @JavascriptInterface public void onLauncherAuthChanged(boolean loggedIn) {
            handler.post(() -> {
                if (settingsBtn != null) settingsBtn.setVisibility(View.VISIBLE);
                if (launcherImportBtn != null) {
                    boolean show = !loggedIn || !hasLauncherPaks() || launcherHasExeUpdate;
                    launcherImportBtn.setVisibility(show ? View.VISIBLE : View.GONE);
                }
            });
        }

        @JavascriptInterface public void openImportLauncherExe() {
            handler.post(() -> RainLauncherActivity.this.openImportLauncherExe());
        }

        @JavascriptInterface public void onIntegrityFailed(String msg) {
            handler.post(() -> Toast.makeText(RainLauncherActivity.this, "Integrity: " + msg, Toast.LENGTH_LONG).show());
        }

        @JavascriptInterface public void startGame(String payloadJson) {
            handler.post(() -> handleStartGame(payloadJson));
        }
    }

    private void handleStartGame(String payloadJson) {
        if (launchingGame) return;
        launchingGame = true;
        try {
            JSONObject obj = new JSONObject(payloadJson);
            String gameDir = obj.optString("gameFolder", gameFolderPath);
            if (gameDir.isEmpty()) gameDir = gameFolderPath;
            while (gameDir.endsWith("/")) gameDir = gameDir.substring(0, gameDir.length() - 1);
            gameFolderPath = gameDir;

            JSONArray arr = obj.optJSONArray("argv");
            if (arr == null || arr.length() < 7) {
                launchingGame = false;
                Toast.makeText(this, "Invalid session arguments from launcher", Toast.LENGTH_LONG).show();
                return;
            }
            if (!new File(gameDir, "client.exe").isFile()) {
                launchingGame = false;
                Toast.makeText(this, "client.exe not found in " + gameDir, Toast.LENGTH_LONG).show();
                return;
            }
            if (!rootfsReady) {
                launchingGame = false;
                Toast.makeText(this, "Please wait a moment...", Toast.LENGTH_SHORT).show();
                return;
            }

            String[] winArgs = new String[6];
            for (int i = 0; i < 6; i++) winArgs[i] = arr.optString(i + 1, "");
            try {
                String decodedJson = URLDecoder.decode(winArgs[1], "UTF-8");
                JSONObject sess = new JSONObject(decodedJson);
                sess.put("mhfFolder", "F:");
                winArgs[1] = URLEncoder.encode(sess.toString(), "UTF-8").replace("+", "%20");
            } catch (Exception e) {
                Log.w(TAG, "sessionJson mhfFolder rewrite fallback: " + e.getMessage());
            }
            // Rewrite localhost:<port> -> 127.0.0.1:<port> so Wine bypasses /etc/hosts LAN IP mapping.
            if (winArgs[3].startsWith("localhost:")) {
                winArgs[3] = "127.0.0.1:" + winArgs[3].substring("localhost:".length());
            }
            winArgs[5] = "F:";

            StringBuilder execArgs = new StringBuilder();
            for (String a : winArgs) {
                execArgs.append(" \"").append(a.replace("\"", "\\\"")).append('"');
            }

            // Read actual Launcher settings (dat/config.bin sec 1/3 or mhf.ini) and apply to Client!
            // Aspect Ratio (16:9 Fit vs Fullscreen stretch) MUST strictly follow Dashboard KEY_FULLSCREEN
            // so 16:9 default actually renders 16:9! Borderless removes the Wine titlebar via forceWindowsFullscreen.
            final RainConfigBridge cfg = RainConfigBridge.read(gameDir);
            final boolean lowRam = prefs.getBoolean(RainDashboardDrawer.KEY_LOW_RAM, false);
            final boolean dashFs = prefs.getBoolean(RainDashboardDrawer.KEY_FULLSCREEN, false);
            final boolean wantFullscreen = dashFs;
            final int[] targetRes = resolveTargetResolution(cfg, lowRam);
            final String resLabel = targetRes[0] + "x" + targetRes[1];

            // Ensure zero lingering Wine/winhandler/client.exe processes from prior sessions!
            RainRuntimeSetup.killOrphanWineProcesses();
            // Auto-place Gamepad Fix files (Xidi dinput/dinput8/xidi.ini/keyconfig.cfg) on first launch if missing
            RainRuntimeSetup.ensureGamepadFixInstalled(this, gameDir);

            final String finalGameDir = gameDir;
            final String finalExecArgs = execArgs.toString();
            final String rainRootDir = new File(gameDir).getParent();

            ensureContainerReady(finalGameDir, cfg, lowRam, container -> {
                if (container == null) {
                    launchingGame = false;
                    Toast.makeText(this, "Failed to launch client", Toast.LENGTH_LONG).show();
                    return;
                }
                Intent intent = new Intent(this, XServerDisplayActivity.class);
                intent.putExtra("container_id", container.id);
                intent.putExtra("exec_path", finalGameDir + "/client.exe");
                intent.putExtra("exec_args", finalExecArgs);
                intent.putExtra("rain_return_to_launcher", true);
                intent.putExtra("rain_fullscreen", wantFullscreen);
                intent.putExtra("rain_screen_mode", cfg.screenMode);
                intent.putExtra("rain_res_label", resLabel);
                intent.putExtra("rain_latin_font", cfg.latinFont);
                if (rainRootDir != null) intent.putExtra("rain_root_dir", rainRootDir);
                startActivity(intent);
                overridePendingTransition(0, 0);
            });
        } catch (Exception e) {
            launchingGame = false;
            Log.e(TAG, "handleStartGame failed: " + e.getMessage(), e);
            Toast.makeText(this, "Launch failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void ensureContainerReady(String gameDir, RainConfigBridge cfg, boolean lowRam,
                                      com.winlator.core.Callback<Container> cb) {
        ContainerManager mgr = new ContainerManager(this);
        if (autoProfile == null) autoProfile = RainDeviceProfile.detect(this);
        ArrayList<Container> list = mgr.getContainers();
        if (!list.isEmpty()) {
            Container c = list.get(0);
            applyContainerConfig(c, gameDir, cfg, lowRam);
            c.saveData();
            cb.call(c);
            return;
        }
        try {
            JSONObject data = new JSONObject();
            data.put("name", "RainFrontier");
            mgr.createContainerAsync(data, c -> {
                if (c != null) {
                    applyContainerConfig(c, gameDir, cfg, lowRam);
                    c.saveData();
                }
                cb.call(c);
            });
        } catch (Exception e) {
            Log.e(TAG, "createContainer failed: " + e.getMessage(), e);
            cb.call(null);
        }
    }

    /** Automatic background emulation tuning synced with Launcher config.bin settings. */
    private void applyContainerConfig(Container c, String gameDir, RainConfigBridge cfg, boolean lowRam) {
        autoProfile.applyTo(c);

        boolean safe = prefs.getBoolean(RainDashboardDrawer.KEY_SAFE_MODE, false);
        String drv = prefs.getString(RainDashboardDrawer.KEY_DRIVER, "auto");
        if (safe || "system".equals(drv)) {
            c.setGraphicsDriver(GraphicsDrivers.VORTEK + "," + GraphicsDrivers.GLADIO);
            c.setDXWrapper(DXWrappers.WINED3D);
            c.setDXWrapperConfig("");
            c.setBox64Preset(Box64Preset.STABILITY);
        } else if (GraphicsDrivers.TURNIP.equals(drv) || GraphicsDrivers.VORTEK.equals(drv)) {
            c.setGraphicsDriver(drv + "," + GraphicsDrivers.GLADIO);
        }

        int[] targetRes = resolveTargetResolution(cfg, lowRam);
        c.setScreenSize(targetRes[0] + "x" + targetRes[1]);

        boolean hudOn = prefs.getBoolean(RainDashboardDrawer.KEY_HUD_ENABLED, true);
        boolean hudExtra = prefs.getBoolean(RainDashboardDrawer.KEY_HUD_CPU, false)
                || prefs.getBoolean(RainDashboardDrawer.KEY_HUD_RAM, false)
                || prefs.getBoolean(RainDashboardDrawer.KEY_HUD_BAT, false);
        int hudMode = !hudOn ? FrameRating.Mode.DISABLED.ordinal()
                : hudExtra ? FrameRating.Mode.FULL.ordinal()
                : FrameRating.Mode.SIMPLE.ordinal();
        c.setHUDMode((byte) hudMode);

        c.setDrives("D:" + AppUtils.DIRECTORY_DOWNLOADS
                + "E:" + AppUtils.INTERNAL_STORAGE
                + "F:" + gameDir);
    }

    private int[] resolveTargetResolution(RainConfigBridge cfg, boolean lowRam) {
        if (lowRam) return new int[]{960, 544};
        if (cfg != null && cfg.useMonitorRes) {
            android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
            getWindowManager().getDefaultDisplay().getRealMetrics(dm);
            int w = Math.max(dm.widthPixels, dm.heightPixels);
            int h = Math.min(dm.widthPixels, dm.heightPixels);
            w = Math.max(640, Math.min(4096, w));
            h = Math.max(480, Math.min(4096, h));
            return new int[]{w, h};
        }
        if (cfg != null && cfg.width >= 640 && cfg.height >= 480) {
            return new int[]{cfg.width, cfg.height};
        }
        return new int[]{1280, 720};
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
