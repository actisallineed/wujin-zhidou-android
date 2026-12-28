package io.github.wujinzhidou;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.webkit.WebChromeClient;
import android.webkit.DownloadListener;
import android.webkit.WebResourceRequest;
import android.webkit.ValueCallback;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

public final class MainActivity extends Activity {
    private static final int REQUEST_CAMERA = 71;
    private static final int REQUEST_SCAN = 72;
    private static final int REQUEST_FILE = 73;
    private static final int REQUEST_EXPORT = 74;
    private static final String LOOPBACK = "http://127.0.0.1:3000";
    private FrameLayout root;
    private LinearLayout toolbar;
    private WebView web;
    private TextView status;
    private Button retryButton;
    private ValueCallback<Uri[]> fileChooser;
    private String exportUrl;
    private volatile boolean waitingForHost;
    private final BroadcastReceiver statusReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            String text = intent.getStringExtra(HostService.EXTRA_STATUS);
            if (text != null && status != null) status.setText(text);
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(Color.rgb(20, 16, 12));
        getWindow().setNavigationBarColor(Color.rgb(20, 16, 12));
        showHome();
    }

    @Override protected void onStart() {
        super.onStart();
        IntentFilter filter = new IntentFilter(HostService.ACTION_STATUS);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(statusReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(statusReceiver, filter);
        if (status != null) status.setText(HostService.currentStatus());
    }

    @Override protected void onStop() {
        unregisterReceiver(statusReceiver);
        super.onStop();
    }

    private void showHome() {
        web = null;
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.rgb(20, 16, 12));
        LinearLayout loading = new LinearLayout(this);
        loading.setOrientation(LinearLayout.VERTICAL);
        loading.setGravity(Gravity.CENTER);
        loading.setPadding(dp(24), dp(30), dp(24), dp(24));

        TextView title = text("无尽智斗", 30, Color.rgb(243, 231, 206));
        title.setTypeface(android.graphics.Typeface.create("serif", android.graphics.Typeface.BOLD));
        loading.addView(title);

        status = text("正在准备游戏首页…", 15, Color.rgb(200, 184, 146));
        status.setGravity(Gravity.CENTER_VERTICAL);
        status.setPadding(dp(12), dp(12), dp(12), dp(12));
        status.setBackgroundColor(Color.rgb(30, 23, 16));
        LinearLayout.LayoutParams statusParams = new LinearLayout.LayoutParams(-1, dp(52));
        statusParams.topMargin = dp(18);
        loading.addView(status, statusParams);

        retryButton = button("重新连接游戏服务", true);
        retryButton.setVisibility(View.GONE);
        LinearLayout.LayoutParams retryParams = new LinearLayout.LayoutParams(-1, dp(52));
        retryParams.topMargin = dp(14);
        loading.addView(retryButton, retryParams);
        retryButton.setOnClickListener(v -> startHost());

        root.addView(loading, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        if (HostService.ownsRunningServer()) openGame(LOOPBACK + "/");
        else startHost();
    }

    private void startHost() {
        if (waitingForHost) return;
        waitingForHost = true;
        if (retryButton != null) retryButton.setVisibility(View.GONE);
        status.setText("正在启动房主服务，首次启动需要准备运行文件…");
        Intent service = new Intent(this, HostService.class);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(service); else startService(service);
        new Thread(() -> {
            long deadline = System.currentTimeMillis() + 300_000;
            while (!isFinishing() && System.currentTimeMillis() < deadline) {
                if (HostService.ownsRunningServer()) {
                    runOnUiThread(() -> openGame(LOOPBACK + "/"));
                    return;
                }
                if (HostService.didStartFail()) {
                    runOnUiThread(() -> {
                        waitingForHost = false;
                        if (status != null) status.setText(HostService.currentStatus());
                        if (retryButton != null) retryButton.setVisibility(View.VISIBLE);
                    });
                    return;
                }
                try { Thread.sleep(500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
            }
            runOnUiThread(() -> {
                waitingForHost = false;
                if (status != null) status.setText(HostService.currentStatus());
                if (retryButton != null) retryButton.setVisibility(View.VISIBLE);
            });
        }, "wujin-host-health").start();
    }

    private void saveExport(Uri destination, String address) {
        new Thread(() -> {
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) new URL(address).openConnection();
                connection.setConnectTimeout(5_000);
                connection.setReadTimeout(30_000);
                if (connection.getResponseCode() != 200) throw new IllegalStateException("游戏导出失败");
                try (InputStream input = connection.getInputStream();
                     OutputStream output = getContentResolver().openOutputStream(destination, "wt")) {
                    if (output == null) throw new IllegalStateException("无法写入所选文件");
                    byte[] buffer = new byte[16 * 1024];
                    int count;
                    while ((count = input.read(buffer)) >= 0) output.write(buffer, 0, count);
                }
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "文件已保存", Toast.LENGTH_LONG).show());
            } catch (Exception e) {
                try { getContentResolver().delete(destination, null, null); }
                catch (Exception ignored) { }
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "导出失败：" + e.getMessage(), Toast.LENGTH_LONG).show());
            } finally {
                if (connection != null) connection.disconnect();
            }
        }, "wujin-export").start();
    }

    private void requestExport(String address) {
        exportUrl = address;
        Intent create = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        create.addCategory(Intent.CATEGORY_OPENABLE);
        create.setType("text/markdown");
        create.putExtra(Intent.EXTRA_TITLE, exportFileName(address, "text/markdown"));
        try {
            startActivityForResult(create, REQUEST_EXPORT);
        } catch (android.content.ActivityNotFoundException e) {
            exportUrl = null;
            Toast.makeText(this, "系统未提供文件保存界面", Toast.LENGTH_LONG).show();
        }
    }

    private void requestScan() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQUEST_CAMERA);
        } else {
            startActivityForResult(new Intent(this, QrScannerActivity.class), REQUEST_SCAN);
        }
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == REQUEST_CAMERA && results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
            startActivityForResult(new Intent(this, QrScannerActivity.class), REQUEST_SCAN);
        } else if (requestCode == REQUEST_CAMERA) {
            Toast.makeText(this, "需要相机权限才能扫描房间二维码", Toast.LENGTH_LONG).show();
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_FILE) {
            if (fileChooser != null) {
                Uri uri = resultCode == RESULT_OK && data != null ? data.getData() : null;
                fileChooser.onReceiveValue(uri == null ? null : new Uri[]{uri});
                fileChooser = null;
            }
            return;
        }
        if (requestCode == REQUEST_EXPORT) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null && exportUrl != null) {
                saveExport(data.getData(), exportUrl);
            }
            exportUrl = null;
            return;
        }
        if (requestCode != REQUEST_SCAN || resultCode != RESULT_OK || data == null) return;
        String address = data.getStringExtra(QrScannerActivity.EXTRA_TEXT);
        if (!isGameInvite(address)) {
            Toast.makeText(this, "这不是无尽智斗房间二维码。请扫房主屏幕上的入局码。", Toast.LENGTH_LONG).show();
            return;
        }
        if (web != null) web.loadUrl(address); else openGame(address);
    }

    private boolean isGameInvite(String address) {
        if (address == null) return false;
        Uri uri = Uri.parse(address);
        String host = uri.getHost();
        String code = uri.getQueryParameter("code");
        return "http".equalsIgnoreCase(uri.getScheme()) && uri.getPort() == 3000
                && host != null && isLanHost(host) && "/play".equals(uri.getPath())
                && code != null && code.matches("[0-9]{4}");
    }

    private boolean isLanHost(String host) {
        if ("localhost".equalsIgnoreCase(host)) return true;
        String[] parts = host.split("\\.");
        if (parts.length != 4) return false;
        try {
            int a = Integer.parseInt(parts[0]);
            int b = Integer.parseInt(parts[1]);
            Integer.parseInt(parts[2]);
            Integer.parseInt(parts[3]);
            return a == 10 || a == 127 || a == 192 && b == 168 || a == 172 && b >= 16 && b <= 31 || a == 169 && b == 254;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private void openGame(String address) {
        waitingForHost = false;
        root.removeAllViews();
        LinearLayout shell = new LinearLayout(this);
        shell.setOrientation(LinearLayout.VERTICAL);
        shell.setBackgroundColor(Color.rgb(20, 16, 12));

        toolbar = new LinearLayout(this);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setPadding(dp(8), dp(4), dp(8), dp(4));
        toolbar.setBackgroundColor(Color.rgb(30, 23, 16));
        Button back = button("首页", false);
        toolbar.addView(back, new LinearLayout.LayoutParams(dp(66), dp(42)));
        back.setOnClickListener(v -> web.loadUrl(LOOPBACK + "/"));
        TextView label = text("无尽智斗", 16, Color.rgb(243, 231, 206));
        label.setGravity(Gravity.CENTER);
        toolbar.addView(label, new LinearLayout.LayoutParams(0, -1, 1));
        Button scan = button("扫码", false);
        toolbar.addView(scan, new LinearLayout.LayoutParams(dp(66), dp(42)));
        scan.setOnClickListener(v -> requestScan());
        shell.addView(toolbar, new LinearLayout.LayoutParams(-1, dp(50)));

        web = new WebView(this);
        web.setBackgroundColor(Color.rgb(20, 16, 12));
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.getSettings().setDatabaseEnabled(true);
        web.getSettings().setAllowFileAccess(false);
        web.getSettings().setAllowContentAccess(false);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                String host = uri.getHost();
                boolean local = "127.0.0.1".equals(host) && uri.getPort() == 3000;
                if (local && "/api/replay".equals(uri.getPath())) {
                    requestExport(uri.toString());
                    return true;
                }
                boolean invite = "http".equalsIgnoreCase(uri.getScheme()) && uri.getPort() == 3000
                        && host != null && isLanHost(host);
                return !(local || invite);
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onJsAlert(WebView view, String url, String message, android.webkit.JsResult result) {
                new AlertDialog.Builder(MainActivity.this)
                        .setMessage(message)
                        .setPositiveButton("确定", (dialog, which) -> result.confirm())
                        .setOnCancelListener(dialog -> result.cancel())
                        .show();
                return true;
            }

            @Override public boolean onJsConfirm(WebView view, String url, String message, android.webkit.JsResult result) {
                new AlertDialog.Builder(MainActivity.this)
                        .setMessage(message)
                        .setPositiveButton("确定", (dialog, which) -> result.confirm())
                        .setNegativeButton("取消", (dialog, which) -> result.cancel())
                        .setOnCancelListener(dialog -> result.cancel())
                        .show();
                return true;
            }

            @Override public boolean onJsPrompt(WebView view, String url, String message, String defaultValue, android.webkit.JsPromptResult result) {
                EditText value = new EditText(MainActivity.this);
                value.setText(defaultValue);
                value.setSingleLine(true);
                value.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
                value.setImeOptions(EditorInfo.IME_ACTION_DONE);
                LinearLayout content = new LinearLayout(MainActivity.this);
                content.setPadding(dp(22), dp(8), dp(22), 0);
                content.addView(value, new LinearLayout.LayoutParams(-1, dp(52)));
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle(message)
                        .setView(content)
                        .setPositiveButton("确定", (dialog, which) -> result.confirm(value.getText().toString()))
                        .setNegativeButton("取消", (dialog, which) -> result.cancel())
                        .setOnCancelListener(dialog -> result.cancel())
                        .show();
                return true;
            }

            @Override public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (fileChooser != null) fileChooser.onReceiveValue(null);
                fileChooser = callback;
                Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                picker.addCategory(Intent.CATEGORY_OPENABLE);
                picker.setType("*/*");
                picker.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/json", "text/json", "text/plain"});
                try {
                    startActivityForResult(picker, REQUEST_FILE);
                    return true;
                } catch (android.content.ActivityNotFoundException e) {
                    fileChooser = null;
                    callback.onReceiveValue(null);
                    Toast.makeText(MainActivity.this, "系统未提供文件选择器", Toast.LENGTH_LONG).show();
                    return false;
                }
            }

        });
        web.setDownloadListener(new DownloadListener() {
            @Override public void onDownloadStart(String address, String userAgent, String contentDisposition, String mimeType, long contentLength) {
                Uri uri = Uri.parse(address);
                if (!"http".equalsIgnoreCase(uri.getScheme()) || !"127.0.0.1".equals(uri.getHost()) || uri.getPort() != 3000) {
                    Toast.makeText(MainActivity.this, "仅允许保存本机游戏导出的文件", Toast.LENGTH_LONG).show();
                    return;
                }
                exportUrl = address;
                Intent create = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                create.addCategory(Intent.CATEGORY_OPENABLE);
                String outputType = mimeType == null || mimeType.isEmpty() ? "text/plain" : mimeType;
                create.setType(outputType);
                create.putExtra(Intent.EXTRA_TITLE, exportFileName(address, outputType));
                startActivityForResult(create, REQUEST_EXPORT);
            }
        });
        shell.addView(web, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(shell, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        web.loadUrl(address);
    }

    @Override public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    private Button button(String label, boolean primary) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextSize(primary ? 17 : 14);
        button.setAllCaps(false);
        button.setTextColor(primary ? Color.rgb(20, 16, 12) : Color.rgb(200, 184, 146));
        button.setBackgroundColor(primary ? Color.rgb(176, 141, 87) : Color.rgb(46, 35, 24));
        return button;
    }

    private TextView text(String label, int size, int color) {
        TextView view = new TextView(this);
        view.setText(label);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private LinearLayout.LayoutParams wrap() { return new LinearLayout.LayoutParams(-2, -2); }
    private int dp(int value) { return (int) (value * getResources().getDisplayMetrics().density + .5f); }

    private String exportFileName(String address, String mimeType) {
        Uri uri = Uri.parse(address);
        String path = uri.getPath() == null ? "" : uri.getPath();
        if (path.startsWith("/api/scenarios/export")) return "无尽智斗-剧本模板.json";
        if (path.startsWith("/api/replay")) return "无尽智斗-复盘.md";
        if (mimeType != null && mimeType.toLowerCase().contains("json")) return "无尽智斗-剧本.json";
        return "无尽智斗-导出文件.txt";
    }
}
