package star;

import com.velocitypowered.api.event.*;
import com.velocitypowered.api.proxy.Player;
import net.elytrium.limboauth.LimboAuth;
import net.elytrium.limboauth.event.*;

public final class Auth {
    final Transfer transfer;
    final LimboAuth plugin;
    Auth(Transfer t) {
        transfer = t;
        plugin = (LimboAuth)t.proxy.getPluginManager().getPlugin("limboauth").orElseThrow().getInstance().orElseThrow();
    }
    boolean valid(Player p) {
        if (!p.isOnlineMode()) return !plugin.needAuth(p);
        // Require a verified Velocity session AND a premium account in LimboAuth.
        var account = plugin.isPremiumInternal(p.getUsername().toLowerCase(java.util.Locale.ROOT));
        return account.getState() == LimboAuth.PremiumState.PREMIUM;
    }

    @Subscribe(order=PostOrder.LAST)
    public void premiumConnected(com.velocitypowered.api.event.player.ServerConnectedEvent e) {
        Player p = e.getPlayer();
        // An online session that completed the login pipeline may request validation.
        // The database check runs on the signing worker, never the network thread.
        if (p.isOnlineMode() && p.isActive()) transfer.accepted.add(p);
    }
    @Subscribe(order=PostOrder.LAST) public void login(PostAuthorizationEvent e) { mark(e); }
    @Subscribe(order=PostOrder.LAST) public void register(PostRegisterEvent e) { mark(e); }
    // LimboAuth skips password events when its session cache accepts this connection.
    @Subscribe(order=PostOrder.LAST)
    public void cachedLogin(net.elytrium.limboapi.api.event.LoginLimboRegisterEvent e) {
        Player p = e.getPlayer();
        if (!p.isOnlineMode() && p.isActive() && valid(p)) transfer.accepted.add(p);
    }
    void mark(PostEvent e) {
        var p = e.getPlayer().getProxyPlayer();
        if (p.isActive() && e.getResult() == TaskEvent.Result.NORMAL) transfer.accepted.add(p);
    }
}
