package dev.testbridge.internal;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.mojang.brigadier.exceptions.CommandSyntaxException;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Stream;

import dev.testbridge.api.StateBuilder;

/** The tools for scenes: written down once, kept with the world, looked at and played as often as wanted. */
public final class SceneTools
{
    private static final int MAX_STILLS = 9;
    private static final int MAX_WARNINGS = 15;
    private static final Gson PRETTY = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private static final String POINT = "{\"type\":\"array\",\"items\":{\"type\":\"number\"},\"minItems\":3,\"maxItems\":3}";
    private static final String NAME = "{\"type\":\"string\",\"description\":\"a-z, 0-9, _ and -.\"}";

    private static final String SAVE_SCHEMA = """
        {"type":"object","additionalProperties":false,"required":["name","scene"],"properties":{\
        "name":%1$s,\
        "scene":{"type":"object","additionalProperties":false,"required":["camera"],"description":"All times are in seconds from its start.","properties":{\
        "camera":{"type":"array","minItems":1,"description":"The shots. Each lasts until the next one begins; a new shot is a cut.","items":{"type":"object","additionalProperties":false,"required":["path"],"properties":{\
        "at":{"type":"number","description":"Default: 0."},\
        "duration":{"type":"number","description":"How long the move takes; then the camera rests. Default: until the next shot."},\
        "path":{"type":"array","minItems":1,"description":"One point: a fixed camera. More: a smooth curve through all of them.","items":{"type":"object","additionalProperties":false,"required":["position"],"properties":{\
        "position":%2$s,"look_at":%2$s,\
        "fov":{"type":"number","description":"Degrees; changing it zooms. 30 is a close-up, 60 normal, 80 wide. Default: 60."},\
        "roll":{"type":"number","description":"Tilts the picture, in degrees."}}}},\
        "look_at":{"description":"For the whole shot: a point, or the name of an actor or squad to keep in view.","anyOf":[%2$s,{"type":"string"}]},\
        "follow":{"type":"string","description":"An actor or squad to move along with. All points of the path are then offsets from its feet."},\
        "ease":{"enum":["smooth","linear","in","out"],"description":"Default: smooth. linear for moves that do not start or stop within the shot."},\
        "shake":{"type":"number","minimum":0,"maximum":1,"description":"0.2 is a handheld camera, 1 an earthquake."}}}},\
        "actors":{"type":"array","description":"Mobs that exist only during the scene, do only what is written here and cannot be hurt.","items":{"type":"object","additionalProperties":false,"required":["name","entity","position"],"properties":{\
        "name":{"type":"string"},"entity":{"type":"string","description":"Any mob, also from mods, or a vehicle of a mod that list_extensions names; vehicles only walk, teleport and look."},\
        "position":%2$s,\
        "facing":{"enum":["north","northeast","east","southeast","south","southwest","west","northwest"],"description":"Default: south."},\
        "equipment":{"type":"object","description":"mainhand, offhand, head, chest, legs, feet: items as in /give. Default: none, so give a skeleton its bow."},\
        "nbt":{"type":"string","description":"More data as in /summon, such as a villager's profession. Looks the game picks at random, like a horse's colour, differ each time unless set here."},\
        "flies":{"type":"boolean","description":"Stays at the exact height; others are put on the ground nearest to it."},\
        "enter":{"type":"number","description":"Default: 0."},"leave":{"type":"number","description":"Default: at the end."},\
        "actions":{"type":"array","items":{"type":"object","additionalProperties":false,"required":["at","do"],"properties":{\
        "at":{"type":"number"},\
        "do":{"enum":["walk","teleport","jump","look","say","swing","hurt","die","lie_down","stand_up","threaten","relax","hold","ride","dismount","fire","cease_fire"],"description":"walk: straight from point to point of path, not around obstacles. \
        look: towards to; without it, ahead. threaten: raised arms or a drawn bow, until relax. die: falls and vanishes within a second; lie_down stays. ride: mounts the actor named in to; the first in a vehicle drives, the next man its guns. fire: with the vehicle's weapon at what they look at, until cease_fire; this is real and does damage."},\
        "path":{"type":"array","items":%2$s},\
        "speed":{"type":"number","description":"Blocks per second. Default: 2.5, a walk; 5 is a run."},\
        "duration":{"type":"number","description":"For walk, instead of speed. For say, how long the subtitle stays."},\
        "to":{"description":"A point; for look and ride an actor's name; for look also camera.","anyOf":[%2$s,{"type":"string"}]},\
        "text":{"type":"string"},"item":{"type":"string"},"slot":{"enum":["mainhand","offhand","head","chest","legs","feet"]}}}}}}},\
        "captions":{"type":"array","items":{"type":"object","additionalProperties":false,"required":["at","text"],"properties":{\
        "at":{"type":"number"},"duration":{"type":"number","description":"Default: by the length of the text."},"text":{"type":"string"},"speaker":{"type":"string"},\
        "style":{"enum":["subtitle","title"],"description":"title: large, in the middle."}}}},\
        "fades":{"type":"array","description":"to clear as the first one opens the scene from black.","items":{"type":"object","additionalProperties":false,"required":["at","to"],"properties":{\
        "at":{"type":"number"},"duration":{"type":"number","description":"Default: 1."},"to":{"enum":["black","clear"]}}}},\
        "cues":{"type":"array","description":"What happens around the actors.","items":{"type":"object","additionalProperties":false,"required":["at"],"properties":{\
        "at":{"type":"number"},"commands":{"type":"array","items":{"type":"string"},"description":"Sounds, particles, lightning, weather, blocks, ..."},\
        "spawn_squad":{"type":"object","description":"As the tool of this name. For battles; the squad vanishes at the end."},\
        "command_squads":{"type":"object","description":"As the tool of this name."},"remove_squads":{"type":"object","description":"As the tool of this name."}}}},\
        "before":{"type":"array","items":{"type":"string"},"description":"Commands to prepare the place, such as the time of day."},\
        "after":{"type":"array","items":{"type":"string"},"description":"Commands to put it back, also if the scene is broken off."},\
        "duration":{"type":"number","description":"Default: until the last thing written here is over. At most 600."},\
        "letterbox":{"type":"boolean","description":"Black bars above and below. Default: true."},\
        "show_player":{"type":"boolean","description":"Default: false."},"keep_squads":{"type":"boolean","description":"Default: false."},\
        "dimension":{"type":"string","description":"Default: minecraft:overworld."}}}}}"""
        .formatted(NAME, POINT);

