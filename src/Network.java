package star;

import java.util.*;
import java.nio.file.*;
import java.io.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;

record Network(Map<String,Node> lookup, List<Node> nodes, List<Rule> rules,
               Map<String,Integer> backends, String initial, Map<String,UUID> identities,
               String premiumOnly, Set<String> messageSources) {
    record Node(String id, String host, int port, String permission, Component display,
                boolean enabled, boolean maintenance, int cooldown, int check, String backend) {}
    record Rule(String destination, boolean first, int delay, int priority, String require, String exclude) {}
    static final Set<String> RESERVED=Set.of("help","list","info","main","status","reload","send","sendall","debug");

    private static String id(String s) {
        if(s==null || !s.matches("[A-Za-z0-9_-]{1,48}")) throw new IllegalArgumentException("invalid id");
        return s;
    }
    private static int number(String value,int min,int max) {
        int n=Integer.parseInt(value);
        if(n<min || n>max) throw new IllegalArgumentException("number out of range");
        return n;
    }
    private static boolean flag(String s) {
        if(!Set.of("true","false").contains(s)) throw new IllegalArgumentException("expected boolean");
        return Boolean.parseBoolean(s);
    }
    private static String permission(String s) {
        if(!s.isEmpty() && !s.matches("[a-z0-9_-]+([.][a-z0-9_-]+)*")) throw new IllegalArgumentException("permission");
        return s;
    }
    private static Map<String,String> file(Path dir,String name,String template) throws IOException {
        Path p=dir.resolve(name);
        if(!Files.exists(p)) Files.writeString(p,template,StandardOpenOption.CREATE_NEW);
        return Settings.parse(Files.readString(p));
    }
    private static Map<String,Map<String,String>> groups(Map<String,String> input,String prefix,Set<String> fields) {
        var result=new TreeMap<String,Map<String,String>>();
        input.forEach((key,value)->{
            String[] path=key.split("[.]");
            if(path.length!=3 || !prefix.equals(path[0]) || !fields.contains(path[2]))
                throw new IllegalArgumentException(key);
            result.computeIfAbsent(id(path[1]),k->new HashMap<>()).put(path[2],value);
        });
        return result;
    }
    private static void alias(Map<String,Node> lookup,String key,Node node) {
        String lower=id(key).toLowerCase(Locale.ROOT);
        if(RESERVED.contains(lower) || lookup.putIfAbsent(lower,node)!=null)
            throw new IllegalArgumentException("reserved or duplicate alias: "+key);
    }

    static Network load(Path dir,Map<String,String> cfg,String legacyPermission,boolean receiver) throws IOException {
        String target=id(cfg.get("node.target"));
        var identities=new HashMap<String,UUID>();
        var security=file(dir,"security.yml",Settings.bundled("security.yml"));
        String premium=permission(Objects.requireNonNull(security.remove("premium-only-permission")));
        var sources=new HashSet<String>();
        String allowed=security.remove("message-sources");
        if(allowed!=null && !allowed.isBlank()) for(String source:allowed.split(",",-1)) sources.add(id(source.trim()));
        var names=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        security.forEach((key,value)->{
            if(!key.matches("identities[.][A-Za-z0-9_]{3,16}")) throw new IllegalArgumentException(key);
            String name=key.substring(11);
            UUID uuid=UUID.fromString(value);
            if(!uuid.toString().equalsIgnoreCase(value) || !names.add(name) || identities.containsValue(uuid))
                throw new IllegalArgumentException("identity conflict");
            identities.put(name,uuid);
        });

        var lookup=new LinkedHashMap<String,Node>();
        var nodes=new ArrayList<Node>();
        var rules=new ArrayList<Rule>();
        var backends=new TreeMap<String,Integer>(String.CASE_INSENSITIVE_ORDER);
        String initial=target;
        if(receiver) {
            var local=file(dir,"backends.yml",Settings.bundled("backends.yml").replace("@id@",target)
                .replace("@port@",cfg.get("inbound.backend-port")));
            initial=id(local.remove("default"));
            local.forEach((k,v)->{
                if(!k.startsWith("servers.")) throw new IllegalArgumentException(k);
                int port=number(v,1,65535);
                if(backends.containsValue(port) || backends.put(id(k.substring(8)),port)!=null)
                    throw new IllegalArgumentException("duplicate backend");
            });
            if(!Map.copyOf(backends).containsKey(initial)) throw new IllegalArgumentException("default backend");
            Node main=new Node("main",cfg.get("return.host"),Integer.parseInt(cfg.get("return.port")),
                legacyPermission,Component.text("main"),flag(cfg.get("return.enabled")),false,3,0,"");
            nodes.add(main);
            lookup.put("main",main);
        } else {
            var servers=file(dir,"servers.yml",Settings.bundled("servers.yml").replace("@id@",target)
                .replace("@host@",cfg.get("outbound.host")).replace("@port@",cfg.get("outbound.port"))
                .replace("@permission@",legacyPermission));
            var fields=Set.of("enabled","maintenance","host","port","display","permission","cooldown","check-ms","aliases","backend");
            for(var entry:groups(servers,"servers",fields).entrySet()) {
                String key=entry.getKey();
                var row=entry.getValue();
                String host=row.get("host");
                if(host==null || !host.matches("[a-zA-Z0-9_.-]{1,253}")) throw new IllegalArgumentException("host");
                String perm=permission(row.getOrDefault("permission","starluminetransfer.target."+key.toLowerCase(Locale.ROOT)));
                if(perm.isEmpty()) throw new IllegalArgumentException("empty permission");
                String backend=row.getOrDefault("backend","");
                int check=number(row.getOrDefault("check-ms","0"),0,5000);
                if(check>0 && check<100) throw new IllegalArgumentException("check-ms");
                var node=new Node(key,host,number(row.get("port"),1,65535),perm,
                    MiniMessage.builder().strict(true).build().deserialize(row.getOrDefault("display",key)),
                    flag(row.getOrDefault("enabled","true")),flag(row.getOrDefault("maintenance","false")),
                    number(row.getOrDefault("cooldown","5"),0,3600),check,backend.isEmpty()?"":id(backend));
                alias(lookup,key,node);
                String aliases=row.getOrDefault("aliases","");
                if(!aliases.isBlank()) for(String a:aliases.split(",",-1)) alias(lookup,a.trim(),node);
                nodes.add(node);
            }
            if(nodes.isEmpty()) throw new IllegalArgumentException("no servers");
            var routes=file(dir,"routes.yml",Settings.bundled("routes.yml").replace("@id@",target));
            boolean enabled=flag(routes.remove("enabled"));
            var keys=Set.of("trigger","priority","destination","delay-seconds","require","exclude");
            for(var r:groups(routes,"rules",keys).values()) {
                String trigger=r.get("trigger");
                if(!Set.of("JOIN","FIRST_JOIN").contains(trigger)) throw new IllegalArgumentException("trigger");
                String dest=id(r.get("destination")).toLowerCase(Locale.ROOT);
                if(enabled && !lookup.containsKey(dest)) throw new IllegalArgumentException("route destination");
                if(enabled) rules.add(new Rule(dest,trigger.equals("FIRST_JOIN"),number(r.getOrDefault("delay-seconds","1"),0,60),
                    Integer.parseInt(r.getOrDefault("priority","0")),permission(r.getOrDefault("require","")),permission(r.getOrDefault("exclude",""))));
            }
            rules.sort(Comparator.comparingInt(Rule::priority).reversed());
        }
        return new Network(Map.copyOf(lookup),List.copyOf(nodes),List.copyOf(rules),Map.copyOf(backends),
            initial,Map.copyOf(identities),premium,Set.copyOf(sources));
    }
    UUID identity(String name) {
        var uuid=identities.get(name);
        if(uuid!=null) return uuid;
        UUID offline=Tickets.offline(name);
        if(identities.containsValue(offline) || identities.keySet().stream().anyMatch(name::equalsIgnoreCase))
            return null;
        return offline;
    }
    boolean compatible(Network next) {
        return identities.equals(next.identities) && backends.equals(next.backends) &&
            initial.equals(next.initial) && premiumOnly.equals(next.premiumOnly) && messageSources.equals(next.messageSources);
    }
}
