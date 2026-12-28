package dev.testbridge.internal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AviFileTest
{
    private static final int WIDTH = 32;
    private static final int HEIGHT = 16;

    @TempDir
    Path folder;

    @Test
    void theIndexLeadsToEveryPicture() throws IOException
    {
        Path path = folder.resolve("test.avi");
        AviFile avi = new AviFile(path, WIDTH, HEIGHT, 25);
        for (int frame = 0; frame < 3; frame++)
            avi.add(picture());
        avi.finish();

        ByteBuffer file = ByteBuffer.wrap(Files.readAllBytes(path)).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals("RIFF", name(file, 0));
        assertEquals(file.capacity() - 8, file.getInt(4));
        // LIST hdrl, then LIST movi, then idx1.
        int movie = 12 + 8 + file.getInt(16);
        assertEquals("movi", name(file, movie + 8));
        int index = movie + 8 + file.getInt(movie + 4);
        assertEquals("idx1", name(file, index));
        assertEquals(3 * 16, file.getInt(index + 4));
        assertEquals(file.capacity(), index + 8 + 3 * 16);
        for (int entry = 0; entry < 3; entry++)
        {
            int at = movie + 8 + file.getInt(index + 8 + entry * 16 + 8);
            int size = file.getInt(index + 8 + entry * 16 + 12);
            assertEquals("00dc", name(file, at));
            assertEquals(size, file.getInt(at + 4));
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(file.array(), at + 8, size));
            assertEquals(WIDTH, image.getWidth());
            assertEquals(HEIGHT, image.getHeight());
            assertTrue((image.getRGB(4, 2) >> 16 & 0xFF) > 200, "red on top");
            assertTrue((image.getRGB(4, 13) & 0xFF) > 200, "blue below");
        }
    }

    /** Red above, blue below, as OpenGL has it: the bottom row first. */
    private static byte[] picture()
    {
        byte[] rgba = new byte[WIDTH * HEIGHT * 4];
        for (int pixel = 0; pixel < WIDTH * HEIGHT; pixel++)
            rgba[pixel * 4 + (pixel < WIDTH * HEIGHT / 2 ? 2 : 0)] = (byte) 255;
        return rgba;
    }

    private static String name(ByteBuffer file, int at)
    {
        return new String(file.array(), at, 4, StandardCharsets.US_ASCII);
    }
}
