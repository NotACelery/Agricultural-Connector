package dev.agriculturalconnector.core;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class MemberRedirect {
    private MemberRedirect() {}

    public record Symbol(int tag, String owner, String name, String descriptor) {
        public Symbol {
            if (tag != 9 && tag != 10 && tag != 11) {
                throw new IllegalArgumentException("Invalid member tag");
            }
            if (owner.isBlank() || name.isBlank() || descriptor.isBlank()) {
                throw new IllegalArgumentException("Empty symbol");
            }
        }
    }

    record Entry(int tag, byte[] raw, int a, int b, String utf) {}

    record Pool(byte[] header, List<Entry> entries, byte[] tail) {
        String utf(int i) throws IOException {
            Entry e = entry(i, 1);
            return e.utf;
        }

        Entry entry(int i, int tag) throws IOException {
            if (i <= 0 || i >= entries.size() || entries.get(i) == null || entries.get(i).tag != tag) {
                throw new IOException("Invalid constant pool index " + i);
            }
            return entries.get(i);
        }

        Symbol symbol(Entry e) throws IOException {
            Entry nt = entry(e.b, 12);
            return new Symbol(e.tag, utf(entry(e.a, 7).a), utf(nt.a), utf(nt.b));
        }
    }

    static Pool parse(byte[] data) throws IOException {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(data))) {
            byte[] header = in.readNBytes(8);
            if (header.length != 8 || header[0] != (byte) 0xca || header[1] != (byte) 0xfe || header[2] != (byte) 0xba || header[3] != (byte) 0xbe) {
                throw new IOException("Invalid class header");
            }
            int count = in.readUnsignedShort();
            List<Entry> cp = new ArrayList<>(count);
            cp.add(null);
            for (int i = 1; i < count; i++) {
                int start = data.length - in.available(), tag = in.readUnsignedByte(), a = 0, b = 0;
                String utf = null;
                switch (tag) {
                    case 1 -> utf = in.readUTF();
                    case 3, 4 -> in.readInt();
                    case 5, 6 -> in.readLong();
                    case 7, 8, 16, 19, 20 -> a = in.readUnsignedShort();
                    case 9, 10, 11, 12, 17, 18 -> {
                        a = in.readUnsignedShort();
                        b = in.readUnsignedShort();
                    }
                    case 15 -> {
                        a = in.readUnsignedByte();
                        b = in.readUnsignedShort();
                    }
                    default -> throw new IOException("Unknown constant tag " + tag);
                }
                cp.add(new Entry(tag, Arrays.copyOfRange(data, start, data.length - in.available()), a, b, utf));
                if (tag == 5 || tag == 6) {
                    cp.add(null);
                    i++;
                }
            }
            if (cp.size() != count || in.available() < 14) {
                throw new IOException("Truncated class");
            }
            return new Pool(header, cp, in.readAllBytes());
        }
    }

    public static boolean hasPublicStaticField(byte[] data, Symbol target) throws IOException {
        Pool p = parse(data);
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(p.tail))) {
            int flags = in.readUnsignedShort();
            int self = in.readUnsignedShort();
            in.readUnsignedShort();
            if ((flags & 1) == 0 || !p.utf(p.entry(self, 7).a).equals(target.owner)) {
                return false;
            }
            int interfaces = in.readUnsignedShort();
            in.skipNBytes(2L * interfaces);
            int fields = in.readUnsignedShort();
            for (int i = 0; i < fields; i++) {
                int access = in.readUnsignedShort();
                String name = p.utf(in.readUnsignedShort());
                String descriptor = p.utf(in.readUnsignedShort());
                int attributes = in.readUnsignedShort();
                for (int j = 0; j < attributes; j++) {
                    in.readUnsignedShort();
                    in.skipNBytes(Integer.toUnsignedLong(in.readInt()));
                }
                if ((access & 9) == 9 && name.equals(target.name) && descriptor.equals(target.descriptor)) {
                    return true;
                }
            }
            return false;
        }
    }

    public static int count(byte[] data, Symbol source) throws IOException {
        Pool p = parse(data);
        int n = 0;
        for (Entry e : p.entries) {
            if (e != null && e.tag == source.tag && p.symbol(e).equals(source)) {
                n++;
            }
        }
        return n;
    }

    public static byte[] redirect(byte[] data, Symbol source, Symbol target, int expected) throws IOException {
        if (source.tag != target.tag || !source.descriptor.equals(target.descriptor) || source.equals(target) || expected < 1
                || source.name.startsWith("<") || target.name.startsWith("<")) {
            throw new IOException("Only descriptor-preserving non-constructor redirects supported");
        }
        Pool p = parse(data);
        List<Integer> matches = new ArrayList<>();
        for (int i = 1; i < p.entries.size(); i++) {
            Entry e = p.entries.get(i);
            if (e != null && e.tag == source.tag && p.symbol(e).equals(source)) {
                matches.add(i);
            }
        }
        if (matches.size() != expected) {
            throw new IOException("Expected " + expected + " symbolic entries, found " + matches.size());
        }
        if (source.tag == 9) {
            StaticFieldAccess.verifyReads(p, new HashSet<>(matches));
        }
        int base = p.entries.size();
        if (base + 5 > 65535) {
            throw new IOException("Constant pool limit");
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(data.length + 256);
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.write(p.header);
            out.writeShort(base + 5);
            Set<Integer> changed = new HashSet<>(matches);
            for (int i = 1; i < base; i++) {
                Entry e = p.entries.get(i);
                if (e == null) {
                    continue;
                }
                if (changed.contains(i)) {
                    out.writeByte(source.tag);
                    out.writeShort(base + 1);
                    out.writeShort(base + 4);
                } else {
                    out.write(e.raw);
                }
            }
            out.writeByte(1);
            out.writeUTF(target.owner);
            out.writeByte(7);
            out.writeShort(base);
            out.writeByte(1);
            out.writeUTF(target.name);
            out.writeByte(1);
            out.writeUTF(target.descriptor);
            out.writeByte(12);
            out.writeShort(base + 2);
            out.writeShort(base + 3);
            out.write(p.tail);
        }
        byte[] result = bytes.toByteArray();
        if (count(result, source) != 0 || count(result, target) != count(data, target) + expected) {
            throw new IOException("Redirect verification failed");
        }
        return result;
    }
}
