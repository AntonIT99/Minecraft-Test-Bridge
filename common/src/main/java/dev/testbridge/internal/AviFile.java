package dev.testbridge.internal;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import it.unimi.dsi.fastutil.ints.IntArrayList;

/**
 * A video as a row of JPEG pictures, which needs nothing but the JDK and which every player and
 * editor can open. Large, because no picture makes use of the one before.
 */
final class AviFile implements VideoFile.Encoder
{
    /** Offsets in the file are 32 bits, and some programs read them as signed. */
    private static final long MAX_BYTES = 2_000_000_000L;
    private static final float QUALITY = 0.92F;
    /** Where the list of pictures begins; the headers before it have a fixed size. */
    private static final int MOVIE = 12 + 8 + 4 + 64 + 8 + 4 + 64 + 48;

    private final RandomAccessFile file;
    private final int width;
    private final int height;
    private final int framesPerSecond;
    private final BufferedImage picture;
    private final ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
    private final ImageWriteParam quality = writer.getDefaultWriteParam();
    private final IntArrayList sizes = new IntArrayList();
    private int largest;

    AviFile(Path path, int width, int height, int framesPerSecond) throws IOException
    {
        this.width = width;
        this.height = height;
        this.framesPerSecond = framesPerSecond;
        picture = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        quality.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        quality.setCompressionQuality(QUALITY);
        file = new RandomAccessFile(path.toFile(), "rw");
        file.setLength(0);
        // Written again at the end, when the numbers in it are known.
        file.write(header(0));
    }

    @Override
    public void add(byte[] rgba) throws IOException
    {
        int[] pixels = ((DataBufferInt) picture.getRaster().getDataBuffer()).getData();
        for (int y = 0; y < height; y++)
            for (int x = 0; x < width; x++)
            {
                // OpenGL counts rows from the bottom.
                int from = ((height - 1 - y) * width + x) * 4;
                pixels[y * width + x] = (rgba[from] & 0xFF) << 16 | (rgba[from + 1] & 0xFF) << 8 | rgba[from + 2] & 0xFF;
            }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(width * height / 4);
        try (MemoryCacheImageOutputStream stream = new MemoryCacheImageOutputStream(bytes))
        {
            writer.setOutput(stream);
            writer.write(null, new IIOImage(picture, null, null), quality);
        }
        int size = bytes.size();
        if (file.length() + size + 16L * sizes.size() > MAX_BYTES)
            throw new IOException("An avi file can hold no more than 2 GB. Record less, at a lower height, or as mp4");
        file.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).put(name("00dc")).putInt(size).array());
        file.write(bytes.toByteArray());
        if (size % 2 != 0)
            file.write(0);
        sizes.add(size);
        largest = Math.max(largest, size);
    }

    @Override
    public void finish() throws IOException
    {
        try (file)
        {
            int movieBytes = (int) (file.length() - MOVIE - 8);
            ByteBuffer index = ByteBuffer.allocate(8 + 16 * sizes.size()).order(ByteOrder.LITTLE_ENDIAN);
            index.put(name("idx1")).putInt(16 * sizes.size());
            int offset = 4;
            for (int size : sizes)
            {
                // Every picture stands alone, which is what 0x10 says.
                index.put(name("00dc")).putInt(0x10).putInt(offset).putInt(size);
                offset += 8 + size + size % 2;
            }
            file.write(index.array());
            file.seek(0);
            file.write(header(movieBytes));
        }
        finally
        {
            writer.dispose();
        }
    }

    private byte[] header(int movieBytes) throws IOException
    {
        ByteBuffer header = ByteBuffer.allocate(MOVIE + 12).order(ByteOrder.LITTLE_ENDIAN);
        header.put(name("RIFF")).putInt((int) Math.max(0, file.length() - 8)).put(name("AVI "));
        header.put(name("LIST")).putInt(4 + 64 + 8 + 4 + 64 + 48).put(name("hdrl"));
        header.put(name("avih")).putInt(56).putInt(1_000_000 / framesPerSecond).putInt(largest * framesPerSecond).putInt(0).putInt(0x10).putInt(sizes.size()).putInt(0).putInt(1).putInt(largest)
            .putInt(width).putInt(height).putInt(0).putInt(0).putInt(0).putInt(0);
        header.put(name("LIST")).putInt(4 + 64 + 48).put(name("strl"));
        header.put(name("strh")).putInt(56).put(name("vids")).put(name("MJPG")).putInt(0).putInt(0).putInt(0).putInt(1).putInt(framesPerSecond).putInt(0).putInt(sizes.size()).putInt(largest)
            .putInt(-1).putInt(0).putShort((short) 0).putShort((short) 0).putShort((short) width).putShort((short) height);
        header.put(name("strf")).putInt(40).putInt(40).putInt(width).putInt(height).putShort((short) 1).putShort((short) 24).put(name("MJPG")).putInt(width * height * 3).putInt(0).putInt(0).putInt(0)
            .putInt(0);
        header.put(name("LIST")).putInt(movieBytes).put(name("movi"));
        return header.array();
    }

    private static byte[] name(String fourLetters)
    {
        return fourLetters.getBytes(StandardCharsets.US_ASCII);
    }
}
