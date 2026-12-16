package star;

import com.google.inject.Inject;

import com.velocitypowered.api.event.*;
import com.velocitypowered.api.event.connection.*;
import com.velocitypowered.api.event.player.CookieReceiveEvent;
import com.velocitypowered.api.event.proxy.*;
import com.velocitypowered.api.network.*;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.*;
import com.velocitypowered.api.proxy.server.ServerInfo;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import org.slf4j.Logger;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.security.*;
import java.security.spec.*;
import java.util.*;
import java.util.concurrent.*;

public final class Transfer implements TransferApi {
    static final Key COOKIE = Key.key("starlumine:transfer");
    static final com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier REQUEST =
        com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier.from("starlumine:request");

    @Subscribe(order=PostOrder.FIRST)
    public void message(PluginMessageEvent e) {
        if(!REQUEST.equals(e.getIdentifier())) return;
        e.setResult(PluginMessageEvent.ForwardResult.handled());
        if(!ready || !(e.getSource() instanceof ServerConnection from)) return;
        var p=from.getPlayer();
        if(e.getTarget()!=p || p.getCurrentServer().orElse(null)!=from ||
            !settings.network().messageSources().contains(from.getServerInfo().getName())) return;
        byte[] data=e.getData();
        if(data.length<1 || data.length>48) return;
        String id=new String(data,java.nio.charset.StandardCharsets.US_ASCII);
        if(id.matches("[a-zA-Z0-9_-]+")) transfer(p,id);
    }
    final ProxyServer proxy;
    final Logger log;
    final Path dir;
    volatile Settings settings;
    final Set<Player> accepted = Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));
    final Map<Player, CompletableFuture<Boolean>> pending = Collections.synchronizedMap(new IdentityHashMap<>());
    final ThreadPoolExecutor worker = new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(32));
    volatile boolean receiver = true, ready;
    String issuer, target, kid, db;
    PrivateKey signing;
    PublicKey trusted;

    Auth auth;

    @Inject public Transfer(ProxyServer proxy, Logger log, @DataDirectory Path dir) {
        this.proxy = proxy;
        this.log = log;
        this.dir = dir;
    }

    @Subscribe public void start(ProxyInitializeEvent e) {
        // A dedicated receiver starts with no configured backends.
        receiver = proxy.getAllServers().isEmpty();
        try {
            settings = Settings.read(dir,receiver);
            issuer = settings.get("node.issuer");
            target = settings.get("node.target");
            kid = settings.get("node.key-id");
            var factory = KeyFactory.getInstance("Ed25519");
            if (receiver) {
                trusted = factory.generatePublic(new X509EncodedKeySpec(Files.readAllBytes(dir.resolve("trusted.der"))));
                db = dir.resolve("used.db").toAbsolutePath().toString();
                if (!Files.isRegularFile(Path.of(db))) throw new IllegalStateException("Missing ledger");
                try (var c = Tickets.open(db); var st = c.createStatement()) {
                    st.executeQuery("SELECT issuer,jti,expires FROM consumed LIMIT 0").close();
                }
                settings.network().backends().forEach((name,port)->proxy.registerServer(
                    new ServerInfo(name,new InetSocketAddress("127.0.0.1",port))));
            } else {
                signing = factory.generatePrivate(new PKCS8EncodedKeySpec(Files.readAllBytes(dir.resolve("private.der"))));
                auth = new Auth(this);
                proxy.getEventManager().register(this,auth);
            }
            proxy.getChannelRegistrar().register(REQUEST);
            proxy.getCommandManager().register(proxy.getCommandManager().metaBuilder("stransfer").plugin(this).build(),
                new Commands(this));
            ready = true;
            log.info("Ready: {}",settings.get("node.role"));
        } catch (Exception | LinkageError ex) {
            log.error("Transfer disabled ({})",error(ex));
        }
    }

    String error(Throwable ex) {
        return ex.getClass()==IllegalArgumentException.class ? ex.getMessage() : ex.getClass().getSimpleName();
    }

    synchronized void reload(com.velocitypowered.api.command.CommandSource sender) {
        try {
            var next = Settings.read(dir,receiver);
            if (!settings.route().equals(next.route()) || !settings.network().compatible(next.network())) {
                sender.sendMessage(settings.msg("restart-required"));
                return;
            }
            settings = next;
            sender.sendMessage(next.msg("reloaded"));
        } catch (Exception ex) {
            log.warn("Configuration rejected ({})",error(ex));
            sender.sendMessage(settings.msg("reload-failed"));
        }
    }

    final Map<Player,String> selected=Collections.synchronizedMap(new IdentityHashMap<>());
    final Map<Player,Long> cooldowns=Collections.synchronizedMap(new IdentityHashMap<>());
    final Set<Player> busy=Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));
    final Set<Player> routed=Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));
    final List<Policy> policies=new CopyOnWriteArrayList<>();

    @Override public AutoCloseable registerPolicy(Policy policy) {
        policies.add(Objects.requireNonNull(policy));
        return ()->policies.remove(policy);
    }
    @Override public List<String> destinations(Player p) {
        if(!ready) return List.of();
        return settings.network().nodes().stream().filter(n->n.enabled() && !n.maintenance()
            && p.hasPermission(n.permission())).map(Network.Node::id).toList();
    }
    void event(Player p,String id,Stage stage,String reason) {
        proxy.getEventManager().fireAndForget(new Event(p,id,stage,reason));
    }
    void fail(Player p,String id,String reason) {
        if(p.isActive()) p.sendMessage(settings.msg(reason));
        event(p,id,Stage.FAILED,reason);
    }

    @Override public void transfer(Player p,String destination) {
        if(!ready || !p.isActive()) return;
        var cfg=settings;
        var n=cfg.network().lookup().get(destination.toLowerCase(Locale.ROOT));
        if(n==null) { fail(p,destination,"not-found"); return; }
        if(!p.hasPermission(n.permission())) { fail(p,n.id(),"no-permission"); return; }
        if(!n.enabled() || n.maintenance()) { fail(p,n.id(),receiver?"return-disabled":"maintenance"); return; }
        if(!accepted.contains(p) || p.getCurrentServer().isEmpty()) { fail(p,n.id(),"login-required"); return; }
        if(p.getProtocolVersion().lessThan(ProtocolVersion.MINECRAFT_1_20_5)) {
            fail(p,n.id(),"unsupported-client"); return;
        }
        long now=System.nanoTime();
        Long until=cooldowns.get(p);
        if((until!=null && until-now>0) || !busy.add(p)) { fail(p,n.id(),"cooldown"); return; }
        try {
            for(var policy:policies) if(!policy.allow(p,n.id())) {
                busy.remove(p);
                fail(p,n.id(),"blocked");
                return;
            }
            event(p,n.id(),Stage.REQUESTED,"");
            worker.execute(()->send(p,cfg,n));
        } catch(RuntimeException ex) {
            busy.remove(p);
            fail(p,n.id(),"unavailable");
        }
    }

    private void send(Player p,Settings cfg,Network.Node n) {
        try {
            if(!p.isActive() || !accepted.contains(p)) return;
            if(n.check()>0) {
                try(var socket=new java.net.Socket()) {
                    socket.connect(new InetSocketAddress(n.host(),n.port()),n.check());
                } catch(java.io.IOException ex) { fail(p,n.id(),"offline"); return; }
            }
            if(!receiver) {
                if(!auth.valid(p)) { fail(p,n.id(),"login-required"); return; }
                String premium=cfg.network().premiumOnly();
                if(!premium.isEmpty() && p.hasPermission(premium) && !p.isOnlineMode()) {
                    fail(p,n.id(),"premium-required"); return;
                }
                if(!p.getUniqueId().equals(cfg.network().identity(p.getUsername()))) {
                    fail(p,n.id(),"identity-mismatch"); return;
                }
            }
            if(cfg!=settings || !p.isActive() || !accepted.contains(p) || p.getCurrentServer().isEmpty()) {
                fail(p,n.id(),"unavailable"); return;
            }
            if(!p.hasPermission(n.permission())) { fail(p,n.id(),"no-permission"); return; }
            var endpoint=InetSocketAddress.createUnresolved(n.host(),n.port());
            if(!receiver) {
                String aud=n.id()+(n.backend().isEmpty()?"":"/"+n.backend());
                byte[] bytes=Tickets.sign(signing,issuer,aud,kid,p.getUsername(),p.getUniqueId(),Tickets.now());
                p.storeCookie(COOKIE,bytes);
            }
            cooldowns.put(p,System.nanoTime()+TimeUnit.SECONDS.toNanos(n.cooldown()));
            p.transferToHost(endpoint);
            event(p,n.id(),Stage.ISSUED,"");
        } catch(Exception ex) { fail(p,n.id(),"unavailable"); }
        finally {
            busy.remove(p);
            if(!p.isActive()) cooldowns.remove(p);
        }
    }

    @Subscribe(order=PostOrder.LAST)
    public void profile(com.velocitypowered.api.event.player.GameProfileRequestEvent e) {
        if(!receiver || !ready || e.getConnection().getHandshakeIntent()!=HandshakeIntent.TRANSFER) return;
        var profile=e.getGameProfile();
        var fixed=settings.network().identities().get(profile.getName());
        if(fixed!=null) e.setGameProfile(profile.withId(fixed));
    }

    @Subscribe(order=PostOrder.LAST)
    public void route(com.velocitypowered.api.event.player.ServerConnectedEvent e) {
        if(receiver || !ready) return;
        var player=e.getPlayer();
        if(!routed.add(player) || player.getHandshakeIntent()==HandshakeIntent.TRANSFER) return;
        var cfg=settings;
        var rules=cfg.network().rules();
        if(rules.isEmpty()) return;
        try {
            worker.execute(()->{
                boolean first=false;
                if(rules.stream().anyMatch(Network.Rule::first)) {
                    try {
                        var folder=Files.createDirectories(dir.resolve("first-joins"));
                        Files.createFile(folder.resolve(player.getUniqueId().toString()));
                        first=true;
                    } catch(FileAlreadyExistsException ignored) {
                    } catch(java.io.IOException ex) { log.warn("Cannot record first join"); return; }
                }
                for(var rule:rules) {
                    if(rule.first() && !first || !matches(player,rule)) continue;
                    proxy.getScheduler().buildTask(this,()->{
                        if(cfg==settings && player.isActive() && matches(player,rule)
                            && player.getCurrentServer().map(c->c.getServer().equals(e.getServer())).orElse(false))
                            transfer(player,rule.destination());
                    }).delay(rule.delay(),TimeUnit.SECONDS).schedule();
                    break;
                }
            });
        } catch(RejectedExecutionException ignored) { log.warn("Route queue full"); }
    }
    private boolean matches(Player p,Network.Rule r) {
        return (r.require().isEmpty() || p.hasPermission(r.require()))
            && (r.exclude().isEmpty() || !p.hasPermission(r.exclude()));
    }


    @Subscribe(order=PostOrder.FIRST) public EventTask login(LoginEvent e) {
        if (!receiver) return null;
        var p = e.getPlayer();
        boolean allowed = e.getResult().isAllowed();
        e.setResult(ResultedEvent.ComponentResult.denied(settings == null ? Component.empty() : settings.msg("denied")));
        if (!ready || !allowed || p.getHandshakeIntent()!=HandshakeIntent.TRANSFER
            || p.getProtocolVersion().lessThan(ProtocolVersion.MINECRAFT_1_20_5)) return null;
        var result = new CompletableFuture<Boolean>();
        pending.put(p,result);
        var done = result.completeOnTimeout(false,settings.number("inbound.cookie-timeout-seconds"),TimeUnit.SECONDS).thenAccept(ok -> {
            pending.remove(p,result);
            if (ok && p.isActive()) {
                accepted.add(p);
                e.setResult(ResultedEvent.ComponentResult.allowed());
                event(p,target,Stage.VERIFIED,"");
            } else {
                event(p,target,Stage.FAILED,"denied");
            }
        });
        try { p.requestCookie(COOKIE); } catch (RuntimeException ex) { result.complete(false); }
        return EventTask.resumeWhenComplete(done);
    }

    @Subscribe(order=PostOrder.FIRST) public void cookie(CookieReceiveEvent e) {
        if (!COOKIE.equals(e.getOriginalKey())) return;
        e.setResult(CookieReceiveEvent.ForwardResult.handled());
        var p = e.getPlayer();
        var result = pending.remove(p);
        if (result == null) return;
        var data = e.getOriginalData();
        if (data == null || data.length > 512) { result.complete(false); return; }
        try {
            var bytes = data.clone();
            worker.execute(() -> {
                try {
                    var net=settings.network();
                    String backend=Tickets.route(bytes,target,net);
                    String aud=backend.isEmpty()?target:target+"/"+backend;
                    boolean ok=!result.isDone() && p.isActive() && p.getUniqueId().equals(net.identity(p.getUsername()))
                        && Tickets.consume(db,trusted,issuer,aud,kid,p.getUsername(),p.getUniqueId(),bytes);
                    if(ok) selected.put(p,backend.isEmpty()?net.initial():backend);
                    if(!result.complete(ok) || !p.isActive()) selected.remove(p);
                } catch (Exception ex) { result.complete(false); }
            });
        } catch (RejectedExecutionException ex) { result.complete(false); }
    }

    @Subscribe public void initial(com.velocitypowered.api.event.player.PlayerChooseInitialServerEvent e) {
        if (receiver && accepted.contains(e.getPlayer())) e.setInitialServer(proxy.getServer(selected.getOrDefault(e.getPlayer(),settings.network().initial())).orElseThrow());
    }

    @Subscribe(order=PostOrder.LAST) public void guard(com.velocitypowered.api.event.player.ServerPreConnectEvent e) {
        if (receiver && !accepted.contains(e.getPlayer()))
            e.setResult(com.velocitypowered.api.event.player.ServerPreConnectEvent.ServerResult.denied());
    }

    @Subscribe public void leave(DisconnectEvent e) {
        var result = pending.remove(e.getPlayer());
        if (result != null) result.complete(false);
        accepted.remove(e.getPlayer());
        selected.remove(e.getPlayer());
        cooldowns.remove(e.getPlayer());
        busy.remove(e.getPlayer());
        routed.remove(e.getPlayer());
    }
    @Subscribe public void stop(ProxyShutdownEvent e) { worker.shutdownNow(); }
}
