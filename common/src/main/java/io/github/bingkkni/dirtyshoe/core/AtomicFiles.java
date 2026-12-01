package io.github.bingkkni.dirtyshoe.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

public final class AtomicFiles {
    private AtomicFiles() {}
    public static void writeAtomic(Path target, byte[] data) throws IOException {
        Path absolute = target.toAbsolutePath();
        Files.createDirectories(absolute.getParent());
        Path temp = Files.createTempFile(absolute.getParent(), ".dirtyshoe-", ".tmp");
        try {
            Files.write(temp, data);
            try {
                Files.move(temp, absolute, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temp, absolute, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally { Files.deleteIfExists(temp); }
    }
    public static byte[] readIfExists(Path target) throws IOException {
        try { return Files.readAllBytes(target); }
        catch (NoSuchFileException ex) { return null; }
    }
    public static String sha256Hex(String input) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(64);
            for (byte b : digest) { result.append(Character.forDigit((b & 255) >>> 4, 16)); result.append(Character.forDigit(b & 15, 16)); }
            return result.toString();
        } catch (NoSuchAlgorithmException ex) { throw new AssertionError(ex); }
    }
    public static String normalizeServerKey(String rawAddress) {
        String key = rawAddress.trim().toLowerCase(Locale.ROOT);
        while (key.endsWith("/")) key = key.substring(0, key.length() - 1);
        if (key.startsWith("[")) {
            int close = key.indexOf(']');
            if (close >= 0 && close == key.length() - 1) key += ":25565";
        } else {
            int colon = key.indexOf(':');
            if (colon < 0) key += ":25565";
            else if (colon != key.lastIndexOf(':')) key = "[" + key + "]:25565";
        }
        return key;
    }
}
