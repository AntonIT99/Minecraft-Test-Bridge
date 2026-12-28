package dev.testbridge.internal;

import com.google.gson.JsonObject;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.exceptions.CommandSyntaxException;

import net.minecraft.ChatFormatting;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.selector.EntitySelector;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.TagParser;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.FlyingMob;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.navigation.FlyingPathNavigation;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.monster.RangedAttackMob;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.PlayerTeam;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

import dev.testbridge.api.StateBuilder;
import dev.testbridge.api.VehicleProvider;

/** The tools that raise squads and give them orders. */
final class SquadTools
{
    private static final int MAX_PER_CALL = 256;
    /** Beyond this a server spends its whole tick on finding paths. */
    private static final int MAX_ALIVE = 600;
    private static final double MIN_FOLLOW_RANGE = 32;
    private static final int MAX_VEHICLES_PER_CALL = 32;
    private static final int MAX_CREW = 16;
    /** Guns reach further than bows, and what weighs tons rolls on a while before it stops. */
    private static final double VEHICLES_ATTACK = 64;
    private static final double VEHICLES_DEFEND = 48;

    private static final String POINT = "{\"type\":\"array\",\"items\":{\"type\":\"number\"},\"minItems\":3,\"maxItems\":3,\"description\":\"%s\"}";
    private static final String NAMES = "{\"type\":\"array\",\"minItems\":1,\"items\":{\"type\":\"string\"},\"description\":\"%s\"}";
    private static final String FORMATION = """
        "formation":{"enum":["line","column","block","wedge","circle","loose"],"description":"line: ranks of up to 12. Archers stand in the rear. Default: %s."},\
        "spacing":{"type":"number","minimum":0.5,"maximum":16,"description":"Blocks between neighbours. Default: by the size of the mobs."},\
        "facing":{"enum":["north","northeast","east","southeast","south","southwest","west","northwest"],"description":"Which way the front looks. Default: %s."}""";

    private static final String SPAWN_SCHEMA = """
        {"type":"object","additionalProperties":false,"required":["squad","position","members"],"properties":{\
        "squad":{"type":"string","description":"Its name: a-z, 0-9, _ and -. An existing name reinforces that squad. Commands reach the members as @e[tag=squad.NAME]."},\
        "side":{"type":"string","description":"Squads of one side are allies, all others enemies. Default: the squad's name."},\
        "color":{"type":"string","description":"The side's colour, used for names and the glowing effect: red, blue, gold, dark_green, ..."},\
        "position":%s,\
        "members":{"type":"array","minItems":1,"items":{"type":"object","additionalProperties":false,"required":["entity"],"properties":{\
        "entity":{"type":"string","description":"Any mob, also from mods: minecraft:skeleton, minecraft:iron_golem, ..."},\
        "count":{"type":"integer","minimum":1,"maximum":256,"description":"Default: 1."},\
        "equipment":{"type":"object","additionalProperties":false,"properties":{"mainhand":{"type":"string"},"offhand":{"type":"string"},"head":{"type":"string"},"chest":{"type":"string"},"legs":{"type":"string"},"feet":{"type":"string"}},"description":"Items as in /give. If given, the mob has only this; otherwise what the game gives it."},\
        "health":{"type":"number","minimum":1,"maximum":1024},\
        "name":{"type":"string","description":"Shown above its head."},\
        "nbt":{"type":"string","description":"More data as in /summon."},\
        "vehicle":{"type":"string","description":"The id of an installed mod's vehicle for them to drive and fight with. list_extensions tells which mods have some. Vehicles are best in a squad of their own."},\
        "crew":{"type":"integer","minimum":1,"maximum":16,"description":"How many of them share one vehicle: the first drives, the others man its guns. Default: 1."}}}},\
        %s,\
        "drops":{"type":"boolean","description":"Whether they drop loot and equipment. Default: false."},\
        "dimension":{"type":"string","description":"Default: minecraft:overworld. get_state has the player's."}}}"""
        .formatted(POINT.formatted("The middle of the formation, [x, y, z]. Everyone is put on the ground nearest to y."), FORMATION.formatted("block", "south"));

