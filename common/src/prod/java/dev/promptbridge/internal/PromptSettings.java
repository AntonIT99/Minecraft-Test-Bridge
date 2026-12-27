package dev.promptbridge.internal;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Properties;

/**
 * {@code config/promptbridge.properties}, written with defaults on first start.
 *
 * <p>
 * A plain properties file rather than either loader's config system: those differ between versions,
 * and the values are needed in the mod constructor, before the loaders have read theirs.
 *
 * <p>
 * {@code enabled} and {@code port} can be overridden by system properties for development runs. The
 * token cannot be left out: anything able to reach the socket can act in the game.
 */
public record PromptSettings(boolean enabled, int port, String token)
{
    public static final String FILE_NAME = "promptbridge.properties";
    public static final int DEFAULT_PORT = 9880;
    private static final int TOKEN_BYTES = 32;

    /**
     * @throws IllegalArgumentException
     *             when a value is unusable
     */
    public static PromptSettings load(Path directory, Properties overrides) throws IOException
    {
        Path file = directory.resolve(FILE_NAME);
        Properties stored = new Properties();
        if (Files.exists(file))
        {
            try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8))
            {
                stored.load(reader);
            }
        }

        boolean incomplete = false;
        if (value(stored, "enabled") == null)
        {
            stored.setProperty("enabled", "false");
            incomplete = true;
        }
        if (value(stored, "port") == null)
        {
            stored.setProperty("port", Integer.toString(DEFAULT_PORT));
            incomplete = true;
        }
        if (value(stored, "token") == null)
        {
            stored.setProperty("token", newToken());
            incomplete = true;
        }
        if (incomplete)
            save(directory, file, stored);

        String enabled = overrides.getProperty("promptbridge.enabled", value(stored, "enabled"));
        String port = overrides.getProperty("promptbridge.port", value(stored, "port"));
        return new PromptSettings(parseEnabled(enabled.trim()), parsePort(port.trim()), value(stored, "token"));
    }

    private static void save(Path directory, Path file, Properties stored) throws IOException
    {
        Files.createDirectories(directory);
        try (Writer writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8))
        {
            stored.store(writer, "PromptBridge. Set enabled=true to let an AI agent connect. Keep the token secret.");
        }
    }

    private static String value(Properties properties, String key)
    {
        String value = properties.getProperty(key);
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static boolean parseEnabled(String value)
    {
        // Strict, because a typo must not decide whether a socket opens.
        if (value.equalsIgnoreCase("true"))
            return true;
        if (value.equalsIgnoreCase("false"))
            return false;
        throw new IllegalArgumentException("enabled must be true or false, not: " + value);
    }

    private static int parsePort(String value)
    {
        int port;
        try
        {
            port = Integer.parseInt(value);
        }
        catch (NumberFormatException exception)
        {
            throw new IllegalArgumentException("port is not a number: " + value);
        }
        if (port < 1 || port > 65535)
            throw new IllegalArgumentException("port is out of range: " + port);
        return port;
    }

    private static String newToken()
    {
        byte[] bytes = new byte[TOKEN_BYTES];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** Leaves the token out, so logging the settings cannot leak it. */
    @Override
    public String toString()
    {
        return "PromptSettings[enabled=" + enabled + ", port=" + port + "]";
    }
}
