package star;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.yaml.snakeyaml.*;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import static java.nio.charset.StandardCharsets.UTF_8;

record Settings(Map<String,String> route, Map<String,String> permissions, Map<String,Component> messages, Network network) {
    static String bundled(String file) throws IOException {
        try(var stream=Settings.class.getResourceAsStream("/resources/"+file)) {
            return new String(Objects.requireNonNull(stream,file).readAllBytes(),UTF_8);
        }
    }

    private static void install(Path dir, boolean receiver) throws IOException {
        Files.createDirectories(dir.resolve("lang"));
        for (String file : List.of("lang/zh_CN.yml","lang/en_US.yml"))
            if (!Files.exists(dir.resolve(file)))
                Files.writeString(dir.resolve(file),bundled(file),StandardOpenOption.CREATE_NEW);
        Path yaml=dir.resolve("config.yml");
        if (Files.exists(yaml)) return;
        var old=new Properties();
        Path legacy=dir.resolve("node.properties");
        if (Files.exists(legacy)) try(var input=Files.newInputStream(legacy)) { old.load(input); }
        String role=receiver?"receiver":"source";
        if (!role.equals(old.getProperty("role",role))) throw new IllegalArgumentException("role");
        Map<String,String> defaults=Map.of("role",role,"issuer","beijing","target","east","kid","lab1",
            "host","127.0.0.1","port","25566","backend","21219","return","false","returnHost","127.0.0.1","returnPort","25565");
        String text=bundled("config.yml");
        if(receiver && old.containsKey("port")) old.setProperty("backend",old.getProperty("port"));
        if(receiver) old.remove("port");
        old.setProperty("return",Boolean.toString(old.containsKey("returnHost")));
        for(var entry:defaults.entrySet()) {
            String value=old.getProperty(entry.getKey(),entry.getValue());
            if(!value.matches("[A-Za-z0-9_.-]{1,253}")) throw new IllegalArgumentException(entry.getKey());
            text=text.replace("@"+entry.getKey()+"@",value);
        }
        Files.writeString(yaml,text,StandardOpenOption.CREATE_NEW);
    }

    static Map<String,String> parse(String text) {
        var opts=new LoaderOptions();
        opts.setAllowDuplicateKeys(false);
        opts.setMaxAliasesForCollections(0);
        Object root=new Yaml(new SafeConstructor(opts)).load(text);
        if(!(root instanceof Map<?,?> map)) throw new IllegalArgumentException("YAML root");
        var result=new HashMap<String,String>();
        flatten("",map,result);
        return result;
    }

    private static void flatten(String prefix, Map<?,?> map, Map<String,String> result) {
        map.forEach((k,v)->{
            if(!(k instanceof String key) || !key.matches("[A-Za-z0-9_-]+")) throw new IllegalArgumentException("YAML key");
            String name=prefix+key;
            if(v instanceof Map<?,?> child) flatten(name+".",child,result);
            else if(v instanceof String || v instanceof Integer || v instanceof Boolean) result.put(name,v.toString());
            else throw new IllegalArgumentException(name);
        });
    }

    static Settings read(Path dir, boolean receiver) throws IOException {
        install(dir,receiver);
        var cfg=parse(Files.readString(dir.resolve("config.yml")));
        var expected=parse(bundled("config.yml").replaceAll("@[A-Za-z]+@","example"));
        for(String key:expected.keySet()) if(!cfg.containsKey(key)) throw new IllegalArgumentException("Missing "+key);
        for(String key:cfg.keySet()) if(!expected.containsKey(key)) throw new IllegalArgumentException("Unknown "+key);
        if(!"1".equals(cfg.get("config-version"))) throw new IllegalArgumentException("config-version");
        for(String field:List.of("node.issuer","node.target","node.key-id"))
            if(!cfg.get(field).matches("[A-Za-z0-9_.-]{1,48}")) throw new IllegalArgumentException(field);
        if(!cfg.get("node.role").equals(receiver?"receiver":"source")) throw new IllegalArgumentException("node.role");
        if(Set.of("main","status","reload").contains(cfg.get("node.target").toLowerCase(Locale.ROOT)))
            throw new IllegalArgumentException("node.target");
        for(String field:List.of("outbound.host","return.host"))
            if(!cfg.get(field).matches("[A-Za-z0-9_.-]{1,253}")) throw new IllegalArgumentException(field);
        for(String field:List.of("outbound.port","return.port","inbound.backend-port","inbound.cookie-timeout-seconds")) {
            int value=Integer.parseInt(cfg.get(field));
            if(value<1 || value>(field.endsWith("seconds")?10:65535)) throw new IllegalArgumentException(field);
        }
        if(!Set.of("true","false").contains(cfg.get("return.enabled"))) throw new IllegalArgumentException("return.enabled");
        String target=receiver?"main":cfg.get("node.target");
        var perms=new HashMap<String,String>();
        for(String action:List.of("transfer","status","reload")) {
            String permission=cfg.remove("permissions."+action).replace("{target}",target.toLowerCase(Locale.ROOT));
            if(!permission.matches("[a-z0-9_-]+([.][a-z0-9_-]+)*") || perms.containsValue(permission))
                throw new IllegalArgumentException("permissions."+action);
            perms.put(action,permission);
        }
        String locale=cfg.remove("language");
        if(!locale.matches("[a-zA-Z0-9_-]{1,32}")) throw new IllegalArgumentException("language");
        var strings=parse(bundled("lang/zh_CN.yml"));
        strings.putAll(parse(bundled("lang/"+(locale.equals("en_US")?"en_US":"zh_CN")+".yml")));
        var local=parse(Files.readString(dir.resolve("lang/"+locale+".yml")));
        if(!strings.keySet().containsAll(local.keySet())) throw new IllegalArgumentException("Unknown message key");
        strings.putAll(local);
        var messages=new HashMap<String,Component>();
        var mini=MiniMessage.builder().strict(true).build();
        strings.forEach((key,value)->{
            String line=value.replace("{prefix}",strings.get("prefix")).replace("{target}",target)
                .replace("{role}",cfg.get("node.role")).replace("{language}",locale);
            if(line.matches(".*[{][a-zA-Z_-]+[}].*")) throw new IllegalArgumentException(key);
            messages.put(key,mini.deserialize(line));
        });
        return new Settings(Map.copyOf(cfg),Map.copyOf(perms),Map.copyOf(messages),Network.load(dir,cfg,perms.get("transfer"),receiver));
    }
    Component msg(String key) { return messages.get(key); }
    String get(String key) { return route.get(key); }
    int number(String key) { return Integer.parseInt(get(key)); }
}
