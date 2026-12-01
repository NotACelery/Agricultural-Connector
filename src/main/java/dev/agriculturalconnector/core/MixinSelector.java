package dev.agriculturalconnector.core;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public final class MixinSelector {
    private static final String INJECTION = "Lorg/spongepowered/asm/mixin/injection/";
    private static final String EXTRAS = "Lcom/llamalad7/mixinextras/injector/";
    private static final Set<String> ROOTS = Set.of("Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyVariable", "ModifyConstant");
    private static final Set<String> EXTRA_ROOTS = Set.of("ModifyExpressionValue", "ModifyReceiver", "ModifyReturnValue",
            "WrapWithCondition", "v2/WrapWithCondition", "wrapoperation/WrapOperation", "wrapmethod/WrapMethod");

    private MixinSelector() {}

    public record Rule(String handler, String handlerDescriptor, String selector, String from, String to, int expected) {
        public Rule {
            if (handler.isBlank() || !handlerDescriptor.startsWith("(") || !Set.of("method", "at.target").contains(selector)
                    || from.isBlank() || to.isBlank() || from.equals(to) || expected < 1
                    || !exactSelector(selector, from) || !exactSelector(selector, to)) {
                throw new IllegalArgumentException("Invalid or non-exact mixin selector rule");
            }
        }
    }

    private static boolean exactSelector(String type, String value) {
        if (value.contains("*") || value.contains("{") || value.contains("}") || value.contains(" ")) {
            return false;
        }
        if (type.equals("method")) {
            return value.matches("(?:L[^;]+;)?[A-Za-z0-9_$<>]+\\([^)]*\\).+");
        }
        return value.matches("L[^;]+;[A-Za-z0-9_$<>]+(?:\\([^)]*\\).+|:.+)");
    }

    public static byte[] rewrite(byte[] data, Rule rule) throws IOException {
        var pool = MemberRedirect.parse(data);
        List<Integer> locations = new ArrayList<>();
        try {
            ByteBuffer tail = ByteBuffer.wrap(pool.tail());
            skip(tail, 6);
            skip(tail, 2L * u2(tail));
            int fields = u2(tail);
            for (int i = 0; i < fields; i++) {
                skip(tail, 6);
                skipAttributes(tail);
            }
            int methods = u2(tail);
            for (int i = 0; i < methods; i++) {
                u2(tail);
                String name = pool.utf(u2(tail)), desc = pool.utf(u2(tail));
                int attrs = u2(tail);
                for (int j = 0; j < attrs; j++) {
                    String attr = pool.utf(u2(tail));
                    int len = length(tail);
                    int start = tail.position();
                    if (name.equals(rule.handler()) && desc.equals(rule.handlerDescriptor()) && (attr.equals("RuntimeVisibleAnnotations")
                            || attr.equals("RuntimeInvisibleAnnotations"))) {
                        ByteBuffer annotations = tail.slice();
                        annotations.limit(len);
                        int n = u2(annotations);
                        for (int a = 0; a < n; a++) {
                            annotation(annotations, pool, rule, locations, start, false, "", 0);
                        }
                        if (annotations.hasRemaining()) {
                            throw new IOException("Invalid annotations attribute");
                        }
                    }
                    skip(tail, len);
                }
            }
            skipAttributes(tail);
            if (tail.hasRemaining()) {
                throw new IOException("Trailing class bytes");
            }
        } catch (java.nio.BufferUnderflowException | IllegalArgumentException e) {
            throw new IOException("Invalid class annotation layout", e);
        }
        if (locations.size() != rule.expected()) {
            throw new IOException("Expected " + rule.expected() + " mixin selectors, found " + locations.size());
        }
        int newIndex = pool.entries().size();
        if (newIndex >= 65535) {
            throw new IOException("Constant pool limit");
        }
        byte[] tail = pool.tail().clone();
        ByteBuffer buf = ByteBuffer.wrap(tail);
        for (int offset : locations) {
            buf.putShort(offset, (short) newIndex);
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(data.length + 128);
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.write(pool.header());
            out.writeShort(newIndex + 1);
            for (var entry : pool.entries()) {
                if (entry != null) {
                    out.write(entry.raw());
                }
            }
            out.writeByte(1);
            out.writeUTF(rule.to());
            out.write(tail);
        }
        byte[] output = bytes.toByteArray();
        MemberRedirect.parse(output);
        return output;
    }

    private static boolean injection(String type) {
        if (!type.endsWith(";")) {
            return false;
        }
        if (type.startsWith(INJECTION)) {
            return ROOTS.contains(type.substring(INJECTION.length(), type.length() - 1));
        }
        return type.startsWith(EXTRAS) && EXTRA_ROOTS.contains(type.substring(EXTRAS.length(), type.length() - 1));
    }

    private static void annotation(ByteBuffer in, MemberRedirect.Pool pool, Rule rule, List<Integer> locations, int base, boolean active,
            String path, int depth) throws IOException {
        if (depth > 64) {
            throw new IOException("Annotation nesting limit");
        }
        String type = pool.utf(u2(in));
        boolean root = depth == 0 && injection(type);
        boolean at = active && path.equals("at") && type.equals(INJECTION + "At;");
        int count = u2(in);
        for (int i = 0; i < count; i++) {
            String key = pool.utf(u2(in));
            String next = root ? key : at ? "at." + key : "";
            element(in, pool, rule, locations, base, root || at, next, depth + 1);
        }
    }

    private static void element(ByteBuffer in, MemberRedirect.Pool pool, Rule rule, List<Integer> locations, int base, boolean active,
            String path, int depth) throws IOException {
        if (depth > 64) {
            throw new IOException("Annotation nesting limit");
        }
        int tag = Byte.toUnsignedInt(in.get());
        switch (tag) {
            case 's' -> {
                int offset = in.position();
                String value = pool.utf(u2(in));
                if (active && path.equals(rule.selector()) && value.equals(rule.from())) {
                    locations.add(base + offset);
                }
            }
            case 'B', 'C', 'D', 'F', 'I', 'J', 'S', 'Z', 'c' -> skip(in, 2);
            case 'e' -> skip(in, 4);
            case '@' -> annotation(in, pool, rule, locations, base, active, path, depth + 1);
            case '[' -> {
                int count = u2(in);
                for (int i = 0; i < count; i++) {
                    element(in, pool, rule, locations, base, active, path, depth + 1);
                }
            }
            default -> throw new IOException("Unknown annotation element tag " + tag);
        }
    }

    private static int u2(ByteBuffer in) {
        return Short.toUnsignedInt(in.getShort());
    }

    private static int length(ByteBuffer in) throws IOException {
        int len = in.getInt();
        if (len < 0 || len > in.remaining()) {
            throw new IOException("Invalid attribute length");
        }
        return len;
    }

    private static void skip(ByteBuffer in, long len) throws IOException {
        if (len < 0 || len > in.remaining()) {
            throw new IOException("Truncated class structure");
        }
        in.position(in.position() + (int) len);
    }

    private static void skipAttributes(ByteBuffer in) throws IOException {
        int n = u2(in);
        for (int i = 0; i < n; i++) {
            u2(in);
            skip(in, length(in));
        }
    }
}