    private static final String NAMED = "{\"type\":\"object\",\"additionalProperties\":false,\"required\":[\"name\"],\"properties\":{\"name\":" + NAME + "%s}}";

    /** One at a time: there is one player to show it to. */
    private static volatile Performance current;

    private final boolean client;
    private final Supplier<MinecraftServer> server;
    private final SquadTools squads;
    private final long timeoutMillis;
    /** The one whose ticks drive the scenes. Weak, so a world that was left can be freed. */
    private WeakReference<MinecraftServer> ticked = new WeakReference<>(null);

    SceneTools(boolean client, Supplier<MinecraftServer> server, SquadTools squads, long timeoutMillis)
    {
        this.client = client;
        this.server = server;
        this.squads = squads;
        this.timeoutMillis = timeoutMillis;
    }

    /** On the server thread, before the world is saved: actors are no part of it. */
    public static void serverStopping()
    {
        Performance performance = current;
        current = null;
        if (performance != null)
            performance.end();
    }

    List<McpTool> tools()
    {
        List<McpTool> tools = new ArrayList<>();
        tools.add(new McpTool("save_scene", "Save a scene",
            "Writes down a cinematic scene: camera shots, actors and cues on a timeline. It is kept with the world and replaces one of the same name. "
                + "The answer has warnings, for example where the camera would be inside a wall. "
                + (client ? "Then check the framing with preview_scene before play_scene, and correct what looks wrong." : "play_scene plays it."),
            SAVE_SCHEMA, false, arguments -> save(new ToolArguments(arguments))));
        if (client)
            tools.add(new McpTool("preview_scene", "Preview a scene",
                "Shows moments of a saved scene as one picture, with actors, captions and fades, but without its cues. Takes the player's view for some seconds; before and after are run. "
                    + "A picture costs about 1200 tokens at the default width.",
                NAMED.formatted(
                    ",\"times\":{\"type\":\"array\",\"items\":{\"type\":\"number\"},\"minItems\":1,\"maxItems\":9,\"description\":\"In seconds. Default: the start and the end of the first shots.\"},"
                        + "\"width\":{\"type\":\"integer\",\"minimum\":320,\"maximum\":1920,\"description\":\"Of the whole picture. Default: 1000.\"}"),
                false, arguments -> preview(new ToolArguments(arguments))));
        tools.add(new McpTool("play_scene", "Play a scene", client
            ? "Plays a saved scene to the player, who can leave it with Escape. Takes the player's view, so make sure they expect it. Returns once it has begun; get_scenes tells how it went."
            : "Plays the actors and cues of a saved scene in the world, for everyone there to see. Camera, captions and fades need the bridge in a client. Returns at once; get_scenes tells how it went.",
            NAMED.formatted(",\"from\":{\"type\":\"number\",\"description\":\"Start at this second; earlier cues are left out. Default: 0.\"}"), false,
            arguments -> play(new ToolArguments(arguments))));
        if (client)
            tools.add(new McpTool("record_scene", "Record a scene as a video",
                "Plays a saved scene and saves it as a video file without sound. Takes the player's view for longer than the scene lasts, during which the game runs in slow motion or fast, "
                    + "so make sure they expect it; the video itself is smooth even where the game is not. Returns once it has begun. get_scenes has its progress and the file.",
                NAMED.formatted(",\"from\":{\"type\":\"number\",\"description\":\"Start at this second; earlier cues are left out. Default: 0.\"},"
                    + "\"height\":{\"enum\":[480,720,1080,1440,2160],\"description\":\"Of the picture, which is 16:9. Default: 1080.\"},"
                    + "\"fps\":{\"enum\":[24,25,30,50,60],\"description\":\"Default: 30.\"},"
                    + "\"format\":{\"enum\":[\"mp4\",\"avi\"],\"description\":\"mp4 is small and needs ffmpeg on the player's computer; avi is large. Default: mp4 if possible.\"}"),
                false, arguments -> record(new ToolArguments(arguments))));
        tools.add(new McpTool("stop_scene", "Stop the scene", "Ends the scene that is playing. Its actors vanish and its after commands are run.", McpTool.NO_INPUT, false, arguments -> stop()));
        tools.add(new McpTool("get_scenes", "Get the scenes", "Lists the saved scenes and tells how the last one played is going or went. With a name, returns that scene as it was saved.",
            "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"name\":" + NAME + "}}", true, arguments -> get(new ToolArguments(arguments))));
        tools.add(new McpTool("delete_scene", "Delete a scene", "Deletes a saved scene for good.", NAMED.formatted(""), false, arguments -> delete(new ToolArguments(arguments))));
        return tools;
    }