    private static final String ORDER_SCHEMA = """
        {"type":"object","additionalProperties":false,"required":["squads","order"],"properties":{\
        "squads":%s,\
        "order":{"enum":["move","advance","hold","attack","follow","free"],"description":"move: go to position and ignore enemies. advance: go to position, fighting whoever comes near on the way. \
        hold: stay at position, or where they are, and fight whoever comes near. attack: seek out the enemies wherever they are. follow: accompany the player or squad named in target. free: no orders, the mobs do what they always do."},\
        "position":%s,\
        "target":{"type":"string","description":"For follow: a player's or squad's name. For the others whom to fight: squad names separated by commas, or a selector such as @e[type=villager,distance=..50]. Default: every squad of another side. \
        Players are only attacked if this names them; ask them first."},\
        "engage":{"type":"number","minimum":0,"maximum":128,"description":"How close an enemy has to come to be fought, in blocks. Default: 24 for attack, 16 for advance and hold, 12 for follow, 0 for move; with vehicles 64 for attack, 48 for advance and hold."},\
        "speed":{"type":"number","minimum":0.3,"maximum":2.5,"description":"1 is the mob's own walking speed. Default: 1."},\
        %s}}"""
        .formatted(NAMES.formatted("Who gets the order. Several squads go to places side by side."), POINT.formatted("[x, y, z], for move, advance and hold."),
            FORMATION.formatted("as before", "the way they go"));

    private final Supplier<MinecraftServer> server;
    private final long timeoutMillis;
    /** Weak, so a world that was left can be freed. The server itself holds the squads. */
    private WeakReference<MinecraftServer> current = new WeakReference<>(null);
    private WeakReference<Squads> squads = new WeakReference<>(null);

    SquadTools(Supplier<MinecraftServer> server, long timeoutMillis)
    {
        this.server = server;
        this.timeoutMillis = timeoutMillis;
    }

    List<McpTool> tools()
    {
        return List.of(
            new McpTool("spawn_squad", "Spawn a squad",
                "Spawns up to " + MAX_PER_CALL
                    + " mobs in formation as one squad, equipped as wanted. They hold their place until command_squads says otherwise, and stay until they die or remove_squads takes them away. "
                    + "Zombies, skeletons and the like burn in daylight without a helmet.",
                SPAWN_SCHEMA, false, arguments -> onServer(all -> spawn(all, new ToolArguments(arguments)))),
            new McpTool("command_squads", "Command squads",
                "Gives squads an order, which they carry out by themselves until the next one; there is no need to steer them. The answer has their situation, get_squads has it later on.",
                ORDER_SCHEMA, false, arguments -> onServer(all -> command(all, new ToolArguments(arguments)))),
            new McpTool("get_squads", "Get the squads", "Lists the squads with their order, situation, strength, losses and place.", McpTool.NO_INPUT, true, arguments -> onServer(all ->
            {
                all.update();
                return report(all, all.byName.values(), List.of(), List.of());
            })),
            new McpTool("remove_squads", "Remove squads", "Makes squads vanish, without dying. Members that are not loaded stay; for those, forceload the place get_squads names, and try again.",
                "{\"type\":\"object\",\"additionalProperties\":false,\"required\":[\"squads\"],\"properties\":{\"squads\":" + NAMES.formatted("Which ones.") + "}}", false,
                arguments -> onServer(all -> remove(all, new ToolArguments(arguments)))));
    }

    /** For cues, on the server thread. */
    String use(String tool, JsonObject arguments)
    {
        ToolArguments given = new ToolArguments(arguments);
        return onServer(all -> switch (tool)
        {
            case "spawn_squad" -> spawn(all, given);
            case "command_squads" -> command(all, given);
            case "remove_squads" -> remove(all, given);
            default -> throw new IllegalArgumentException(tool);
        });
    }

    /**
     * What takes one place in the formation.
     *
     * @param mobs
     *            one, or the crew of the vehicle with the driver first
     * @param vehicle
     *            its id, or {@code null}
     */
    private record Unit(List<Mob> mobs, VehicleProvider provider, String vehicle, double size)
    {}

    /** On the server thread. @return where each squad is */
    Map<String, Vec3> places(MinecraftServer running)
    {
        Squads all = squads.get();
        Map<String, Vec3> places = new LinkedHashMap<>();
        if (current.get() == running && all != null)
            for (Squad squad : all.byName.values())
                if (squad.center() != null)
                    places.put(squad.name, squad.center());
        return places;
    }

