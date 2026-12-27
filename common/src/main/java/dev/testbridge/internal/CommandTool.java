package dev.testbridge.internal;

import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import dev.testbridge.api.StateBuilder;

/**
 * Runs any command. With a server in this process it runs as the server, so with every right, and
 * its output comes back. A client on somebody else's server can only send it as the player.
 */
final class CommandTool
{
    /** Receives how a command ended. The versions name their own interface for it differently. */
    interface ResultListener
    {
        void ended(boolean success, int result);
    }

    private static final int MAX_COMMANDS = 100;
    private static final int MAX_OUTPUT_LINES = 200;
    /** Longer than for other calls: /locate and large /fill commands take their time. */
    private static final long TIMEOUT_MILLIS = 30_000;

    private static final String SCHEMA = """
        {"type":"object","additionalProperties":false,"required":["commands"],"properties":{\
        "commands":{"type":"array","items":{"type":"string"},"minItems":1,"maxItems":100,"description":"Run in order and in the same tick. A failing one does not stop the rest."}}}""";

    private final boolean client;
    private final Supplier<MinecraftServer> server;

    CommandTool(boolean client, Supplier<MinecraftServer> server)
    {
        this.client = client;
        this.server = server;
    }

    McpTool tool()
    {
        return new McpTool("run_commands", "Run commands",
            "Runs any Minecraft commands, mods' own included, with full rights, and returns their output. They run at the world spawn as the server: "
                + "to act at or as a player, write for example 'execute as Steve at @s run ...', since @s and ~ alone do not mean the player. "
                + "undo_edit does not take commands back; prefer place_blocks for building. "
                + "On a multiplayer server without the bridge they are sent as the player instead, with that player's rights and without output.",
            SCHEMA, false, arguments -> run(new ToolArguments(arguments)));
    }

    private String run(ToolArguments arguments)
    {
        List<String> commands = arguments.strings("commands").stream().map(CommandTool::withoutSlash).toList();
        if (commands.isEmpty() || commands.size() > MAX_COMMANDS)
            throw ToolArguments.wrong("commands", "1 to " + MAX_COMMANDS + " commands");

        MinecraftServer running = server.get();
        if (running != null)
            return GameThread.call(running, "server", () -> JsonWriter.document(json -> json.array("results", results ->
            {
                for (String command : commands)
                    results.object(result -> execute(running, command, result));
            })), TIMEOUT_MILLIS);
        if (!client)
            throw new BridgeException(409, "The server is not running");
        commands.forEach(command -> ClientCommand.send(command, TIMEOUT_MILLIS));
        return JsonWriter.document(json ->
        {
            json.put("sentAsPlayer", commands.size());
            json.put("note", "The output is only shown in the game's chat");
        });
    }

    private static void execute(MinecraftServer server, String command, StateBuilder json)
    {
        List<String> output = new ArrayList<>();
        Outcome outcome = new Outcome();
        CommandSourceStack source = server.createCommandSourceStack().withSource(new Capture(output));
        server.getCommands().performPrefixedCommand(ServerVersion.withListener(source, outcome), command);

        json.put("command", command);
        json.put("success", outcome.success);
        json.put("result", outcome.result);
        json.array("output", lines -> output.stream().limit(MAX_OUTPUT_LINES).forEach(lines::add));
        if (output.size() > MAX_OUTPUT_LINES)
            json.put("linesLeftOut", output.size() - MAX_OUTPUT_LINES);
    }

    /** @return the command's output if it failed, otherwise {@code null} */
    static String failure(MinecraftServer server, String command)
    {
        List<String> output = new ArrayList<>();
        Outcome outcome = new Outcome();
        server.getCommands().performPrefixedCommand(ServerVersion.withListener(server.createCommandSourceStack().withSource(new Capture(output)), outcome), command);
        return outcome.success ? null : String.join(" ", output);
    }

    /** Commands are written with a leading slash as often as without. */
    static String withoutSlash(String raw)
    {
        String command = raw == null ? "" : raw.trim();
        while (command.startsWith("/"))
            command = command.substring(1).trim();
        if (command.isEmpty())
            throw new BridgeException(400, "The command is empty");
        return command;
    }

    /** A command that cannot be parsed never reports an end, and has failed too. */
    private static final class Outcome implements ResultListener
    {
        private boolean success;
        private int result;

        @Override
        public void ended(boolean succeeded, int value)
        {
            success |= succeeded;
            result += value;
        }
    }

    private record Capture(List<String> output) implements CommandSource
    {
        @Override
        public void sendSystemMessage(Component message)
        {
            output.add(message.getString());
        }

        @Override
        public boolean acceptsSuccess()
        {
            return true;
        }

        @Override
        public boolean acceptsFailure()
        {
            return true;
        }

        /** Operators and the log see what an agent does, as with any other operator. */
        @Override
        public boolean shouldInformAdmins()
        {
            return true;
        }
    }
}
