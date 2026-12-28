package io.github.wujinzhidou;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.system.OsConstants;
import android.net.wifi.WifiManager;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.InetAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

public final class HostService extends Service {
    static final String ACTION_STATUS = "io.github.wujinzhidou.STATUS";
    static final String ACTION_STOP = "io.github.wujinzhidou.STOP_HOST";
    static final String EXTRA_STATUS = "status";
    private static final int NOTIFICATION_ID = 31;
    private static volatile String status = "尚未启动房主服务";
    private static volatile boolean serverReady;
    private static volatile boolean startFailed;

    private volatile Process process;
    private volatile boolean stopping;
    private File prootPidFile;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private Thread worker;
    private final Object processLock = new Object();

    static String currentStatus() { return status; }
    static boolean ownsRunningServer() { return serverReady; }
    static boolean didStartFail() { return startFailed; }

    @Override public void onCreate() {
        super.onCreate();
        createChannel();
        startForeground(NOTIFICATION_ID, notification("正在准备房主服务"));
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WujinZhidou:Host");
        wakeLock.acquire();
        WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
        wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "WujinZhidou:LAN");
        wifiLock.acquire();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (worker == null || !worker.isAlive()) {
            startFailed = false;
            if (process == null || !process.isAlive()) serverReady = false;
            worker = new Thread(this::startServer, "wujin-host-start");
            worker.start();
        }
        return START_NOT_STICKY;
    }

    private void startServer() {
        try {
            Process active = process;
            if (active != null && active.isAlive()) {
                waitForServer();
                return;
            }
            closeStaleOwnedServer();
            if (!isPortAvailable()) {
                publish("端口 3000 仍被其他服务占用。请在对应应用中停止服务后，点击重新连接游戏服务");
                return;
            }
            publish("正在安装精简运行环境…");
            File rootfs = RuntimeInstaller.install(this);
            if (stopping) return;
            publish("正在准备游戏文件…");
            File game = GameInstaller.install(this);
            if (stopping) return;
            writeResolver(rootfs);

            String nativeDir = getApplicationInfo().nativeLibraryDir;
            File temporary = new File(getCacheDir(), "proot-tmp");
            if (!temporary.isDirectory() && !temporary.mkdirs()) throw new IllegalStateException("无法创建临时目录");
            ArrayList<String> argv = new ArrayList<>();
            argv.add(new File(nativeDir, "libproot.so").getAbsolutePath());
            argv.add("--kill-on-exit");
            argv.add("--link2symlink");
            argv.add("--sysvipc");
            argv.add("-L");
            argv.add("-0");
            argv.add("--rootfs=" + rootfs.getAbsolutePath());
            argv.add("--cwd=/opt/wujin");
            bind(argv, "/dev");
            bind(argv, "/dev/urandom:/dev/random");
            bind(argv, "/proc");
            bind(argv, "/proc/self/fd:/dev/fd");
            bind(argv, "/proc/self/fd/0:/dev/stdin");
            bind(argv, "/proc/self/fd/1:/dev/stdout");
            bind(argv, "/proc/self/fd/2:/dev/stderr");
            bind(argv, "/sys");
            bind(argv, new File(rootfs, "var/lib/dsh-app/shm").getAbsolutePath() + ":/dev/shm");
            bind(argv, new File(rootfs, "var/lib/dsh-app/empty").getAbsolutePath() + ":/sys/fs/selinux");
            bind(argv, "/system");
            bind(argv, "/apex");
            bind(argv, game.getAbsolutePath() + ":/opt/wujin");
            argv.add("/usr/bin/env");
            argv.add("-i");
            argv.add("HOME=/root");
            argv.add("USER=root");
            argv.add("LOGNAME=root");
            argv.add("PATH=/opt/node/bin:/usr/local/bin:/usr/bin:/bin");
            argv.add("LANG=C.UTF-8");
            argv.add("TERM=xterm-256color");
            argv.add("TMPDIR=/tmp");
            argv.add("NODE_OPTIONS=--dns-result-order=ipv4first");
            argv.add("NODE_USE_SYSTEM_CA=1");
            argv.add("/opt/node/bin/node");
            argv.add("/opt/wujin/server.js");

            prootPidFile = new File(getCacheDir(), "wujin-proot.pid");
            prootPidFile.delete();
            ArrayList<String> launch = new ArrayList<>();
            launch.add("/system/bin/sh");
            launch.add("-c");
            launch.add("echo $$ > \"$1\"; shift; exec \"$@\"");
            launch.add("wujin-proot");
            launch.add(prootPidFile.getAbsolutePath());
            launch.addAll(argv);
            ProcessBuilder builder = new ProcessBuilder(launch).directory(getFilesDir());
            builder.redirectErrorStream(true);
            builder.environment().clear();
            builder.environment().put("PATH", "/system/bin:/system/xbin");
            builder.environment().put("HOME", getFilesDir().getAbsolutePath());
            builder.environment().put("TMPDIR", temporary.getAbsolutePath());
            builder.environment().put("PROOT_TMP_DIR", temporary.getAbsolutePath());
            builder.environment().put("PROOT_L2S_DIR", new File(rootfs, "root/.l2s").getAbsolutePath());
            builder.environment().put("PROOT_LOADER", new File(nativeDir, "libproot-loader.so").getAbsolutePath());
            builder.environment().put("LD_LIBRARY_PATH", nativeDir);
            builder.environment().put("ANDROID_ROOT", "/system");
            builder.environment().put("ANDROID_DATA", "/data");

            synchronized (processLock) {
                if (stopping) return;
                process = builder.start();
            }
            publish("Node.js 正在启动…");
            Thread logReader = new Thread(this::readOutput, "wujin-host-log");
            logReader.setDaemon(true);
            logReader.start();
            waitForServer();
        } catch (Exception e) {
            Log.e("WujinHost", "房主服务启动失败", e);
            if (!stopping) publish("启动失败：" + cleanMessage(e));
        }
    }

    private boolean isPortAvailable() {
        try (ServerSocket socket = new ServerSocket()) {
            socket.setReuseAddress(false);
            socket.bind(new InetSocketAddress("0.0.0.0", 3000));
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** Stops only a PRoot process recorded by this app and still running our own game command. */
    private void closeStaleOwnedServer() throws Exception {
        File pidFile = new File(getCacheDir(), "wujin-proot.pid");
        if (!pidFile.isFile()) return;
        int pid;
        try {
            pid = Integer.parseInt(new String(java.nio.file.Files.readAllBytes(pidFile.toPath()), StandardCharsets.UTF_8).trim());
        } catch (Exception invalidPid) {
            pidFile.delete();
            return;
        }
        if (pid <= 1 || !isOwnedGameProcess(pid)) {
            // A stale or reused PID is not authority to signal an unrelated process.
            pidFile.delete();
            return;
        }

        publish("正在关闭旧服务…");
        try { android.system.Os.kill(pid, OsConstants.SIGTERM); }
        catch (Exception gone) { if (isOwnedGameProcess(pid)) throw gone; }
        long gracefulDeadline = System.currentTimeMillis() + 5_000;
        while (System.currentTimeMillis() < gracefulDeadline && isOwnedGameProcess(pid)) {
            Thread.sleep(250);
        }
        if (isOwnedGameProcess(pid)) {
            try { android.system.Os.kill(pid, OsConstants.SIGKILL); }
            catch (Exception gone) { if (isOwnedGameProcess(pid)) throw gone; }
        }
        long deadline = System.currentTimeMillis() + 5_000;
        while (System.currentTimeMillis() < deadline && (!isPortAvailable() || isOwnedGameProcess(pid))) {
            Thread.sleep(250);
        }
        if (isPortAvailable() && !isOwnedGameProcess(pid)) pidFile.delete();
    }

    private boolean isOwnedGameProcess(int pid) {
        File commandLine = new File("/proc/" + pid + "/cmdline");
        try {
            byte[] bytes = java.nio.file.Files.readAllBytes(commandLine.toPath());
            String command = new String(bytes, StandardCharsets.UTF_8).replace('\0', ' ');
            String expectedRoot = new File(getFilesDir(), "runtime/rootfs").getAbsolutePath();
            String expectedProot = new File(getApplicationInfo().nativeLibraryDir, "libproot.so").getAbsolutePath();
            return command.contains(expectedProot)
                    && command.contains("--rootfs=" + expectedRoot)
                    && command.contains("/opt/wujin/server.js");
        } catch (Exception ignored) {
            return false;
        }
    }

    private void waitForServer() {
        for (int i = 0; i < 480 && !stopping; i++) {
            Process child = process;
            if (child == null || !child.isAlive()) {
                publish("游戏服务已退出，请检查运行环境");
                return;
            }
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) new URL("http://127.0.0.1:3000/api/version").openConnection();
                connection.setConnectTimeout(700);
                connection.setReadTimeout(700);
                if (connection.getResponseCode() == 200) {
                    serverReady = true;
                    publish("房主服务已就绪 · 端口 3000");
                    return;
                }
            } catch (Exception ignored) {
            } finally {
                if (connection != null) connection.disconnect();
            }
            try { Thread.sleep(500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
        }
        if (!stopping) publish("启动超时，请检查手机 Wi-Fi 或热点连接后重试");
    }

    private void readOutput() {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            while (reader.readLine() != null) { }
        } catch (Exception ignored) {
        }
        if (!stopping && process != null && !process.isAlive()) publish("游戏服务已退出，请重新启动");
    }

    private void writeResolver(File rootfs) throws Exception {
        StringBuilder content = new StringBuilder();
        ConnectivityManager manager = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        Network network = manager.getActiveNetwork();
        LinkProperties properties = network == null ? null : manager.getLinkProperties(network);
        if (properties != null) for (InetAddress address : properties.getDnsServers()) {
            content.append("nameserver ").append(address.getHostAddress()).append('\n');
        }
        File file = new File(rootfs, "etc/resolv.conf");
        try (FileOutputStream out = new FileOutputStream(file, false)) {
            out.write(content.toString().getBytes(StandardCharsets.UTF_8));
        }
    }

    private static void bind(List<String> args, String pair) {
        args.add("-b");
        args.add(pair);
    }

    private String cleanMessage(Exception e) {
        String message = e.getMessage();
        return message == null || message.trim().isEmpty() ? e.getClass().getSimpleName() : message;
    }

    private void publish(String text) {
        status = text;
        serverReady = text.startsWith("房主服务已就绪") || text.startsWith("本机游戏服务已运行");
        startFailed = text.startsWith("启动失败：") || text.startsWith("端口 3000 已被其他服务占用")
                || text.startsWith("游戏服务已退出") || text.startsWith("启动超时");
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        manager.notify(NOTIFICATION_ID, notification(text));
        Intent event = new Intent(ACTION_STATUS).setPackage(getPackageName()).putExtra(EXTRA_STATUS, text);
        sendBroadcast(event);
    }

    private Notification notification(String text) {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent content = PendingIntent.getActivity(this, 1, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent stop = new Intent(this, HostService.class).setAction(ACTION_STOP);
        PendingIntent action = PendingIntent.getService(this, 2, stop, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, "wujin-host")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentTitle("无尽智斗房主服务")
                .setContentText(text)
                .setContentIntent(content)
                .setOngoing(true)
                .addAction(android.R.drawable.ic_media_pause, "停止", action)
                .build();
    }

    private void createChannel() {
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(new NotificationChannel("wujin-host", "房主服务", NotificationManager.IMPORTANCE_LOW));
        }
    }

    @Override public void onDestroy() {
        synchronized (processLock) {
            stopping = true;
            serverReady = false;
            Process child = process;
            if (child != null && child.isAlive()) {
                try {
                    int pid = prootPidFile != null ? Integer.parseInt(new String(java.nio.file.Files.readAllBytes(prootPidFile.toPath()), StandardCharsets.UTF_8).trim()) : 0;
                    if (pid > 0) android.system.Os.kill(pid, OsConstants.SIGQUIT);
                    else child.destroy();
                }
                catch (Exception ignored) { child.destroy(); }
            }
        }
        if (prootPidFile != null) prootPidFile.delete();
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        publish("房主服务已停止");
        stopForeground(true);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
