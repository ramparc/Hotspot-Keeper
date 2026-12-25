package io.github.ramparc.hotspotkeeper;

import java.io.Closeable;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

import javax.crypto.Cipher;

/**
 * Minimal ADB client that talks to the car's own ADB service on 127.0.0.1, so the app
 * can run the same shell commands you would type in atvTools (as the "shell" user).
 *
 * The first connection makes the car show "Allow USB debugging?". After "Always allow",
 * later connections need no approval. Plain Java (no Android classes), so it can be
 * tested off the car.
 *
 * Based on Nag Killer by jasoisjaso (https://github.com/jasoisjaso/byd-nag-killer),
 * MIT licence, Copyright (c) 2026 jasoisjaso. See THIRD_PARTY_NOTICES.md.
 */
final class AdbLocal implements Closeable {

    /**
     * Called when the car is showing "Allow USB debugging?" and we wait for the driver.
     * Pass null to connect quietly: then the app never triggers that dialog.
     */
    interface AuthPrompt {
        void onPrompt();
    }

    /** The driver didn't allow this app (or didn't answer in time). */
    static final class NotAllowedException extends IOException {
        NotAllowedException(String m) { super(m); }
    }

    /** ADB on this port only accepts the encrypted "Wireless debugging" mode. */
    static final class TlsOnlyException extends IOException {
        TlsOnlyException(String m) { super(m); }
    }

    private static final int A_CNXN = 0x4e584e43;
    private static final int A_AUTH = 0x48545541;
    private static final int A_OPEN = 0x4e45504f;
    private static final int A_OKAY = 0x59414b4f;
    private static final int A_CLSE = 0x45534c43;
    private static final int A_WRTE = 0x45545257;
    private static final int A_STLS = 0x534c5453;

    private static final int AUTH_TOKEN = 1;
    private static final int AUTH_SIGNATURE = 2;
    private static final int AUTH_RSAPUBLICKEY = 3;

    private static final int VERSION = 0x01000001;
    private static final int MAX_DATA = 256 * 1024;

    /** ASN.1 DigestInfo prefix for SHA-1: ADB signs its 20-byte token as a SHA-1 digest. */
    private static final byte[] SHA1_PREFIX = {
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
    };
    private static final int KEY_BYTES = 256; // 2048-bit RSA

    private final Socket socket;
    private final DataInputStream in;
    private final OutputStream out;
    private final KeyPair key;
    private int nextLocalId = 1;

    private AdbLocal(Socket socket, KeyPair key) throws IOException {
        this.socket = socket;
        this.in = new DataInputStream(socket.getInputStream());
        this.out = socket.getOutputStream();
        this.key = key;
    }

    // ------------------------------------------------------------------ connect

    static AdbLocal connect(String host, int port, KeyPair key, AuthPrompt prompt,
                            int promptTimeoutMs) throws IOException {
        Socket s = new Socket();
        s.connect(new InetSocketAddress(host, port), 3_000);
        s.setTcpNoDelay(true);
        s.setSoTimeout(10_000);
        AdbLocal adb = new AdbLocal(s, key);
        try {
            adb.handshake(prompt, promptTimeoutMs);
            return adb;
        } catch (IOException e) {
            adb.close();
            throw e;
        }
    }

    private void handshake(AuthPrompt prompt, int promptTimeoutMs) throws IOException {
        send(A_CNXN, VERSION, MAX_DATA, "host::\0".getBytes(StandardCharsets.UTF_8));
        boolean sentSignature = false;
        boolean sentKey = false;
        while (true) {
            Msg m;
            try {
                m = read();
            } catch (SocketTimeoutException e) {
                if (sentKey) throw new NotAllowedException("No answer to \"Allow USB debugging?\"");
                throw e;
            } catch (EOFException e) {
                if (sentKey) throw new NotAllowedException("The car did not allow this app");
                throw e;
            }
            if (m.cmd == A_CNXN) {
                socket.setSoTimeout(15_000);
                return;
            }
            if (m.cmd == A_STLS) {
                throw new TlsOnlyException("ADB asks for TLS (Wireless debugging only)");
            }
            if (m.cmd == A_AUTH && m.arg0 == AUTH_TOKEN) {
                if (!sentSignature) {
                    send(A_AUTH, AUTH_SIGNATURE, 0, sign(m.data));
                    sentSignature = true;
                } else if (prompt == null) {
                    // Quiet mode: never make the car show a dialog on its own.
                    throw new NotAllowedException("This app's key isn't allowed yet");
                } else if (!sentKey) {
                    send(A_AUTH, AUTH_RSAPUBLICKEY, 0, publicKeyBytes((RSAPublicKey) key.getPublic()));
                    sentKey = true;
                    socket.setSoTimeout(promptTimeoutMs);
                    prompt.onPrompt();
                } else {
                    throw new NotAllowedException("The car did not allow this app");
                }
            }
            // anything else during the handshake is ignored
        }
    }

    // ------------------------------------------------------------------ shell

