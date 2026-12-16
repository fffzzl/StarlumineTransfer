package star;

import java.nio.file.*;
import java.util.*;

public final class ConfigTest {
    static void check(boolean condition) { if(!condition) throw new AssertionError(); }
    static void reject(Path dir,String file,String text) throws Exception {
        Path path=dir.resolve(file);
        String saved=Files.readString(path);
        try {
            Files.writeString(path,text);
            try { Settings.read(dir,false); throw new AssertionError("Accepted invalid "+file); }
            catch(IllegalArgumentException | org.yaml.snakeyaml.error.YAMLException expected) {}
        } finally { Files.writeString(path,saved); }
    }
    public static void main(String[] args) throws Exception {
        Path dir=Files.createTempDirectory("starlumine-config");
        Path remote=Files.createTempDirectory("starlumine-receiver");
        var old=Settings.read(dir,false);
        check(old.network().lookup().containsKey("east"));
        Path servers=dir.resolve("servers.yml");
        String base=Files.readString(servers);
        String extra="""
                  west:
                    port: 25667
                    host: 'localhost'
                    aliases: 'w,west-1'
                    maintenance: true
                """;
        Files.writeString(servers,base+"\n"+extra);
        Path routes=dir.resolve("routes.yml");
        Files.writeString(routes,Files.readString(routes).replace("enabled: false","enabled: true").replace("trigger: JOIN","trigger: FIRST_JOIN"));
        var cfg=Settings.read(dir,false);
        check(cfg.network().rules().getFirst().first());
        check(cfg.network().nodes().size()==2 && cfg.network().lookup().get("w").maintenance());
        check(cfg.network().lookup().get("west-1").permission().equals("starluminetransfer.target.west"));
        reject(dir,"servers.yml",base+"\n"+extra.replace("w,west-1","east"));
        reject(dir,"servers.yml",base+"\n"+extra.replace("25667","65536"));
        reject(dir,"servers.yml",base+"\n"+extra.replace("west:","reload:"));
        reject(dir,"servers.yml",base+"\n"+extra+extra);
        var fixed=UUID.randomUUID();
        String security="premium-only-permission: ''\nidentities:\n  LabUser: '"+fixed+"'\n";
        Files.writeString(dir.resolve("security.yml"),security);
        var pinned=Settings.read(dir,false).network();
        check(fixed.equals(pinned.identity("LabUser")) && pinned.identity("labuser")==null);
        reject(dir,"security.yml",security+"  Other: '"+fixed+"'\n");
        var recv=Settings.read(remote,true);
        Files.writeString(remote.resolve("backends.yml"),"  survival: 21321\n",StandardOpenOption.APPEND);
        var two=Settings.read(remote,true);
        check(two.network().backends().size()==2 && !two.network().compatible(recv.network()));
        Files.writeString(dir.resolve("config.yml"),Files.readString(dir.resolve("config.yml")).replace("language: zh_CN","language: en_US"));
        check(!Settings.read(dir,false).msg("offline").equals(old.msg("offline")));
        System.out.println("PASS configuration, routes, aliases, permissions, pins, backends, languages");
    }
}
