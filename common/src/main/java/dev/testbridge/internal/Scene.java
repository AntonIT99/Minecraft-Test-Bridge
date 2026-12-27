package dev.testbridge.internal;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** A scene as it is written down, checked as far as that is possible without a game. Times are in seconds. */
record Scene(String name, String dimension, double duration, boolean letterbox, boolean showPlayer, boolean keepSquads, List<Shot> shots, List<Actor> actors, List<Caption> captions, List<Fade> fades,
    List<Cue> cues, List<String> before, List<String> after)
{
    enum Ease
    {
        LINEAR, SMOOTH, IN, OUT;

        double apply(double share)
        {
            return switch (this)
            {
                case LINEAR -> share;
                case SMOOTH -> share * share * (3 - 2 * share);
                case IN -> share * share;
                case OUT -> share * (2 - share);
            };
        }
    }

    /**
     * @param target
     *            the actor or squad to look at instead of the path's points, or {@code null}
     * @param follow
     *            the actor or squad whose place is added to the path's points, or {@code null}
     */
    record Shot(double start, double end, CameraPath path, Ease ease, String target, String follow, double shake)
    {
        CameraPath.Point at(double time)
        {
            return path.along(ease.apply(end <= start ? 1 : Math.max(0, Math.min(1, (time - start) / (end - start)))));
        }
    }

    record Caption(double start, double end, String speaker, String text, boolean title)
    {}

    /** Goes to black or back from it, and stays there. */
    record Fade(double start, double duration, boolean toBlack)
    {}

    /**
     * @param tool
     *            the squad tool to use, or {@code null} for commands
     */
    record Cue(double at, List<String> commands, String tool, JsonObject arguments)
    {}

    enum Act
    {
        LOOK, SWING, HURT, DIE, LIE_DOWN, STAND_UP, THREATEN, RELAX, HOLD, RIDE, DISMOUNT, FIRE, CEASE_FIRE
    }

    /**
     * @param point
     *            where to look, or {@code null}; without a target either, it looks ahead
     * @param target
     *            an actor, or the item to hold, or {@code null}
     */
    record Action(double at, Act act, double[] point, String target, String slot)
    {}

    /**
     * @param mob
     *            what {@code spawn_squad} takes for one member, or only the id of a mod's vehicle as entity
     */
    record Actor(String name, ToolArguments mob, double enter, double leave, double yaw, boolean flies, ActorTrack track, List<Action> actions)
    {}

    static final double MAX_SECONDS = 600;
    /** Somebody looking at this one looks into the camera. */
    static final String CAMERA = "camera";
    private static final int MAX_ACTORS = 100;
    private static final int MAX_ENTRIES = 500;
    private static final double DEFAULT_FOV = 60;
    private static final double WALKING_SPEED = 2.5;
    private static final List<String> COMPASS = List.of("south", "southwest", "west", "northwest", "north", "northeast", "east", "southeast");

    static Scene parse(String name, JsonObject json)
    {
        ToolArguments given = new ToolArguments(json);
        given.only("dimension", "duration", "letterbox", "show_player", "keep_squads", "camera", "actors", "captions", "fades", "cues", "before", "after");
        List<Caption> captions = new ArrayList<>();
        for (ToolArguments entry : list(given, "captions"))
        {
            entry.only("at", "duration", "text", "speaker", "style");
            String text = entry.string("text");
            double at = time(entry, "at");
            captions.add(new Caption(at, at + seconds(entry, "duration", readingTime(text)), entry.string("speaker", null), text, "title".equals(choice(entry, "style", "subtitle", "title"))));
        }
        Set<String> names = new HashSet<>();
        List<Actor> actors = new ArrayList<>();
        for (ToolArguments entry : list(given, "actors"))
        {
            Actor actor = actor(entry, captions);
            if (!names.add(actor.name()) || actor.name().equals(CAMERA))
                throw new BridgeException(400, "Two actors are called " + actor.name() + ", or one is called " + CAMERA);
            actors.add(actor);
        }
        if (actors.size() > MAX_ACTORS)
            throw new BridgeException(400, "At most " + MAX_ACTORS + " actors; use squads for crowds");
        for (Actor actor : actors)
            for (Action action : actor.actions())
                if (action.target() != null && action.act() != Act.HOLD && !names.contains(action.target()) && !(action.act() == Act.LOOK && action.target().equals(CAMERA)))
                    throw new BridgeException(400, actor.name() + " needs an actor called " + action.target() + ", and there is none");

        List<Fade> fades = new ArrayList<>();
        for (ToolArguments entry : list(given, "fades"))
        {
            entry.only("at", "duration", "to");
            fades.add(new Fade(time(entry, "at"), seconds(entry, "duration", 1), "black".equals(choice(entry, "to", "black", "clear"))));
        }
        fades.sort(Comparator.comparingDouble(Fade::start));
        List<Cue> cues = new ArrayList<>();
        for (ToolArguments entry : list(given, "cues"))
            cues.add(cue(entry));
        cues.sort(Comparator.comparingDouble(Cue::at));

        List<ToolArguments> camera = list(given, "camera");
        if (camera.isEmpty())
            throw new BridgeException(400, "A scene needs at least one shot in camera");
        double end = 0;
        for (ToolArguments shot : camera)
            end = Math.max(end, start(shot) + seconds(shot, "duration", 0));
        for (Caption caption : captions)
            end = Math.max(end, caption.end());
        for (Fade fade : fades)
            end = Math.max(end, fade.start() + fade.duration());
        for (Cue cue : cues)
            end = Math.max(end, cue.at());
        for (Actor actor : actors)
            for (Action action : actor.actions())
                end = Math.max(end, action.at());
        double duration = given.has("duration") ? given.number("duration", 0.5, MAX_SECONDS) : end;
        if (duration < 0.5 || duration > MAX_SECONDS)
            throw new BridgeException(400, "The scene is " + duration + " seconds long; it must be between 0.5 and " + MAX_SECONDS + ". Set duration");

        return new Scene(name, given.string("dimension", "minecraft:overworld"), duration, given.flag("letterbox", true), given.flag("show_player", false), given.flag("keep_squads", false),
            shots(camera, duration), actors, captions, fades, cues, strings(given, "before"), strings(given, "after"));
    }

    Shot shotAt(double time)
    {
        Shot current = shots.get(0);
        for (Shot shot : shots)
            if (shot.start() <= time)
                current = shot;
        return current;
    }

    /** @return how black the picture is, from 0 to 1 */
    double blackness(double time)
    {
        double black = 0;
        for (Fade fade : fades)
            if (fade.start() <= time)
            {
                double share = fade.duration() <= 0 ? 1 : Math.min(1, (time - fade.start()) / fade.duration());
                black += ((fade.toBlack() ? 1 : 0) - black) * share;
            }
        // The first one opening up from black means that it was black until then.
        return !fades.isEmpty() && !fades.get(0).toBlack() && (fades.get(0).start() > time || fades.size() == 1 || fades.get(1).start() > time) ? opening(time) : black;
    }

    private double opening(double time)
    {
        Fade first = fades.get(0);
        return first.duration() <= 0 ? time < first.start() ? 1 : 0 : 1 - Math.max(0, Math.min(1, (time - first.start()) / first.duration()));
    }

    private static List<Shot> shots(List<ToolArguments> camera, double duration)
    {
        List<ToolArguments> ordered = new ArrayList<>(camera);
        ordered.sort(Comparator.comparingDouble(Scene::start));
        List<Shot> shots = new ArrayList<>();
        for (int index = 0; index < ordered.size(); index++)
        {
            ToolArguments shot = ordered.get(index);
            shot.only("at", "duration", "path", "look_at", "follow", "ease", "shake");
            double start = start(shot);
            double next = index + 1 < ordered.size() ? start(ordered.get(index + 1)) : Math.max(start, duration);
            String target = nameOrNull(shot, "look_at");
            List<CameraPath.Point> points = new ArrayList<>();
            for (ToolArguments point : shot.objects("path"))
            {
                point.only("position", "look_at", "fov", "roll");
                double[] lookAt = point.has("look_at") ? point.point("look_at") : target == null && shot.has("look_at") ? shot.point("look_at") : null;
                if (lookAt == null && target == null)
                    throw new BridgeException(400, "The shot at " + start + " needs look_at, for the shot or for each point");
                points.add(new CameraPath.Point(point.point("position"), target == null ? lookAt : null, point.has("fov") ? point.number("fov", 5, 120) : DEFAULT_FOV,
                    point.has("roll") ? point.number("roll", -180, 180) : 0));
            }
            if (points.isEmpty())
                throw new BridgeException(400, "The shot at " + start + " has no points in its path");
            Ease ease = Ease.valueOf(choice(shot, "ease", "smooth", "linear", "in", "out").toUpperCase(Locale.ROOT));
            shots.add(new Shot(start, Math.min(next, start + seconds(shot, "duration", MAX_SECONDS)), new CameraPath(points), ease, target, shot.string("follow", null),
                shot.has("shake") ? shot.number("shake", 0, 1) : 0));
        }
        return shots;
    }

    private static Actor actor(ToolArguments entry, List<Caption> captions)
    {
        entry.only("name", "entity", "position", "facing", "equipment", "nbt", "flies", "enter", "leave", "actions");
        String name = entry.string("name");
        JsonObject mob = new JsonObject();
        // The game would equip it at random, so differently each time.
        mob.add("equipment", new JsonObject());
        for (String key : List.of("entity", "equipment", "nbt"))
            if (entry.has(key))
                mob.add(key, entry.json().get(key));

        ActorTrack track = new ActorTrack(entry.point("position"));
        List<Action> actions = new ArrayList<>();
        List<ToolArguments> ordered = new ArrayList<>(list(entry, "actions"));
        ordered.sort(Comparator.comparingDouble(action -> time(action, "at")));
        for (ToolArguments action : ordered)
        {
            action.only("at", "do", "path", "speed", "duration", "to", "text", "item", "slot");
            double at = time(action, "at");
            String kind = action.string("do");
            switch (kind)
            {
                case "walk" -> {
                    List<double[]> path = new ArrayList<>();
                    for (var point : action.array("path"))
                    {
                        JsonObject single = new JsonObject();
                        single.add("path", point);
                        path.add(new ToolArguments(single).point("path"));
                    }
                    if (path.isEmpty())
                        throw ToolArguments.wrong("path", "at least one point");
                    track.walk(at, path, action.has("speed") ? action.number("speed", 0.1, 40) : WALKING_SPEED, seconds(action, "duration", 0));
                }
                case "teleport" -> track.teleport(at, action.point("to"));
                case "jump" -> track.jump(at);
                case "say" -> {
                    String text = action.string("text");
                    captions.add(new Caption(at, at + seconds(action, "duration", readingTime(text)), name, text, false));
                }
                case "look" -> actions.add(new Action(at, Act.LOOK, action.has("to") && nameOrNull(action, "to") == null ? action.point("to") : null, nameOrNull(action, "to"), null));
                case "ride" -> actions.add(new Action(at, Act.RIDE, null, action.string("to"), null));
                case "hold" -> actions.add(new Action(at, Act.HOLD, null, action.string("item"), choice(action, "slot", "mainhand", "offhand", "head", "chest", "legs", "feet")));
                case "swing", "hurt", "die", "lie_down", "stand_up", "threaten", "relax", "dismount", "fire", "cease_fire" ->
                    actions.add(new Action(at, Act.valueOf(kind.toUpperCase(Locale.ROOT)), null, null, null));
                default ->
                    throw ToolArguments.wrong("do", "walk, teleport, jump, look, say, swing, hurt, die, lie_down, stand_up, threaten, relax, hold, ride, dismount, fire or cease_fire, not " + kind);
            }
        }
        int direction = COMPASS.indexOf(entry.string("facing", "south"));
        if (direction < 0)
            throw ToolArguments.wrong("facing", String.join(", ", COMPASS));
        return new Actor(name, new ToolArguments(mob), seconds(entry, "enter", 0), seconds(entry, "leave", MAX_SECONDS + 1), direction * 45, entry.flag("flies", false), track, actions);
    }

    private static Cue cue(ToolArguments entry)
    {
        entry.only("at", "commands", "spawn_squad", "command_squads", "remove_squads");
        double at = time(entry, "at");
        if (entry.has("commands"))
            return new Cue(at, entry.strings("commands").stream().map(CommandTool::withoutSlash).toList(), null, null);
        for (String tool : List.of("spawn_squad", "command_squads", "remove_squads"))
            if (entry.has(tool))
                return new Cue(at, List.of(), tool, entry.object(tool));
        throw new BridgeException(400, "The cue at " + at + " has neither commands nor spawn_squad, command_squads or remove_squads");
    }

    private static List<ToolArguments> list(ToolArguments given, String key)
    {
        List<ToolArguments> entries = given.has(key) ? given.objects(key) : List.of();
        if (entries.size() > MAX_ENTRIES)
            throw ToolArguments.wrong(key, "at most " + MAX_ENTRIES + " entries");
        return entries;
    }

    private static List<String> strings(ToolArguments given, String key)
    {
        return given.has(key) ? given.strings(key).stream().map(CommandTool::withoutSlash).toList() : List.of();
    }

    private static double start(ToolArguments shot)
    {
        return seconds(shot, "at", 0);
    }

    private static double time(ToolArguments entry, String key)
    {
        return entry.number(key, 0, MAX_SECONDS);
    }

    private static double seconds(ToolArguments entry, String key, double fallback)
    {
        return entry.has(key) ? entry.number(key, 0, MAX_SECONDS) : fallback;
    }

    private static double readingTime(String text)
    {
        return Math.max(1.8, 0.8 + text.length() * 0.06);
    }

    /** Points are arrays; a string is the name of something that may move. */
    private static String nameOrNull(ToolArguments entry, String key)
    {
        return entry.has(key) && !(entry.json().get(key) instanceof JsonArray) ? entry.string(key) : null;
    }

    /** The first choice is the default. */
    private static String choice(ToolArguments entry, String key, String... choices)
    {
        String chosen = entry.string(key, choices[0]);
        if (!List.of(choices).contains(chosen))
            throw ToolArguments.wrong(key, String.join(", ", choices));
        return chosen;
    }
}
