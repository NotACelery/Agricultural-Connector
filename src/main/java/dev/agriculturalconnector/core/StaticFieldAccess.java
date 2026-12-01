package dev.agriculturalconnector.core;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.HashSet;
import java.util.Set;

final class StaticFieldAccess {
    private StaticFieldAccess() {}

    static void verifyReads(MemberRedirect.Pool pool, Set<Integer> refs) throws IOException {
        for (var entry : pool.entries()) {
            if (entry != null && entry.tag() == 15 && refs.contains(entry.b())) {
                throw new IOException("Field reference used by a method handle");
            }
        }
        Set<Integer> seen = new HashSet<>();
        try (var in = new DataInputStream(new ByteArrayInputStream(pool.tail()))) {
            in.skipNBytes(6);
            in.skipNBytes(2L * in.readUnsignedShort());
            int fields = in.readUnsignedShort();
            for (int i = 0; i < fields; i++) {
                in.skipNBytes(6);
                skipAttributes(in);
            }
            int methods = in.readUnsignedShort();
            for (int i = 0; i < methods; i++) {
                in.skipNBytes(6);
                int attrs = in.readUnsignedShort();
                for (int j = 0; j < attrs; j++) {
                    String name = pool.utf(in.readUnsignedShort());
                    long len = Integer.toUnsignedLong(in.readInt());
                    if (!name.equals("Code")) {
                        in.skipNBytes(len);
                        continue;
                    }
                    if (len > in.available() || len < 8) {
                        throw new IOException("Invalid Code attribute");
                    }
                    byte[] raw = in.readNBytes((int) len);
                    try (var code = new DataInputStream(new ByteArrayInputStream(raw))) {
                        code.skipNBytes(4);
                        int size = code.readInt();
                        if (size < 1 || size > 65535 || size > code.available()) {
                            throw new IOException("Invalid code length");
                        }
                        scan(code.readNBytes(size), refs, seen);
                    }
                }
            }
        }
        if (!seen.equals(refs)) {
            throw new IOException("Not all symbolic references are direct GETSTATIC reads");
        }
    }

    private static void skipAttributes(DataInputStream in) throws IOException {
        int count = in.readUnsignedShort();
        for (int i = 0; i < count; i++) {
            in.skipNBytes(2);
            in.skipNBytes(Integer.toUnsignedLong(in.readInt()));
        }
    }

    private static void scan(byte[] code, Set<Integer> refs, Set<Integer> seen) throws IOException {
        int p = 0;
        while (p < code.length) {
            int op = code[p] & 255;
            int n;
            switch (op) {
                case 16, 18, 21, 22, 23, 24, 25, 54, 55, 56, 57, 58, 169, 188 -> n = 2;
                case 17, 19, 20, 132, 153, 154, 155, 156, 157, 158, 159, 160, 161, 162, 163, 164, 165, 166, 167, 168,
                        178, 179, 180, 181, 182, 183, 184, 187, 189, 192, 193, 198, 199 -> n = 3;
                case 185, 186, 200, 201 -> n = 5;
                case 197 -> n = 4;
                case 170, 171 -> {
                    int aligned = (p + 4) & ~3;
                    if (aligned + 8 > code.length) {
                        throw new IOException("Truncated switch");
                    }
                    long end;
                    if (op == 170) {
                        if (aligned + 12 > code.length) {
                            throw new IOException("Truncated tableswitch");
                        }
                        long lo = i4(code, aligned + 4), hi = i4(code, aligned + 8);
                        if (hi < lo) {
                            throw new IOException("Invalid tableswitch");
                        }
                        end = aligned + 12L + 4L * (hi - lo + 1);
                    } else {
                        long pairs = i4(code, aligned + 4);
                        if (pairs < 0) {
                            throw new IOException("Invalid lookupswitch");
                        }
                        end = aligned + 8L + 8L * pairs;
                    }
                    if (end > code.length) {
                        throw new IOException("Invalid switch length");
                    }
                    n = (int) end - p;
                }
                case 196 -> {
                    if (p + 1 >= code.length) {
                        throw new IOException("Truncated wide");
                    }
                    int sub = code[p + 1] & 255;
                    if (sub == 132) {
                        n = 6;
                    } else if ((sub >= 21 && sub <= 25) || (sub >= 54 && sub <= 58) || sub == 169) {
                        n = 4;
                    } else {
                        throw new IOException("Invalid wide opcode");
                    }
                }
                default -> {
                    if (op > 201) {
                        throw new IOException("Unsupported bytecode opcode " + op);
                    }
                    n = 1;
                }
            }
            if (p + n > code.length) {
                throw new IOException("Truncated instruction");
            }
            if (op >= 178 && op <= 181) {
                int ref = ((code[p + 1] & 255) << 8) | (code[p + 2] & 255);
                if (refs.contains(ref)) {
                    if (op != 178) {
                        throw new IOException("Field is not used exclusively by GETSTATIC");
                    }
                    seen.add(ref);
                }
            }
            p += n;
        }
    }

    private static int i4(byte[] b, int i) {
        return (b[i] & 255) << 24 | (b[i + 1] & 255) << 16 | (b[i + 2] & 255) << 8 | (b[i + 3] & 255);
    }
}
