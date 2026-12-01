package dev.agriculturalconnector.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

public final class MetadataPatch {
    public static final String PROFILE = "fdr-launchpad-v1";
    private static final Set<String> VERSIONS = Set.of("26.1-3.6.28", "26.1-3.6.30", "26.1-3.6.28+refabricated", "26.1-3.6.30+refabricated");
    private static final int MAX_BYTES = 1_048_576;

    public record Result(String id, String version, byte[] bytes, boolean changed) {}

    private MetadataPatch() {}

    public static Result evaluate(byte[] input) throws IOException {
        if (input.length > MAX_BYTES) {
            throw new IOException("Metadata too large");
        }
        String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(input)).toString();
        Parser parser = new Parser(text);
        Value root = parser.parse();
        String id = root.field("id").string();
        String version = root.field("version").string();
        Value optIn = root.field("custom").field("launchpad:compatible");
        if (!"farmersdelight".equals(id) || !VERSIONS.contains(version == null ? "" : version)
                || !Boolean.TRUE.equals(optIn.value())) {
            return new Result(id, version, input.clone(), false);
        }
        String patched = text.substring(0, optIn.start()) + "false" + text.substring(optIn.end());
        return new Result(id, version, patched.getBytes(StandardCharsets.UTF_8), true);
    }

    public static String readId(byte[] input) throws IOException {
        if (input.length > MAX_BYTES) {
            throw new IOException("Metadata too large");
        }
        String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(input)).toString();
        return new Parser(text).parse().field("id").string();
    }

    public static Result replaceDependency(byte[] input, String expectedId, String expectedVersion,
            String expectedRange, String targetVersion) throws IOException {
        if (input.length > MAX_BYTES) {
            throw new IOException("Metadata too large");
        }
        if (!targetVersion.matches("[A-Za-z0-9.+_-]+")) {
            throw new IOException("Invalid exact target version");
        }
        String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(input)).toString();
        Value root = new Parser(text).parse();
        String id = root.field("id").string(), version = root.field("version").string();
        Value dep = root.field("depends").field("farmersdelight");
        if (!expectedId.equals(id) || !expectedVersion.equals(version) || !expectedRange.equals(dep.string())) {
            throw new IOException("Dependency profile precondition failed");
        }
        String patched = text.substring(0, dep.start()) + "\"=" + targetVersion + "\"" + text.substring(dep.end());
        return new Result(id, version, patched.getBytes(StandardCharsets.UTF_8), true);
    }

    private record Value(Object value, int start, int end) {
        private static final Value EMPTY = new Value(null, -1, -1);

        Value field(String key) {
            if (value instanceof Map<?, ?> map && map.get(key) instanceof Value v) {
                return v;
            }
            return EMPTY;
        }

        String string() {
            return value instanceof String s ? s : null;
        }
    }

    private static final class Parser {
        private final String s;
        private int pos;

        Parser(String s) {
            this.s = s;
        }

        Value parse() throws IOException {
            Value result = value(0);
            ws();
            if (pos != s.length() || !(result.value() instanceof Map<?, ?>)) {
                throw error("Expected one JSON object");
            }
            return result;
        }

        private Value value(int depth) throws IOException {
            if (depth > 64) {
                throw error("Too deeply nested");
            }
            ws();
            int start = pos;
            if (pos == s.length()) {
                throw error("Missing value");
            }
            Object v;
            char c = s.charAt(pos);
            if (c == '{') {
                pos++;
                Map<String, Value> fields = new LinkedHashMap<>();
                if (!take('}')) {
                    do {
                        ws();
                        String key = string();
                        expect(':');
                        if (fields.putIfAbsent(key, value(depth + 1)) != null) {
                            throw error("Duplicate key: " + key);
                        }
                    } while (take(','));
                    expect('}');
                }
                v = fields;
            } else if (c == '[') {
                pos++;
                if (!take(']')) {
                    do {
                        value(depth + 1);
                    } while (take(','));
                    expect(']');
                }
                v = java.util.List.of();
            } else if (c == '"') {
                v = string();
            } else if (s.startsWith("true", pos)) {
                pos += 4;
                v = true;
            } else if (s.startsWith("false", pos)) {
                pos += 5;
                v = false;
            } else if (s.startsWith("null", pos)) {
                pos += 4;
                v = null;
            } else {
                if (c == '-') {
                    pos++;
                }
                if (pos < s.length() && s.charAt(pos) == '0') {
                    pos++;
                } else {
                    digits();
                }
                if (pos < s.length() && s.charAt(pos) == '.') {
                    pos++;
                    digits();
                }
                if (pos < s.length() && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
                    pos++;
                    if (pos < s.length() && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) {
                        pos++;
                    }
                    digits();
                }
                v = null;
            }
            return new Value(v, start, pos);
        }

        private void digits() throws IOException {
            int start = pos;
            while (pos < s.length() && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') {
                pos++;
            }
            if (start == pos) {
                throw error("Expected digit");
            }
        }

        private String string() throws IOException {
            expect('"');
            StringBuilder out = new StringBuilder();
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == '"') {
                    return out.toString();
                }
                if (c < 32) {
                    throw error("Control character");
                }
                if (c != '\\') {
                    out.append(c);
                    continue;
                }
                if (pos == s.length()) {
                    throw error("Incomplete escape");
                }
                char esc = s.charAt(pos++);
                switch (esc) {
                    case '"', '\\', '/' -> out.append(esc);
                    case 'b' -> out.append('\b');
                    case 'f' -> out.append('\f');
                    case 'n' -> out.append('\n');
                    case 'r' -> out.append('\r');
                    case 't' -> out.append('\t');
                    case 'u' -> {
                        if (pos + 4 > s.length()) {
                            throw error("Incomplete unicode escape");
                        }
                        int code = 0;
                        for (int i = 0; i < 4; i++) {
                            char hex = s.charAt(pos++);
                            int digit = Character.digit(hex, 16);
                            if (hex > 127 || digit < 0) {
                                throw error("Invalid unicode escape");
                            }
                            code = code * 16 + digit;
                        }
                        out.append((char) code);
                    }
                    default -> throw error("Unknown escape");
                }
            }
            throw error("Unterminated string");
        }

        private void ws() {
            while (pos < s.length() && " \t\r\n".indexOf(s.charAt(pos)) >= 0) {
                pos++;
            }
        }

        private boolean take(char c) {
            ws();
            if (pos < s.length() && s.charAt(pos) == c) {
                pos++;
                return true;
            }
            return false;
        }

        private void expect(char c) throws IOException {
            if (!take(c)) {
                throw error("Expected " + c);
            }
        }

        private IOException error(String message) {
            return new IOException(message + " at " + pos);
        }
    }
}
