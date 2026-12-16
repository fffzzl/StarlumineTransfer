package star;

import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

public class Test {
    static void check(boolean value) { if (!value) throw new AssertionError(); }
    public static void main(String[] args) throws Exception {
        var pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        if (args.length != 0) {
            var a = Path.of("../lab/proxy/plugins/starluminetransfer");
            var b = Path.of("../lab/remote/plugins/starluminetransfer");
            Files.createDirectories(a);
            Files.createDirectories(b);
            Files.write(a.resolve("private.der"),pair.getPrivate().getEncoded(),StandardOpenOption.CREATE_NEW);
            Files.write(b.resolve("trusted.der"),pair.getPublic().getEncoded(),StandardOpenOption.CREATE_NEW);
            Tickets.init(b.resolve("used.db").toString());
            String base="issuer=beijing\ntarget=east\nkid=lab1\n";
            Files.writeString(a.resolve("node.properties"),base+"role=source\nhost=127.0.0.1\nport=25566\n");
            Files.writeString(b.resolve("node.properties"),base+"role=receiver\nport=21219\nreturnHost=127.0.0.1\nreturnPort=25565\n");
            return;
        }
        var file = Files.createTempFile("ledger",".db");
        var db = file.toString();
        Tickets.init(db);
        var id = Tickets.offline("LabUser");
        var key = pair.getPublic();
        var token = Tickets.sign(pair.getPrivate(),"a","b","k","LabUser",id,Tickets.now());
        for (long delta : new long[]{-70,10})
            check(!Tickets.consume(db,key,"a","b","k","LabUser",id,Tickets.sign(pair.getPrivate(),"a","b","k","LabUser",id,Tickets.now()+delta)));
        check(!Tickets.consume(db,key,"a","c","k","LabUser",id,token));
        check(!Tickets.consume(db,key,"x","b","k","LabUser",id,token));
        check(!Tickets.consume(db,key,"a","b","k","LabUser",UUID.randomUUID(),token));
        token[1]^=1;
        check(!Tickets.consume(db,key,"a","b","k","LabUser",id,token));
        token[1]^=1;
        try (var c=Tickets.open(db); var st=c.createStatement()) {
            st.execute("BEGIN EXCLUSIVE");
            try { Tickets.consume(db,key,"a","b","k","LabUser",id,token); throw new AssertionError(); }
            catch (java.sql.SQLException expected) { check(expected.getErrorCode()==5); }
        }
        var count=new AtomicInteger();
        try (var pool=Executors.newFixedThreadPool(16)) {
            var jobs=new ArrayList<Future<Boolean>>();
            for(int i=0;i<16;i++) jobs.add(pool.submit(()->Tickets.consume(db,key,"a","b","k","LabUser",id,token)));
            for(var job:jobs) if(job.get()) count.incrementAndGet();
        }
        check(count.get()==1);
        check(!Tickets.consume(db,key,"a","b","k","LabUser",id,token));
        Files.delete(file);
        check(!Tickets.consume(db,key,"a","b","k","LabUser",id,token));
        System.out.println("PASS: identity, signature, time, routing, lock, 1/16, reopen, missing ledger");
    }
}
