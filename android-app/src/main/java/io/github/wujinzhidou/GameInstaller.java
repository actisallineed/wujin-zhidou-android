package io.github.wujinzhidou;

import android.content.Context;
import android.content.res.AssetManager;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;

final class GameInstaller {
    static final String BUILD_ID = "v3.4.0-2abc3b4";
    private static final String[] CODE = {"server.js", "qr.js", "package.json", "src", "public", "node_modules"};

    static File install(Context context) throws IOException {
        File root = new File(context.getFilesDir(), "game");
        File marker = new File(root, ".apk-code-version");
        if (!root.isDirectory() && !root.mkdirs()) throw new IOException("无法创建游戏目录");
        String current = marker.isFile() ? read(marker) : "";
        boolean updating = !BUILD_ID.equals(current);
        if (updating) {
            for (String path : CODE) {
                File destination = new File(root, path);
                if ("src".equals(path) || "public".equals(path) || "node_modules".equals(path)) deleteTree(destination);
                copyTree(context.getAssets(), "game/" + path, destination);
            }
        }
        File scenarios = new File(root, "data/scenarios");
        ScenarioBundleInstaller.install(scenarios, new ScenarioBundleInstaller.AssetSource() {
            @Override public String[] list() throws IOException {
                return context.getAssets().list("game/data/scenarios");
            }
            @Override public InputStream open(String name) throws IOException {
                return context.getAssets().open("game/data/scenarios/" + name);
            }
        }, current);
        if (updating) {
            try (FileOutputStream out = new FileOutputStream(marker, false)) {
                out.write(BUILD_ID.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        }
        return root;
    }

    private static void deleteTree(File path) throws IOException {
        if (!path.exists()) return;
        if (path.isDirectory()) {
            File[] children = path.listFiles();
            if (children != null) for (File child : children) deleteTree(child);
        }
        if (!path.delete()) throw new IOException("无法清理旧游戏文件：" + path.getName());
    }

    private static String read(File file) throws IOException {
        byte[] bytes = new byte[(int) file.length()];
        try (InputStream in = new java.io.FileInputStream(file)) {
            int at = 0;
            while (at < bytes.length) {
                int n = in.read(bytes, at, bytes.length - at);
                if (n < 0) break;
                at += n;
            }
        }
        return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
    }

    private static void copyTree(AssetManager assets, String source, File destination) throws IOException {
        String[] children = assets.list(source);
        if (children != null && children.length > 0) {
            if (!destination.isDirectory() && !destination.mkdirs()) throw new IOException("无法创建游戏目录");
            for (String child : children) copyTree(assets, source + "/" + child, new File(destination, child));
            return;
        }
        File parent = destination.getParentFile();
        if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("无法创建游戏目录");
        try (InputStream in = assets.open(source); FileOutputStream out = new FileOutputStream(destination, false)) {
            byte[] buffer = new byte[32 * 1024];
            int n;
            while ((n = in.read(buffer)) >= 0) out.write(buffer, 0, n);
        }
    }

    private GameInstaller() {}
}
