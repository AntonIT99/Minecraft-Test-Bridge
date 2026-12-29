package dev.testbridge.internal;

import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.NativeImage;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;

import java.io.File;
import java.io.IOException;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

import dev.testbridge.api.ActionRequest;
import dev.testbridge.api.BridgeTool;
import dev.testbridge.api.StateBuilder;
import dev.testbridge.api.ToolRequest;

/**
 * The tools that play the game and work its screens like a person. They belong to the development
 * edition alone: in a real game that is the player's own business.
 */
final class DrivingTools
{
    static final String INSTRUCTIONS = " This is a development client to test in. ui_state reads the open screen and numbers what it saw; "
        + "ui_click, ui_hover, ui_scroll and ui_close take that number and answer with the new state, so there is no need to read again in between. "
        + "Release every held key and mouse button. run_commands acts as the server: write execute as @p at @s run ... where a command needs the player. "
        + "After placing or summoning something, wait_ticks before looking at it.";

    private static final int MAX_KEY_PRESSES = 500;
    private static final int MAX_WAIT_TICKS = 1200;
    private static final int DEFAULT_PICTURE_WIDTH = 800;
    private static final long SCREEN_TIMEOUT_MILLIS = 10_000L;
    private static final long PLAYER_TIMEOUT_MILLIS = 60_000L;
    private static final long POLL_MILLIS = 50L;
    /** Lets the answer leave before the client that sends it is gone. */
    private static final long QUIT_DELAY_MILLIS = 300L;
    private static final double INTERACTION_REACH = 16D;
    private static final String NO_SCREEN = "none";

    private final Supplier<MinecraftServer> server;
    private final long timeoutMillis;
    /** Made on the client thread, with the first use. */
    private ClientUi ui;

    DrivingTools(Supplier<MinecraftServer> server, long timeoutMillis)
    {
        this.server = server;
        this.timeoutMillis = timeoutMillis;
    }

