package io.github.bingkkni.dirtyshoe.core;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

public final class AtomicFiles {
    private static final ThreadLocal<MessageDigest> SHA256 = new ThreadLocal<MessageDigest>() {
        @Override protected MessageDigest initialValue() {
            try { return MessageDigest.getInstance("SHA-256"); }
            catch (NoSuchAlgorithmException ex) { throw new AssertionError(ex); }
        }
    };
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
        MessageDigest md = SHA256.get();
        md.reset();
        byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
        char[] chars = new char[64];
        int j = 0;
        for (byte b : digest) {
            chars[j++] = Character.forDigit((b & 255) >>> 4, 16);
            chars[j++] = Character.forDigit(b & 15, 16);
        }
        return new String(chars);
    }
    public static String formatSocketAddress(SocketAddress address) {
        if (address instanceof InetSocketAddress) {
            InetSocketAddress inet = (InetSocketAddress) address;
            String host = inet.getHostString();
            if (host.startsWith("[") && host.endsWith("]")) return host + ":" + inet.getPort();
            return (host.indexOf(':') < 0 ? host : "[" + host + "]") + ":" + inet.getPort();
        }
        return String.valueOf(address);
    }
    public static String normalizeServerKey(String rawAddress) {
        if (rawAddress == null) return ":25565";
        String key = rawAddress.trim().toLowerCase(Locale.ROOT);
        while (key.endsWith("/")) key = key.substring(0, key.length() - 1);
        while (key.startsWith("/")) key = key.substring(1);
        // Strip resolved IP from InetSocketAddress.toString() forms such as "example.org/93.184.216.34:25565"
        // or "example.org/[2001:db8::1]:1234" while preserving any explicit port suffix.
        int slash = key.indexOf('/');
        if (slash > 0) {
            String hostPart = key.substring(0, slash);
            String addrAndPort = key.substring(slash + 1);
            String portSuffix = "";
            if (addrAndPort.startsWith("[")) {
                int close = addrAndPort.indexOf(']');
                if (close >= 0 && close + 1 < addrAndPort.length() && addrAndPort.charAt(close + 1) == ':') {
                    portSuffix = addrAndPort.substring(close + 1);
                }
            } else {
                int firstColon = addrAndPort.indexOf(':'), lastColon = addrAndPort.lastIndexOf(':');
                if (firstColon >= 0 && firstColon == lastColon) portSuffix = addrAndPort.substring(lastColon);
            }
            while (hostPart.endsWith(".")) hostPart = hostPart.substring(0, hostPart.length() - 1);
            key = (hostPart.indexOf(':') >= 0 && !hostPart.startsWith("[") ? "[" + hostPart + "]" : hostPart) + portSuffix;
        }
        if (key.startsWith("[")) {
            int close = key.indexOf(']');
            if (close >= 0 && close == key.length() - 1) key += ":25565";
        } else {
            int colon = key.indexOf(':');
            if (colon < 0) {
                while (key.endsWith(".")) key = key.substring(0, key.length() - 1);
                key += ":25565";
            } else if (colon != key.lastIndexOf(':')) {
                key = "[" + key + "]:25565";
            } else {
                String host = key.substring(0, colon);
                while (host.endsWith(".")) host = host.substring(0, host.length() - 1);
                key = host + key.substring(colon);
            }
        }
        return key;
    }
}
