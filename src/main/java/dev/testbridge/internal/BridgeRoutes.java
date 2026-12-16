package dev.testbridge.internal;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.GenericDirtMessageScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPreset;
import net.minecraft.world.level.storage.LevelStorageSource;

import java.io.File;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import dev.testbridge.api.ActionRequest;
import dev.testbridge.api.BridgeAction;
import dev.testbridge.api.TestBridge;

/**
 * The endpoints. One method per route, each of them short, because the interesting decisions live
 * elsewhere: {@link ClientThread} owns the threading and {@link dev.testbridge.api.TestBridge} owns
 * what a consuming mod can add.
 */
public final class BridgeRoutes
{
    private static final Pattern SAFE_FILE_NAME = Pattern.compile("[A-Za-z0-9._-]{1,96}");
    private static final Pattern SAFE_WORLD_NAME = Pattern.compile("[A-Za-z0-9 _-]{1,64}");
    /** Creating a world generates terrain on the client thread; it is not a ten-second job. */
    private static final long WORLD_TIMEOUT_MILLIS = 180_000L;

    private BridgeRoutes()
    {}

    /**
     * Built once: {@code /health} reports the endpoint list, and rebuilding the handlers on every
     * poll would be silly.
     */
    private static Map<String, HttpHandler> cachedRoutes;

    public static synchronized Map<String, HttpHandler> routes(String version)
    {
        if (cachedRoutes != null)
            return cachedRoutes;
        Map<String, HttpHandler> routes = new LinkedHashMap<>();
        routes.put("/health", exchange -> health(exchange, version));
        routes.put("/state", BridgeRoutes::state);
        routes.put("/sources", BridgeRoutes::sources);
        routes.put("/command", BridgeRoutes::command);
        routes.put("/screenshot", BridgeRoutes::screenshot);
        routes.put("/action", BridgeRoutes::action);
        routes.put("/input", BridgeInput::handle);
        routes.put("/wait", BridgeRoutes::awaitTicks);
        routes.put("/world", BridgeRoutes::world);
        routes.put("/leave", BridgeRoutes::leave);
        routes.put("/quit", BridgeRoutes::quit);
        cachedRoutes = java.util.Collections.unmodifiableMap(routes);
        return cachedRoutes;
    }

    /**
     * Deliberately touches nothing but static state, so it answers while the client is still
     * loading. A driving script polls this to know when to start.
     */
    private static void health(HttpExchange exchange, String version) throws IOException
    {
        BridgeServer.requireMethod(exchange, "GET");
        Minecraft minecraft = Minecraft.getInstance();
        HttpSupport.respond(exchange, 200, JsonWriter.document(state ->
        {
            state.put("ok", true);
            state.put("mod", TestBridge.MOD_ID);
            state.put("version", version);
            // Not just isRunning(): that is true from the moment Minecraft is constructed, long
            // before the game loop turns, so a script polling it would start driving a client that
            // is still loading mods. A tick having happened is the honest signal.
            state.put("clientReady", minecraft != null && minecraft.isRunning() && BridgeTicks.count() > 0L);
            state.put("tick", BridgeTicks.count());
            state.array("endpoints", endpoints -> routes(version).keySet().forEach(endpoints::add));
        }));
    }

    private static void state(HttpExchange exchange) throws IOException
    {
        BridgeServer.requireMethod(exchange, "GET");
        Map<String, String> parameters = HttpSupport.query(exchange);
        Set<String> wanted = BridgeServer.first(parameters, "sources")
            .map(value -> java.util.Arrays.stream(value.split(",")).map(name -> name.trim().toLowerCase(Locale.ROOT)).filter(name -> !name.isEmpty()).collect(Collectors.toSet())).orElse(null);
        boolean includeVanilla = !"false".equalsIgnoreCase(parameters.getOrDefault("vanilla", "true"));
        long tick = BridgeTicks.count();
        String body = ClientThread.call(() -> JsonWriter.document(state ->
        {
            state.put("ok", true);
            state.put("tick", tick);
            VanillaState.write(state, includeVanilla, wanted);
        }), BridgeSettings.timeoutMillis());
        HttpSupport.respond(exchange, 200, body);
    }

