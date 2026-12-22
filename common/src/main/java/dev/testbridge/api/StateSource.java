package dev.testbridge.api;

/**
 * A named contributor to the bridge's state response.
 *
 * <p>
 * Register one with {@link TestBridge#registerStateSource(String, StateSource)}; it then appears
 * under {@code sources.<name>} in the answer to {@code GET /state}.
 *
 * <p>
 * <strong>Called on the client thread.</strong> The bridge hands the call to
 * {@code Minecraft.getInstance().submit(...)} and waits for it, so reading {@code Minecraft},
 * the level and the player directly is safe and no synchronisation of your own is needed. For the
 * same reason the body must be quick and must never block: it runs between two frames.
 *
 * <p>
 * Report what the game actually did, not what it was asked to do. A renderer that remembers the
 * fog density it last applied turns "the water looks wrong" into a number a test can compare.
 */
@FunctionalInterface
public interface StateSource
{
    /**
     * Writes this source's values into {@code state}. An exception thrown here is caught and
     * reported as {@code sources.<name>.error}; the rest of the response still arrives.
     */
    void writeState(StateBuilder state);
}
