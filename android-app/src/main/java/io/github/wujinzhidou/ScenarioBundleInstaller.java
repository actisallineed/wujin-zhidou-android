package io.github.wujinzhidou;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;

/** Installs APK-bundled scenarios while keeping files imported or edited by the owner. */
final class ScenarioBundleInstaller {
    static final String LEGACY_BUILD_ID = "v3.2.0-d6106db";
    private static final String MANIFEST_NAME = ".apk-bundled-scenarios";
    private static final Map<String, String> LEGACY_BUNDLE;

    static {
        Map<String, String> files = new TreeMap<>();
        files.put("minsu-ye.json", "c313ce8bee47a88f0dd6f579c6bf6885515e9b46949500aa6de495672563dd4f");
        files.put("shuangyuan.json", "19591bda6c4f39fe3e10f1c650adb6a2bffd33ef6bf8f10056680386d5315f5c");
        files.put("wushanzhuang.json", "6c3728d02f281bd9c2a3e0a0c02e9cf06f4d5b8407f5430043f33a1021e9673e");
        LEGACY_BUNDLE = Collections.unmodifiableMap(files);
    }

    interface AssetSource {
        String[] list() throws IOException;
        InputStream open(String name) throws IOException;
    }

    static void install(File directory, AssetSource assets, String previousBuildId) throws IOException {
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("无法创建剧本目录");
        Map<String, byte[]> bundled = readBundle(assets);
        if (bundled.isEmpty()) throw new IOException("APK 中没有内置剧本");

        File marker = new File(directory, MANIFEST_NAME);
        Map<String, String> previous = marker.isFile()
                ? readManifest(marker)
                : LEGACY_BUILD_ID.equals(previousBuildId) ? LEGACY_BUNDLE : Collections.emptyMap();

        for (Map.Entry<String, String> entry : previous.entrySet()) {
            File installed = new File(directory, entry.getKey());
            if (!installed.isFile() || !entry.getValue().equals(sha256(readFile(installed)))) continue;
            byte[] replacement = bundled.get(entry.getKey());
            if (replacement == null) Files.delete(installed.toPath());
            else writeAtomic(installed, replacement);
        }

        for (Map.Entry<String, byte[]> entry : bundled.entrySet()) {
            File installed = new File(directory, entry.getKey());
            if (installed.exists() && !installed.isFile()) throw new IOException("剧本路径不是文件：" + entry.getKey());
            if (!installed.exists()) writeAtomic(installed, entry.getValue());
        }

        StringBuilder record = new StringBuilder();
        for (Map.Entry<String, byte[]> entry : bundled.entrySet()) {
            record.append(entry.getKey()).append('\t').append(sha256(entry.getValue())).append('\n');
        }
        writeAtomic(marker, record.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static Map<String, byte[]> readBundle(AssetSource assets) throws IOException {
        Map<String, byte[]> bundled = new TreeMap<>();
        String[] names = assets.list();
        if (names == null) return bundled;
        for (String name : names) {
            if (!name.endsWith(".json")) continue;
            if (name.startsWith(".") || name.contains("/") || name.contains("\\")) {
                throw new IOException("APK 内置剧本文件名无效：" + name);
            }
            bundled.put(name, readAll(assets.open(name)));
        }
        return bundled;
    }

    private static Map<String, String> readManifest(File marker) throws IOException {
        Map<String, String> result = new TreeMap<>();
        for (String line : new String(readFile(marker), StandardCharsets.UTF_8).split("\\r?\\n")) {
            if (line.isEmpty()) continue;
            String[] parts = line.split("\\t", 2);
            if (parts.length != 2 || !parts[0].endsWith(".json") || !parts[1].matches("[0-9a-f]{64}")) {
                throw new IOException("内置剧本版本清单格式无效");
            }
            if (result.put(parts[0], parts[1]) != null) throw new IOException("内置剧本版本清单含重复文件");
        }
        return result;
    }

    private static byte[] readFile(File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            return readAll(in);
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        try (InputStream input = in; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) >= 0) out.write(buffer, 0, count);
            return out.toByteArray();
        }
    }

    private static void writeAtomic(File destination, byte[] bytes) throws IOException {
        File parent = destination.getParentFile();
        File temp = File.createTempFile(".apk-scenario-", ".tmp", parent);
        try {
            try (FileOutputStream out = new FileOutputStream(temp)) {
                out.write(bytes);
                out.getFD().sync();
            }
            try {
                Files.move(temp.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temp.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp.toPath());
        }
    }

    private static String sha256(byte[] bytes) throws IOException {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder text = new StringBuilder(64);
            for (byte value : digest) text.append(String.format("%02x", value & 0xff));
            return text.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IOException("设备不支持 SHA-256", impossible);
        }
    }

    private ScenarioBundleInstaller() {}
}