    private String onServer(Function<Squads, String> work)
    {
        MinecraftServer running = server.get();
        if (running == null)
            throw new BridgeException(409, "No server runs here. Open a single-player world, or connect to the bridge on the server");
        return GameThread.call(running, "server", () ->
        {
            if (!running.isSameThread() || !running.isRunning())
                throw new BridgeException(409, "The world was closed");
            Squads all = squads.get();
            if (current.get() != running || all == null)
            {
                all = new Squads(running);
                current = new WeakReference<>(running);
                squads = new WeakReference<>(all);
            }
            all.adopt();
            return work.apply(all);
        }, timeoutMillis);
    }

    private static String report(Squads all, Collection<Squad> squads, List<String> notPlaced, Collection<String> harmless)
    {
        return JsonWriter.document(json ->
        {
            if (all.isPaused())
                json.put("note", "The game is paused, so nobody moves until the player goes on. If it pauses whenever its window is not in front, F3+P in the game turns that off");
            json.array("squads", list -> squads.forEach(squad -> list.object(squad::write)));
            if (!notPlaced.isEmpty())
                json.array("notPlaced", list -> notPlaced.forEach(list::add));
            if (!harmless.isEmpty())
                json.array("cannotFight", list -> harmless.forEach(list::add));
        });
    }

    private static String spawn(Squads all, ToolArguments arguments)
    {
        MinecraftServer running = all.server();
        String name = name(arguments, "squad", null);
        all.update();
        Squad known = all.byName.get(name);
        // A destroyed squad is raised anew, instead of marching to where the fallen stood.
        Squad squad = known == null || known.members.isEmpty() ? null : known;
        String side = name(arguments, "side", squad == null ? name : squad.side);
        ServerLevel level = arguments.has("dimension") || squad == null ? BuildTools.level(running, arguments) : squad.level;
        if (squad != null && (!squad.side.equals(side) || squad.level != level))
            throw new BridgeException(409, "Squad " + name + " exists on side " + squad.side + " in " + squad.level.dimension().location() + "; use another name");
        ChatFormatting color = arguments.has("color") ? ChatFormatting.getByName(arguments.string("color")) : null;
        if (arguments.has("color") && (color == null || !color.isColor()))
            throw ToolArguments.wrong("color", "one of the 16 chat colours, such as red or dark_green");

        double[] at = arguments.point("position");
        Vec3 middle = new Vec3(at[0], at[1], at[2]);
        // Generates the ground if need be, before anyone is put on it.
        level.getChunk((int) Math.floor(middle.x) >> 4, (int) Math.floor(middle.z) >> 4);

        List<Mob> mobs = new ArrayList<>();
        List<Unit> units = new ArrayList<>();
        Set<String> harmless = new LinkedHashSet<>();
        for (ToolArguments entry : arguments.objects("members"))
        {
            int count = entry.has("count") ? entry.integer("count", 1, MAX_PER_CALL) : 1;
            if (mobs.size() + count > MAX_PER_CALL)
                throw new BridgeException(400, "At most " + MAX_PER_CALL + " mobs in one call");
            String vehicle = entry.string("vehicle", null);
            int crew = entry.has("crew") ? entry.integer("crew", 1, MAX_CREW) : 1;
            if (vehicle == null && entry.has("crew"))
                throw new BridgeException(400, "crew needs a vehicle");
            VehicleProvider provider = vehicle == null ? null : Vehicles.need(vehicle);
            double size = provider == null ? 0 : Vehicles.size(provider, vehicle);
            for (int each = 0; each < count; each++)
            {
                Mob mob = mob(level, entry, middle, arguments.flag("drops", false));
                mobs.add(mob);
                if (each % crew == 0)
                    units.add(new Unit(new ArrayList<>(), provider, vehicle, provider == null ? mob.getBbWidth() : size));
                units.get(units.size() - 1).mobs().add(mob);
            }
            if (units.stream().filter(unit -> unit.vehicle() != null).count() > MAX_VEHICLES_PER_CALL)
                throw new BridgeException(400, "At most " + MAX_VEHICLES_PER_CALL + " vehicles in one call");
            if (vehicle == null && !Squad.canFight(mobs.get(mobs.size() - 1)))
                harmless.add(entry.string("entity"));
        }
        int alive = all.byName.values().stream().mapToInt(each -> each.members.size()).sum();
        if (alive + mobs.size() > MAX_ALIVE)
            throw new BridgeException(409, "There are " + alive + " squad members already, and at most " + MAX_ALIVE + " are allowed");

        Vec3 facing = facing(arguments, new Vec3(0, 0, 1));
        Formation formation = formation(arguments, Formation.BLOCK);
        double spacing = spacing(arguments, units);
        Squad.Order hold = new Squad.Order(Squad.Kind.HOLD, middle, engage(Squad.Kind.HOLD, units.stream().anyMatch(unit -> unit.vehicle() != null)), null, null, formation, spacing, facing, 1, null);
        boolean isNew = squad == null;
        if (isNew)
            squad = new Squad(name, side, level, hold);

        units.sort(Comparator.comparing(unit -> unit.vehicle() == null && unit.mobs().get(0) instanceof RangedAttackMob));
        double[][] slots = formation.slots(units.size(), spacing);
        List<String> notPlaced = new ArrayList<>();
        if (isNew && known != null)
            all.remove(known);
        PlayerTeam team = all.team(side);
        if (color != null)
            team.setColor(color);
        for (int index = 0; index < slots.length; index++)
        {
            Unit unit = units.get(index);
            Mob mob = unit.mobs().get(0);
            Vec3 slot = Squad.at(middle, facing, slots[index]);
            if (unit.vehicle() != null)
            {
                crew(all, squad, unit, slot, facing, team, notPlaced);
                continue;
            }
            Vec3 place = place(level, mob, slot);
            if (place == null)
            {
                notPlaced.add(EntityType.getKey(mob.getType()) + " at " + Math.round(slot.x) + " " + Math.round(slot.y) + " " + Math.round(slot.z) + ": no ground, or no room");
                continue;
            }
            float yaw = (float) Math.toDegrees(Math.atan2(-facing.x, facing.z));
            mob.moveTo(place.x, place.y, place.z, yaw, 0);
            mob.setYHeadRot(yaw);
            mob.setYBodyRot(yaw);
            level.getServer().getScoreboard().addPlayerToTeam(mob.getScoreboardName(), team);
            if (!level.addFreshEntity(mob))
            {
                notPlaced.add(EntityType.getKey(mob.getType()) + ": another mod or the game refused it");
                continue;
            }
            all.add(squad, mob);
            squad.members.get(squad.members.size() - 1).post = place;
        }
        if (squad.members.isEmpty())
        {
            all.remove(squad);
            all.dropTeams();
            throw new BridgeException(409, "Nobody could be put there. " + notPlaced.get(0));
        }
        if (isNew)
            all.byName.put(name, squad);
        else if (squad.order.kind() != Squad.Kind.FREE && squad.order.position() != null)
            // The newcomers join the others where those are, or are going.
            squad.form(squad.order.position(), squad.order.facing());
        all.update();
        return report(all, List.of(squad), notPlaced, harmless);
    }

