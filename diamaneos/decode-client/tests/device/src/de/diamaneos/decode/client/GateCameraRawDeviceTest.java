/* Copyright (C) 2026 DiamaneOS */
package de.diamaneos.decode.client;

import static org.junit.Assert.*;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.DecodeGate;
import android.graphics.ImageDecoder;
import android.media.ThumbnailUtils;
import android.util.Size;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Camera raw files and large streams as stock reads them, gate off and on. A DNG the DNG SDK develops keeps its stored
 * orientation (Skia's SkRawCodec does not turn it, and the camera app turns such thumbnails itself), and at a sample
 * size it is developed smaller by SkRawCodec's whole factor. A size read of a stream reads only the header, so a caller
 * can rewind to a mark: Glide marks 5 MiB, reads the size, rewinds and decodes, and a DNG from the camera is 25 MB.
 */
@RunWith(AndroidJUnit4.class)
public class GateCameraRawDeviceTest {
    private static final int MARK = 5 << 20;

    @Before public void prepare() {
        DecodeGate.setLocal(null);
        DecodeGate.setWaitForTest(30_000L);
        DecodeGate.resetForTest();
    }

    @After public void restore() {
        DecodeGate.setForcedForTest(null);
        DecodeGate.setWaitForTest(null);
        DecodeGate.resetForTest();
    }

    private static void gate(boolean on) {
        DecodeGate.setForcedForTest(on);
        DecodeGate.resetForTest();
    }

    /**
     * A width x height RGGB 12-bit DNG, uncompressed in one strip, with the given orientation (the tags of the decoder
     * VM's warm-up DNG, after the DNG 1.4 specification). No preview: the DNG SDK develops it. Its top left quarter is
     * bright and the rest dark, so a turn shows.
     */
    static byte[] dng(int width, int height, int orientation) {
        final byte[] make = "DiamaneOS\0".getBytes(StandardCharsets.US_ASCII);
        final byte[] model = "test\0\0".getBytes(StandardCharsets.US_ASCII);
        final byte[] unique = "DiamaneOS test\0\0".getBytes(StandardCharsets.US_ASCII);
        final int entries = 24;
        final int makeAt = 8 + 2 + entries * 12 + 4;
        final int modelAt = makeAt + make.length;
        final int uniqueAt = modelAt + model.length;
        final int matrixAt = uniqueAt + unique.length;
        final int neutralAt = matrixAt + 9 * 8;
        final int stripAt = neutralAt + 3 * 8;
        final int stripBytes = width * height * 2;
        final ByteBuffer b = ByteBuffer.allocate(stripAt + stripBytes).order(ByteOrder.LITTLE_ENDIAN);
        b.put((byte) 'I').put((byte) 'I').putShort((short) 42).putInt(8);
        b.putShort((short) entries);
        entry(b, 254, 4, 1, 0);
        entry(b, 256, 4, 1, width);
        entry(b, 257, 4, 1, height);
        shortEntry(b, 258, 1, 16, 0);
        shortEntry(b, 259, 1, 1, 0);
        shortEntry(b, 262, 1, 0x8023, 0);  // CFA
        entry(b, 271, 2, make.length, makeAt);
        entry(b, 272, 2, model.length, modelAt);
        entry(b, 273, 4, 1, stripAt);
        shortEntry(b, 274, 1, orientation, 0);
        shortEntry(b, 277, 1, 1, 0);
        entry(b, 278, 4, 1, height);
        entry(b, 279, 4, 1, stripBytes);
        shortEntry(b, 284, 1, 1, 0);
        shortEntry(b, 33421, 2, 2, 2);  // CFARepeatPatternDim 2 x 2
        bytesEntry(b, 33422, 0, 1, 1, 2);  // CFAPattern RGGB
        bytesEntry(b, 50706, 1, 4, 0, 0);  // DNGVersion 1.4
        bytesEntry(b, 50707, 1, 1, 0, 0);  // DNGBackwardVersion 1.1
        entry(b, 50708, 2, unique.length, uniqueAt);
        entry(b, 50714, 4, 1, 0);  // BlackLevel
        entry(b, 50717, 4, 1, 0xfff);  // WhiteLevel
        entry(b, 50721, 10, 9, matrixAt);  // ColorMatrix1: identity
        entry(b, 50728, 5, 3, neutralAt);  // AsShotNeutral
        shortEntry(b, 50778, 1, 21, 0);  // CalibrationIlluminant1: D65
        b.putInt(0);
        b.put(make).put(model).put(unique);
        for (int i = 0; i < 9; i++) b.putInt(i % 4 == 0 ? 10000 : 0).putInt(10000);
        for (int i = 0; i < 3; i++) b.putInt(1).putInt(1);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                b.putShort((short) (x < width / 2 && y < height / 2 ? 3500 : 300));
            }
        }
        return b.array();
    }

    private static void entry(ByteBuffer b, int tag, int type, int count, int value) {
        b.putShort((short) tag).putShort((short) type).putInt(count).putInt(value);
    }

    private static void shortEntry(ByteBuffer b, int tag, int count, int first, int second) {
        b.putShort((short) tag).putShort((short) 3).putInt(count).putShort((short) first).putShort((short) second);
    }

    private static void bytesEntry(ByteBuffer b, int tag, int b0, int b1, int b2, int b3) {
        b.putShort((short) tag).putShort((short) 1).putInt(4)
                .put((byte) b0).put((byte) b1).put((byte) b2).put((byte) b3);
    }

    /** A JPEG of noise, larger than Glide's mark. */
    private static byte[] largeJpeg() {
        final int w = 2400, h = 1600;
        final int[] pixels = new int[w * h];
        final java.util.Random random = new java.util.Random(6);
        for (int i = 0; i < pixels.length; i++) pixels[i] = 0xff000000 | random.nextInt(0x1000000);
        final Bitmap bitmap = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888);
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 100, out));
        bitmap.recycle();
        return out.toByteArray();
    }

    // The quarter of the image (0 top left, 1 top right, 2 bottom left, 3 bottom right) with the brightest mean.
    private static int brightQuarter(Bitmap bitmap) {
        final Bitmap soft = bitmap.getConfig() == Bitmap.Config.HARDWARE
                ? bitmap.copy(Bitmap.Config.ARGB_8888, false) : bitmap;
        final long[] sums = new long[4];
        final int w = soft.getWidth(), h = soft.getHeight();
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                final int c = soft.getPixel(x, y);
                sums[(y < h / 2 ? 0 : 2) + (x < w / 2 ? 0 : 1)] += ((c >> 16) & 255) + ((c >> 8) & 255) + (c & 255);
            }
        }
        int best = 0;
        for (int i = 1; i < 4; i++) if (sums[i] > sums[best]) best = i;
        return best;
    }

    private static String imageDecoderShape(byte[] bytes) throws IOException {
        final int[] header = new int[2];
        final Bitmap bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes)),
                (decoder, info, source) -> {
                    header[0] = info.getSize().getWidth();
                    header[1] = info.getSize().getHeight();
                    decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                });
        return "header " + header[0] + "x" + header[1] + ", image " + bitmap.getWidth() + "x" + bitmap.getHeight()
                + ", bright quarter " + brightQuarter(bitmap);
    }

    // MediaProvider's thumbnail of an image file: ThumbnailUtils over ImageDecoder, which the camera's gallery shows.
    private static String thumbnailShape(byte[] bytes, int orientation) throws IOException {
        final File file = new File(InstrumentationRegistry.getInstrumentation().getTargetContext().getCacheDir(),
                "raw-" + orientation + ".dng");
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(bytes);
        }
        try {
            final Bitmap thumbnail = ThumbnailUtils.createImageThumbnail(file, new Size(64, 64), null);
            return "thumbnail " + thumbnail.getWidth() + "x" + thumbnail.getHeight() + ", bright quarter "
                    + brightQuarter(thumbnail);
        } finally {
            file.delete();
        }
    }

    @Test public void aDevelopedDngIsTurnedAsStockTurnsIt() throws Exception {
        for (int orientation : new int[] {1, 3, 6, 8}) {
            final byte[] bytes = dng(64, 32, orientation);
            gate(false);
            final String stock = imageDecoderShape(bytes) + "; " + thumbnailShape(bytes, orientation);
            gate(true);
            final String gated = imageDecoderShape(bytes) + "; " + thumbnailShape(bytes, orientation);
            assertEquals("orientation " + orientation, stock, gated);
        }
    }

    // BitmapFactory's decode of a DNG at a sample size: SkRawCodec develops it smaller by a whole factor.
    private static String sampledShape(byte[] bytes, int sample) {
        final BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        final Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
        assertNotNull("sample " + sample, bitmap);
        return "sample " + sample + ": " + bitmap.getWidth() + "x" + bitmap.getHeight() + ", bright quarter "
                + brightQuarter(bitmap);
    }

    @Test public void aSampledDngIsDevelopedAsStockDevelopsIt() throws Exception {
        final byte[] bytes = dng(320, 240, 1);
        for (int sample : new int[] {1, 2, 3, 4}) {
            gate(false);
            final String stock = sampledShape(bytes, sample);
            gate(true);
            assertEquals(stock, sampledShape(bytes, sample));
        }
    }

    // In the stream, the bytes read so far.
    private static final class Counting extends FilterInputStream {
        long read;

        Counting(InputStream in) {
            super(in);
        }

        @Override public int read() throws IOException {
            final int b = super.read();
            if (b >= 0) read++;
            return b;
        }

        @Override public int read(byte[] b, int off, int len) throws IOException {
            final int n = super.read(b, off, len);
            if (n > 0) read += n;
            return n;
        }
    }

    // As Glide's Downsampler: mark, read the size, rewind to the mark, decode sampled.
    private static String markedRead(byte[] bytes, boolean gated) throws IOException {
        gate(gated);
        final Counting counting = new Counting(new ByteArrayInputStream(bytes));
        final BufferedInputStream in = new BufferedInputStream(counting, 64 * 1024);
        in.mark(MARK);
        final BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        assertNull(BitmapFactory.decodeStream(in, null, bounds));
        final long readForSize = counting.read;
        if (gated) {
            // What the decode service looks at of a header (1 MiB) and one buffer fill, never the whole stream.
            assertTrue("a size read took " + readForSize + " bytes of the stream",
                    readForSize <= (1 << 20) + 64 * 1024);
        }
        in.reset();  // IOException "Resetting to invalid mark" when the size read ran past the mark
        final BitmapFactory.Options sampled = new BitmapFactory.Options();
        sampled.inSampleSize = 8;
        final Bitmap bitmap = BitmapFactory.decodeStream(in, null, sampled);
        assertNotNull((gated ? "gated" : "stock") + " decode after the rewind", bitmap);
        return bounds.outMimeType + " " + bounds.outWidth + "x" + bounds.outHeight + ", sampled "
                + bitmap.getWidth() + "x" + bitmap.getHeight();
    }

    @Test public void aSizeReadOfALargeStreamRewindsToGlidesMark() throws Exception {
        final byte[][] images = {dng(2048, 1536, 6), largeJpeg()};
        for (byte[] bytes : images) {
            assertTrue("the image must be larger than the mark: " + bytes.length, bytes.length > MARK);
            assertEquals(markedRead(bytes, false), markedRead(bytes, true));
        }
    }
}