    private MinecraftServer running()
    {
        MinecraftServer running = server.get();
        if (running == null)
            throw new BridgeException(409, "No server runs here. Open a single-player world, or connect to the bridge on the server");
        return running;
    }

    private <T> T onServer(MinecraftServer running, Supplier<T> work)
    {
        return GameThread.call(running, "server", () ->
        {
            if (!running.isSameThread() || !running.isRunning())
                throw new BridgeException(409, "The world was closed");
            if (ticked.get() != running)
            {
                ticked = new WeakReference<>(running);
                running.addTickable(SceneTools::tick);
                removeLeftovers(running);
            }
            return work.get();
        }, timeoutMillis);
    }

    private static void tick()
    {
        Performance performance = current;
        if (performance != null)
            performance.tick();
    }

    /** A game that crashed during a scene has saved its actors with the world. */
    private static void removeLeftovers(MinecraftServer running)
    {
        for (ServerLevel level : running.getAllLevels())
        {
            List<Entity> found = new ArrayList<>();
            for (Entity entity : level.getAllEntities())
                if (entity.getTags().contains(Performance.TAG))
                    found.add(entity);
            found.forEach(Entity::discard);
        }
    }

    private String save(ToolArguments arguments)
    {
        MinecraftServer running = running();
        String name = name(arguments);
        JsonObject json = arguments.object("scene");
        Scene scene = Scene.parse(name, json);
        List<String> warnings = onServer(running, () -> check(running, scene));
        Path file = file(running, name);
        try
        {
            Files.createDirectories(file.getParent());
            Files.writeString(file, PRETTY.toJson(json));
        }
        catch (IOException failure)
        {
            throw new BridgeException(500, "Could not save " + file + ": " + failure.getMessage(), failure);
        }
        return JsonWriter.document(answer ->
        {
            answer.put("saved", name);
            answer.put("seconds", scene.duration());
            if (!warnings.isEmpty())
                answer.array("warnings", list -> warnings.stream().limit(MAX_WARNINGS).forEach(list::add));
        });
    }