    List<McpTool> tools()
    {
        String snapshot = "The snapshot number of the state this is based on.";
        String waitFor = "Wait up to 10 seconds until this screen is open, by its name in ui_state, or \"none\" for no screen. Fails if it does not open.";
        return List.of(
            tool(BridgeTool.onClient("ui_state", "Reads the open screen: its name, title, size and widgets with their ids, labels, positions and values. Coordinates are GUI units.").readOnly(),
                request -> screenState()),
            tool(BridgeTool.onClient("ui_click", """
                Clicks a widget, or a position for what is no widget of its own, such as slots and list rows. With to_x and to_y it drags there. \
                handled says whether the screen took the click; judge by the state that comes back.""").integer("snapshot", snapshot, 0, Integer.MAX_VALUE).required()
                .text("widget", "The widget's id. Or give x and y.").number("x", "In GUI units.", 0, 10_000).number("y", "In GUI units.", 0, 10_000)
                .number("to_x", "Where to let go, for a drag.", 0, 10_000).number("to_y", "Where to let go, for a drag.", 0, 10_000).choice("button", "Default: left.", "left", "right", "middle")
                .flag("shift", "Hold Shift meanwhile. Windows only.").text("wait_for", waitFor), this::click),
            tool(BridgeTool.onClient("ui_hover", "Rests the pointer at a position, or focuses a widget like the Tab key, so that the next ui_capture shows the tooltip. A position needs Windows.")
                .integer("snapshot", snapshot, 0, Integer.MAX_VALUE).required().text("widget", "The widget's id. Or give x and y.").number("x", "In GUI units.", 0, 10_000)
                .number("y", "In GUI units.", 0, 10_000), this::hover),
            tool(
                BridgeTool.onClient("ui_scroll", "Turns the mouse wheel over a position of the open screen.").integer("snapshot", snapshot, 0, Integer.MAX_VALUE).required()
                    .number("x", "In GUI units.", 0, 10_000).required().number("y", "In GUI units.", 0, 10_000).required().number("notches", "Up is positive, down negative.", -100, 100).required(),
                request -> input(screen -> screen.scroll(request.integer("snapshot"), position(request, "x", "y"), request.number("notches")))),
            tool(BridgeTool.onClient("ui_type", "Types into the focused text field; ui_click focuses one. handled is false if the screen did not take every character.").text("text", "").required()
                .flag("replace", "Empty the field first."), request -> input(screen ->
                {
                    String text = request.string("text");
                    return screen.type(text, request.flag("replace", false)) == text.length();
                })),
            tool(BridgeTool.onClient("ui_close", "Closes the open screen as its Escape key does, so that it can save.").integer("snapshot", snapshot, 0, Integer.MAX_VALUE).required().text("wait_for",
                waitFor), request ->
                {
                    String state = input(screen ->
                    {
                        screen.close(request.integer("snapshot"));
                        return null;
                    });
                    return awaitScreen(request, state);
                }),
            tool(BridgeTool.onClient("ui_capture", """
                Saves the current frame at full size in the game's screenshots folder, and shows it. distinct_colors is counted in a sample: \
                one or two mean an empty picture. For the world without the HUD, use take_picture.""").text("name", "File name of letters, digits, '.', '_' and '-'. Default: one with the time.")
                .flag("shift", "Draw the open screen as with Shift held, for longer tooltips. Windows only.")
                .integer("width", "Width of the picture shown here, not of the file. Default: " + DEFAULT_PICTURE_WIDTH + ".", 160, 1920), this::capture),
            tool(BridgeTool.onClient("press_key", "Presses and releases a key, for the open screen or in the game. Answers with the state of the screen.")
                .text("key", "Such as e, 1, escape, enter, backspace, tab, space, f5, left.shift.").required().integer("times", "Default: 1.", 1, MAX_KEY_PRESSES), request ->
                {
                    input(screen ->
                    {
                        for (long press = request.integer("times", 1); press > 0; press--)
                            ClientInput.pressKey(request.string("key"));
                        return null;
                    });
                    // Outside a screen the game only notes the key, and acts on it in its next tick.
                    BridgeTicks.await(2, timeoutMillis);
                    return screenState();
                }),
            tool(BridgeTool.onClient("hold_key", "Holds or releases a key binding while playing. Opening a screen releases it.")
                .text("binding", "Such as key.forward, key.jump, key.sneak or key.attack.").required().flag("down", "true holds it, false releases it.").required(), request -> onClient(state ->
                {
                    ClientInput.holdKey(request.string("binding"), request.flag("down", false));
                    state.put("binding", request.string("binding"));
                    state.put("down", request.flag("down", false));
                })),
            tool(BridgeTool.onClient("mouse_button", "Holds or releases a mouse button while playing, for what needs it held, such as aiming and automatic fire. Windows only.")
                .choice("button", "", "left", "right").required().flag("down", "true holds it, false releases it.").required(), request -> onClient(state ->
                {
                    ClientInput.mouseButton(request.string("button").equals("left"), request.flag("down", false));
                    state.put("button", request.string("button"));
                    state.put("down", request.flag("down", false));
                })),
            tool(BridgeTool.onClient("turn_view", "Turns the player's view by degrees, the way the mouse does.").number("yaw", "To the right.", -360, 360).number("pitch", "Down.", -180, 180),
                request -> onClient(state ->
                {
                    LocalPlayer player = ClientInput.turn(request.number("yaw", 0), request.number("pitch", 0));
                    state.put("yaw", player.getYRot());
                    state.put("pitch", player.getXRot());
                })),
            tool(BridgeTool.onServer("interact_entity", "Has the player use the nearest entity of a kind within 16 blocks, with whatever the main hand holds, wherever the crosshair is.")
                .text("entity", "Its type, such as minecraft:villager.").required().text("tag", "Only one with this scoreboard tag.").flag("sneak", "Sneak meanwhile."), this::interact),
            tool(BridgeTool.onClient("wait_ticks", "Lets the game run on. 20 ticks are a second.").integer("ticks", "", 1, MAX_WAIT_TICKS).required(), request ->
            {
                int ticks = request.integer("ticks");
                long reached = BridgeTicks.await(ticks, Math.max(5_000L, ticks * 200L));
                return JsonWriter.document(state -> state.put("tick", reached));
            }),
            tool(BridgeTool.onClient("open_world", """
                Opens a single-player world, or creates it with cheats if there is none of that name. Leave the current one first. \
                Waits until the player is in, or a screen asks something.""").text("name", "Default: testbridge.").text("preset", "World preset. Default: minecraft:flat.")
                .choice("gamemode", "Default: creative.", "creative", "survival", "adventure", "spectator").choice("difficulty", "Default: peaceful.", "peaceful", "easy", "normal", "hard")
                .integer("seed", "Default: 0.", Integer.MIN_VALUE, Integer.MAX_VALUE).flag("recreate", "Delete an existing world of that name first."), this::openWorld),
            tool(BridgeTool.onClient("leave_world", "Saves and leaves the world, to the title screen or out of the game.").flag("quit", "End the client as well."), this::leave));
    }

