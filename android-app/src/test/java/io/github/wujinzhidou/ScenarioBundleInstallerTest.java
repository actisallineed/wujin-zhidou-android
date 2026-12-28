package io.github.wujinzhidou;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.Enumeration;

/** Plain-JDK regression tests for first install and APK upgrades of built-in scenarios. */
public final class ScenarioBundleInstallerTest {
    private static final String PREFIX = "assets/game/data/scenarios/";

    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("Expected previous APK and new scenario asset directory");
        File previousApk = new File(args[0]);
        File newAssetDirectory = new File(args[1]);
        testFirstInstall(newAssetDirectory);
        testUpgradeAndUserData(previousApk, newAssetDirectory);
        System.out.println("Scenario bundle tests passed: first install, v3.2 migration, updated defaults, retired defaults, user data, and idempotent retry.");
    }

    private static void testFirstInstall(File newAssetDirectory) throws Exception {
        File target = temporaryDirectory();
        try {
            ScenarioBundleInstaller.install(target, new DirectoryAssets(newAssetDirectory), "");
            assertNames(target, "mei-xia-che-de-ren.json", "qing-si-zhe-an-ling.json", "shuangyuan.json");
            require(new File(target, ".apk-bundled-scenarios").isFile(), "first install writes the scenario manifest");
        } finally {
            deleteTree(target);
        }
    }

    private static void testUpgradeAndUserData(File previousApk, File newAssetDirectory) throws Exception {
        Map<String, byte[]> previous = readApkScenarios(previousApk);
        assertNames(previous.keySet(), "minsu-ye.json", "shuangyuan.json", "wushanzhuang.json");

        File target = temporaryDirectory();
        try {
            for (Map.Entry<String, byte[]> entry : previous.entrySet()) write(new File(target, entry.getKey()), entry.getValue());
            byte[] custom = bytes("imported by the owner\n");
            write(new File(target, "my-own-mystery.json"), custom);

            DirectoryAssets current = new DirectoryAssets(newAssetDirectory);
            ScenarioBundleInstaller.install(target, current, ScenarioBundleInstaller.LEGACY_BUILD_ID);
            assertNames(target, "mei-xia-che-de-ren.json", "my-own-mystery.json", "qing-si-zhe-an-ling.json", "shuangyuan.json");
            assertBytes(new File(target, "shuangyuan.json"), current.read("shuangyuan.json"), "bundled Shuangyuan is upgraded");
            assertBytes(new File(target, "my-own-mystery.json"), custom, "an imported scenario is preserved");

            byte[] userEdit = bytes("edited locally after the APK update\n");
            write(new File(target, "shuangyuan.json"), userEdit);
            Map<String, byte[]> nextBundle = new TreeMap<>();
            nextBundle.put("mei-xia-che-de-ren.json", current.read("mei-xia-che-de-ren.json"));
            nextBundle.put("shuangyuan.json", bytes("future packaged Shuangyuan\n"));
            nextBundle.put("next-case.json", bytes("new future script\n"));
            ScenarioBundleInstaller.install(target, new MapAssets(nextBundle), "v3.3.0-1ff8b0f");
            assertNames(target, "mei-xia-che-de-ren.json", "my-own-mystery.json", "next-case.json", "shuangyuan.json");
            assertBytes(new File(target, "shuangyuan.json"), userEdit, "a modified bundled scenario is preserved");
            assertBytes(new File(target, "my-own-mystery.json"), custom, "an imported scenario remains unchanged across later updates");

            ScenarioBundleInstaller.install(target, new MapAssets(nextBundle), "v3.3.0-1ff8b0f");
            assertBytes(new File(target, "shuangyuan.json"), userEdit, "retry is idempotent");
        } finally {
            deleteTree(target);
        }
    }

    private static Map<String, byte[]> readApkScenarios(File apk) throws IOException {
        Map<String, byte[]> result = new TreeMap<>();
        try (ZipFile zip = new ZipFile(apk)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (!entry.getName().startsWith(PREFIX) || !entry.getName().endsWith(".json")) continue;
                String name = entry.getName().substring(PREFIX.length());
                try (InputStream in = zip.getInputStream(entry)) {
                    result.put(name, readAll(in));
                }
            }
        }
        return result;
    }

    private static void assertNames(File directory, String... expected) throws IOException {
        assertNames(new TreeSet<>(Arrays.asList(directory.list((ignored, name) -> name.endsWith(".json")))), expected);
    }

    private static void assertNames(Iterable<String> actualNames, String... expected) {
        TreeSet<String> actual = new TreeSet<>();
        for (String name : actualNames) actual.add(name);
        TreeSet<String> want = new TreeSet<>(Arrays.asList(expected));
        require(want.equals(actual), "expected " + want + " but found " + actual);
    }

    private static void assertBytes(File file, byte[] expected, String message) throws IOException {
        require(Arrays.equals(Files.readAllBytes(file.toPath()), expected), message);
    }

    private static File temporaryDirectory() throws IOException {
        return Files.createTempDirectory("wujin-scenario-test-").toFile();
    }

    private static void write(File file, byte[] contents) throws IOException {
        File parent = file.getParentFile();
        if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("Cannot create test directory");
        Files.write(file.toPath(), contents);
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] readAll(InputStream in) throws IOException {
        try (InputStream input = in; java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) >= 0) out.write(buffer, 0, count);
            return out.toByteArray();
        }
    }

    private static void deleteTree(File path) throws IOException {
        if (!path.exists()) return;
        if (path.isDirectory()) {
            File[] children = path.listFiles();
            if (children != null) for (File child : children) deleteTree(child);
        }
        if (!path.delete()) throw new IOException("Cannot remove temporary test file: " + path);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static final class DirectoryAssets implements ScenarioBundleInstaller.AssetSource {
        private final File directory;

        DirectoryAssets(File directory) { this.directory = directory; }

        @Override public String[] list() {
            String[] names = directory.list((ignored, name) -> name.endsWith(".json"));
            return names == null ? new String[0] : names;
        }

        @Override public InputStream open(String name) throws IOException {
            return new FileInputStream(new File(directory, name));
        }

        byte[] read(String name) throws IOException {
            try (InputStream in = open(name)) { return readAll(in); }
        }
    }

    private static final class MapAssets implements ScenarioBundleInstaller.AssetSource {
        private final Map<String, byte[]> files;

        MapAssets(Map<String, byte[]> files) { this.files = files; }

        @Override public String[] list() { return files.keySet().toArray(new String[0]); }

        @Override public InputStream open(String name) throws IOException {
            byte[] contents = files.get(name);
            if (contents == null) throw new IOException("Missing test asset: " + name);
            return new ByteArrayInputStream(contents);
        }
    }

    private ScenarioBundleInstallerTest() {}
}