    /** What the scene needs from this world. What is certain to fail throws, the rest are warnings. */
    private List<String> check(MinecraftServer running, Scene scene)
    {
        List<String> warnings = new ArrayList<>();
        ServerLevel level = level(running, scene);
        for (Scene.Actor actor : scene.actors())
        {
            double[] at = {actor.track().at(0).x(), actor.track().at(0).y(), actor.track().at(0).z()};
            if (Vehicles.find(actor.mob().string("entity")) == null)
                SquadTools.mob(level, actor.mob(), new Vec3(at[0], at[1], at[2]), false);
            else
                for (Scene.Action action : actor.actions())
                    if (action.act() != Scene.Act.LOOK)
                        throw new BridgeException(400, actor.name() + " is a vehicle and cannot " + action.act().name().toLowerCase(Locale.ROOT));
            for (Scene.Action action : actor.actions())
                if (action.act() == Scene.Act.HOLD)
                    SquadTools.item(running, action.slot(), action.target());
        }

        CommandSourceStack source = running.createCommandSourceStack();
        Stream.of(scene.before().stream(), scene.after().stream(), scene.cues().stream().flatMap(cue -> cue.commands().stream())).flatMap(commands -> commands).forEach(command ->
        {
            CommandSyntaxException wrong = Commands.getParseException(running.getCommands().getDispatcher().parse(command, source));
            if (wrong != null)
                warnings.add(command + ": " + wrong.getMessage());
        });

        Set<String> known = new LinkedHashSet<>(squads.places(running).keySet());
        scene.actors().forEach(actor -> known.add(actor.name()));
        scene.cues().stream().filter(cue -> "spawn_squad".equals(cue.tool())).forEach(cue -> known.add(new ToolArguments(cue.arguments()).string("squad")));
        for (Scene.Shot shot : scene.shots())
        {
            for (String wanted : new String[]{shot.target(), shot.follow()})
                if (wanted != null && !known.contains(wanted))
                    warnings.add("The shot at " + shot.start() + " needs an actor or squad called " + wanted + ", and there is none");
            if (shot.follow() == null)
                for (double time = shot.start(); time <= shot.end(); time += 0.25)
                {
                    double[] at = shot.at(time).position();
                    BlockPos pos = BlockPos.containing(at[0], at[1], at[2]);
                    BlockState state = level.isLoaded(pos) ? level.getBlockState(pos) : null;
                    if (state != null && state.isSolidRender(level, pos))
                    {
                        warnings.add("At " + time + " s the camera is inside " + state.getBlock().getDescriptionId() + " at " + pos.toShortString());
                        break;
                    }
                }
        }
        return warnings;
    }

    private Object preview(ToolArguments arguments)
    {
        MinecraftServer running = running();
        Scene scene = load(running, name(arguments));
        int width = arguments.has("width") ? arguments.integer("width", 320, 1920) : 1000;
        List<Double> times = times(arguments, scene);
        Performance performance = onServer(running, () -> begin(running, scene, true, times.get(0)));
        try
        {
            SceneCamera.rehearse(performance, timeoutMillis);
            return SceneCamera.stills(performance, times, width, time -> onServer(running, () ->
            {
                performance.seek(time);
                return time;
            }), timeoutMillis);
        }
        finally
        {
            finish(running, performance);
        }
    }

    private String play(ToolArguments arguments)
    {
        return play(arguments, performance ->
        {
        });
    }

    private String record(ToolArguments arguments)
    {
        int height = arguments.has("height") ? arguments.integer("height", 480, 2160) : 1080;
        int framesPerSecond = arguments.has("fps") ? arguments.integer("fps", 24, 60) : 30;
        if (!Set.of(480, 720, 1080, 1440, 2160).contains(height))
            throw ToolArguments.wrong("height", "480, 720, 1080, 1440 or 2160");
        if (!Set.of(24, 25, 30, 50, 60).contains(framesPerSecond))
            throw ToolArguments.wrong("fps", "24, 25, 30, 50 or 60");
        String format = arguments.string("format", "");
        if (!Set.of("", "mp4", "avi").contains(format))
            throw ToolArguments.wrong("format", "mp4 or avi");
        return play(arguments, performance -> SceneCamera.record(performance, format, height, framesPerSecond, timeoutMillis));
    }

    /**
     * @param prepared
     *            what to do between the rehearsal and the start
     */
    private String play(ToolArguments arguments, Consumer<Performance> prepared)
    {
        MinecraftServer running = running();
        Scene scene = load(running, name(arguments));
        double from = arguments.has("from") ? arguments.number("from", 0, scene.duration()) : 0;
        Performance performance = onServer(running, () -> begin(running, scene, false, from));
        if (client)
            try
            {
                SceneCamera.rehearse(performance, timeoutMillis);
                prepared.accept(performance);
            }
            catch (RuntimeException failure)
            {
                finish(running, performance);
                throw failure;
            }
        performance.started = true;
        return JsonWriter.document(answer -> status(answer, performance));
    }

    /** On the server thread. */
    private Performance begin(MinecraftServer running, Scene scene, boolean still, double from)
    {
        Performance before = current;
        if (before != null && !before.over && before.server() == running)
            throw new BridgeException(409, before.scene.name() + " is playing. Wait for its end, or use stop_scene");
        Performance performance = new Performance(scene, level(running, scene), squads, still, from);
        current = performance;
        return performance;
    }