    private static McpTool tool(BridgeTool.Builder builder, Function<ToolRequest, Object> handler)
    {
        // The declaration a mod's tool has as well; only the answer is made differently, because some
        // of these wait, which must not happen on the thread of the game.
        BridgeTool declared = builder.run((request, result) ->
        {
        });
        return new McpTool(declared.name(), ModTools.title(declared.name()), declared.description(), ModTools.schema(declared).toString(), declared.isReadOnly(),
            (JsonObject arguments) -> handler.apply(ModTools.request(declared, arguments)));
    }

    // -- the screen -------------------------------------------------------------------------------

    /**
     * Does something with the screen, then says how it looks.
     *
     * @param work
     *            answers whether the screen took the input, or {@code null} where that says nothing
     */
    private String input(Function<ClientUi, Boolean> work)
    {
        // Where vanilla handles input too. A button that opens a world would hang in a submitted task;
        // ClientTickQueue says why. For the same button the time has to do for loading a world.
        return ClientTickQueue.call(() -> describe(work), BridgeRoutes.WORLD_TIMEOUT_MILLIS);
    }

    private String screenState()
    {
        return ClientThread.call(() -> describe(screen -> null), timeoutMillis);
    }

    private String describe(Function<ClientUi, Boolean> work)
    {
        return JsonWriter.document(state ->
        {
            Boolean handled = work.apply(ui());
            if (handled != null)
                state.put("handled", handled);
            ui().write(state);
        });
    }

    private String onClient(Consumer<StateBuilder> work)
    {
        return ClientThread.call(() -> JsonWriter.document(work), timeoutMillis);
    }

    private ClientUi ui()
    {
        if (ui == null)
            ui = new ClientUi();
        return ui;
    }

    private String click(ToolRequest request)
    {
        boolean drag = request.has("to_x") || request.has("to_y");
        double[] to = drag ? position(request, "to_x", "to_y") : null;
        int button = switch (request.string("button", "left"))
        {
            case "right" -> 1;
            case "middle" -> 2;
            default -> 0;
        };
        String state = input(screen ->
        {
            int snapshot = request.integer("snapshot");
            double[] from = request.has("widget") ? screen.middleOf(snapshot, request.string("widget")) : position(request, "x", "y");
            return screen.click(snapshot, from, to, button, request.flag("shift", false));
        });
        return awaitScreen(request, state);
    }

    private String hover(ToolRequest request)
    {
        return input(screen ->
        {
            int snapshot = request.integer("snapshot");
            if (request.has("widget"))
                screen.focus(snapshot, request.string("widget"));
            else
                screen.hover(snapshot, position(request, "x", "y"));
            return null;
        });
    }

    private static double[] position(ToolRequest request, String x, String y)
    {
        return new double[]{request.number(x), request.number(y)};
    }

    /** @return the state once the screen named by {@code wait_for} is open, or the given one if none is named */
    private String awaitScreen(ToolRequest request, String state)
    {
        if (!request.has("wait_for"))
            return state;
        String wanted = request.string("wait_for");
        if (!await(SCREEN_TIMEOUT_MILLIS, () -> ClientThread.call(() -> wanted.equals(currentScreen()), timeoutMillis)))
            throw new BridgeException(504, "The input was made, but " + wanted + " did not open; the client shows " + ClientThread.call(DrivingTools::currentScreen, timeoutMillis));
        return screenState();
    }

    private static String currentScreen()
    {
        String name = ClientUi.screenName(Minecraft.getInstance().screen);
        return name == null ? NO_SCREEN : name;
    }

