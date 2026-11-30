package dev.acc.common;

import java.security.SecureRandom;

/** Time-ordered, prefixed ids: prefix_ + 10 chars base32 millis + 10 chars random. Sortable by creation time. */
public final class Ids {
    private static final char[] B32 = "0123456789abcdefghjkmnpqrstvwxyz".toCharArray();
    private static final SecureRandom RND = new SecureRandom();

    private Ids() {}

    public static String next(String prefix) {
        long t = System.currentTimeMillis();
        char[] out = new char[20];
        for (int i = 9; i >= 0; i--) { out[i] = B32[(int) (t & 31)]; t >>>= 5; }
        for (int i = 10; i < 20; i++) out[i] = B32[RND.nextInt(32)];
        return prefix + "_" + new String(out);
    }

    public static String secret(int bytes) {
        byte[] b = new byte[bytes];
        RND.nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }
}
