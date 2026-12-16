package star;
import java.io.*;
import java.net.*;
import java.util.zip.*;
import java.util.UUID;

class Flow extends Probe {
    static boolean expectDenied;
    static final String user="Lab"+UUID.randomUUID().toString().substring(0,8);
    static byte[] play(int port, byte[] cookie, boolean reconnect, boolean transfer) throws Exception {
        try(var socket=new Socket("127.0.0.1",port)){
            socket.setSoTimeout(8000);
            var o=socket.getOutputStream();
            var in=socket.getInputStream();
            packet(o,0,777,"127.0.0.1",new byte[]{(byte)(port>>8),(byte)port},transfer?3:2);
            packet(o,0,user,new byte[16]);
            int state=0, joins=0;
            boolean compressed=false;
            byte[] stored=null;
            long until=System.nanoTime()+32_000_000_000L;
            while(System.nanoTime()<until){
                var b=new ByteArrayInputStream(in.readNBytes(read(in)));
                if(compressed && read(b)!=0){
                    try(var z=new InflaterInputStream(b)){b=new ByteArrayInputStream(z.readAllBytes());}
                }
                int id=read(b);
                if(state==0){
                    if(id==3){compressed=true;continue;}
                    if(id==5 && cookie!=null){
                        var bytes=new ByteArrayOutputStream();
                        put(bytes,4);bytes.write(b.readAllBytes());put(bytes,1);put(bytes,cookie.length);bytes.write(cookie);
                        var compressedBytes=new ByteArrayOutputStream();
                        put(compressedBytes,bytes.size());
                        try(var z=new DeflaterOutputStream(compressedBytes)){bytes.writeTo(z);}
                        packet(o,bytes.size()>=256?compressedBytes.toByteArray():concat(bytes.toByteArray()));
                        continue;
                    }
                    if(id!=2) throw new IOException("login "+id);
                    packet(o,0,3); state=1;
                } else if(state==1){
                    if(id==15) packet(o,0,7,0);
                    if(id==4) packet(o,0,4,b.readAllBytes());
                    if(id==2) throw new IOException("config disconnect");
                    if(id==3){ packet(o,0,3); state=2; }
                } else {
                    if(id==45) packet(o,0,28,b.readAllBytes());
                    if(id==32) throw new IOException("play disconnect");
                    if(id==120){packet(o,0,16);state=1;}
                    if(id==50){
                        System.out.println("Join "+port+" #"+(++joins));
                        Thread.sleep(850);
                        if(cookie!=null) { packet(o,0,7,"stransfer main"); continue; }
                        if(reconnect) packet(o,0,7,"stransfer east");
                        else if(joins==1){
                            var pass=UUID.randomUUID().toString().substring(0,14);
                            packet(o,0,7,"register "+pass+" "+pass);
                        } else if(joins==2) packet(o,0,7,"server Normal-21");
                        else packet(o,0,7,"stransfer east");
                    }
                    if(id==124 && expectDenied && new String(b.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).contains("你没有使用该命令的权限")) return null;
                    if(id==122){
                        if(expectDenied) throw new AssertionError("Unauthorized ticket");
                        if(!"starlumine:transfer".equals(new String(b.readNBytes(read(b))))) continue;
                        stored=b.readNBytes(read(b));
                        System.out.println("StoreCookie");
                    }
                    if(id==132){
                        if(cookie!=null){
                            if(stored!=null || !"127.0.0.1".equals(new String(b.readNBytes(read(b)))) || read(b)!=25565)
                                throw new AssertionError("Unexpected return credentials or destination");
                            System.out.println("Return to main without new ticket");
                            return null;
                        }
                        if(joins<(reconnect ? 1 : 3) || stored==null || !"127.0.0.1".equals(new String(b.readNBytes(read(b)))) || read(b)!=25566)
                            throw new AssertionError("Transfer order/target");
                        System.out.println("Transfer");
                        return stored;
                    }
                }
            }
            throw new IOException("timeout state="+state+" joins="+joins);
        }
    }
    static byte[] concat(byte[] bytes) {
        var full=new byte[bytes.length+1];
        System.arraycopy(bytes,0,full,1,bytes.length);
        return full;
    }
    public static void main(String[] args) throws Exception {
        if(args.length>0 && args[0].equals("deny")) {
            expectDenied=true;
            play(25565,null,false,true);
            System.out.println("PASS permission denied");
            return;
        }
        play(25566,play(25565,null,false,true),false,true);
        Thread.sleep(3500);
        play(25566,play(25565,null,true,true),true,true);
        System.out.println("PASS cached reconnect transfer");
        System.out.println("PASS full flow");
    }
}