    /** Runs a shell command and returns everything it printed. */
    String shell(String command, int timeoutMs) throws IOException {
        int localId = nextLocalId++;
        int remoteId = 0;
        socket.setSoTimeout(timeoutMs);
        send(A_OPEN, localId, 0, ("shell:" + command + "\0").getBytes(StandardCharsets.UTF_8));
        StringBuilder output = new StringBuilder();
        while (true) {
            Msg m = read();
            if (m.arg1 != localId) continue; // not for this stream
            if (m.cmd == A_OKAY) {
                remoteId = m.arg0;
            } else if (m.cmd == A_WRTE) {
                remoteId = m.arg0;
                output.append(new String(m.data, StandardCharsets.UTF_8));
                send(A_OKAY, localId, remoteId, new byte[0]);
            } else if (m.cmd == A_CLSE) {
                if (remoteId != 0) send(A_CLSE, localId, remoteId, new byte[0]);
                return output.toString();
            }
        }
    }

    @Override
    public void close() {
        try { socket.close(); } catch (IOException ignored) {}
    }

    // ------------------------------------------------------------------ wire format

    private static final class Msg {
        int cmd, arg0, arg1;
        byte[] data;
    }

    private void send(int cmd, int arg0, int arg1, byte[] data) throws IOException {
        ByteBuffer h = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        int sum = 0;
        for (byte b : data) sum += b & 0xff;
        h.putInt(cmd).putInt(arg0).putInt(arg1).putInt(data.length).putInt(sum).putInt(~cmd);
        out.write(h.array());
        out.write(data);
        out.flush();
    }

    private Msg read() throws IOException {
        byte[] hb = new byte[24];
        in.readFully(hb);
        ByteBuffer h = ByteBuffer.wrap(hb).order(ByteOrder.LITTLE_ENDIAN);
        Msg m = new Msg();
        m.cmd = h.getInt();
        m.arg0 = h.getInt();
        m.arg1 = h.getInt();
        int len = h.getInt();
        h.getInt(); // checksum (not checked)
        int magic = h.getInt();
        if (magic != ~m.cmd) throw new IOException("Bad ADB message");
        if (len < 0 || len > 16 * 1024 * 1024) throw new IOException("Bad ADB length " + len);
        m.data = new byte[len];
        in.readFully(m.data);
        return m;
    }

    // ------------------------------------------------------------------ keys

    static KeyPair newKey() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        return g.generateKeyPair();
    }

    static String keyToString(KeyPair k) {
        Base64.Encoder e = Base64.getEncoder();
        return e.encodeToString(k.getPrivate().getEncoded()) + ":" + e.encodeToString(k.getPublic().getEncoded());
    }

    static KeyPair keyFromString(String s) throws Exception {
        String[] p = s.split(":");
        Base64.Decoder d = Base64.getDecoder();
        KeyFactory f = KeyFactory.getInstance("RSA");
        PrivateKey priv = f.generatePrivate(new PKCS8EncodedKeySpec(d.decode(p[0])));
        PublicKey pub = f.generatePublic(new X509EncodedKeySpec(d.decode(p[1])));
        return new KeyPair(pub, priv);
    }

    private byte[] sign(byte[] token) throws IOException {
        try {
            // PKCS#1 v1.5 signature block built by hand (00 01 FF.. 00 DigestInfo token),
            // then a raw RSA private-key operation. Works the same on every Android version.
            byte[] block = new byte[KEY_BYTES];
            int pad = KEY_BYTES - 3 - SHA1_PREFIX.length - token.length;
            block[0] = 0x00;
            block[1] = 0x01;
            for (int i = 0; i < pad; i++) block[2 + i] = (byte) 0xff;
            block[2 + pad] = 0x00;
            System.arraycopy(SHA1_PREFIX, 0, block, 3 + pad, SHA1_PREFIX.length);
            System.arraycopy(token, 0, block, 3 + pad + SHA1_PREFIX.length, token.length);
            Cipher c = Cipher.getInstance("RSA/ECB/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key.getPrivate());
            return c.doFinal(block);
        } catch (Exception e) {
            throw new IOException("Signing failed", e);
        }
    }

    /** The public key in ADB's own format ("adbkey.pub"), with a trailing NUL. */
    static byte[] publicKeyBytes(RSAPublicKey pub) {
        String s = Base64.getEncoder().encodeToString(androidPublicKey(pub)) + " hotspotkeeper@car\0";
        return s.getBytes(StandardCharsets.UTF_8);
    }

    /** Android's RSAPublicKey struct: len, n0inv, n[], rr[], exponent (little-endian words). */
    static byte[] androidPublicKey(RSAPublicKey pub) {
        final int words = 64; // 2048-bit key
        BigInteger n = pub.getModulus();
        BigInteger r32 = BigInteger.ONE.shiftLeft(32);
        BigInteger n0inv = r32.subtract(n.mod(r32).modInverse(r32));
        BigInteger rr = BigInteger.ONE.shiftLeft(64 * words).mod(n); // R^2 mod n, R = 2^2048
        ByteBuffer b = ByteBuffer.allocate(4 + 4 + words * 4 * 2 + 4).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(words);
        b.putInt(n0inv.intValue());
        for (int i = 0; i < words; i++) b.putInt(n.shiftRight(32 * i).intValue());
        for (int i = 0; i < words; i++) b.putInt(rr.shiftRight(32 * i).intValue());
        b.putInt(pub.getPublicExponent().intValue());
        return b.array();
    }
}
