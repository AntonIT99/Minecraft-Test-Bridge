package dev.testbridge.api;

import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.regex.Pattern;

/**
 * The bridge's public surface: how a mod contributes its own state, actions, tools and
 * vehicles.
 *
 * <h2>How to use it</h2>
 *
 * <pre>{@code
 * // Client-side setup of the consuming mod, behind a presence check:
 * if (ModList.get().isLoaded("testbridge"))
 * TestBridgeHooks.register(); // a class of your own, see below
 *
 * // TestBridgeHooks, the only class that mentions the bridge:
 * static void register()
 * {
 * TestBridge.registerStateSource("subnautica", state ->
 * {
 * LocalPlayer player = Minecraft.getInstance().player;
 * state.put("oxygen", player == null ? -1 : OxygenState.of(player).breath());
 * state.object("fog", fog ->
 * {
 * fog.put("start", WaterFog.lastAppliedStart());
 * fog.put("end", WaterFog.lastAppliedEnd());
 * });
 * });
 * }
 * }</pre>
 *
 * <h2>Rules that matter</h2>
 *
 * <ul>
 * <li>Registration always succeeds, whether or not the HTTP server is running. Register
 * unconditionally in client setup; a run that did not ask for the bridge simply never reads it.
 * There is no need to consult {@link #isRunning()} first.</li>
 * <li>The bridge jar belongs on the <em>compile</em> classpath only, and at runtime in one
 * development run. Keep every mention of this class inside one small class of your own and enter it
 * behind {@code ModList.get().isLoaded("testbridge")}, so a run without the bridge cannot raise
 * {@code NoClassDefFoundError}.</li>
 * <li>{@link StateSource} and {@link BridgeAction} bodies run on the client thread, those of a
 * {@link BridgeTool} on the thread it names, and a {@link VehicleProvider} on the server thread.</li>
 * <li>PromptBridge, the edition for real games, has the same classes under the mod id
 * {@code promptbridge}. Check for both ids, and register tools and vehicles in common setup, because
 * it also runs on dedicated servers. State sources and actions belong in client setup.</li>
 * <li>Names are lower case, from {@code a-z 0-9 . _ -}, at most 64 characters. Use your mod id as
 * the name of your main source, so two consuming mods in one run cannot collide.</li>
 * </ul>
 */
public final class TestBridge
{
    /**
     * The bridge's own mod id, for the presence check in a consuming mod.
     */
    public static final String MOD_ID = "testbridge";

    private static final Pattern VALID_NAME = Pattern.compile("[a-z0-9][a-z0-9._-]{0,63}");

    private static final Map<String, StateSource> STATE_SOURCES = new ConcurrentSkipListMap<>();
    private static final Map<String, BridgeAction> ACTIONS = new ConcurrentSkipListMap<>();
    private static final Map<String, BridgeTool> TOOLS = new ConcurrentSkipListMap<>();
    private static final Map<String, VehicleProvider> VEHICLES = new ConcurrentSkipListMap<>();

    private static volatile boolean running;

    private TestBridge()
    {}

    /**
     * Whether the HTTP server is listening. Only useful for logging: registration does not depend
     * on it, and a consuming mod should not branch on it.
     */
    public static boolean isRunning()
    {
        return running;
    }

    /**
     * Adds a state source. It shows up as {@code sources.<name>} in {@code GET /state}.
     *
     * @throws IllegalArgumentException
     *             when the name is malformed or already taken
     */
    public static void registerStateSource(String name, StateSource source)
    {
        String key = validate(name);
        if (source == null)
            throw new IllegalArgumentException("State source must not be null: " + key);
        if (STATE_SOURCES.putIfAbsent(key, source) != null)
            throw new IllegalArgumentException("A state source named " + key + " is already registered");
    }

    /**
     * @return whether a source of that name was present
     */
    public static boolean removeStateSource(String name)
    {
        return STATE_SOURCES.remove(normalise(name)) != null;
    }

    /**
     * Adds an action, callable as {@code POST /action?name=<name>}.
     *
     * @throws IllegalArgumentException
     *             when the name is malformed or already taken
     */
    public static void registerAction(String name, BridgeAction action)
    {
        String key = validate(name);
        if (action == null)
            throw new IllegalArgumentException("Action must not be null: " + key);
        if (ACTIONS.putIfAbsent(key, action) != null)
            throw new IllegalArgumentException("An action named " + key + " is already registered");
    }

    /**
     * @return whether an action of that name was present
     */
    public static boolean removeAction(String name)
    {
        return ACTIONS.remove(normalise(name)) != null;
    }

    /**
     * Adds a tool for AI agents. The bridge's own tools win over one of the same name, so start yours
     * with your mod id.
     *
     * @throws IllegalArgumentException
     *             when the name is already taken
     */
    public static void registerTool(BridgeTool tool)
    {
        if (tool == null)
            throw new IllegalArgumentException("Tool must not be null");
        if (TOOLS.putIfAbsent(tool.name(), tool) != null)
            throw new IllegalArgumentException("A tool named " + tool.name() + " is already registered");
    }

    /**
     * @return whether a tool of that name was present
     */
    public static boolean removeTool(String name)
    {
        return TOOLS.remove(normalise(name)) != null;
    }

    /**
     * Lets squads and scenes use your vehicles.
     *
     * @param name
     *            your mod id
     * @throws IllegalArgumentException
     *             when the name is malformed or already taken
     */
    public static void registerVehicles(String name, VehicleProvider provider)
    {
        String key = validate(name);
        if (provider == null)
            throw new IllegalArgumentException("Vehicle provider must not be null: " + key);
        if (VEHICLES.putIfAbsent(key, provider) != null)
            throw new IllegalArgumentException("Vehicles of " + key + " are already registered");
    }

    /**
     * @return whether vehicles of that name were present
     */
    public static boolean removeVehicles(String name)
    {
        return VEHICLES.remove(normalise(name)) != null;
    }

    public static Set<String> stateSourceNames()
    {
        return Collections.unmodifiableSet(STATE_SOURCES.keySet());
    }

    public static Set<String> actionNames()
    {
        return Collections.unmodifiableSet(ACTIONS.keySet());
    }

    // The lookups below, and the running flag, are how the bridge's own HTTP layer reaches the
    // registry. They are public because Java has no narrower way to say "same jar", not because a
    // consuming mod has any reason to call them.

    /**
     * For the bridge's own use.
     */
    public static Map<String, StateSource> stateSources()
    {
        return Collections.unmodifiableMap(new TreeMap<>(STATE_SOURCES));
    }

    /**
     * For the bridge's own use.
     */
    public static BridgeAction action(String name)
    {
        return ACTIONS.get(normalise(name));
    }

    /**
     * For the bridge's own use.
     */
    public static Map<String, BridgeTool> tools()
    {
        return Collections.unmodifiableMap(TOOLS);
    }

    /**
     * For the bridge's own use.
     */
    public static Map<String, VehicleProvider> vehicles()
    {
        return Collections.unmodifiableMap(VEHICLES);
    }

    /**
     * For the bridge's own use.
     */
    public static void setRunning(boolean value)
    {
        running = value;
    }

    private static String validate(String name)
    {
        String key = normalise(name);
        if (!VALID_NAME.matcher(key).matches())
            throw new IllegalArgumentException("Name must be 1-64 characters of a-z, 0-9, '.', '_' or '-', starting with a letter or digit: " + name);
        return key;
    }

    private static String normalise(String name)
    {
        return name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
    }
}
