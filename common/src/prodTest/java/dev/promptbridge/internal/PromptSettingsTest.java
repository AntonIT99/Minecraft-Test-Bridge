package dev.promptbridge.internal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PromptSettingsTest
{
    @TempDir
    Path directory;

    @Test
    void firstStartIsOffAndKeepsItsToken() throws IOException
    {
        PromptSettings first = PromptSettings.load(directory, new Properties());
        assertFalse(first.enabled());
        assertEquals(PromptSettings.DEFAULT_PORT, first.port());
        assertEquals(43, first.token().length());
        assertEquals(first, PromptSettings.load(directory, new Properties()));
    }

    @Test
    void blankTokenIsReplacedAndTheRestIsKept() throws IOException
    {
        write("enabled=true\nport=1234\ntoken=\n");
        PromptSettings settings = PromptSettings.load(directory, new Properties());
        assertTrue(settings.enabled());
        assertEquals(1234, settings.port());
        assertFalse(settings.token().isBlank());
    }

    @Test
    void systemPropertiesOverrideTheFile() throws IOException
    {
        Properties overrides = new Properties();
        overrides.setProperty("promptbridge.enabled", "true");
        overrides.setProperty("promptbridge.port", "4321");
        PromptSettings settings = PromptSettings.load(directory, overrides);
        assertTrue(settings.enabled());
        assertEquals(4321, settings.port());
        assertFalse(PromptSettings.load(directory, new Properties()).enabled());
    }

    @Test
    void unusableValuesAreRefused() throws IOException
    {
        write("enabled=yes\nport=1234\ntoken=x\n");
        assertThrows(IllegalArgumentException.class, () -> PromptSettings.load(directory, new Properties()));
        write("enabled=true\nport=70000\ntoken=x\n");
        assertThrows(IllegalArgumentException.class, () -> PromptSettings.load(directory, new Properties()));
    }

    @Test
    void tokenStaysOutOfToString()
    {
        assertFalse(new PromptSettings(true, 1, "secret").toString().contains("secret"));
    }

    private void write(String content) throws IOException
    {
        Files.writeString(directory.resolve(PromptSettings.FILE_NAME), content);
    }
}
