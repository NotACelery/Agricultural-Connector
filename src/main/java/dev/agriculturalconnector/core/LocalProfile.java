package dev.agriculturalconnector.core;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.zip.ZipFile;

public final class LocalProfile {
    private static final java.util.regex.Pattern NATIVE_ID = java.util.regex.Pattern.compile("(?m)^\\s*modId\\s*=\\s*[\"']farmersdelight[\"']\\s*(?:#.*)?$");
    private static final int MAX_CLASS = 8 * 1024 * 1024;
    private final Properties p;
    private final String fingerprint;

    private LocalProfile(Properties p, String fingerprint) {
        this.p = p;
        this.fingerprint = fingerprint;
    }

    public static LocalProfile load(Path profile) throws IOException {
        byte[] bytes;
        try (InputStream in = Files.newInputStream(profile)) {
            bytes = in.readNBytes(65537);
        }
        if (bytes.length > 65536) {
            throw new IOException("Profile too large");
        }
        Properties props = new Properties() {
            @Override
            public synchronized Object put(Object key, Object value) {
                if (containsKey(key)) {
                    throw new IllegalArgumentException("Duplicate profile key: " + key);
                }
                return super.put(key, value);
            }
        };
        try {
            props.load(new ByteArrayInputStream(bytes));
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid profile", e);
        }
        String hash;
        try {
            hash = HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
        LocalProfile result = new LocalProfile(props, hash);
        if (!"1".equals(result.required("schema")) || !CompatibilityCatalog.isLocalTarget(result.required("addon.id"))) {
            throw new IOException("Unsupported local profile schema or addon");
        }
        result.hash("addon.sha256");
        result.hash("provider.sha256");
        result.required("addon.version");
        int n = result.number("redirect.count", 0, 128), m = result.optionalCount("mixin.count");
        if (n + m == 0) {
            throw new IOException("Profile has no code patches");
        }
        if (result.p.containsKey("dependency.from")) {
            result.required("dependency.from");
            result.required("provider.version");
            if (n == 0) {
                throw new IOException("Dependency changes require field redirects");
            }
        }
        for (int i = 1; i <= n; i++) {
            result.validateRule(i);
        }
        for (int i = 1; i <= m; i++) {
            result.mixinRule(i);
        }
        return result;
    }

    public String id() throws IOException {
        return required("addon.id");
    }

    public String profileId() {
        return "local-v1-" + fingerprint;
    }

    public boolean matches(Path source) throws IOException {
        return hash("addon.sha256").equals(JarWorkspace.sha256(source));
    }

    private String required(String k) throws IOException {
        String v = p.getProperty(k);
        if (v == null || v.isBlank()) {
            throw new IOException("Missing profile property: " + k);
        }
        return v;
    }

    private String hash(String k) throws IOException {
        String v = required(k);
        if (!v.matches("[a-f0-9]{64}")) {
            throw new IOException("Invalid SHA-256: " + k);
        }
        return v;
    }

    private int number(String k, int min, int max) throws IOException {
        try {
            int v = Integer.parseInt(required(k));
            if (v < min || v > max) {
                throw new NumberFormatException();
            }
            return v;
        } catch (NumberFormatException e) {
            throw new IOException("Invalid number: " + k, e);
        }
    }

    private int optionalCount(String key) throws IOException {
        return p.containsKey(key) ? number(key, 0, 128) : 0;
    }

    private MixinSelector.Rule mixinRule(int i) throws IOException {
        String k = "mixin." + i + ".";
        classEntry(k);
        hash(k + "sha256");
        try {
            return new MixinSelector.Rule(required(k + "handler"), required(k + "handlerDescriptor"), required(k + "selector"),
                    required(k + "from"), required(k + "to"), number(k + "expected", 1, 65534));
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid mixin selector rule", e);
        }
    }

    private String classEntry(String k) throws IOException {
        String name = required(k + "class");
        if (!name.matches("[A-Za-z0-9_$/]+\\.class") || name.startsWith("/") || name.contains("//")) {
            throw new IOException("Invalid class entry");
        }
        return name;
    }

    private MemberRedirect.Symbol symbol(String prefix) throws IOException {
        try {
            return new MemberRedirect.Symbol(number(prefix + "tag", 9, 11), required(prefix + "owner"), required(prefix + "name"),
                    required(prefix + "descriptor"));
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid member in " + prefix, e);
        }
    }

    private String validateRule(int i) throws IOException {
        String k = "redirect." + i + ".";
        String name = classEntry(k);
        var a = symbol(k + "from.");
        var b = symbol(k + "to.");
        if (a.tag() != 9 || b.tag() != 9 || !a.descriptor().equals(b.descriptor()) || a.equals(b)) {
            throw new IOException("Local profiles only accept descriptor-preserving field redirects");
        }
        hash(k + "sha256");
        number(k + "expected", 1, 65534);
        return name;
    }

    private static String nativeVersion(ZipFile provider) throws IOException {
        String toml = new String(JarWorkspace.readEntry(provider, "META-INF/neoforge.mods.toml", 1048576), java.nio.charset.StandardCharsets.UTF_8);
        String[] tables = toml.split("(?m)^\\s*\\[\\[mods\\]\\]\\s*(?:#.*)?$");
        for (int i = 1; i < tables.length; i++) {
            String section = tables[i].split("(?m)^\\s*\\[", 2)[0];
            if (!NATIVE_ID.matcher(section).find()) {
                continue;
            }
            var match = java.util.regex.Pattern.compile("(?m)^\\s*version\\s*=\\s*([\"'])(.*?)\\1\\s*(?:#.*)?$").matcher(section);
            if (!match.find()) {
                throw new IOException("Cannot identify the native FD version");
            }
            String version = match.group(2);
            if (version.equals("${file.jarVersion}")) {
                byte[] manifest = JarWorkspace.readEntry(provider, "META-INF/MANIFEST.MF", 1048576);
                version = new java.util.jar.Manifest(new ByteArrayInputStream(manifest)).getMainAttributes().getValue("Implementation-Version");
            }
            if (version == null || !version.matches("[A-Za-z0-9.+_-]+")) {
                throw new IOException("Unsupported native version format");
            }
            return version;
        }
        throw new IOException("Missing native FD mod table");
    }

    public JarWorkspace.Prepared prepare(Path source, Path mods, Path cache) throws IOException {
        Path original = source.toRealPath();
        String originalHash = JarWorkspace.sha256(original);
        if (!hash("addon.sha256").equals(originalHash)) {
            throw new IOException("Addon SHA-256 mismatch");
        }
        Path provider = null;
        int providers = 0;
        try (var files = Files.list(mods)) {
            for (Path candidate : files.filter(f -> Files.isRegularFile(f) && f.getFileName().toString().endsWith(".jar")).toList()) {
                try (ZipFile z = new ZipFile(candidate.toFile())) {
                    boolean isFd = false;
                    if (z.getEntry(JarWorkspace.METADATA) != null) {
                        isFd = "farmersdelight".equals(MetadataPatch.readId(JarWorkspace.readEntry(z, JarWorkspace.METADATA, 1048576)));
                    }
                    if (!isFd && z.getEntry("META-INF/neoforge.mods.toml") != null) {
                        String toml = new String(JarWorkspace.readEntry(z, "META-INF/neoforge.mods.toml", 1048576),
                                java.nio.charset.StandardCharsets.UTF_8);
                        String[] tables = toml.split("(?m)^\\s*\\[\\[mods\\]\\]\\s*(?:#.*)?$");
                        for (int i = 1; i < tables.length; i++) {
                            String section = tables[i].split("(?m)^\\s*\\[", 2)[0];
                            if (NATIVE_ID.matcher(section).find()) {
                                isFd = true;
                            }
                        }
                    }
                    if (isFd) {
                        providers++;
                        if (JarWorkspace.sha256(candidate).equals(hash("provider.sha256"))) {
                            provider = candidate;
                        }
                    }
                }
            }
        }
        if (providers != 1 || provider == null) {
            throw new IOException("Expected exactly one FD provider matching the profile hash; found " + providers);
        }
        Map<String, byte[]> replacements = new LinkedHashMap<>();
        try (ZipFile input = new ZipFile(original.toFile()); ZipFile nativeFd = new ZipFile(provider.toFile())) {
            boolean nativeProvider = nativeFd.getEntry("META-INF/neoforge.mods.toml") != null && nativeFd.getEntry(JarWorkspace.METADATA) == null;
            if (p.containsKey("dependency.from")) {
                if (!nativeProvider) {
                    throw new IOException("Expected native provider for dependency adaptation");
                }
                String version = nativeVersion(nativeFd);
                if (!required("provider.version").equals(version)) {
                    throw new IOException("Provider version mismatch: " + version);
                }
            }
            byte[] metadata = JarWorkspace.readEntry(input, JarWorkspace.METADATA, 1048576);
            var identity = MetadataPatch.evaluate(metadata);
            if (!id().equals(identity.id()) || !required("addon.version").equals(identity.version())) {
                throw new IOException("Addon identity mismatch");
            }
            if (p.containsKey("dependency.from")) {
                var patch = MetadataPatch.replaceDependency(metadata, id(), required("addon.version"), required("dependency.from"),
                        required("provider.version"));
                replacements.put(JarWorkspace.METADATA, patch.bytes());
            }
            int n = number("redirect.count", 0, 128);
            for (int i = 1; i <= n; i++) {
                String k = "redirect." + i + ".";
                String name = validateRule(i);
                byte[] raw = JarWorkspace.readEntry(input, name, MAX_CLASS);
                String actual;
                try {
                    actual = HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(raw));
                } catch (java.security.NoSuchAlgorithmException e) {
                    throw new AssertionError(e);
                }
                if (!actual.equals(hash(k + "sha256"))) {
                    throw new IOException("Class SHA-256 mismatch: " + name);
                }
                var from = symbol(k + "from.");
                var to = symbol(k + "to.");
                if (!to.owner().startsWith("vectorwing/farmersdelight/")) {
                    throw new IOException("Target must belong to the selected FD provider");
                }
                byte[] target = JarWorkspace.readEntry(nativeFd, to.owner() + ".class", MAX_CLASS);
                if (!MemberRedirect.hasPublicStaticField(target, to)) {
                    throw new IOException("Target field not declared public static: " + to);
                }
                replacements.put(name, MemberRedirect.redirect(replacements.getOrDefault(name, raw), from, to, number(k + "expected", 1, 65534)));
            }
            for (int i = 1; i <= optionalCount("mixin.count"); i++) {
                String k = "mixin." + i + ".";
                String name = classEntry(k);
                byte[] raw = JarWorkspace.readEntry(input, name, MAX_CLASS);
                String actual;
                try {
                    actual = HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(raw));
                } catch (java.security.NoSuchAlgorithmException e) {
                    throw new AssertionError(e);
                }
                if (!actual.equals(hash(k + "sha256"))) {
                    throw new IOException("Mixin class SHA-256 mismatch: " + name);
                }
                replacements.put(name, MixinSelector.rewrite(replacements.getOrDefault(name, raw), mixinRule(i)));
            }
            if (!hash("provider.sha256").equals(JarWorkspace.sha256(provider))) {
                throw new IOException("Provider changed during preparation");
            }
            return JarWorkspace.write(original, originalHash, input, cache, profileId(), identity.version(), replacements);
        }
    }
}