    private static void sources(HttpExchange exchange) throws IOException
    {
        BridgeServer.requireMethod(exchange, "GET");
        HttpSupport.respond(exchange, 200, JsonWriter.document(state ->
        {
            state.put("ok", true);
            state.array("stateSources", array -> TestBridge.stateSourceNames().forEach(array::add));
            state.array("actions", array -> TestBridge.actionNames().forEach(array::add));
        }));
    }

    /**
     * Runs a chat command.
     *
     * <p>
     * It goes through {@code player.connection.sendCommand(String)}. There is no command method on
     * {@code LocalPlayer} in 1.20.1 either, and typing into the chat screen from outside the game
     * does not work — both were measured before this project existed, which is half the reason it
     * exists.
     */
    private static void command(HttpExchange exchange) throws IOException
    {
        BridgeServer.requireMethod(exchange, "POST");
        Map<String, String> parameters = HttpSupport.query(exchange);
        String raw = BridgeServer.first(parameters, "command").orElseGet(() ->
        {
            try
            {
                return HttpSupport.body(exchange);
            }
            catch (IOException exception)
            {
                throw new BridgeException(400, "Could not read the request body: " + exception.getMessage());
            }
        });
        String command = raw == null ? "" : raw.trim();
        while (command.startsWith("/"))
            command = command.substring(1).trim();
        if (command.isEmpty())
            throw new BridgeException(400, "No command given; send ?command=... or put it in the body");

        String sent = command;
        long tick = ClientThread.call(() ->
        {
            Minecraft minecraft = Minecraft.getInstance();
            LocalPlayer player = minecraft.player;
            if (player == null)
                throw new BridgeException(409, "No player; load a world first (POST /world)");
            ClientPacketListener connection = player.connection;
            if (connection == null)
                throw new BridgeException(409, "The player has no server connection");
            connection.sendCommand(sent);
            return BridgeTicks.count();
        }, BridgeSettings.timeoutMillis());

        HttpSupport.respond(exchange, 200, JsonWriter.document(state ->
        {
            state.put("ok", true);
            state.put("command", sent);
            // The server answers asynchronously, so "sent" is all the bridge can honestly claim.
            // Check the effect with GET /state, which is the point of having state sources.
            state.put("tick", tick);
        }));
    }

    private static void screenshot(HttpExchange exchange) throws IOException
    {
        BridgeServer.requireMethod(exchange, "POST");
        Map<String, String> parameters = HttpSupport.query(exchange);
        String name = BridgeServer.first(parameters, "name").orElse("testbridge-" + System.currentTimeMillis() + ".png");
        if (!name.toLowerCase(Locale.ROOT).endsWith(".png"))
            name = name + ".png";
        if (!SAFE_FILE_NAME.matcher(name).matches())
            throw new BridgeException(400, "A screenshot name may only hold letters, digits, '.', '_' and '-': " + name);

        String fileName = name;
        CountDownLatch written = new CountDownLatch(1);
        AtomicReference<String> message = new AtomicReference<>();
        AtomicReference<int[]> size = new AtomicReference<>(new int[]{0, 0});

        File gameDirectory = ClientThread.call(() ->
        {
            Minecraft minecraft = Minecraft.getInstance();
            var target = minecraft.getMainRenderTarget();
            size.set(new int[]{target.width, target.height});
            Screenshot.grab(minecraft.gameDirectory, fileName, target, component ->
            {
                message.set(component.getString());
                written.countDown();
            });
            return minecraft.gameDirectory;
        }, BridgeSettings.timeoutMillis());

        // grab() hands the encode and the write to the IO pool, so the file is not there yet when
        // the client thread returns. Waiting for its callback is what makes the answer mean "the
        // PNG is on disk" rather than "a screenshot was requested".
        try
        {
            if (!written.await(BridgeSettings.timeoutMillis(), TimeUnit.MILLISECONDS))
                throw new BridgeException(504, "The screenshot was not written within " + BridgeSettings.timeoutMillis() + " ms");
        }
        catch (InterruptedException exception)
        {
            Thread.currentThread().interrupt();
            throw new BridgeException(503, "Interrupted while waiting for the screenshot");
        }

        // Canonical, because Minecraft's game directory is often a relative "." and a script
        // should get a path it can hand to any other tool unchanged.
        File file = canonical(new File(new File(gameDirectory, "screenshots"), fileName));
        if (!file.isFile() || file.length() == 0L)
            throw new BridgeException(500, "Minecraft reported: " + message.get());

        int[] dimensions = size.get();
        HttpSupport.respond(exchange, 200, JsonWriter.document(state ->
        {
            state.put("ok", true);
            state.put("file", file.getAbsolutePath());
            state.put("bytes", file.length());
            state.put("width", dimensions[0]);
            state.put("height", dimensions[1]);
            state.put("message", message.get());
        }));
    }

