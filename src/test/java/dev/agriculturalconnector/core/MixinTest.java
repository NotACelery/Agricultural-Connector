package dev.agriculturalconnector.core;

import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.Properties;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

public final class MixinTest {
    private static final String OLD = "Lexample/Block;old()V", NEW = "Lexample/Hooks;newMethod()V";
    private static int count;

    public static final class Sample {
        @Inject(method = {"oldMethod()V", "another()V"}, at = {@At(value = "INVOKE", target = OLD)}, require = 1)
        public static String handler() {
            return OLD;
        }

        @Inject(method = {"oldMethod()V"}, at = {@At(value = "INVOKE", target = OLD)}, require = 1)
        public static String other() {
            return OLD;
        }
    }

    private static Class<?> define(byte[] b) {
        return new ClassLoader(MixinTest.class.getClassLoader()) {
            Class<?> load() {
                return defineClass(Sample.class.getName(), b, 0, b.length);
            }
        }.load();
    }

    private static void check(boolean ok, String name) {
        if (!ok) {
            throw new AssertionError(name);
        }
        count++;
        System.out.println("PASS " + name);
    }

    private interface Action {
        void run() throws Exception;
    }

    private static void fails(Action action, String name) throws Exception {
        try {
            action.run();
        } catch (IOException e) {
            check(true, name);
            return;
        }
        throw new AssertionError(name);
    }

    public static void main(String[] args) throws Exception {
        byte[] raw;
        try (var in = Sample.class.getResourceAsStream("/" + Sample.class.getName().replace('.', '/') + ".class")) {
            raw = in.readAllBytes();
        }
        var rule = new MixinSelector.Rule("handler", "()Ljava/lang/String;", "at.target", OLD, NEW, 1);
        byte[] patched = MixinSelector.rewrite(raw, rule);
        Class<?> c = define(patched);
        var handler = c.getMethod("handler");
        var other = c.getMethod("other");
        check(handler.getAnnotation(Inject.class).at()[0].target().equals(NEW), "nested @At target replaced");
        check(handler.getAnnotation(Inject.class).at()[0].value().equals("INVOKE"), "injection type preserved");
        check(other.getAnnotation(Inject.class).at()[0].target().equals(OLD), "other handler not patched");
        check(handler.invoke(null).equals(OLD), "shared constant string not changed");
        check(handler.getAnnotation(Inject.class).require() == 1, "required injection preserved");
        check(define(raw).getMethod("handler").getAnnotation(Inject.class).at()[0].target().equals(OLD), "original annotation unchanged");
        var method = new MixinSelector.Rule("handler", "()Ljava/lang/String;", "method", "oldMethod()V", "newMethod()V", 1);
        var annotation = define(MixinSelector.rewrite(patched, method)).getMethod("handler").getAnnotation(Inject.class);
        check(Arrays.equals(annotation.method(), new String[] {"newMethod()V", "another()V"}), "method selector array edited");
        check(annotation.at()[0].target().equals(NEW), "sequential independent patches preserved");
        fails(() -> MixinSelector.rewrite(patched, rule), "already patched selector rejected");
        fails(() -> MixinSelector.rewrite(raw, new MixinSelector.Rule("handler", "()V", "at.target", OLD, NEW, 1)),
                "wrong handler descriptor rejected");
        fails(() -> MixinSelector.rewrite(raw, new MixinSelector.Rule("handler", "()Ljava/lang/String;", "at.target", OLD, NEW, 2)),
                "wrong count rejected");
        Path root = Files.createTempDirectory("ac-mixin-test");
        try {
            Path mods = Files.createDirectory(root.resolve("mods")), addon = mods.resolve("delightful.jar"), fd = mods.resolve("fdr.jar"),
                    profile = root.resolve("test.properties");
            String entry = Sample.class.getName().replace('.', '/') + ".class";
            byte[] addonMetadata = "{\"id\":\"delightful\",\"version\":\"test\",\"depends\":{\"farmersdelight\":\">=26.1-3.6.28\"}}".getBytes(StandardCharsets.UTF_8);
            try (var z = new ZipOutputStream(Files.newOutputStream(addon))) {
                z.putNextEntry(new ZipEntry(JarWorkspace.METADATA));
                z.write(addonMetadata);
                z.closeEntry();
                z.putNextEntry(new ZipEntry(entry));
                z.write(raw);
                z.closeEntry();
            }
            try (var z = new ZipOutputStream(Files.newOutputStream(fd))) {
                z.putNextEntry(new ZipEntry(JarWorkspace.METADATA));
                z.write("{\"id\":\"farmersdelight\",\"version\":\"26.1-3.6.30\"}".getBytes(StandardCharsets.UTF_8));
                z.closeEntry();
            }
            Properties p = new Properties();
            p.setProperty("schema", "1");
            p.setProperty("addon.id", "delightful");
            p.setProperty("addon.version", "test");
            p.setProperty("addon.sha256", JarWorkspace.sha256(addon));
            p.setProperty("provider.sha256", JarWorkspace.sha256(fd));
            p.setProperty("redirect.count", "0");
            p.setProperty("mixin.count", "1");
            p.setProperty("mixin.1.class", entry);
            p.setProperty("mixin.1.sha256", HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(raw)));
            p.setProperty("mixin.1.handler", "handler");
            p.setProperty("mixin.1.handlerDescriptor", "()Ljava/lang/String;");
            p.setProperty("mixin.1.selector", "at.target");
            p.setProperty("mixin.1.from", OLD);
            p.setProperty("mixin.1.to", NEW);
            p.setProperty("mixin.1.expected", "1");
            try (var out = Files.newOutputStream(profile)) {
                p.store(out, null);
            }
            var prepared = LocalProfile.load(profile).prepare(addon, mods, root.resolve("cache"));
            check(prepared.changed(), "mixin-only local profile applied");
            try (var z = new ZipFile(prepared.path().toFile())) {
                check(Arrays.equals(addonMetadata, JarWorkspace.readEntry(z, JarWorkspace.METADATA, 1048576)),
                        "mixin-only profile leaves dependencies unchanged");
                check(define(JarWorkspace.readEntry(z, entry, 1048576)).getMethod("handler").getAnnotation(Inject.class).at()[0].target().equals(NEW), "profile applies exact selector");
            }
            p.setProperty("dependency.from", ">=26.1-3.6.28");
            p.setProperty("provider.version", "1.3.4");
            try (var out = Files.newOutputStream(profile)) {
                p.store(out, null);
            }
            fails(() -> LocalProfile.load(profile), "mixin-only profile cannot override dependency");
        } finally {
            try (var paths = Files.walk(root)) {
                for (var path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
        System.out.println("PASS mixin total=" + count);
    }
}
