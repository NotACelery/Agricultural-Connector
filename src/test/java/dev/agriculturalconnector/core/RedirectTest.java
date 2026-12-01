package dev.agriculturalconnector.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.Map;
import java.util.Properties;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

public final class RedirectTest {
    public static final class Legacy {
        public static Object FACING = "wrong";
    }

    public static final class Addon {
        public static Object read() {
            return Legacy.FACING;
        }

        public static String unrelated() {
            return "FACING";
        }
    }

    public static final class Writer {
        public static void write() {
            Legacy.FACING = "bad";
        }
    }
    private static int assertions;

    private static void check(boolean test, String name) {
        if (!test) {
            throw new AssertionError(name);
        }
        assertions++;
        System.out.println("PASS " + name);
    }

    private interface Action {
        void run() throws Exception;
    }

    private static void fails(Action a, String name) throws Exception {
        try {
            a.run();
        } catch (IOException e) {
            check(true, name);
            return;
        }
        throw new AssertionError(name);
    }

    private static byte[] clazz(Class<?> type) throws IOException {
        try (var in = type.getResourceAsStream("/" + type.getName().replace('.', '/') + ".class")) {
            return in.readAllBytes();
        }
    }

    private static String hash(byte[] data) throws Exception {
        return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(data));
    }

    private static byte[] text(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static void jar(Path file, Map<String, byte[]> entries) throws IOException {
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(file))) {
            for (var e : entries.entrySet()) {
                out.putNextEntry(new ZipEntry(e.getKey()));
                out.write(e.getValue());
                out.closeEntry();
            }
        }
    }

    private static Class<?> define(byte[] data) {
        return new ClassLoader(RedirectTest.class.getClassLoader()) {
            Class<?> define() {
                return defineClass(Addon.class.getName(), data, 0, data.length);
            }
        }.define();
    }

    public static void main(String[] args) throws Exception {
        String provider = "vectorwing/farmersdelight/FieldProvider", desc = "Ljava/lang/Object;", source = Legacy.class.getName().replace('.', '/');
        var from = new MemberRedirect.Symbol(9, source, "FACING", desc);
        var to = new MemberRedirect.Symbol(9, provider, "DIRECTION", desc);
        byte[] raw = clazz(Addon.class), target = clazz(vectorwing.farmersdelight.FieldProvider.class);
        check(MemberRedirect.count(raw, from) == 1, "exact field reference found");
        check(MemberRedirect.hasPublicStaticField(target, to), "target public static field verified");
        check(!MemberRedirect.hasPublicStaticField(target, new MemberRedirect.Symbol(9, provider, "PRIVATE", desc)), "private rejected");
        check(!MemberRedirect.hasPublicStaticField(target, new MemberRedirect.Symbol(9, provider, "instance", desc)), "instance rejected");
        check(!MemberRedirect.hasPublicStaticField(target, new MemberRedirect.Symbol(9, provider, "DIRECTION", "Ljava/lang/String;")),
                "wrong descriptor rejected");
        var missing = new MemberRedirect.Symbol(9, source, "MISSING", desc);
        byte[] broken = MemberRedirect.redirect(raw, from, missing, 1);
        try {
            define(broken).getMethod("read").invoke(null);
            throw new AssertionError("Expected linkage error");
        } catch (java.lang.reflect.InvocationTargetException e) {
            check(e.getCause() instanceof NoSuchFieldError, "reproduced missing-field linkage error");
        }
        check("north".equals(define(MemberRedirect.redirect(broken, missing, to, 1)).getMethod("read").invoke(null)),
                "missing-field linkage repaired on JVM");
        byte[] changed = MemberRedirect.redirect(raw, from, to, 1);
        check(MemberRedirect.count(changed, from) == 0 && MemberRedirect.count(changed, to) == 1, "exact redirect count");
        check("north".equals(define(changed).getMethod("read").invoke(null)), "JVM executes redirected access");
        check("FACING".equals(define(changed).getMethod("unrelated").invoke(null)), "unrelated literal preserved");
        check("wrong".equals(define(raw).getMethod("read").invoke(null)), "original class unaffected");
        fails(() -> MemberRedirect.redirect(raw, from, to, 2), "wrong count rejected");
        fails(() -> MemberRedirect.redirect(clazz(Writer.class), from, to, 1), "static field write rejected");
        fails(() -> MemberRedirect.redirect(raw, from, new MemberRedirect.Symbol(9, provider, "DIRECTION", "Ljava/lang/String;"), 1),
                "descriptor change rejected");
        fails(() -> MemberRedirect.redirect(Arrays.copyOf(raw, 12), from, to, 1), "truncated class rejected");
        Path root = Files.createTempDirectory("ac-profile");
        try {
            Path mods = Files.createDirectory(root.resolve("mods")), cache = root.resolve("cache"), addon = mods.resolve("addon.jar"),
                    fd = mods.resolve("fd.jar"), profile = root.resolve("plan.properties");
            String entry = Addon.class.getName().replace('.', '/') + ".class";
            String meta = "{\"id\":\"mynethersdelight\",\"version\":\"test\",\"depends\":{\"farmersdelight\":\">=26.1-3.6.6\",\"other\":\"*\"}}";
            jar(addon, Map.of(JarWorkspace.METADATA, text(meta), entry, raw, "data/a.json", text("{}")));
            jar(fd, Map.of("META-INF/neoforge.mods.toml", text("[[mods]]\nmodId=\"farmersdelight\"\nversion=\"1.3.4\"\n"),
                    provider + ".class", target));
            Properties p = new Properties();
            p.setProperty("schema", "1");
            p.setProperty("addon.id", "mynethersdelight");
            p.setProperty("addon.version", "test");
            p.setProperty("addon.sha256", JarWorkspace.sha256(addon));
            p.setProperty("provider.sha256", JarWorkspace.sha256(fd));
            p.setProperty("provider.version", "1.3.4");
            p.setProperty("dependency.from", ">=26.1-3.6.6");
            p.setProperty("redirect.count", "1");
            p.setProperty("redirect.1.class", entry);
            p.setProperty("redirect.1.sha256", hash(raw));
            p.setProperty("redirect.1.expected", "1");
            for (var pair : Map.of("from", from, "to", to).entrySet()) {
                String k = "redirect.1." + pair.getKey() + ".";
                var s = pair.getValue();
                p.setProperty(k + "tag", "9");
                p.setProperty(k + "owner", s.owner());
                p.setProperty(k + "name", s.name());
                p.setProperty(k + "descriptor", s.descriptor());
            }
            try (var out = Files.newOutputStream(profile)) {
                p.store(out, null);
            }
            var plan = LocalProfile.load(profile);
            var ready = plan.prepare(addon, mods, cache);
            check(ready.changed() && !ready.path().equals(addon), "profile transaction created");
            check(JarWorkspace.sha256(addon).equals(p.getProperty("addon.sha256")), "original add-on hash preserved");
            check(JarWorkspace.sha256(fd).equals(p.getProperty("provider.sha256")), "provider hash preserved");
            try (ZipFile z = new ZipFile(ready.path().toFile())) {
                check(new String(JarWorkspace.readEntry(z, JarWorkspace.METADATA, 1048576),
                        StandardCharsets.UTF_8).equals(meta.replace(">=26.1-3.6.6", "=1.3.4")), "only FD dependency replaced");
                check("north".equals(define(JarWorkspace.readEntry(z, entry, 1048576)).getMethod("read").invoke(null)),
                        "derived jar contains executable patch");
                check(Arrays.equals(text("{}"), JarWorkspace.readEntry(z, "data/a.json", 1048576)), "data unmodified");
            }
            Path duplicate = mods.resolve("duplicate.jar");
            Files.copy(fd, duplicate);
            fails(() -> plan.prepare(addon, mods, cache), "duplicate provider rejected");
            Files.delete(duplicate);
            jar(duplicate, Map.of(JarWorkspace.METADATA, text("{\"id\":\"farmersdelight\"}")));
            fails(() -> plan.prepare(addon, mods, cache), "mixed providers rejected");
            Files.delete(duplicate);
            Files.move(fd, root.resolve("fd.jar"));
            fails(() -> plan.prepare(addon, mods, cache), "missing provider rejected");
            Files.move(root.resolve("fd.jar"), fd);
            p.setProperty("redirect.1.sha256", "0".repeat(64));
            try (var out = Files.newOutputStream(profile)) {
                p.store(out, null);
            }
            fails(() -> LocalProfile.load(profile).prepare(addon, mods, cache), "wrong class hash rejected");
            p.setProperty("redirect.1.sha256", hash(raw));
            p.setProperty("provider.version", "1.3.5");
            try (var out = Files.newOutputStream(profile)) {
                p.store(out, null);
            }
            fails(() -> LocalProfile.load(profile).prepare(addon, mods, cache), "wrong provider version rejected");
            p.setProperty("provider.version", "1.3.4");
            p.setProperty("dependency.from", "wrong");
            try (var out = Files.newOutputStream(profile)) {
                p.store(out, null);
            }
            fails(() -> LocalProfile.load(profile).prepare(addon, mods, cache), "wrong dependency rejected");
        } finally {
            try (var paths = Files.walk(root)) {
                for (var path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
        System.out.println("PASS redirect total=" + assertions);
    }
}