    /** Puts a vehicle there with its crew. */
    private static void crew(Squads all, Squad squad, Unit unit, Vec3 slot, Vec3 facing, PlayerTeam team, List<String> notPlaced)
    {
        ServerLevel level = squad.level;
        level.getChunk((int) Math.floor(slot.x) >> 4, (int) Math.floor(slot.z) >> 4);
        Vec3 place = Squad.surface(level, slot);
        Entity vehicle;
        try
        {
            vehicle = Vehicles.spawn(unit.provider(), unit.vehicle(), level, place, Math.toDegrees(Math.atan2(-facing.x, facing.z)));
        }
        catch (BridgeException failure)
        {
            notPlaced.add(failure.getMessage());
            return;
        }
        all.add(squad, vehicle);
        int seats = Vehicles.seats(unit.provider(), vehicle);
        for (int seat = 0; seat < unit.mobs().size(); seat++)
        {
            Mob mob = unit.mobs().get(seat);
            if (seat >= seats)
            {
                notPlaced.add(unit.mobs().size() - seat + " of a crew: " + unit.vehicle() + " has " + seats + " seats");
                return;
            }
            mob.moveTo(vehicle.getX(), vehicle.getY(), vehicle.getZ(), vehicle.getYRot(), 0);
            level.getServer().getScoreboard().addPlayerToTeam(mob.getScoreboardName(), team);
            if (!level.addFreshEntity(mob) || !Vehicles.board(unit.provider(), mob, vehicle.getUUID(), seat))
            {
                mob.discard();
                level.getServer().getScoreboard().removePlayerFromTeam(mob.getScoreboardName());
                notPlaced.add(EntityType.getKey(mob.getType()) + ": could not take seat " + seat + " of " + unit.vehicle());
                continue;
            }
            all.add(squad, mob);
            squad.members.get(squad.members.size() - 1).post = place;
        }
    }

