package dev.testbridge.api;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * A tool an installed mod gives an AI agent, offered next to the bridge's own over MCP.
 *
 * <pre>{@code
 * TestBridge.registerTool(BridgeTool.onServer("mymod_start_storm", "Starts a sandstorm. It lasts until it is over by itself.").position("center", "Where it begins.").required()
 *     .integer("minutes", "Default: 5.", 1, 60).run((request, result) -> result.put("id", Storms.start(request.position("center"), request.integer("minutes", 5)))));
 * }</pre>
 *
 * <p>
 * An agent decides by the description alone whether and how to use a tool, so say what it does, what
 * it leaves behind, and what a value means. Prefer few tools that do a whole job over many small
 * ones: each costs the agent attention in every conversation.
 *
 * <p>
 * Unlike a {@link BridgeAction}, a tool has typed parameters and can run on a dedicated server.
 */
public final class BridgeTool
{
    /** Where a tool runs. It is only offered where that thread exists. */
    public enum Side
    {
        CLIENT, SERVER
    }

    public enum Type
    {
        TEXT, CHOICE, INTEGER, NUMBER, FLAG, POSITION, TEXTS
    }

    /**
     * @param min
     *            the smallest number allowed, for the types that have one
     * @param choices
     *            the only values allowed, for {@link Type#CHOICE}
     */
    public record Parameter(String name, Type type, String description, boolean required, double min, double max, List<String> choices)
    {}

    /** What a tool does, on the thread of its {@link Side}. */
    @FunctionalInterface
    public interface Handler
    {
        /**
         * Does the work and writes the answer. The game stands still meanwhile, so start long work and
         * return.
         *
         * @throws Exception
         *             an {@link IllegalArgumentException} or {@link IllegalStateException} for something
         *             the agent can do differently; it gets to read the message
         */
        void run(ToolRequest request, StateBuilder result) throws Exception;
    }

    // The names the models accept, with room for the prefix agents put in front.
    private static final Pattern VALID_NAME = Pattern.compile("[a-z][a-z0-9_]{2,39}");
    private static final Pattern VALID_PARAMETER = Pattern.compile("[a-z][a-z0-9_]{0,39}");

    private final String name;
    private final String description;
    private final Side side;
    private final boolean readOnly;
    private final List<Parameter> parameters;
    private final Handler handler;

    private BridgeTool(Builder builder, Handler handler)
    {
        this.name = builder.name;
        this.description = builder.description;
        this.side = builder.side;
        this.readOnly = builder.readOnly;
        this.parameters = List.copyOf(builder.parameters);
        this.handler = handler;
    }

    /**
     * A tool that runs on the server thread, for anything that reads or changes the world. It works in
     * single-player and on a dedicated server; {@code ServerLifecycleHooks.getCurrentServer()} is the
     * server it runs on.
     *
     * @param name
     *            3-40 characters of a-z, 0-9 and '_', starting with your mod id
     */
    public static Builder onServer(String name, String description)
    {
        return new Builder(name, description, Side.SERVER);
    }

    /**
     * A tool that runs on the client thread, for what only the player's own game knows.
     *
     * @param name
     *            3-40 characters of a-z, 0-9 and '_', starting with your mod id
     */
    public static Builder onClient(String name, String description)
    {
        return new Builder(name, description, Side.CLIENT);
    }

    public String name()
    {
        return name;
    }

    public String description()
    {
        return description;
    }

    public Side side()
    {
        return side;
    }

    public boolean isReadOnly()
    {
        return readOnly;
    }

    public List<Parameter> parameters()
    {
        return parameters;
    }

    public Handler handler()
    {
        return handler;
    }

    /** Parameters are optional unless {@link #required()} follows them. */
    public static final class Builder
    {
        private final String name;
        private final String description;
        private final Side side;
        private final List<Parameter> parameters = new ArrayList<>();
        private boolean readOnly;

        private Builder(String name, String description, Side side)
        {
            if (name == null || !VALID_NAME.matcher(name).matches())
                throw new IllegalArgumentException("A tool's name must be 3-40 characters of a-z, 0-9 or '_', starting with a letter: " + name);
            if (description == null || description.isBlank())
                throw new IllegalArgumentException("Without a description an agent cannot use the tool " + name);
            this.name = name;
            this.description = description;
            this.side = side;
        }

        /** The tool changes nothing, so an agent may use it without asking the player. */
        public Builder readOnly()
        {
            readOnly = true;
            return this;
        }

        public Builder text(String parameter, String description)
        {
            return add(parameter, Type.TEXT, description, 0, 0, List.of());
        }

        public Builder choice(String parameter, String description, String... choices)
        {
            if (choices.length == 0)
                throw new IllegalArgumentException(parameter + " needs something to choose from");
            return add(parameter, Type.CHOICE, description, 0, 0, List.of(choices));
        }

        public Builder integer(String parameter, String description, int min, int max)
        {
            return add(parameter, Type.INTEGER, description, min, max, List.of());
        }

        public Builder number(String parameter, String description, double min, double max)
        {
            return add(parameter, Type.NUMBER, description, min, max, List.of());
        }

        public Builder flag(String parameter, String description)
        {
            return add(parameter, Type.FLAG, description, 0, 0, List.of());
        }

        /** Three numbers: x, y and z. */
        public Builder position(String parameter, String description)
        {
            return add(parameter, Type.POSITION, description, 0, 0, List.of());
        }

        /** A list of strings. */
        public Builder texts(String parameter, String description)
        {
            return add(parameter, Type.TEXTS, description, 0, 0, List.of());
        }

        /** The parameter before this must be given. */
        public Builder required()
        {
            if (parameters.isEmpty())
                throw new IllegalStateException("required() follows the parameter it is about");
            Parameter last = parameters.remove(parameters.size() - 1);
            parameters.add(new Parameter(last.name(), last.type(), last.description(), true, last.min(), last.max(), last.choices()));
            return this;
        }

        public BridgeTool run(Handler handler)
        {
            if (handler == null)
                throw new IllegalArgumentException("The tool " + name + " does nothing");
            return new BridgeTool(this, handler);
        }

        private Builder add(String parameter, Type type, String description, double min, double max, List<String> choices)
        {
            if (parameter == null || !VALID_PARAMETER.matcher(parameter).matches())
                throw new IllegalArgumentException("A parameter's name must be 1-40 characters of a-z, 0-9 or '_', starting with a letter: " + parameter);
            if (parameters.stream().anyMatch(known -> known.name().equals(parameter)))
                throw new IllegalArgumentException("Two parameters are called " + parameter);
            if (min > max)
                throw new IllegalArgumentException(parameter + ": " + min + " is more than " + max);
            parameters.add(new Parameter(parameter, type, description == null ? "" : description, false, min, max, choices));
            return this;
        }
    }
}
