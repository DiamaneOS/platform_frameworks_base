/* Copyright (C) 2026 DiamaneOS */
package de.diamaneos.decode.client;

import static org.junit.Assert.*;

import android.graphics.Bitmap;
import android.graphics.DecodeGate;
import android.graphics.ImageDecoder;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.Drawable;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/** The header of an image from an InputStream is read the way stock reads it: from a prefix that is no verdict. */
@RunWith(AndroidJUnit4.class)
public class GateStreamHeaderDeviceTest {
    @Before public void gate() {
        DecodeGate.setForcedForTest(true);
        DecodeGate.setWaitForTest(30000L);
        DecodeGate.resetForTest();
    }

    @After public void restore() {
        DecodeGate.setForcedForTest(null);
        DecodeGate.setWaitForTest(null);
        DecodeGate.resetForTest();
    }

    // A GIF of the given frames, each of 12 x 12 pixels in two colours, its pixel data a clear code before every
    // second pixel, so its code width stays at three bits and no dictionary is needed. The first frame's data is
    // longer than the first prefixes the stream is probed with.
    private static byte[] gif(int frames) {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes("GIF89a".getBytes());
        out.writeBytes(new byte[] {12, 0, 12, 0, (byte) 0x80, 0, 0, 0, 0, 0, (byte) 255, (byte) 255, (byte) 255});
        out.writeBytes(new byte[] {0x21, (byte) 0xff, 11});
        out.writeBytes("NETSCAPE2.0".getBytes());
        out.writeBytes(new byte[] {3, 1, 0, 0, 0});
        for (int frame = 0; frame < frames; frame++) {
            out.writeBytes(new byte[] {0x21, (byte) 0xf9, 4, 0, 10, 0, 0, 0});
            out.writeBytes(new byte[] {0x2c, 0, 0, 0, 0, 12, 0, 12, 0, 0, 2});
            final ByteArrayOutputStream bits = new ByteArrayOutputStream();
            int buffer = 0, count = 0;
            final int[] codes = new int[144 / 2 * 3 + 1];
            int n = 0;
            for (int pixel = 0; pixel < 144; pixel += 2) {
                codes[n++] = 4; // clear
                codes[n++] = (pixel + frame) & 1;
                codes[n++] = (pixel + frame + 1) & 1;
            }
            codes[n++] = 5; // end
            for (int i = 0; i < n; i++) {
                buffer |= codes[i] << count;
                count += 3;
                while (count >= 8) {
                    bits.write(buffer & 255);
                    buffer >>= 8;
                    count -= 8;
                }
            }
            if (count > 0) bits.write(buffer & 255);
            final byte[] data = bits.toByteArray();
            for (int at = 0; at < data.length; at += 255) {
                final int size = Math.min(255, data.length - at);
                out.write(size);
                out.write(data, at, size);
            }
            out.write(0);
        }
        out.write(0x3b);
        return out.toByteArray();
    }

    private static android.content.res.Resources resources() {
        return androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().getTargetContext().getResources();
    }

    private static Drawable drawable(byte[] bytes) throws IOException {
        return ImageDecoder.decodeDrawable(ImageDecoder.createSource(resources(), new ByteArrayInputStream(bytes) {
            // Pieces of a few bytes, as a network stream gives them.
            @Override public synchronized int read(byte[] b, int off, int len) {
                return super.read(b, off, Math.min(len, 7));
            }
        }));
    }

    @Test public void anAnimatedGifFromAStreamIsAnimatedAsStock() throws Exception {
        final byte[] bytes = gif(2);
        assertTrue("the frame data must be longer than the first probes", bytes.length > 200);
        DecodeGate.setForcedForTest(false);
        final Drawable stock = drawable(bytes);
        assertTrue(stock instanceof AnimatedImageDrawable);
        DecodeGate.setForcedForTest(true);
        final Drawable gated = drawable(bytes);
        assertTrue("an animated GIF from a stream is decoded as a still", gated instanceof AnimatedImageDrawable);
    }

    @Test public void aStillGifFromAStreamIsStill() throws Exception {
        final Drawable gated = drawable(gif(1));
        assertFalse(gated instanceof AnimatedImageDrawable);
    }

    // A stream of no image: the probes stop at what the service reads of one (1 MiB), not at every doubling of the
    // bytes read up to the decode limit.
    @Test public void aStreamOfNoImageIsProbedOnlyUpToTheServiceLimit() throws Exception {
        final long[] read = {0};
        final InputStream zeros = new InputStream() {
            @Override public int read() {
                read[0]++;
                return 0;
            }

            @Override public int read(byte[] b, int off, int len) {
                if (read[0] >= (40L << 20)) return -1;
                final int n = (int) Math.min(len, (40L << 20) - read[0]);
                java.util.Arrays.fill(b, off, off + n, (byte) 0);
                read[0] += n;
                return n;
            }
        };
        final int before = DecodeGate.countsForTest()[1];
        try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(resources(), zeros));
            fail("a stream of zeros is no image");
        } catch (IOException expected) {
            // refused, as stock refuses it
        }
        assertTrue("probes " + (DecodeGate.countsForTest()[1] - before), DecodeGate.countsForTest()[1] - before <= 18);
        assertTrue("the stream was read on past what the service looks at: " + read[0], read[0] < (4L << 20));
    }
}
