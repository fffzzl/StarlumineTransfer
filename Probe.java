package star;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.security.*;
import java.security.spec.*;

public class Probe {
    static int read(InputStream in) throws Exception {
        int n=0;
        for(int i=0;i<35;i+=7){
            int b=in.read();
            if(b<0) throw new EOFException();
            n|=(b&127)<<i;
            if(b<128) return n;
        }
        throw new IOException();
    }
    static void put(OutputStream o,int n) throws IOException {
        while(n>=128){o.write(n|128);n>>>=7;}
        o.write(n);
    }
    static void packet(OutputStream o, Object... fields) throws IOException {
        var b=new ByteArrayOutputStream();
        for(Object field:fields) {
            if(field instanceof Integer i) put(b,i);
            if(field instanceof String s) {put(b,s.length());b.write(s.getBytes());}
            if(field instanceof byte[] data) b.write(data);
        }
        put(o,b.size());b.writeTo(o);o.flush();
    }
    static void probe(int intent,byte[] ticket,int expected) throws Exception {
        try(var socket=new Socket("127.0.0.1",25566)){
            socket.setSoTimeout(6000);
            var o=socket.getOutputStream();
            var in=socket.getInputStream();
            packet(o,0,777,"127.0.0.1",new byte[]{99,(byte)222},intent);
            packet(o,0,"LabUser",new byte[16]);
            boolean compressed=false;
            while(true){
                var b=new ByteArrayInputStream(in.readNBytes(read(in)));
                if(compressed && read(b)!=0) throw new IOException("unexpected compression");
                int id=read(b);
                System.out.println("login packet "+id);
                if(id==3){compressed=true; continue;}
                if(id==5){
                    if(ticket!=null) {
                        var bytes=new ByteArrayOutputStream();
                        if(compressed) put(bytes,0);
                        put(bytes,4); bytes.write(b.readAllBytes()); put(bytes,1);put(bytes,ticket.length);bytes.write(ticket);
                        packet(o,bytes.toByteArray());
                    }
                    continue;
                }
                if(id==2){packet(o,0,3); Thread.sleep(2500); } if(id!=expected) throw new AssertionError("expected "+expected);
                break;
            }
        }
    }
    public static void main(String[] args) throws Exception {
        var key=KeyFactory.getInstance("Ed25519").generatePrivate(new PKCS8EncodedKeySpec(Files.readAllBytes(Path.of("../lab/proxy/plugins/starluminetransfer/private.der"))));
        var token=Tickets.sign(key,"beijing","east","lab1","LabUser",Tickets.offline("LabUser"),Tickets.now());
        probe(2,null,0);
        Thread.sleep(3200);
        probe(3,null,0);
        Thread.sleep(3200);
        probe(3,token,2);
        Thread.sleep(3200);
        probe(3,token,0);
        System.out.println("PASS remote login");
    }
}
