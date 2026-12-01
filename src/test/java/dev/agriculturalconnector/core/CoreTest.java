package dev.agriculturalconnector.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

public final class CoreTest {
    private static int assertions;

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static String metadata(String id, String version, String flag) {
        return "{\n\"id\":\"" + id + "\",\"version\":\"" + version + "\",\"custom\":{\"launchpad:compatible\":" + flag + ",\"other\":true},\"nested\":[1,-3.5e+2, null, {\"launchpad:compatible\":true}],\"name\":\"Delícia\"}";
    }

    private static void check(boolean condition, String label) {
        if (!condition) {
            throw new AssertionError(label);
        }
        assertions++;
        System.out.println("PASS " + label);
    }

    private static void expectFailure(Throwing action, String label) throws Exception {
        try {
            action.run();
        } catch (IOException expected) {
            check(true, label);
            return;
        }
        throw new AssertionError("Expected failure: " + label);
    }

    @FunctionalInterface
    private interface Throwing {
        void run() throws Exception;
    }

    private static void makeJar(Path file, Map<String, byte[]> entries) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file))) {
            for (var entry : entries.entrySet()) {
                ZipEntry e = new ZipEntry(entry.getKey());
                e.setTime(0);
                zip.putNextEntry(e);
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
    }

    public static void main(String[] args) throws Exception {
        String base = metadata("farmersdelight", "26.1-3.6.30", "true");
        byte[] original = bytes(base);
        var result = MetadataPatch.evaluate(original);
        check(result.changed(), "FDR 3.6.30 matched");
        check(new String(result.bytes(), StandardCharsets.UTF_8).equals(base.replaceFirst("compatible\\\":true", "compatible\":false")),
                "only exact opt-in literal changed");
        check(MetadataPatch.evaluate(bytes(metadata("farmersdelight", "26.1-3.6.28", "true"))).changed(), "3.6.28 matched");
        check(MetadataPatch.evaluate(bytes(metadata("farmersdelight", "26.1-3.6.30+refabricated", "true"))).changed(), "version suffix matched");
        check(!MetadataPatch.evaluate(bytes(metadata("farmersdelight", "26.1-3.6.26", "true"))).changed(), "3.6.26 untouched");
        check(!MetadataPatch.evaluate(bytes(metadata("farmersdelight", "26.2-3.6.30", "true"))).changed(), "26.2 untouched");
        check(!MetadataPatch.evaluate(bytes(metadata("farmersdelight", "26.1-3.6.31", "true"))).changed(), "unknown version untouched");
        check(!MetadataPatch.evaluate(bytes(metadata("other", "26.1-3.6.30", "true"))).changed(), "unrelated mod untouched");
        check(!MetadataPatch.evaluate(bytes(metadata("farmersdelight", "26.1-3.6.30", "\"true\""))).changed(), "string flag untouched");
        check(!MetadataPatch.evaluate(result.bytes()).changed(), "idempotence");
        check(!MetadataPatch.evaluate(bytes("{\"id\":\"farmersdelight\",\"version\":\"26.1-3.6.30\",\"other\":{\"launchpad:compatible\":true}}")).changed(), "wrong nesting untouched");
        expectFailure(() -> MetadataPatch.evaluate(bytes("{\"id\":1,\"id\":2}")), "duplicate keys rejected");
        expectFailure(() -> MetadataPatch.evaluate(bytes("{\"id\":true,}")), "malformed JSON rejected");
        expectFailure(() -> MetadataPatch.evaluate(new byte[] {(byte) 0xff}), "invalid UTF-8 rejected");
        Path dir = Files.createTempDirectory("agc-core-test");
        try {
            Path input = dir.resolve("original.jar"), cache = dir.resolve("cache");
            Map<String, byte[]> entries = new LinkedHashMap<>();
            entries.put(JarWorkspace.METADATA, original);
            entries.put("META-INF/MANIFEST.MF", bytes("Manifest-Version: 1.0\r\n\r\n"));
            entries.put("data/example/test.json", bytes("{}"));
            entries.put("test/Example.class", new byte[] {1, 2, 3, 4});
            makeJar(input, entries);
            String hash = JarWorkspace.sha256(input);
            var p = JarWorkspace.prepare(input, cache);
            check(p.changed() && !p.path().equals(input), "cached copy created");
            check(hash.equals(JarWorkspace.sha256(input)), "original SHA-256 preserved");
            try (ZipFile copy = new ZipFile(p.path().toFile())) {
                check(copy.size() == entries.size(), "entry count preserved");
                for (var e : entries.entrySet()) {
                    try (var in = copy.getInputStream(copy.getEntry(e.getKey()))) {
                        check(Arrays.equals(in.readAllBytes(), e.getKey().equals(JarWorkspace.METADATA) ? result.bytes() : e.getValue()),
                                "entry bytes: " + e.getKey());
                    }
                }
            }
            String first = JarWorkspace.sha256(p.path());
            check(JarWorkspace.prepare(input, cache).path().equals(p.path()), "stable cache path");
            check(first.equals(JarWorkspace.sha256(p.path())), "deterministic cache content");
            Files.writeString(p.path(), "corrupt");
            check(first.equals(JarWorkspace.sha256(JarWorkspace.prepare(input, cache).path())), "corrupt cache rebuilt");
            Path signed = dir.resolve("signed.jar");
            entries.put("META-INF/TEST.SF", bytes("test"));
            makeJar(signed, entries);
            expectFailure(() -> JarWorkspace.prepare(signed, cache), "signed JAR rejected");
            entries.remove("META-INF/TEST.SF");
            Path nativeJar = dir.resolve("native.jar");
            entries.put("META-INF/neoforge.mods.toml", bytes("modLoader=\"javafml\""));
            makeJar(nativeJar, entries);
            expectFailure(() -> JarWorkspace.prepare(nativeJar, cache), "native/hybrid JAR rejected");
            Path unaffected = dir.resolve("old.jar");
            entries.remove("META-INF/neoforge.mods.toml");
            entries.put(JarWorkspace.METADATA, bytes(metadata("farmersdelight", "26.1-3.6.26", "true")));
            makeJar(unaffected, entries);
            check(!JarWorkspace.prepare(unaffected, cache).changed(), "unaffected archive not rewritten");
        } finally {
            try (var paths = Files.walk(dir)) {
                for (Path p : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(p);
                }
            }
        }
        System.out.println("PASS total=" + assertions);
    }
}