    static Mob mob(ServerLevel level, ToolArguments entry, Vec3 middle, boolean drops)
    {
        String id = entry.string("entity");
        EntityType<?> type = EntityType.byString(id).filter(EntityType::canSummon).orElseThrow(() -> new BridgeException(400, "No such entity: " + id));
        Entity created = type.create(level);
        if (!(created instanceof Mob mob))
            throw new BridgeException(400, id + " is not a mob");
        if (level.getDifficulty() == Difficulty.PEACEFUL && mob instanceof Enemy)
            throw new BridgeException(409, id + " vanishes at once in a peaceful world. Ask whether to change the difficulty");
        mob.moveTo(middle.x, middle.y, middle.z);
        ServerVersion.finalizeSpawn(mob, level);
        // The game makes some a child, or puts them on a chicken.
        mob.setBaby(false);
        mob.stopRiding();
        mob.setPersistenceRequired();
        if (entry.has("nbt"))
            merge(mob, id, entry.string("nbt"));
        if (entry.has("equipment"))
            equip(mob, level, new ToolArguments(entry.object("equipment")));
        if (!drops)
            silenceLoot(mob);
        if (entry.has("health"))
        {
            double health = entry.number("health", 1, 1024);
            mob.getAttribute(Attributes.MAX_HEALTH).setBaseValue(health);
            mob.setHealth(mob.getMaxHealth());
        }
        // Path finding reaches only as far as this.
        if (mob.getAttribute(Attributes.FOLLOW_RANGE).getBaseValue() < MIN_FOLLOW_RANGE)
            mob.getAttribute(Attributes.FOLLOW_RANGE).setBaseValue(MIN_FOLLOW_RANGE);
        if (entry.has("name"))
        {
            mob.setCustomName(Component.literal(entry.string("name")));
            mob.setCustomNameVisible(true);
        }
        return mob;
    }

    private static void merge(Mob mob, String id, String nbt)
    {
        try
        {
            CompoundTag tag = mob.saveWithoutId(new CompoundTag());
            UUID uuid = mob.getUUID();
            mob.load(tag.merge(TagParser.parseTag(nbt)));
            mob.setUUID(uuid);
        }
        catch (CommandSyntaxException failure)
        {
            throw new BridgeException(400, "Cannot read the nbt of " + id + ": " + failure.getMessage());
        }
    }

    private static void equip(Mob mob, ServerLevel level, ToolArguments equipment)
    {
        for (String slotName : List.of("mainhand", "offhand", "head", "chest", "legs", "feet"))
        {
            ItemStack stack = ItemStack.EMPTY;
            if (equipment.has(slotName))
                stack = item(level.getServer(), slotName, equipment.string(slotName));
            mob.setItemSlot(EquipmentSlot.byName(slotName), stack);
        }
    }

    static ItemStack item(MinecraftServer server, String slotName, String text)
    {
        try
        {
            StringReader reader = new StringReader(text);
            ItemStack stack = ServerVersion.item(server, reader);
            if (reader.canRead())
                throw new BridgeException(400, "Cannot read the item " + reader.getString() + " from " + reader.getRemaining());
            return stack;
        }
        catch (CommandSyntaxException failure)
        {
            throw new BridgeException(400, slotName + ": " + failure.getMessage());
        }
    }

    private static void silenceLoot(Mob mob)
    {
        for (EquipmentSlot slot : List.of(EquipmentSlot.MAINHAND, EquipmentSlot.OFFHAND, EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET))
            mob.setDropChance(slot, 0);
        CompoundTag tag = mob.saveWithoutId(new CompoundTag());
        tag.putString("DeathLootTable", "minecraft:empty");
        mob.load(tag);
    }