    private static void action(HttpExchange exchange) throws IOException
    {
        BridgeServer.requireMethod(exchange, "POST");
        Map<String, String> parameters = HttpSupport.query(exchange);
        String name = BridgeServer.first(parameters, "name").orElseThrow(() -> new BridgeException(400, "No action given; send ?name=..."));
        BridgeAction action = TestBridge.action(name);
        if (action == null)
            throw new BridgeException(404, "No action named " + name + "; GET /sources lists them");

        ActionRequest request = new ActionRequest(parameters, HttpSupport.body(exchange));
        String body = ClientThread.call(() -> JsonWriter.document(state ->
        {
            state.put("ok", true);
            state.put("action", name);
            state.object("result", result ->
            {
                try
                {
                    action.run(request, result);
                }
                catch (IllegalArgumentException failure)
                {
                    throw new BridgeException(400, String.valueOf(failure.getMessage()), failure);
                }
                catch (Exception failure)
                {
                    throw new BridgeException(500, failure.getClass().getSimpleName() + ": " + failure.getMessage(), failure);
                }
            });
        }), BridgeSettings.timeoutMillis());
        HttpSupport.respond(exchange, 200, body);
    }

    private static void awaitTicks(HttpExchange exchange) throws IOException
    {
        BridgeServer.requireMethod(exchange, "POST", "GET");
        Map<String, String> parameters = HttpSupport.query(exchange);
        ActionRequest request = new ActionRequest(parameters, "");
        long ticks = request.integer("ticks", 1);
        long timeout = request.integer("timeoutMillis", (int) Math.max(5_000L, ticks * 200L));
        long reached = BridgeTicks.await(ticks, timeout);
        HttpSupport.respond(exchange, 200, JsonWriter.document(state ->
        {
            state.put("ok", true);
            state.put("tick", reached);
        }));
    }

    /**
     * Creates or opens a single-player world, so a run can get from the title screen to something
     * worth looking at without anyone touching a menu.
     */
    private static void world(HttpExchange exchange) throws IOException
    {
        BridgeServer.requireMethod(exchange, "POST");
        ActionRequest request = new ActionRequest(HttpSupport.query(exchange), "");
        String name = request.string("name", "testbridge");
        if (!SAFE_WORLD_NAME.matcher(name).matches())
            throw new BridgeException(400, "A world name may only hold letters, digits, spaces, '_' and '-'");
        // Any registered preset works, modded ones included, which is why this takes a resource
        // location rather than a fixed list.
        ResourceLocation presetId = ResourceLocation.tryParse(request.string("preset", "minecraft:normal"));
        if (presetId == null)
            throw new BridgeException(400, "Not a resource location: " + request.string("preset", ""));
        ResourceKey<WorldPreset> preset = ResourceKey.create(Registries.WORLD_PRESET, presetId);
        GameType gameType = gameType(request.string("gamemode", "creative"));
        Difficulty difficulty = difficulty(request.string("difficulty", "normal"));
        // Cheats on by default: without them POST /command can only run the commands any player
        // may run, which is not enough to set up a test.
        boolean cheats = request.flag("cheats", true);
        boolean structures = request.flag("structures", true);
        boolean bonusChest = request.flag("bonusChest", false);
        boolean recreate = request.flag("recreate", false);
        long seed = (long) request.number("seed", 0);

        String outcome = ClientTickQueue.call(() ->
        {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.level != null)
                throw new BridgeException(409, "A world is already loaded; POST /leave first");
            LevelStorageSource source = minecraft.getLevelSource();
            boolean exists = source.levelExists(name);
            if (exists && recreate)
            {
                try (LevelStorageSource.LevelStorageAccess access = source.createAccess(name))
                {
                    access.deleteLevel();
                }
                catch (IOException exception)
                {
                    throw new BridgeException(500, "Could not delete the world " + name + ": " + exception);
                }
                exists = false;
            }
            if (exists)
            {
                // 1.21.1 has openWorld(name, onFail); 1.20.1 only has loadLevel(lastScreen, name),
                // where lastScreen is where the client lands if the world cannot be opened. The
                // current screen is the honest answer: on a driven run that is the title screen.
                minecraft.createWorldOpenFlows().loadLevel(minecraft.screen, name);
                return "opened";
            }
            LevelSettings settings = new LevelSettings(name, gameType, false, difficulty, cheats, new GameRules(), WorldDataConfiguration.DEFAULT);
            WorldOptions options = new WorldOptions(seed, structures, bonusChest);
            // No trailing screen argument on 1.20.1: createFreshLevel takes four parameters.
            minecraft.createWorldOpenFlows().createFreshLevel(name, settings, options, registries -> registries.registryOrThrow(Registries.WORLD_PRESET).getHolder(preset)
                .orElseThrow(() -> new BridgeException(400, "No world preset " + presetId)).value().createWorldDimensions());
            return "created";
        }, WORLD_TIMEOUT_MILLIS);

