package star;

import java.nio.file.*;
import java.security.KeyPairGenerator;

/** Explicit offline provisioning. Never create or replace a missing ledger during startup. */
public final class Provision {
    public static void main(String[] args) throws Exception {
        if(args.length!=2 || !(args[0].equals("source") || args[0].equals("receiver")))
            throw new IllegalArgumentException("source|receiver NEW_DIRECTORY");
        Path dir=Files.createDirectory(Path.of(args[1]));
        if(args[0].equals("source")) {
            var pair=KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
            Files.write(dir.resolve("private.der"),pair.getPrivate().getEncoded(),StandardOpenOption.CREATE_NEW);
            Files.write(dir.resolve("trusted.der"),pair.getPublic().getEncoded(),StandardOpenOption.CREATE_NEW);
        } else {
            Tickets.init(dir.resolve("used.db").toString());
        }
    }
}
