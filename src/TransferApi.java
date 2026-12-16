package star;

import com.velocitypowered.api.proxy.Player;
import java.util.List;

/** Obtain from Velocity's plugin container. Requests always pass the command's checks. */
public interface TransferApi {
    List<String> destinations(Player player);
    void transfer(Player player, String destination);

    /** Returning false cancels the request. Implementations must not block. */
    interface Policy { boolean allow(Player player, String destination); }
    AutoCloseable registerPolicy(Policy policy);

    enum Stage { REQUESTED, ISSUED, VERIFIED, FAILED }
    /** ISSUED means submitted to Velocity, not confirmation of arrival. */
    record Event(Player player, String destination, Stage stage, String reason) {}
}
