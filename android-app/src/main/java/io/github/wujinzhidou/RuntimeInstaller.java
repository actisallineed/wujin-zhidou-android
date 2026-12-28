package io.github.wujinzhidou;

import android.content.Context;
import android.util.Log;

import org.tukaani.xz.XZInputStream;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.UUID;

final class RuntimeInstaller {
    private static final String ASSET = "runtime/wujin-rootfs-arm64.tar.xz";
    private static final String VERSION = "dsh-go-v2.3.3-r17-wujin1";
    private static final String TAG = "WujinRuntime";
    private static final long MIN_AVAILABLE_BYTES = 350L * 1024 * 1024;

    static File install(Context context) throws IOException {
        File files = context.getFilesDir();
        File root = new File(files, "runtime/rootfs");
        File node = new File(root, "opt/node/bin/node");
        File marker = new File(root, ".wujin-runtime-ready");
        if (node.isFile() && marker.isFile() && markerContents(marker).equals(VERSION) && node.canExecute()) return root;

        File parent = root.getParentFile();
        if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("无法创建运行目录");
        cleanStaleStagingDirectories(parent);
        long available = files.getUsableSpace();
        if (available < MIN_AVAILABLE_BYTES) {
            long availableMb = available / (1024 * 1024);
            throw new IOException("手机存储空间不足：运行环境安装至少需要 350 MB 可用空间，当前约 " + availableMb + " MB");
        }

        File staging = new File(parent, "rootfs.pending." + UUID.randomUUID());
        if (!staging.mkdir()) throw new IOException("无法创建运行目录");
        try {
            try (InputStream asset = context.getAssets().open(ASSET);
                 XZInputStream xz = new XZInputStream(new BufferedInputStream(asset))) {
                extractTar(xz, staging.toPath());
            }

            deleteTree(root);
            if (!staging.renameTo(root)) throw new IOException("无法安装 Node 运行环境");
            for (String path : new String[]{"root", "root/.l2s", "tmp", "var/lib/dsh-app/shm", "var/lib/dsh-app/empty"}) {
                File dir = new File(root, path);
                if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("无法创建运行目录 " + path);
            }
            makeExecutable(root, "opt/node/bin/node", "Node.js");
            makeExecutable(root, "usr/bin/env", "环境变量工具");
            makeExecutable(root, "usr/lib/aarch64-linux-gnu/ld-linux-aarch64.so.1", "Node.js 动态链接器");
            try (FileOutputStream out = new FileOutputStream(marker, false)) {
                out.write(VERSION.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            return root;
        } catch (Throwable failure) {
            try {
                deleteTree(staging);
            } catch (Throwable cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
                Log.w(TAG, "无法清理失败的运行环境暂存目录 " + staging.getName(), cleanupFailure);
            }
            if (failure instanceof IOException) throw (IOException) failure;
            if (failure instanceof RuntimeException) throw (RuntimeException) failure;
            if (failure instanceof Error) throw (Error) failure;
            throw new IOException("运行环境安装失败", failure);
        }
    }

    private static void cleanStaleStagingDirectories(File parent) {
        File[] children = parent.listFiles();
        if (children == null) return;
        for (File child : children) {
            String name = child.getName();
            if (!name.equals("rootfs.pending") && !name.startsWith("rootfs.pending.")) continue;
            try {
                deleteTree(child);
            } catch (Exception e) {
                Log.w(TAG, "无法清理旧的运行环境暂存目录 " + name, e);
            }
        }
    }

    private static void makeExecutable(File root, String relativePath, String label) throws IOException {
        File file = new File(root, relativePath);
        if (!file.isFile()) throw new IOException("运行环境缺少" + label + "文件：" + relativePath);
        if (!file.setExecutable(true, false)) throw new IOException("无法设置" + label + "运行权限：" + relativePath);
    }

    private static String markerContents(File marker) throws IOException {
        byte[] bytes = new byte[(int) marker.length()];
        try (InputStream in = new FileInputStream(marker)) {
            int at = 0;
            while (at < bytes.length) {
                int n = in.read(bytes, at, bytes.length - at);
                if (n < 0) break;
                at += n;
            }
        }
        return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
    }

    private static void extractTar(InputStream in, Path root) throws IOException {
        byte[] header = new byte[512];
        while (true) {
            int got = readBlock(in, header);
            if (got == 0) return;
            if (got != 512 || allZero(header)) return;

            String name = field(header, 0, 100);
            String prefix = field(header, 345, 155);
            if (!prefix.isEmpty()) name = prefix + "/" + name;
            if (name.isEmpty()) throw new IOException("运行包中的文件名为空");

            long size = octal(header, 124, 12);
            int type = header[156] & 0xff;
            Path target = root.resolve(name).normalize();
            if (!target.startsWith(root)) throw new IOException("运行包路径越界");

            if (type == '5') {
                Files.createDirectories(target);
            } else if (type == '2') {
                String link = field(header, 157, 100);
                Path linkPath = target.getParent().resolve(link).normalize();
                if (!linkPath.startsWith(root)) throw new IOException("运行包链接越界");
                Files.createDirectories(target.getParent());
                Files.createSymbolicLink(target, Paths.get(link));
            } else if (type == 0 || type == '0') {
                Files.createDirectories(target.getParent());
                try (FileOutputStream out = new FileOutputStream(target.toFile())) {
                    copyExactly(in, out, size);
                }
                skipExactly(in, (512 - size % 512) % 512);
                continue;
            } else {
                throw new IOException("运行包含不支持的条目类型 " + type);
            }
            skipExactly(in, size + (512 - size % 512) % 512);
        }
    }

    private static int readBlock(InputStream in, byte[] block) throws IOException {
        int at = 0;
        while (at < block.length) {
            int n = in.read(block, at, block.length - at);
            if (n < 0) return at;
            at += n;
        }
        return at;
    }

    private static String field(byte[] bytes, int start, int length) {
        int end = start;
        while (end < start + length && bytes[end] != 0) end++;
        return new String(bytes, start, end - start, java.nio.charset.StandardCharsets.UTF_8);
    }

    private static long octal(byte[] bytes, int start, int length) throws IOException {
        long value = 0;
        int end = start + length;
        int at = start;
        while (at < end && (bytes[at] == 0 || bytes[at] == ' ')) at++;
        for (; at < end && bytes[at] >= '0' && bytes[at] <= '7'; at++) {
            value = value * 8 + bytes[at] - '0';
        }
        if (value < 0) throw new IOException("运行包大小无效");
        return value;
    }

    private static boolean allZero(byte[] bytes) {
        for (byte b : bytes) if (b != 0) return false;
        return true;
    }

    private static void copyExactly(InputStream in, FileOutputStream out, long left) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        while (left > 0) {
            int n = in.read(buffer, 0, (int) Math.min(buffer.length, left));
            if (n < 0) throw new IOException("运行包文件被截断");
            out.write(buffer, 0, n);
            left -= n;
        }
    }

    private static void skipExactly(InputStream in, long left) throws IOException {
        while (left > 0) {
            long n = in.skip(left);
            if (n == 0) {
                if (in.read() < 0) throw new IOException("运行包被截断");
                n = 1;
            }
            left -= n;
        }
    }

    static void deleteTree(File file) throws IOException {
        Path root = file.toPath();
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return;
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult visitFile(Path path, BasicFileAttributes attributes) throws IOException {
                Files.delete(path);
                return FileVisitResult.CONTINUE;
            }

            @Override public FileVisitResult postVisitDirectory(Path directory, IOException failure) throws IOException {
                if (failure != null) throw failure;
                Files.delete(directory);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private RuntimeInstaller() {}
}
