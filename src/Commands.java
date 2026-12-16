package star;

import com.velocitypowered.api.command.*;
import com.velocitypowered.api.proxy.Player;
import net.kyori.adventure.text.Component;
import java.util.*;

final class Commands implements SimpleCommand {
    final Transfer plugin;
    Commands(Transfer plugin) { this.plugin=plugin; }
    boolean admin(CommandSource sender,String action) {
        return sender.hasPermission(plugin.settings.permissions().getOrDefault(action,
            "starluminetransfer.admin."+action));
    }
    boolean visible(CommandSource source,Network.Node n) {
        return n.enabled() && !n.maintenance() && source.hasPermission(n.permission());
    }

    public void execute(Invocation invocation) {
        var sender=invocation.source();
        String[] args=invocation.arguments();
        String action=args.length==0?"help":args[0].toLowerCase(Locale.ROOT);
        var cfg=plugin.settings;
        var net=cfg.network();
        if(Set.of("reload","status","debug","send","sendall").contains(action) && !admin(sender,action)) {
            sender.sendMessage(cfg.msg("no-permission"));
            return;
        }
        switch(action) {
            case "reload" -> plugin.reload(sender);
            case "debug" -> sender.sendMessage(cfg.msg("debug").append(Component.text(
                net.nodes().size()+" / "+plugin.pending.size()+" / "+plugin.worker.getQueue().size())));
            case "status","help" -> sender.sendMessage(cfg.msg(action));
            case "info","list" -> {
                boolean info=action.equals("info");
                Component result=cfg.msg("list");
                boolean any=false;
                for(var n:net.nodes()) {
                    if(!visible(sender,n)) continue;
                    if(info && (args.length!=2 || net.lookup().get(args[1].toLowerCase(Locale.ROOT))!=n)) continue;
                    result=result.append(Component.newline()).append(n.display()).append(Component.text("  /stransfer "+n.id()));
                    any=true;
                }
                sender.sendMessage(any?result:cfg.msg("not-found"));
            }
            case "send","sendall" -> {
                boolean all=action.equals("sendall");
                if(args.length!=(all?2:3)) { sender.sendMessage(cfg.msg("help")); return; }
                var n=net.lookup().get(args[args.length-1].toLowerCase(Locale.ROOT));
                if(n==null || !n.enabled() || n.maintenance()) { sender.sendMessage(cfg.msg("not-found")); return; }
                Collection<Player> players=all?plugin.proxy.getAllPlayers():plugin.proxy.getPlayer(args[1]).stream().toList();
                if(players.isEmpty()) { sender.sendMessage(cfg.msg("not-found")); return; }
                // Spread batches so a full server does not overflow the bounded signing queue.
                int index=0;
                for(Player player:players) {
                    int batch=index++/8;
                    if(batch==0) plugin.transfer(player,n.id());
                    else plugin.proxy.getScheduler().buildTask(plugin,()->{
                        if(plugin.settings==cfg && player.isActive() && admin(sender,action)) plugin.transfer(player,n.id());
                    }).delay(batch*500L,java.util.concurrent.TimeUnit.MILLISECONDS).schedule();
                }
                sender.sendMessage(cfg.msg("queued"));
            }
            default -> {
                if(!(sender instanceof Player p)) sender.sendMessage(cfg.msg("player-only"));
                else if(args.length!=1) sender.sendMessage(cfg.msg("help"));
                else plugin.transfer(p,action);
            }
        }
    }

    public List<String> suggest(Invocation inv) {
        var sender=inv.source();
        var args=inv.arguments();
        var words=new TreeSet<String>();
        if(args.length<=1) {
            words.addAll(List.of("list","info","help"));
            for(String action:List.of("status","reload","debug","send","sendall"))
                if(admin(sender,action)) words.add(action);
        }
        if(args.length<=1 || (args.length==2 && args[0].equals("info")) ||
            (args.length==3 && args[0].equals("send") && admin(sender,"send")) ||
            (args.length==2 && args[0].equals("sendall") && admin(sender,"sendall"))) {
            plugin.settings.network().lookup().forEach((alias,n)->{if(visible(sender,n)) words.add(alias);});
        } else if(args.length==2 && args[0].equals("send") && admin(sender,"send")) {
            plugin.proxy.getAllPlayers().forEach(p->words.add(p.getUsername()));
        }
        String prefix=args.length==0?"":args[args.length-1].toLowerCase(Locale.ROOT);
        return words.stream().filter(word->word.toLowerCase(Locale.ROOT).startsWith(prefix)).toList();
    }
}