    private static Vec3 place(ServerLevel level, Mob mob, Vec3 slot)
    {
        level.getChunk((int) Math.floor(slot.x) >> 4, (int) Math.floor(slot.z) >> 4);
        boolean flies = mob.isNoGravity() || mob instanceof FlyingMob || mob.getNavigation() instanceof FlyingPathNavigation;
        Vec3 place = flies ? slot : Squad.ground(level, slot);
        if (place == null)
            return null;
        mob.moveTo(place.x, place.y, place.z);
        return level.noCollision(mob) ? place : null;
    }

    private static String command(Squads all, ToolArguments arguments)
    {
        List<Squad> addressed = squads(all, arguments);
        all.update();
        Squad.Kind kind;
        try
        {
            kind = Squad.Kind.valueOf(arguments.string("order").toUpperCase(Locale.ROOT));
        }
        catch (IllegalArgumentException unknown)
        {
            throw ToolArguments.wrong("order", "move, advance, hold, attack, follow or free");
        }

        String target = arguments.string("target", null);
        if (kind == Squad.Kind.FOLLOW)
        {
            if (target == null)
                throw new BridgeException(400, "follow needs a target: a player's or squad's name");
            if (all.byName.get(target) == null && all.server().getPlayerList().getPlayerByName(target) == null)
                throw new BridgeException(404, "No player or squad named " + target);
            if (addressed.stream().anyMatch(squad -> squad.name.equals(target)))
                throw new BridgeException(400, "A squad cannot follow itself");
        }
        Set<String> enemySquads = null;
        EntitySelector enemies = null;
        if (target != null && kind != Squad.Kind.FOLLOW)
        {
            // A lone name can also be a player's.
            if (target.startsWith("@") || !target.contains(",") && !all.byName.containsKey(target))
                enemies = selector(target);
            else
            {
                enemySquads = new HashSet<>();
                for (String name : target.split(","))
                    enemySquads.add(known(all, name.trim()).name);
            }
        }

        boolean goes = kind == Squad.Kind.MOVE || kind == Squad.Kind.ADVANCE;
        if (goes && !arguments.has("position"))
            throw new BridgeException(400, kind.name().toLowerCase(Locale.ROOT) + " needs a position");
        Double engage = arguments.has("engage") ? arguments.number("engage", 0, 128) : null;
        double speed = arguments.has("speed") ? arguments.number("speed", 0.3, 2.5) : 1;

        Vec3 position = null;
        if (arguments.has("position"))
        {
            double[] at = arguments.point("position");
            position = new Vec3(at[0], at[1], at[2]);
        }
        Vec3 common = addressed.stream().map(Squad::center).filter(Objects::nonNull).findFirst().orElse(null);
        Vec3 way = position == null || common == null ? Vec3.ZERO : new Vec3(position.x - common.x, 0, position.z - common.z);
        if (position != null)
        {
            Vec3 before = addressed.get(0).order.facing() == null ? new Vec3(0, 0, 1) : addressed.get(0).order.facing();
            Vec3 ahead = facing(arguments, way.length() < 3 ? before : way.normalize());
            // Those on the left go to the left, so that nobody crosses another squad's way.
            addressed.sort(Comparator.comparingDouble(squad -> squad.center() == null ? 0 : squad.center().z * ahead.x - squad.center().x * ahead.z));
        }

        // Side by side: each squad's middle is shifted by the width of those before it.
        double[] widths = new double[addressed.size()];
        double total = 0;
        Formation[] formations = new Formation[widths.length];
        double[] spacings = new double[widths.length];
        for (int index = 0; index < widths.length; index++)
        {
            Squad squad = addressed.get(index);
            formations[index] = formation(arguments, squad.order.formation());
            spacings[index] = arguments.has("spacing") ? arguments.number("spacing", 0.5, 16) : Math.max(squad.order.spacing(), 0.5);
            double most = 0;
            for (double[] slot : formations[index].slots((int) Math.max(1, squad.members.stream().filter(Squad.Member::hasPlace).count()), spacings[index]))
                most = Math.max(most, Math.abs(slot[0]));
            widths[index] = 2 * most + 2 * spacings[index];
            total += widths[index];
        }

        double shift = -total / 2;
        for (int index = 0; index < widths.length; index++)
        {
            Squad squad = addressed.get(index);
            Vec3 center = squad.center();
            Vec3 before = squad.order.facing() == null ? new Vec3(0, 0, 1) : squad.order.facing();
            Vec3 facing = facing(arguments, way.length() < 3 ? before : way.normalize());
            Vec3 place = position != null ? Squad.at(position, facing, new double[]{shift + widths[index] / 2, 0}) : kind == Squad.Kind.HOLD ? center : null;
            shift += widths[index];
            squad.order = new Squad.Order(kind, place, engage == null ? engage(kind, !squad.vehicles.isEmpty()) : engage, enemySquads, enemies, formations[index], spacings[index], facing, speed,
                target);
            if (place != null)
                squad.form(place, facing);
            else
                squad.members.forEach(member -> member.post = member.mob == null ? null : member.mob.position());
        }
        all.update();
        return report(all, addressed, List.of(), List.of());
    }

