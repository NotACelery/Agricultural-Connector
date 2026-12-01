package dev.agriculturalconnector.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

public final class JarWorkspace {
    public static final String METADATA = "fabric.mod.json";
    private static final int MAX_METADATA = 1_048_576;

    private JarWorkspace() {}

    public record Prepared(Path path, String version, String originalSha256, boolean changed) {}

    public static Prepared prepare(Path source, Path cache) throws IOException {
        Path original = source.toRealPath();
        if (!Files.isRegularFile(original)) {
            throw new IOException("Expected ordinary JAR: " + source);
        }
        String hash = sha256(original);
        try (ZipFile in = new ZipFile(original.toFile())) {
            ZipEntry metadata = in.getEntry(METADATA);
            if (metadata == null) {
                return new Prepared(original, null, hash, false);
            }
            MetadataPatch.Result patch = MetadataPatch.evaluate(readMetadata(in, metadata));
            if (!patch.changed()) {
                return new Prepared(original, patch.version(), hash, false);
            }
            return write(original, hash, in, cache, MetadataPatch.PROFILE, patch.version(), Map.of(METADATA, patch.bytes()));
        }
    }

    static Prepared write(Path original, String hash, ZipFile in, Path cache, String profile, String version,
            Map<String, byte[]> replacements) throws IOException {
        validate(in);
        if (!profile.matches("[a-zA-Z0-9_-]+")) {
            throw new IOException("Invalid profile ID");
        }
        for (String name : replacements.keySet()) {
            ZipEntry e = in.getEntry(name);
            if (e == null || e.isDirectory()) {
                throw new IOException("Missing replacement target: " + name);
            }
        }
        Files.createDirectories(cache);
        Path output = cache.resolve("agc-" + profile + "-" + hash + ".jar").toAbsolutePath().normalize();
        if (output.equals(original) || (Files.exists(output) && Files.isSameFile(output, original))) {
            throw new IOException("Refusing to overwrite original");
        }
        Path tmp = Files.createTempFile(cache, "agc-", ".tmp");
        try {
            try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(tmp))) {
                for (Enumeration<? extends ZipEntry> entries = in.entries(); entries.hasMoreElements();) {
                    ZipEntry e = entries.nextElement();
                    ZipEntry copy = new ZipEntry(e.getName());
                    copy.setTime(e.getTime() < 0 ? 0 : e.getTime());
                    out.putNextEntry(copy);
                    byte[] replacement = replacements.get(e.getName());
                    if (replacement != null) {
                        out.write(replacement);
                    } else if (!e.isDirectory()) {
                        try (InputStream data = in.getInputStream(e)) {
                            data.transferTo(out);
                        }
                    }
                    out.closeEntry();
                }
            }
            if (!hash.equals(sha256(original))) {
                throw new IOException("Input changed during transformation");
            }
            verify(in, tmp, replacements);
            if (!hash.equals(sha256(original))) {
                throw new IOException("Input changed during verification");
            }
            if (Files.isRegularFile(output, LinkOption.NOFOLLOW_LINKS) && sha256(tmp).equals(sha256(output))) {
                return new Prepared(output, version, hash, true);
            }
            try {
                Files.move(tmp, output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, output, StandardCopyOption.REPLACE_EXISTING);
            }
            return new Prepared(output, version, hash, true);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    static byte[] readEntry(ZipFile zip, String name, int limit) throws IOException {
        ZipEntry entry = zip.getEntry(name);
        if (entry == null || entry.isDirectory()) {
            throw new IOException("Missing entry: " + name);
        }
        try (InputStream in = zip.getInputStream(entry)) {
            byte[] bytes = in.readNBytes(limit + 1);
            if (bytes.length > limit) {
                throw new IOException("Entry exceeds limit: " + name);
            }
            return bytes;
        }
    }

    private static byte[] readMetadata(ZipFile zip, ZipEntry entry) throws IOException {
        try (InputStream in = zip.getInputStream(entry)) {
            byte[] data = in.readNBytes(MAX_METADATA + 1);
            if (data.length > MAX_METADATA) {
                throw new IOException("Metadata exceeds limit");
            }
            return data;
        }
    }

    private static void validate(ZipFile zip) throws IOException {
        Set<String> seen = new HashSet<>();
        for (Enumeration<? extends ZipEntry> entries = zip.entries(); entries.hasMoreElements();) {
            String name = entries.nextElement().getName();
            if (!seen.add(name)) {
                throw new IOException("Duplicate ZIP entry: " + name);
            }
            String upper = name.toUpperCase(Locale.ROOT);
            if (upper.startsWith("META-INF/") && (upper.endsWith(".SF") || upper.endsWith(".RSA") || upper.endsWith(".DSA")
                    || upper.endsWith(".EC") || upper.startsWith("META-INF/SIG-"))) {
                throw new IOException("Signed JAR not supported: " + name);
            }
        }
        ZipEntry entry = zip.getEntry("META-INF/MANIFEST.MF");
        if (entry != null) {
            try (InputStream data = zip.getInputStream(entry)) {
                Manifest manifest = new Manifest(data);
                if (manifest.getMainAttributes().getValue("FMLModType") != null) {
                    throw new IOException("Native/library JAR not supported");
                }
                if (manifest.getEntries().values().stream().flatMap(m -> m.keySet().stream()).anyMatch(k -> k.toString().toLowerCase(Locale.ROOT).contains("-digest"))) {
                    throw new IOException("Manifest contains signed entries");
                }
            }
        }
        if (zip.getEntry("META-INF/neoforge.mods.toml") != null || zip.getEntry("META-INF/mods.toml") != null) {
            throw new IOException("Native or hybrid metadata not supported in this candidate");
        }
    }

    private static void verify(ZipFile original, Path output, Map<String, byte[]> replacements) throws IOException {
        try (ZipFile copy = new ZipFile(output.toFile())) {
            if (copy.size() != original.size()) {
                throw new IOException("ZIP entry count changed");
            }
            for (Enumeration<? extends ZipEntry> entries = original.entries(); entries.hasMoreElements();) {
                ZipEntry src = entries.nextElement();
                ZipEntry dst = copy.getEntry(src.getName());
                if (dst == null) {
                    throw new IOException("Missing entry: " + src.getName());
                }
                byte[] replacement = replacements.get(src.getName());
                if (replacement != null) {
                    if (!Arrays.equals(replacement, readEntry(copy, dst.getName(), replacement.length))) {
                        throw new IOException("Replacement verification failed: " + src.getName());
                    }
                } else {
                    try (InputStream a = original.getInputStream(src); InputStream b = copy.getInputStream(dst)) {
                        byte[] ab, bb;
                        do {
                            ab = a.readNBytes(65536);
                            bb = b.readNBytes(65536);
                            if (!Arrays.equals(ab, bb)) {
                                throw new IOException("Unexpected modified entry: " + src.getName());
                            }
                        } while (ab.length != 0);
                    }
                }
            }
        }
    }

    public static String sha256(Path path) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream in = Files.newInputStream(path)) {
                byte[] buf = new byte[65536];
                for (int n;(n = in.read(buf)) != -1;) {
                    digest.update(buf, 0, n);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