    private void finish(MinecraftServer running, Performance performance)
    {
        try
        {
            if (client)
                SceneCamera.close(timeoutMillis);
        }
        finally
        {
            onServer(running, () ->
            {
                performance.end();
                return performance;
            });
        }
    }

    private String stop()
    {
        MinecraftServer running = running();
        Performance performance = current;
        if (performance == null || performance.over)
            throw new BridgeException(409, "No scene is playing");
        finish(running, performance);
        return JsonWriter.document(answer -> status(answer, performance));
    }

    private String get(ToolArguments arguments)
    {
        MinecraftServer running = running();
        if (arguments.has("name"))
            return PRETTY.toJson(read(running, name(arguments)));
        Path folder = folder(running);
        List<String> names = new ArrayList<>();
        if (Files.isDirectory(folder))
            try (Stream<Path> files = Files.list(folder))
            {
                files.map(file -> file.getFileName().toString()).filter(file -> file.endsWith(".json")).map(file -> file.substring(0, file.length() - 5)).sorted().forEach(names::add);
            }
            catch (IOException failure)
            {
                throw new BridgeException(500, "Could not read " + folder + ": " + failure.getMessage(), failure);
            }
        Performance last = current;
        return JsonWriter.document(answer ->
        {
            answer.array("saved", list -> names.forEach(list::add));
            if (last != null && !last.still && last.server() == running)
                answer.object("last", entry -> status(entry, last));
        });
    }

    private static void status(StateBuilder json, Performance performance)
    {
        json.put("scene", performance.scene.name());
        json.put("playing", !performance.over);
        json.put("at", Math.round(performance.time * 100) / 100.0);
        json.put("seconds", performance.scene.duration());
        VideoFile video = performance.video;
        if (video != null)
            json.object("video", video::write);
        if (!performance.problems.isEmpty())
            json.array("problems", list -> performance.problems.forEach(list::add));
    }

    private String delete(ToolArguments arguments)
    {
        String name = name(arguments);
        Path file = file(running(), name);
        try
        {
            if (!Files.deleteIfExists(file))
                throw new BridgeException(404, "No scene named " + name);
        }
        catch (IOException failure)
        {
            throw new BridgeException(500, "Could not delete " + file + ": " + failure.getMessage(), failure);
        }
        return JsonWriter.document(answer -> answer.put("deleted", name));
    }

    private static List<Double> times(ToolArguments arguments, Scene scene)
    {
        List<Double> times = new ArrayList<>();
        if (arguments.has("times"))
            for (var time : arguments.array("times"))
            {
                JsonObject single = new JsonObject();
                single.add("times", time);
                times.add(new ToolArguments(single).number("times", 0, scene.duration()));
            }
        else
            for (Scene.Shot shot : scene.shots())
                if (times.size() < MAX_STILLS - 1)
                {
                    times.add(shot.start());
                    times.add(Math.round((shot.end() - 0.05) * 100) / 100.0);
                }
        if (times.isEmpty() || times.size() > MAX_STILLS)
            throw ToolArguments.wrong("times", "1 to " + MAX_STILLS + " numbers");
        // Actors only ever go forward.
        times.sort(null);
        return times;
    }

    private static Scene load(MinecraftServer running, String name)
    {
        return Scene.parse(name, read(running, name));
    }

    private static JsonObject read(MinecraftServer running, String name)
    {
        Path file = file(running, name);
        if (!Files.exists(file))
            throw new BridgeException(404, "No scene named " + name + "; get_scenes lists them");
        try
        {
            return JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        }
        catch (IOException | JsonParseException | IllegalStateException failure)
        {
            throw new BridgeException(500, "Could not read " + file + ": " + failure.getMessage(), failure);
        }
    }

    private static ServerLevel level(MinecraftServer running, Scene scene)
    {
        JsonObject json = new JsonObject();
        json.addProperty("dimension", scene.dimension());
        return BuildTools.level(running, new ToolArguments(json));
    }

    private static Path folder(MinecraftServer running)
    {
        return running.getWorldPath(LevelResource.ROOT).resolve("promptbridge").resolve("scenes").normalize();
    }

    private static Path file(MinecraftServer running, String name)
    {
        return folder(running).resolve(name + ".json");
    }

    /** It becomes a file name, so nothing else may be in it. */
    private static String name(ToolArguments arguments)
    {
        String name = arguments.string("name");
        if (!name.matches("[a-z0-9_-]{1,64}"))
            throw ToolArguments.wrong("name", "up to 64 of a-z, 0-9, _ and -");
        return name;
    }
}