    private static double engage(Squad.Kind kind, boolean vehicles)
    {
        return switch (kind)
        {
            case ATTACK -> vehicles ? VEHICLES_ATTACK : 24;
            case ADVANCE, HOLD -> vehicles ? VEHICLES_DEFEND : 16;
            case FOLLOW -> 12;
            default -> 0;
        };
    }

    private static String remove(Squads all, ToolArguments arguments)
    {
        Map<String, Integer> left = new LinkedHashMap<>();
        for (Squad squad : squads(all, arguments))
            left.put(squad.name, all.remove(squad));
        return JsonWriter.document(json -> json.array("squads", list -> left.forEach((name, count) -> list.object((StateBuilder entry) ->
        {
            entry.put("squad", name);
            entry.put("removed", count == 0);
            if (count > 0)
                entry.put("notLoaded", count);
        }))));
    }

    private static List<Squad> squads(Squads all, ToolArguments arguments)
    {
        Set<Squad> named = new LinkedHashSet<>();
        for (String name : arguments.strings("squads"))
            named.add(known(all, name));
        if (named.isEmpty())
            throw new BridgeException(400, "squads is empty");
        return new ArrayList<>(named);
    }

    private static Squad known(Squads all, String name)
    {
        Squad squad = all.byName.get(name);
        if (squad == null)
            throw new BridgeException(404, "No squad named " + name + (all.byName.isEmpty() ? "; there are none" : "; there are " + String.join(", ", all.byName.keySet())));
        return squad;
    }

    private static EntitySelector selector(String text)
    {
        try
        {
            StringReader reader = new StringReader(text);
            EntitySelector selector = EntityArgument.entities().parse(reader);
            if (reader.canRead())
                throw new BridgeException(400, "Cannot read the target from " + reader.getRemaining());
            return selector;
        }
        catch (CommandSyntaxException failure)
        {
            throw new BridgeException(400, "No squad, player or selector: " + text + " (" + failure.getMessage() + ")");
        }
    }

    private static String name(ToolArguments arguments, String key, String fallback)
    {
        String name = fallback == null ? arguments.string(key) : arguments.string(key, fallback);
        if (!name.matches("[a-z0-9_-]{1,32}"))
            throw ToolArguments.wrong(key, "up to 32 of a-z, 0-9, _ and -");
        return name;
    }

    private static Formation formation(ToolArguments arguments, Formation fallback)
    {
        if (!arguments.has("formation"))
            return fallback;
        try
        {
            return Formation.valueOf(arguments.string("formation").toUpperCase(Locale.ROOT));
        }
        catch (IllegalArgumentException unknown)
        {
            throw ToolArguments.wrong("formation", "line, column, block, wedge, circle or loose");
        }
    }

    private static double spacing(ToolArguments arguments, List<Unit> units)
    {
        return arguments.has("spacing") ? arguments.number("spacing", 0.5, 16) : 1 + units.stream().mapToDouble(Unit::size).max().orElse(0.6);
    }

    private static Vec3 facing(ToolArguments arguments, Vec3 fallback)
    {
        if (!arguments.has("facing"))
            return fallback;
        List<String> names = List.of("north", "northeast", "east", "southeast", "south", "southwest", "west", "northwest");
        int index = names.indexOf(arguments.string("facing"));
        if (index < 0)
            throw ToolArguments.wrong("facing", String.join(", ", names));
        double angle = index * Math.PI / 4;
        return new Vec3(Math.sin(angle), 0, -Math.cos(angle));
    }
}
