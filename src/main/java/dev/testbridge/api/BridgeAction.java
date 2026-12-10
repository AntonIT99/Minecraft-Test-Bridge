package dev.testbridge.api;

/**
 * Something a consuming mod lets a driving script do, reachable as
 * {@code POST /action?name=<name>}.
 *
 * <p>
 * Register one with {@link TestBridge#registerAction(String, BridgeAction)}. Actions exist for the
 * things a chat command cannot express: filling a tank to an exact value, forcing a renderer to
 * recompute, dropping a cached state. If a {@code /}-command can do it, prefer the command — the
 * bridge already runs those.
 *
 * <p>
 * <strong>Called on the client thread</strong>, like {@link StateSource}. An exception leaving the
 * body becomes an HTTP 400 (for {@link IllegalArgumentException}) or 500, with the message in the
 * response, so a failed action is visible to the script rather than only in the log.
 */
@FunctionalInterface
public interface BridgeAction
{
    /**
     * Performs the action and writes whatever the caller should see into {@code result}, which
     * becomes the {@code result} object of the response. Writing nothing is fine.
     */
    void run(ActionRequest request, StateBuilder result) throws Exception;
}