        HttpSupport.respond(exchange, 200, JsonWriter.document(state ->
        {
            state.put("ok", true);
            state.put("world", name);
            state.put("outcome", outcome);
            state.putString("preset", presetId);
            state.put("tick", BridgeTicks.count());
        }));
    }

    private static void leave(HttpExchange exchange) throws IOException
    {
        BridgeServer.requireMethod(exchange, "POST");
        ClientTickQueue.run(() ->
        {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.level == null)
                throw new BridgeException(409, "No world is loaded");
            minecraft.level.disconnect();
            // 1.20.1 has no Minecraft.disconnect(). clearLevel is what that method calls
            // underneath, and the dirt screen is the one the pause menu hands it, so the
            // integrated server has somewhere to render while it finishes saving.
            minecraft.clearLevel(new GenericDirtMessageScreen(Component.translatable("menu.savingLevel")));
            minecraft.setScreen(new TitleScreen());
        }, WORLD_TIMEOUT_MILLIS);
        HttpSupport.respond(exchange, 200, JsonWriter.document(state -> state.put("ok", true)));
    }

    /**
     * Ends the run. The answer is written before the client is told to stop, because afterwards
     * there is no process left to write it.
     */
    private static void quit(HttpExchange exchange) throws IOException
    {
        BridgeServer.requireMethod(exchange, "POST");
        ActionRequest request = new ActionRequest(HttpSupport.query(exchange), "");
        boolean save = request.flag("save", true);
        HttpSupport.respond(exchange, 200, JsonWriter.document(state ->
        {
            state.put("ok", true);
            state.put("quitting", true);
        }));
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft != null)
        {
            minecraft.submit(() ->
            {
                // Leaving the world first stops the integrated server, which is how the save
                // actually reaches disk; stop() alone just ends the loop.
                if (save && minecraft.level != null)
                {
                    minecraft.level.disconnect();
                    minecraft.clearLevel(new GenericDirtMessageScreen(Component.translatable("menu.savingLevel")));
                }
                minecraft.stop();
            });
        }
    }

    private static File canonical(File file)
    {
        try
        {
            return file.getCanonicalFile();
        }
        catch (IOException exception)
        {
            return file.getAbsoluteFile();
        }
    }

    private static GameType gameType(String value)
    {
        GameType type = GameType.byName(value.toLowerCase(Locale.ROOT), null);
        if (type == null)
            throw new BridgeException(400, "Not a game mode: " + value);
        return type;
    }

    private static Difficulty difficulty(String value)
    {
        Difficulty difficulty = Difficulty.byName(value.toLowerCase(Locale.ROOT));
        if (difficulty == null)
            throw new BridgeException(400, "Not a difficulty: " + value);
        return difficulty;
    }
}