    private static boolean await(long timeout, BooleanSupplier condition)
    {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout);
        while (!condition.getAsBoolean())
        {
            if (System.nanoTime() > deadline)
                return false;
            try
            {
                Thread.sleep(POLL_MILLIS);
            }
            catch (InterruptedException exception)
            {
                Thread.currentThread().interrupt();
                throw new BridgeException(503, "Interrupted while waiting");
            }
        }
        return true;
    }

    private McpTool.Picture capture(ToolRequest request)
    {
        String name = BridgeRoutes.pictureName(request.string("name", ""));
        File file = new File(new File(ClientThread.call(() -> Minecraft.getInstance().gameDirectory, timeoutMillis), "screenshots"), name);
        NativeImage image = ClientThread.call(() -> ui().capture(request.flag("shift", false)), timeoutMillis);
        try
        {
            file.getParentFile().mkdirs();
            image.writeToFile(file);
        }
        catch (IOException failure)
        {
            image.close();
            throw new BridgeException(500, "Could not write " + file + ": " + failure.getMessage(), failure);
        }
        String text = JsonWriter.document(state ->
        {
            state.put("file", BridgeRoutes.canonical(file).getAbsolutePath());
            state.put("width", image.getWidth());
            state.put("height", image.getHeight());
            state.put("distinct_colors", distinctColors(image));
        });
        return Photographer.picture(image, request.integer("width", DEFAULT_PICTURE_WIDTH), text);
    }

    private static int distinctColors(NativeImage image)
    {
        Set<Integer> colors = new HashSet<>();
        for (int y = 0; y < image.getHeight(); y += Math.max(1, image.getHeight() / 24))
            for (int x = 0; x < image.getWidth(); x += Math.max(1, image.getWidth() / 32))
                colors.add(image.getPixelRGBA(x, y));
        return colors.size();
    }

    // -- the world --------------------------------------------------------------------------------

    /** On the server, because a click can miss a large hitbox that this is meant to reach. */
    private String interact(ToolRequest request)
    {
        MinecraftServer running = server.get();
        if (running == null)
            throw new BridgeException(409, "Open a single-player world first");
        String type = request.string("entity");
        String tag = request.string("tag", null);
        return GameThread.call(running, "server", () -> JsonWriter.document(state ->
        {
            ServerPlayer player = running.getPlayerList().getPlayer(Minecraft.getInstance().getUser().getProfileId());
            if (player == null)
                throw new BridgeException(409, "The player is not in the world yet");
            Entity target = player.level()
                .getEntities(player, player.getBoundingBox().inflate(INTERACTION_REACH),
                    entity -> EntityType.getKey(entity.getType()).toString().equals(type) && (tag == null || entity.getTags().contains(tag)))
                .stream().min(Comparator.comparingDouble(player::distanceToSqr)).orElseThrow(() -> new BridgeException(409, "No " + type + " within 16 blocks of the player"));
            boolean sneaking = player.isShiftKeyDown();
            player.setShiftKeyDown(request.flag("sneak", false));
            try
            {
                // As a click arrives from the network, so that mods get their event and the held item its turn.
                state.put("handled", player.interactOn(target, InteractionHand.MAIN_HAND).consumesAction());
            }
            finally
            {
                player.setShiftKeyDown(sneaking);
            }
            state.putString("uuid", target.getUUID());
        }), timeoutMillis);
    }

    private String openWorld(ToolRequest request)
    {
        Map<String, String> parameters = new LinkedHashMap<>();
        parameters.put("preset", request.string("preset", "minecraft:flat"));
        parameters.put("difficulty", request.string("difficulty", "peaceful"));
        parameters.put("seed", String.valueOf(request.integer("seed", 0)));
        parameters.put("recreate", String.valueOf(request.flag("recreate", false)));
        for (String name : List.of("name", "gamemode"))
            if (request.has(name))
                parameters.put(name, request.string(name));
        // Loading a world under the loading screen of the start locks 1.21.1 up for good.
        if (!await(PLAYER_TIMEOUT_MILLIS, () -> ClientThread.call(() -> Minecraft.getInstance().getOverlay() == null, timeoutMillis)))
            throw new BridgeException(504, "The client is still loading; try again later");
        BridgeRoutes.openWorld(new ActionRequest(parameters, ""));
        // The player joins a moment after the world is up, and a mod may ask something first.
        await(PLAYER_TIMEOUT_MILLIS, () -> ClientThread.call(() ->
        {
            Minecraft minecraft = Minecraft.getInstance();
            return minecraft.player != null && minecraft.screen == null || minecraft.level == null && minecraft.screen != null && !minecraft.screen.children().isEmpty();
        }, timeoutMillis));
        return screenState();
    }

    private String leave(ToolRequest request)
    {
        boolean quit = request.flag("quit", false);
        if (quit)
            CompletableFuture.delayedExecutor(QUIT_DELAY_MILLIS, TimeUnit.MILLISECONDS).execute(() -> BridgeRoutes.stopClient(true));
        else
            BridgeRoutes.leaveWorld();
        return JsonWriter.document(state -> state.put(quit ? "quitting" : "left", true));
    }
}
