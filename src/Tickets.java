package star;

import java.io.*;
import java.security.*;
import java.sql.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

final class Tickets {
    static long now() { return Instant.now().getEpochSecond(); }

    static UUID offline(String name) {
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
    }

    static byte[] sign(PrivateKey key, String issuer, String target, String kid,
                       String name, UUID id, long time) throws Exception {
        if (!name.matches("[a-zA-Z0-9_]{3,16}"))
            throw new IllegalArgumentException("Unsupported identity");
        var bytes = new ByteArrayOutputStream();
        var out = new DataOutputStream(bytes);
        out.writeByte(1);
        for (String s : List.of("starlumine.login", issuer, target, kid, name, id.toString()))
            out.writeUTF(s);
        out.writeLong(time);
        out.writeLong(time + 60);
        out.write(new SecureRandom().generateSeed(16));
        var sig = Signature.getInstance("Ed25519");
        sig.initSign(key);
        sig.update(bytes.toByteArray());
        out.write(sig.sign());
        if (bytes.size() > 512) throw new IOException("oversize");
        return bytes.toByteArray();
    }

    static Connection open(String db) throws Exception {
        var c = new org.sqlite.JDBC().connect("jdbc:sqlite:" + db, new Properties());
        try (var st = c.createStatement()) {
            st.execute("PRAGMA busy_timeout=500");
            st.execute("PRAGMA synchronous=FULL");
            return c;
        } catch (Exception ex) { c.close(); throw ex; }
    }

    static void init(String db) throws Exception {
        try (var c = open(db); var st = c.createStatement()) {
            st.execute("CREATE TABLE consumed(issuer TEXT,jti BLOB,expires INTEGER,PRIMARY KEY(issuer,jti))");
            st.execute("CREATE INDEX expiry ON consumed(expires)");
        }
    }

    // Route hint only. No destination is used until consume verifies the exact audience.
    static String route(byte[] data, String target, Network net) throws IOException {
        var in=new DataInputStream(new ByteArrayInputStream(data));
        in.readByte();
        in.readUTF();
        in.readUTF();
        String audience=in.readUTF();
        if(audience.equals(target)) return "";
        if(!audience.startsWith(target+"/")) throw new IOException("wrong audience");
        String backend=audience.substring(target.length()+1);
        if(!net.backends().containsKey(backend)) throw new IOException("unknown backend");
        return backend;
    }

    static boolean consume(String db, PublicKey key, String issuer, String target, String kid,
                           String name, UUID id, byte[] data) throws Exception {
        if (data == null || data.length <= 64 || data.length > 512) return false;
        int size = data.length - 64;
        var sig = Signature.getInstance("Ed25519");
        sig.initVerify(key);
        sig.update(data, 0, size);
        if (!sig.verify(data, size, 64)) return false;
        var in = new DataInputStream(new ByteArrayInputStream(data, 0, size));
        if (in.readByte() != 1) return false;
        for (String s : List.of("starlumine.login", issuer, target, kid, name, id.toString()))
            if (!s.equals(in.readUTF())) return false;
        long start = in.readLong(), end = in.readLong(), time = now();
        if (start < time - 63 || start > time + 3 || end != start + 60 || in.available() != 16) return false;
        byte[] nonce = in.readNBytes(16);
        if (!java.nio.file.Files.isRegularFile(java.nio.file.Path.of(db))) return false;
        try (var c = open(db);
             var insert = c.prepareStatement("INSERT INTO consumed VALUES(?,?,?) ON CONFLICT DO NOTHING");
             var clean = c.prepareStatement("DELETE FROM consumed WHERE expires < ?")) {
            clean.setLong(1, time - 120);
            clean.executeUpdate();
            insert.setString(1, issuer);
            insert.setBytes(2, nonce);
            insert.setLong(3, end);
            return insert.executeUpdate() == 1 && now() <= end + 3;
        }
    }
}
