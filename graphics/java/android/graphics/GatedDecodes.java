/*
 * Copyright (C) 2026 DiamaneOS
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package android.graphics;

import android.annotation.Nullable;
import android.graphics.drawable.Drawable;

import java.io.FileDescriptor;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;

/**
 * DiamaneOS: what BitmapFactory, ImageDecoder and BitmapRegionDecoder give in a gated process ({@link DecodeGate}),
 * made from what the VM decoded: the sizes, sample sizes, densities, crops, configs, premultiplication, alpha masks,
 * mutability, reused bitmaps, allocators and post-processing of the APIs are applied here to the VM's pixels, by
 * scaling, cropping and drawing, never by decoding. BitmapFactory and BitmapRegionDecoder give the pixels as stored
 * (never turned or mirrored, as their decoders read them), made from the VM's regions of the stored image, so an image
 * above the VM's pixel limit comes in stripes at full detail. ImageDecoder gives them upright (turned and mirrored as
 * the file asks) and its header shows the upright size: the VM's upright decode, or above the VM's limit the stored
 * stripes turned here. Sample sizes are taken as given and sampled sizes and pixels are Android's: the codec's for a
 * whole image (JPEG scaled by its DCT and rounded up, WebP to the nearest size, others down) and a region rounded down,
 * every sample-th pixel of a JPEG's DCT scale or of a PNG, WebP scaled by libwebp. A header is the VM's probe. An
 * opaque image is marked as one (no alpha), so a preferred RGB_565 applies only to it, as in Android. ImageDecoder's
 * animated drawable is an AnimatedImageDrawable backed by checked VM frames ({@link GatedAnimation}).
 * Nine-patch chunks are not read: such an
 * image is a plain bitmap. At most {@link #MAX_OUTPUT_PIXELS} are made for one image.
 */
final class GatedDecodes {
    /** A decode makes at most this many pixels, the stored stripes it is made from included. */
    static final long MAX_OUTPUT_PIXELS = 8L * DecodeGate.MAX_VM_PIXELS;
    /** An animation with a post-processor is drawn at its size: all its frames at most this many bytes. */
    static final long MAX_ANIMATION_BYTES = 32L * 1024 * 1024;

    private GatedDecodes() {
    }

    // BitmapFactory

    static Bitmap bitmapFactory(byte[] data, int offset, int length, @Nullable BitmapFactory.Options opts) {
        try (DecodeGate.Op op = DecodeGate.begin();
                DecodeGate.Bytes bytes = GateInput.of(op, data, offset, length)) {
            return retained(bitmapFactory(op, bytes, null, opts), opts);
        } catch (DecodeGate.Failure | OutOfMemoryError e) {
            if (e instanceof OutOfMemoryError) DecodeGate.notNow("no memory for the image");
            return failedBitmap(opts);
        }
    }

    static Bitmap bitmapFactory(InputStream in, @Nullable Rect outPadding, @Nullable BitmapFactory.Options opts) {
        try (DecodeGate.Op op = DecodeGate.begin()) {
            if (opts != null && opts.inJustDecodeBounds && !op.critical) return factoryBounds(op, in, outPadding, opts);
            try (DecodeGate.Bytes bytes = GateInput.of(op, in)) {
                return retained(bitmapFactory(op, bytes, outPadding, opts), opts);
            }
        } catch (DecodeGate.Failure | OutOfMemoryError e) {
            if (e instanceof OutOfMemoryError) DecodeGate.notNow("no memory for the image");
            return failedBitmap(opts);
        }
    }

    /**
     * The size of a stream's image read as stock's codec reads it: from the header at its start, probed as the stream
     * is read on (as ImageDecoder's header), never from the whole stream. A caller may mark the stream, ask for the
     * size and rewind to the mark (Glide marks 5 MiB), so a size read never runs past what the header needs.
     */
    private static Bitmap factoryBounds(DecodeGate.Op op, InputStream in, @Nullable Rect outPadding,
            BitmapFactory.Options opts) throws DecodeGate.Failure {
        DecodeGate.mayAsk();
        try (GateInput.HeaderStream stream = new GateInput.HeaderStream(in)) {
            DecodeGate.Failure last = null;
            while (stream.next()) {
                if (!stream.canProbe()) continue;
                try (DecodeGate.Bytes prefix = stream.prefix()) {
                    final DecodeGate.Info info;
                    try {
                        op.headerPrefix = true;
                        info = DecodeGate.probe(op, prefix, false);
                    } catch (DecodeGate.Failure e) {
                        // A prefix may end before the codec's header does. A transport or resource failure stops here.
                        if (stream.completeHeader()
                                || !e.refused && e.sourceError != ImageDecoder.DecodeException.SOURCE_INCOMPLETE) {
                            throw e;
                        }
                        last = e;
                        continue;
                    } finally {
                        op.headerPrefix = false;
                    }
                    return bitmapFactory(op, prefix, info, outPadding, opts);
                }
            }
            throw last != null ? last : DecodeGate.failed(true, "no image header");
        }
    }

    static Bitmap bitmapFactory(FileDescriptor fd, @Nullable Rect outPadding,
            @Nullable BitmapFactory.Options opts) {
        try (DecodeGate.Op op = DecodeGate.begin(); DecodeGate.Bytes bytes = GateInput.of(op, fd, -1, -1)) {
            return retained(bitmapFactory(op, bytes, outPadding, opts), opts);
        } catch (DecodeGate.Failure | OutOfMemoryError e) {
            if (e instanceof OutOfMemoryError) DecodeGate.notNow("no memory for the image");
            return failedBitmap(opts);
        }
    }

    static Bitmap bitmapFactory(String path, @Nullable BitmapFactory.Options opts) {
        try (DecodeGate.Op op = DecodeGate.begin();
                GateInput.Acquired input = GateInput.acquireFile(op, new java.io.File(path))) {
            if (input.stream != null) return DecodeGate.trustedBitmap(input.stream.getFD(), opts);
            return retained(bitmapFactory(op, input.bytes, null, opts), opts);
        } catch (DecodeGate.Failure | IOException | RuntimeException | OutOfMemoryError e) {
            if (e instanceof OutOfMemoryError) DecodeGate.notNow("no memory for the image");
            return failedBitmap(opts);
        }
    }

    static Movie movie(String path) {
        try (DecodeGate.Op op = DecodeGate.begin();
                GateInput.Acquired input = GateInput.acquireFile(op, new java.io.File(path))) {
            return input.stream != null ? DecodeGate.trustedMovie(input.stream) : movie(op, input.bytes);
        } catch (DecodeGate.Failure | IOException | RuntimeException | OutOfMemoryError e) {
            return null;
        }
    }

    static Movie movie(InputStream input) {
        try (DecodeGate.Op op = DecodeGate.begin(); DecodeGate.Bytes bytes = GateInput.of(op, input)) {
            return movie(op, bytes);
        } catch (DecodeGate.Failure | IOException | RuntimeException | OutOfMemoryError e) {
            return null;
        }
    }

    static Movie movie(byte[] data, int offset, int length) {
        try (DecodeGate.Op op = DecodeGate.begin(); DecodeGate.Bytes bytes = GateInput.of(op, data, offset, length)) {
            return movie(op, bytes);
        } catch (DecodeGate.Failure | IOException | RuntimeException | OutOfMemoryError e) {
            return null;
        }
    }

    private static Movie movie(DecodeGate.Op op, DecodeGate.Bytes bytes)
            throws DecodeGate.Failure, ImageDecoder.DecodeException {
        final DecodeGate.Info info = DecodeGate.probe(op, bytes, true);
        if (!"image/gif".equals(info.mimeType)) return null;
        final Header header = new Header(op, bytes, info);
        return new GatedMovie(heldAnimation(header));
    }

    private static Bitmap retained(Bitmap bitmap, BitmapFactory.Options options) throws DecodeGate.Failure {
        return options != null && options.inBitmap == bitmap ? bitmap : retained(bitmap);
    }

    private static Bitmap retained(Bitmap bitmap) throws DecodeGate.Failure {
        if (bitmap == null) return null;
        try {
            DecodeMemory.keep(bitmap);
            return bitmap;
        } catch (DecodeMemory.NoRoomException e) {
            DecodeMemory.recycle(bitmap, null);
            throw e.later ? DecodeGate.notNow(e.getMessage()) : DecodeGate.failed(true, e.getMessage());
        } catch (OutOfMemoryError e) {
            DecodeMemory.recycle(bitmap, null);
            throw DecodeGate.notNow("no memory to retain the image");
        }
    }

    private static Bitmap failedBitmap(BitmapFactory.Options opts) {
        if (opts != null) {
            opts.outWidth = -1;
            opts.outHeight = -1;
            opts.outMimeType = null;
            opts.outConfig = null;
            opts.outColorSpace = null;
        }
        return null;
    }

    private static Bitmap bitmapFactory(DecodeGate.Op op, DecodeGate.Bytes bytes, Rect outPadding,
            BitmapFactory.Options opts) throws DecodeGate.Failure {
        return bitmapFactory(op, bytes, DecodeGate.probe(op, bytes, false), outPadding, opts);
    }

    private static Bitmap bitmapFactory(DecodeGate.Op op, DecodeGate.Bytes bytes, DecodeGate.Info info,
            Rect outPadding, BitmapFactory.Options opts) throws DecodeGate.Failure {
        final ColorSpace requestedColor = opts != null
                && !(opts.inPreferredConfig == Bitmap.Config.ALPHA_8 && bytes.singleChannel())
                ? opts.inPreferredColorSpace : null;
        // As BitmapFactory: the sample size as given, the size its codec samples to, or with the density's scale the
        // size rounded down and scaled.
        final boolean packedAvif = info.bitDepth == 10 && "image/avif".equals(info.mimeType)
                && opts != null && !opts.inPremultiplied && opts.inPreferredConfig != Bitmap.Config.RGBA_F16
                && (info.hasAlpha || opts.inPreferredConfig != Bitmap.Config.RGB_565);
        final int sample = opts != null && opts.inSampleSize > 1 ? opts.inSampleSize : 1;
        int width = packedAvif ? Math.max(1, Math.round(info.width * (1.0f / sample))) : codecSampled(info.mimeType, info.width, sample);
        int height = packedAvif ? Math.max(1, Math.round(info.height * (1.0f / sample))) : codecSampled(info.mimeType, info.height, sample);
        if (opts != null && opts.inScaled && opts.inDensity != 0 && opts.inTargetDensity != 0
                && opts.inDensity != opts.inTargetDensity && opts.inDensity != opts.inScreenDensity) {
            final float scale = (float) opts.inTargetDensity / opts.inDensity;
            width = Math.max(1, (int) ((packedAvif ? width : info.width / sample) * scale + 0.5f));
            height = Math.max(1, (int) ((packedAvif ? height : info.height / sample) * scale + 0.5f));
        }
        if (opts != null) {
            opts.outWidth = width;
            opts.outHeight = height;
            opts.outMimeType = info.mimeType;
            opts.outConfig = factoryConfig(info, opts, bytes);
            final ColorSpace outputColor = requestedColor != null ? requestedColor : info.colorSpace;
            opts.outColorSpace = opts.outConfig == Bitmap.Config.ALPHA_8 ? null
                    : opts.outConfig == Bitmap.Config.RGBA_F16 ? GateWidePixels.outputColor(outputColor)
                    : outputColor;
            if (opts.inJustDecodeBounds) {
                return null;
            }
        }
        if ((long) width * height > MAX_OUTPUT_PIXELS) {
            throw DecodeGate.failed(true, "larger than the gate makes");
        }
        final int storedSample = storedSample(info, sample);
        final boolean hdrFormat = "image/jpeg".equals(info.mimeType);
        final boolean wide = info.bitDepth > 8;
        final long storedPixels = (long) roundedUp(info.width, storedSample)
                * roundedUp(info.height, storedSample);
        final boolean large = storedPixels > DecodeGate.MAX_VM_PIXELS
                || (long) width * height > DecodeGate.MAX_VM_PIXELS;
        Bitmap bitmap = null;
        Bitmap result = null;
        try {
            if (opts != null && !opts.inPremultiplied && (info.hasAlpha || packedAvif)) {
                bitmap = GateFactoryStraight.decode(new Header(op, bytes, info, true), storedSample,
                        packedAvif ? Math.max(1, Math.round(info.width * (1.0f / storedSample))) : codecSampled(info.mimeType, info.width, storedSample),
                        packedAvif ? Math.max(1, Math.round(info.height * (1.0f / storedSample))) : codecSampled(info.mimeType, info.height, storedSample), width, height,
                        requestedColor, info.colorSpace, factoryConfig(info, null, bytes), opts);
                if (bitmap == null) return null;
                GatePartialImages.bitmapFactory(op.sourceError);
                if (outPadding != null) outPadding.set(-1, -1, -1, -1);
                opts.outConfig = bitmap.getConfig();
                opts.outColorSpace = bitmap.getColorSpace();
                return result = bitmap;
            }
            if ((long) width * height > DecodeGate.MAX_VM_PIXELS && hdrFormat && opts != null
                    && opts.inPreferredConfig == Bitmap.Config.HARDWARE && opts.inBitmap == null
                    && !opts.inMutable && GateLargeHardware.supportsColor(requestedColor)) {
                bitmap = GateLargeHardware.decode(op, bytes, info.width, info.height, storedSample,
                        width, height, 0, false, requestedColor, !info.plainJpegHeader, true, false, info.plainJpegHeader);
                if (bitmap != null) {
                    GatePartialImages.bitmapFactory(op.sourceError);
                    if (outPadding != null) outPadding.set(-1, -1, -1, -1);
                    opts.outConfig = bitmap.getConfig();
                    opts.outColorSpace = bitmap.getColorSpace();
                    return result = bitmap;
                }
            }
            if (wide) {
                op.checkFit(bytes.reserved() + GateWidePixels.peakBytes(width, height,
                        opts != null && (opts.inBitmap != null || opts.inPreferredConfig == Bitmap.Config.HARDWARE)));
                bitmap = GateWidePixels.decode(op, bytes, info.width, info.height, storedSample, width, height,
                        0, false, info.mimeType, requestedColor);
                bitmap.setHasAlpha(info.hasAlpha);
            } else {
            op.checkFit(bytes.reserved() + (large
                    ? GateLargePixels.peakBytes(width, height, finalBytesPerPixel(opts),
                            opts != null && opts.inBitmap != null, hdrFormat)
                    : peakBytes(storedPixels, (long) width * height, finalBytesPerPixel(opts))
                            + (hdrFormat ? GateGainmaps.extraBytes(width, height) : 0)));
            bitmap = large ? GateLargePixels.decode(op, bytes, 0, 0, info.width, info.height,
                    storedSample, width, height, 0, false, requestedColor, false, info.plainJpegHeader)
                    : exactly(stored(op, bytes, info.width, info.height, storedSample), width, height);
            }
            // DiamaneOS: regions carry stored base pixels, the whole-image reply supplies the checked gain map.
            try {
                if (hdrFormat && (!info.plainJpegHeader || bitmap.hasGainmap())) GateGainmaps.attach(op, bytes, bitmap, true, info.width, info.height);
            } catch (DecodeGate.Failure e) {
                bitmap.recycle();
                throw e;
            }
            GatePartialImages.bitmapFactory(op.sourceError);
            markOpaque(bitmap, info.mimeType, info.hasAlpha);
            final Bitmap.Config outputConfig = factoryConfig(info, opts, bytes);
            bitmap = GateImageSettings.convert(bitmap, requestedColor,
                    outputConfig == Bitmap.Config.HARDWARE || outputConfig == Bitmap.Config.ALPHA_8
                            ? bitmap.getConfig() : outputConfig);
            if (opts != null && !opts.inPremultiplied) {
                bitmap = unpremultiplied(bitmap);
            }
            bitmap = configured(bitmap, opts, bytes);
            if (bitmap == null) {
                return null; // The reused bitmap could not take it: BitmapFactory says so.
            }
            if (outPadding != null) {
                outPadding.set(-1, -1, -1, -1);
            }
            if (opts != null) {
                opts.outConfig = bitmap.getConfig();
                opts.outColorSpace = bitmap.getColorSpace();
            }
            return result = bitmap;
        } finally {
            DecodeMemory.recycle(bitmap, result);
        }
    }

    private static Bitmap.Config factoryConfig(DecodeGate.Info info, BitmapFactory.Options opts,
            DecodeGate.Bytes bytes) {
        final Bitmap.Config wanted = opts == null || opts.inPreferredConfig == null
                ? Bitmap.Config.ARGB_8888 : opts.inPreferredConfig;
        if (wanted == Bitmap.Config.HARDWARE) return wanted;
        if (wanted == Bitmap.Config.ALPHA_8 && bytes.singleChannel()) return Bitmap.Config.ALPHA_8;
        if (wanted == Bitmap.Config.RGB_565 && !info.hasAlpha) return Bitmap.Config.RGB_565;
        if (wanted == Bitmap.Config.RGBA_F16) return Bitmap.Config.RGBA_F16;
        if (info.bitDepth == 10 && "image/avif".equals(info.mimeType)) return Bitmap.Config.RGBA_1010102;
        if (info.bitDepth > 8) return Bitmap.Config.RGBA_F16;
        return Bitmap.Config.ARGB_8888;
    }

    // The VM's sample size for the stored pixels of a BitmapFactory decode: the caller's (at most the VM's largest),
    // larger when the stored pixels would be more than the gate makes.
    private static int storedSample(DecodeGate.Info info, int sample) {
        int s = Math.min(sample, DecodeGate.MAX_REGION_SAMPLE);
        while (s < DecodeGate.MAX_REGION_SAMPLE
                && (long) roundedUp(info.width, s) * roundedUp(info.height, s) > MAX_OUTPUT_PIXELS) {
            s++;
        }
        return s;
    }

    private static Bitmap stored(DecodeGate.Op op, DecodeGate.Bytes bytes, int width, int height, int sample)
            throws DecodeGate.Failure {
        return stored(op, bytes, 0, 0, width, height, sample);
    }

    /**
     * A conservative ceiling for a decode, checked before it allocates ({@link DecodeMemory}): {@code stored}
     * pixels as the VM gives them (one answer and its copy, or the whole image and one stripe's answer and copy), the
     * {@code target} pixels in ARGB as it is scaled, cropped or unpremultiplied (the step's source and its result), and
     * a requested conversion at {@code finalBytesPerPixel}. Private working pixels are frozen without a copy.
     * Each step gives back its source before the next one.
     */
    static long peakBytes(long stored, long target, int finalBytesPerPixel) {
        return peakBytes(stored, target, finalBytesPerPixel, true);
    }

    static long peakBytes(long stored, long target, int finalBytesPerPixel, boolean scaled) {
        final long vm = Math.min(stored, DecodeGate.MAX_VM_PIXELS) * 4;
        final long storing = stored > DecodeGate.MAX_VM_PIXELS ? stored * 4 + 2 * vm : 2 * vm;
        final long scaling = scaled ? stored * 4 + target * 4 : storing;
        final long finishing = target * 4 + (finalBytesPerPixel != 4 ? target * Math.max(1, finalBytesPerPixel) : 0);
        return Math.max(storing, Math.max(scaling, finishing));
    }

    // Bytes per pixel of what a BitmapFactory call hands out.
    private static int finalBytesPerPixel(BitmapFactory.Options opts) {
        final Bitmap.Config want = opts != null && opts.inPreferredConfig != null ? opts.inPreferredConfig : null;
        return want == Bitmap.Config.RGBA_F16 ? 8 : want == Bitmap.Config.RGB_565 ? 2
                : want == Bitmap.Config.ALPHA_8 ? 1 : 4;
    }

    /**
     * The part {@code left}, {@code top}, {@code width} x {@code height} of the image as the file stores it (never
     * turned or mirrored), sampled by {@code sample} as Android's region decoder samples it (the VM's region
     * operation: at most ceil(width / sample) x ceil(height / sample)), from the VM's regions: one, or stripes of at
     * most the VM's pixel limit each. Stripes are of nearly the same height and each a whole number of samples tall
     * but the last, so their sampled rows are the rows of the whole part.
     */
    private static Bitmap stored(DecodeGate.Op op, DecodeGate.Bytes bytes, int left, int top, int width, int height,
            int sample) throws DecodeGate.Failure {
        final int outW = roundedUp(width, sample);
        final int outH = roundedUp(height, sample);
        if ((long) outW * outH > MAX_OUTPUT_PIXELS) {
            throw DecodeGate.failed(true, "larger than the gate makes");
        }
        if ((long) outW * outH <= DecodeGate.MAX_VM_PIXELS) {
            return DecodeGate.region(op, bytes, left, top, width, height, sample);
        }
        final int most = Math.max(1, DecodeGate.MAX_VM_PIXELS / outW); // output rows a stripe may have
        final int stripes = (outH + most - 1) / most;
        Bitmap whole = null;
        Canvas canvas = null;
        final Paint copy = new Paint();
        copy.setBlendMode(BlendMode.SRC);
        int y = 0; // of the part, in stored pixels
        int made = 0; // rows of the output so far
        for (int i = 0; i < stripes && y < height; i++) {
            final int rows = outH / stripes + (i < outH % stripes ? 1 : 0); // of the output, this stripe
            final int tall = Math.min(rows * sample, height - y);
            final Bitmap stripe;
            try {
                stripe = DecodeGate.region(op, bytes, left, top + y, width, tall, sample);
            } catch (DecodeGate.Failure e) {
                if (whole != null) {
                    GatePixels.releaseCanvas(canvas);
                    whole.recycle();
                }
                throw e;
            }
            if (whole == null) {
                whole = GatePixels.blank(stripe.getWidth(), outH, Bitmap.Config.ARGB_8888, true,
                        GateColorSpaces.nativeOf(stripe));
                canvas = new Canvas(whole);
            }
            if (stripe.getWidth() != whole.getWidth() || made + stripe.getHeight() > outH) {
                stripe.recycle();
                GatePixels.releaseCanvas(canvas);
                whole.recycle();
                throw DecodeGate.failed(false, "bad region stripe");
            }
            canvas.drawBitmap(stripe, 0, made, copy);
            made += stripe.getHeight();
            stripe.recycle();
            y += tall;
        }
        GatePixels.releaseCanvas(canvas);
        if (made < outH) {
            // The sampled height rounds down: the rows past it were never drawn.
            whole.reconfigure(whole.getWidth(), made, Bitmap.Config.ARGB_8888);
        }
        return whole;
    }

    // n / sample rounded up and down (at least 1), and as a codec samples it for ImageDecoder and whole regions.
    static int roundedUp(int n, int sample) {
        return (int) (((long) n + sample - 1) / sample);
    }

    static int roundedDown(int n, int sample) {
        return Math.max(1, n / sample);
    }

    static int codecSampled(String mimeType, int n, int sample) {
        if (sample <= 1) {
            return n;
        }
        if ("image/jpeg".equals(mimeType)) {
            // libjpeg scales by 1/2, 1/4 and 1/8 (rounding up), Skia samples what is left (rounding down).
            for (int native_ : new int[] {8, 4, 2}) {
                if (sample % native_ == 0) {
                    return roundedDown(roundedUp(n, native_), sample / native_);
                }
            }
            return roundedDown(n, sample);
        }
        if ("image/webp".equals(mimeType)) {
            // SkScalingCodec: the scale in float, rounded to the nearest pixel.
            return Math.max(1, (int) Math.floor((1.0f / sample) * n + 0.5f));
        }
        return roundedDown(n, sample);
    }

    // Marks an image opaque as Android's decoders do: from the encoded alpha the VM probe reports (stock gives an
    // RGBA PNG alpha even when every pixel is opaque, BitmapFactory.cpp and ImageDecoder.cpp through the codec's
    // computeOutputAlphaType). GIF and ICO, whose probe reports no encoded alpha, are judged from their pixels, a
    // stripe of rows at a time.
    private static void markOpaque(Bitmap bitmap, String mimeType, boolean encodedAlpha) throws DecodeGate.Failure {
        if (!bitmap.hasAlpha() || bitmap.getConfig() != Bitmap.Config.ARGB_8888) {
            return;
        }
        final boolean pixelsDecide = "image/gif".equals(mimeType) || "image/x-ico".equals(mimeType);
        if (!pixelsDecide && encodedAlpha && !"image/jpeg".equals(mimeType)) return;
        if (pixelsDecide) {
            final int w = bitmap.getWidth();
            final int h = bitmap.getHeight();
            final int rows = Math.max(1, Math.min(h, 256 * 1024 / w));
            try (DecodeMemory.Reservation scratch = GatePixels.scratch((long) w * rows * 4)) {
                final int[] colors = new int[w * rows];
                for (int y = 0; y < h; y += rows) {
                    final int n = Math.min(rows, h - y);
                    bitmap.getPixels(colors, 0, w, 0, y, w, n);
                    for (int i = 0; i < w * n; i++) {
                        if ((colors[i] >>> 24) != 0xff) return;
                    }
                }
            }
        }
        bitmap.setHasAlpha(false);
    }

    // The options' config, mutability and reused bitmap applied to a software bitmap of the VM's pixels.
    private static Bitmap configured(Bitmap bitmap, BitmapFactory.Options opts, DecodeGate.Bytes bytes) throws DecodeGate.Failure {
        final Bitmap.Config preferred = opts != null && opts.inPreferredConfig != null
                ? opts.inPreferredConfig : Bitmap.Config.ARGB_8888;
        final Bitmap.Config want = preferred == Bitmap.Config.ARGB_4444 ? Bitmap.Config.ARGB_8888 : preferred;
        final boolean mutable = opts != null && opts.inMutable;
        if (opts != null && opts.inBitmap != null) {
            try {
                return into(bitmap, opts.inBitmap);
            } finally {
                DecodeMemory.recycle(bitmap, opts.inBitmap);
            }
        }
        if (want == Bitmap.Config.HARDWARE) {
            final Bitmap hardware = GatePixels.preferredHardware(bitmap);
            if (hardware == null) return immutable(bitmap);
            DecodeMemory.recycle(bitmap, hardware);
            return hardware;
        }
        if (want == Bitmap.Config.ALPHA_8) {
            // As Android decodes only a one-channel image (grey PNG, grey JPEG) into an alpha mask, others in colour.
            final Bitmap mask = bytes.singleChannel() ? greyAsAlpha(bitmap, mutable) : null;
            if (mask != null) {
                return mask;
            }
        } else if (want != bitmap.getConfig() && want != Bitmap.Config.ARGB_8888
                && (want != Bitmap.Config.RGB_565 || !bitmap.hasAlpha())) {
            // RGB_565 only for an opaque image, as Android keeps the alpha of others in full colour.
            final Bitmap copy = GatePixels.copy(bitmap, want, mutable);
            if (copy != null) {
                DecodeMemory.recycle(bitmap, copy);
                return mutable ? copy : immutable(copy);
            }
        }
        if (mutable && !bitmap.isMutable()) {
            final Bitmap copy = GatePixels.copy(bitmap, bitmap.getConfig(), true);
            DecodeMemory.recycle(bitmap, copy);
            return copy;
        }
        return mutable ? bitmap : immutable(bitmap);
    }

    // Draws {@code bitmap} into the caller's reused bitmap, as BitmapFactory decodes into it, or null when it cannot.
    // As BitmapFactory, clear the previous gain map before installing this image's checked map.
    private static Bitmap into(Bitmap bitmap, Bitmap reused) {
        if (reused.isRecycled()) {
            return null;
        }
        reused.setGainmap(null);
        if (!reused.isMutable() || reused.getConfig() == Bitmap.Config.HARDWARE) {
            return null;
        }
        final Bitmap.Config config = reused.getConfig() != null ? reused.getConfig() : Bitmap.Config.ARGB_8888;
        final int bytesPerPixel = config == Bitmap.Config.RGBA_F16 ? 8
                : config == Bitmap.Config.ALPHA_8 ? 1
                : config == Bitmap.Config.RGB_565 ? 2 : 4;
        if ((long) bitmap.getWidth() * bitmap.getHeight() * bytesPerPixel > reused.getAllocationByteCount()) {
            return null;
        }
        try {
            reused.reconfigure(bitmap.getWidth(), bitmap.getHeight(), config);
        } catch (IllegalArgumentException | IllegalStateException e) {
            return null;
        }
        reused.eraseColor(Color.TRANSPARENT);
        final Canvas canvas = new Canvas(reused);
        try {
            canvas.drawBitmap(bitmap, 0, 0, null);
        } finally {
            GatePixels.releaseCanvas(canvas);
        }
        // DiamaneOS: a reused output receives this image's map after its previous map was cleared.
        reused.setGainmap(bitmap.getGainmap());
        return reused;
    }

    // Finalize exclusively owned working pixels, as the APIs return immutable results by default.
    private static Bitmap immutable(Bitmap bitmap) throws DecodeGate.Failure {
        if (!bitmap.isMutable()) {
            return bitmap;
        }
        bitmap.freezeForDecodeGate();
        return bitmap;
    }

    // Rows per block of the conversions below: about 256 K pixels at a time, never the whole image in one array.
    private static int blockRows(int width, int height) {
        return Math.max(1, Math.min(height, 256 * 1024 / Math.max(1, width)));
    }

    // The same colours with their alpha not multiplied in, as Android's decoders give them when asked. Converted a
    // block of rows at a time, the source given back after.
    private static Bitmap unpremultiplied(Bitmap bitmap) throws DecodeGate.Failure {
        if (!bitmap.hasAlpha() || bitmap.getConfig() != Bitmap.Config.ARGB_8888) {
            return bitmap;
        }
        final int w = bitmap.getWidth();
        final int h = bitmap.getHeight();
        final Bitmap out = GatePixels.blank(w, h, Bitmap.Config.ARGB_8888, true, GateColorSpaces.nativeOf(bitmap));
        try {
            out.setPremultiplied(false);
            final int rows = blockRows(w, h);
            try (DecodeMemory.Reservation scratch = GatePixels.scratch((long) w * rows * 4)) {
                final int[] colors = new int[w * rows];
                for (int y = 0; y < h; y += rows) {
                    final int n = Math.min(rows, h - y);
                    bitmap.getPixels(colors, 0, w, 0, y, w, n);
                    out.setPixels(colors, 0, w, 0, y, w, n);
                }
            }
            out.setGainmap(bitmap.getGainmap());
            DecodeMemory.recycle(bitmap, out);
            return out;
        } catch (DecodeGate.Failure | RuntimeException | Error e) {
            DecodeMemory.recycle(out, bitmap);
            throw e;
        }
    }

    // A one-channel image's grey as an ALPHA_8 mask (Android's alpha mask), else null. Callers check the encoding.
    // Read and written a block of rows at a time.
    private static Bitmap greyAsAlpha(Bitmap bitmap, boolean mutable) throws DecodeGate.Failure {
        if (bitmap.hasAlpha() || bitmap.getConfig() != Bitmap.Config.ARGB_8888) {
            return null;
        }
        final int w = bitmap.getWidth();
        final int h = bitmap.getHeight();
        final int rows = blockRows(w, h);
        try (DecodeMemory.Reservation scratch = GatePixels.scratch((long) w * rows * 5)) {
            final int[] colors = new int[w * rows];
            for (int y = 0; y < h; y += rows) {
                final int n = Math.min(rows, h - y);
                bitmap.getPixels(colors, 0, w, 0, y, w, n);
                for (int i = 0; i < w * n; i++) {
                    final int c = colors[i];
                    final int r = (c >> 16) & 0xff;
                    if (r != ((c >> 8) & 0xff) || r != (c & 0xff) || (c >>> 24) != 0xff) return null;
                }
            }
            final Bitmap mask = GatePixels.blank(w, h, Bitmap.Config.ALPHA_8, true, null);
            Bitmap block = null;
            try {
                block = GatePixels.blank(w, rows, Bitmap.Config.ALPHA_8, true, null);
                final byte[] alpha = new byte[w * rows];
                final Canvas canvas = new Canvas(mask);
                final Paint copy = new Paint();
                copy.setBlendMode(BlendMode.SRC);
                try {
                    for (int y = 0; y < h; y += rows) {
                        final int n = Math.min(rows, h - y);
                        bitmap.getPixels(colors, 0, w, 0, y, w, n);
                        for (int i = 0; i < w * n; i++) alpha[i] = (byte) (colors[i] >> 16);
                        block.copyPixelsFromBuffer(ByteBuffer.wrap(alpha));
                        canvas.drawBitmap(block, new Rect(0, 0, w, n), new Rect(0, y, w, y + n), copy);
                    }
                } finally {
                    GatePixels.releaseCanvas(canvas);
                }
                final Bitmap result = mutable ? mask : immutable(mask);
                DecodeMemory.recycle(bitmap, result);
                return result;
            } catch (DecodeGate.Failure | RuntimeException | Error e) {
                DecodeMemory.recycle(mask, null);
                throw e;
            } finally {
                DecodeMemory.recycle(block, null);
            }
        }
    }

    // {@code bitmap} at exactly {@code width} x {@code height} (the VM fits the box keeping the shape and rounds).
    // The source is given back once scaled.
    private static Bitmap exactly(Bitmap bitmap, int width, int height) throws DecodeGate.Failure {
        if (bitmap.getWidth() == width && bitmap.getHeight() == height) {
            return bitmap;
        }
        final Bitmap scaled = GatePixels.scale(bitmap, Math.max(1, width), Math.max(1, height));
        DecodeMemory.recycle(bitmap, scaled);
        return scaled;
    }

    // ImageDecoder

    /**
     * What an ImageDecoder of the VM holds: the call (its time from the source's open, its memory), the bytes and
     * their header, sizes upright, and the file's orientation.
     */
    static final class Header implements AutoCloseable {
        final DecodeGate.Op op;
        DecodeGate.Bytes bytes;
        GateInput.HeaderStream stream;
        final int width;
        final int height;
        final String mimeType;
        final boolean animated;
        final int storedWidth;
        final int storedHeight;
        final int rotation;
        final boolean mirrored;
        final ColorSpace colorSpace;
        final int bitDepth;
        final boolean hasAlpha;
        final boolean plainJpegHeader;
        boolean packedAvif;

        Header(DecodeGate.Op op, DecodeGate.Bytes bytes, DecodeGate.Info info) {
            this(op, bytes, info, false);
        }

        Header(DecodeGate.Op op, DecodeGate.Bytes bytes, DecodeGate.Info info, boolean stored) {
            this.op = op;
            this.bytes = bytes;
            final boolean turned = !stored && (info.rotation == 90 || info.rotation == 270);
            this.width = turned ? info.height : info.width;
            this.height = turned ? info.width : info.height;
            this.storedWidth = info.width;
            this.storedHeight = info.height;
            this.rotation = stored ? 0 : info.rotation;
            this.mirrored = !stored && info.mirrored;
            this.bitDepth = info.bitDepth;
            this.hasAlpha = info.hasAlpha;
            this.plainJpegHeader = info.plainJpegHeader;
            this.colorSpace = info.bitDepth > 8 ? GateWidePixels.outputColor(info.colorSpace) : info.colorSpace;
            this.mimeType = info.mimeType != null ? info.mimeType : "image/unknown";
            this.animated = info.animated && ("image/gif".equals(mimeType) || "image/webp".equals(mimeType)
                    || "image/avif".equals(mimeType) || "image/heif".equals(mimeType));
        }

        @Override
        public void close() {
            if (stream != null) stream.close();
            bytes.close();
            op.close();
        }

        void finishInput() throws DecodeGate.Failure {
            if (stream == null) return;
            // The listener's options have been applied before the remaining stream read.
            bytes.close();
            bytes = stream.finish();
            stream.close();
            stream = null;
        }
    }

    // The reading a header starts with, given the call.
    private interface Input {
        DecodeGate.Bytes read(DecodeGate.Op op) throws DecodeGate.Failure;
    }

    private static Header header(Input input, ImageDecoder.Source source) throws IOException {
        final DecodeGate.Op op = DecodeGate.begin();
        try {
            return header(op, input.read(op), source);
        } catch (DecodeGate.Failure e) {
            op.close();
            throw headerException(e, source);
        } catch (OutOfMemoryError e) {
            op.close();
            throw decodeException(DecodeGate.notNow("no memory for the image header"), source);
        } catch (RuntimeException | Error e) {
            op.close();
            throw e;
        }
    }

    static Header header(byte[] data, int offset, int length, ImageDecoder.Source source)
            throws IOException {
        return header(op -> GateInput.of(op, data, offset, length), source);
    }

    static Header header(ByteBuffer buffer, ImageDecoder.Source source) throws IOException {
        return header(op -> GateInput.of(op, buffer), source);
    }

    static Header header(InputStream in, ImageDecoder.Source source) throws IOException {
        final DecodeGate.Op op = DecodeGate.begin();
        if (op.critical) {
            try {
                return header(op, GateInput.of(op, in), source);
            } catch (DecodeGate.Failure e) {
                op.close();
                throw headerException(e, source);
            } catch (OutOfMemoryError e) {
                op.close();
                throw decodeException(DecodeGate.notNow("no memory for the image header"), source);
            } catch (RuntimeException | Error e) {
                op.close();
                throw e;
            }
        }
        GateInput.HeaderStream stream = null;
        DecodeGate.Bytes prefix = null;
        // A GIF's header from a prefix, kept while the stream is read on for its second frame's header.
        DecodeGate.Bytes kept = null;
        DecodeGate.Info keptInfo = null;
        try {
            DecodeGate.mayAsk();
            stream = new GateInput.HeaderStream(in);
            DecodeGate.Failure last = null;
            while (stream.next()) {
                if (!stream.canProbe()) continue;
                prefix = stream.prefix();
                final DecodeGate.Info info;
                try {
                    op.headerPrefix = true;
                    info = DecodeGate.probe(op, prefix, true);
                } catch (DecodeGate.Failure e) {
                    prefix.close();
                    prefix = null;
                    // A prefix may end before the codec's header does. A transport or resource failure stops here.
                    if (stream.completeHeader()
                            || !e.refused && e.sourceError != ImageDecoder.DecodeException.SOURCE_INCOMPLETE) throw e;
                    last = e;
                    continue;
                } finally {
                    op.headerPrefix = false;
                }
                if (kept != null) kept.close();
                kept = null;
                if (stream.mayAnimateLater(info)) {
                    kept = prefix;
                    keptInfo = info;
                    prefix = null;
                    continue;
                }
                final Header header = new Header(op, prefix, info);
                header.stream = stream;
                return header;
            }
            if (kept != null) {
                final Header header = new Header(op, kept, keptInfo);
                kept = null;
                header.stream = stream;
                return header;
            }
            throw last != null ? last : DecodeGate.failed(true, "no image header");
        } catch (DecodeGate.Failure e) {
            if (kept != null) kept.close();
            if (prefix != null) prefix.close();
            if (stream != null) stream.close();
            op.close();
            throw headerException(e, source);
        } catch (RuntimeException | Error e) {
            if (kept != null) kept.close();
            if (prefix != null) prefix.close();
            if (stream != null) stream.close();
            op.close();
            throw e;
        }
    }

    static Header header(FileDescriptor fd, long offset, long length, ImageDecoder.Source source)
            throws IOException {
        return header(op -> GateInput.of(op, fd, offset, length), source);
    }

    /**
     * The header of what {@code uri} opens to, opened as ImageDecoder opens it (typed as an image for content,
     * else plainly, and as a stream when the provider gives no descriptor), the open and the read within the call's
     * time. Null for a verified system file ({@link DecodeGate#exempt}): {@code exempt[0]} is then its open
     * descriptor, decoded as before.
     */
    static Header header(android.content.ContentResolver resolver, android.net.Uri uri, ImageDecoder.Source source,
            android.content.res.AssetFileDescriptor[] exempt) throws IOException {
        final int sourceUser;
        try {
            sourceUser = GateSourceUsers.of(resolver, uri);
        } catch (IllegalArgumentException e) {
            throw new IOException("the image source user is unresolved", e);
        }
        final DecodeGate.Op op = sourceUser >= 0 ? DecodeGate.beginForUser(sourceUser) : DecodeGate.begin();
        try (GateInput.Acquired input = GateInput.acquireUri(op, resolver, uri)) {
            if (input.descriptor != null) {
                exempt[0] = input.descriptor;
                input.descriptor = null;
                op.close();
                return null;
            }
            return header(op, input.takeBytes(), source);
        } catch (DecodeGate.Failure e) {
            op.close();
            throw headerException(op.received(e), source);
        } catch (OutOfMemoryError e) {
            op.close();
            throw decodeException(DecodeGate.notNow("no memory for the image header"), source);
        } catch (RuntimeException | Error e) {
            op.close();
            throw e;
        }
    }

    /** A file source is acquired and snapshotted on a bounded input worker. */
    static Header header(java.io.File file, ImageDecoder.Source source, java.io.FileInputStream[] exempt)
            throws IOException {
        final DecodeGate.Op op = DecodeGate.begin();
        try (GateInput.Acquired input = GateInput.acquireFile(op, file)) {
            if (input.stream != null) {
                exempt[0] = input.stream;
                input.stream = null;
                op.close();
                return null;
            }
            return header(op, input.takeBytes(), source);
        } catch (DecodeGate.Failure e) {
            op.close();
            throw headerException(op.received(e), source);
        } catch (OutOfMemoryError e) {
            op.close();
            throw decodeException(DecodeGate.notNow("no memory for the image header"), source);
        } catch (RuntimeException | Error e) {
            op.close();
            throw e;
        }
    }

    static Header header(java.util.concurrent.Callable<android.content.res.AssetFileDescriptor> callable,
            ImageDecoder.Source source) throws IOException {
        return header(op -> {
            if (op.critical) throw DecodeGate.notThisWay("a callable image source needs a worker thread");
            final android.content.res.AssetFileDescriptor opened;
            try {
                opened = callable.call();
            } catch (IOException e) {
                throw DecodeGate.sourceUnavailable(e); // as stock ImageDecoder.java:613-619
            } catch (Exception e) {
                throw DecodeGate.sourceUnavailable(new IOException(e));
            }
            if (opened == null) throw DecodeGate.sourceUnavailable(new java.io.FileNotFoundException());
            try (android.content.res.AssetFileDescriptor fd = opened) {
                return GateInput.of(op, fd.getFileDescriptor(), fd.getStartOffset(), fd.getDeclaredLength());
            } catch (IOException | RuntimeException e) {
                throw DecodeGate.notNow("callable input not read: " + e.getClass().getSimpleName());
            }
        }, source);
    }

    // The probe of the bytes read for the call op. On a failure both are closed.
    private static Header header(DecodeGate.Op op, DecodeGate.Bytes bytes, ImageDecoder.Source source)
            throws ImageDecoder.DecodeException {
        try {
            return new Header(op, bytes, DecodeGate.probe(op, bytes, true));
        } catch (DecodeGate.Failure e) {
            bytes.close();
            op.close();
            throw decodeException(e, source);
        } catch (RuntimeException | Error e) {
            bytes.close();
            op.close();
            throw e;
        }
    }

    /** The Size {@code setTargetSampleSize} gives for {@code header}: the codec's sampled size. */
    static android.util.Size sampledSize(Header header, int sampleSize) {
        return new android.util.Size(codecSampled(header.mimeType, header.width, sampleSize),
                codecSampled(header.mimeType, header.height, sampleSize));
    }

    /**
     * The bitmap an ImageDecoder of the VM gives with these settings ({@code width} x {@code height} and
     * {@code crop} upright, as the header gave the size).
     */
    static Bitmap decode(Header header, int width, int height, @Nullable Rect crop, boolean mutable,
            int allocator, boolean unpremultiplied, boolean alphaMask, @Nullable PostProcessor postProcessor,
            ImageDecoder.Source source, @Nullable ColorSpace colorSpace, boolean conserveMemory,
            @Nullable ImageDecoder.OnPartialImageListener partialListener) throws ImageDecoder.DecodeException {
        GateImageSettings.validateColorSpace(colorSpace);
        try {
            return retained(decodePixels(header, width, height, crop, mutable, allocator, unpremultiplied,
                    alphaMask, postProcessor, source, colorSpace, conserveMemory, partialListener));
        } catch (DecodeGate.Failure e) {
            throw decodeException(e, source);
        } catch (OutOfMemoryError e) {
            throw decodeException(DecodeGate.notNow("no memory for the image"), source);
        }
    }

    private static Bitmap decodePixels(Header header, int width, int height, @Nullable Rect crop, boolean mutable,
            int allocator, boolean unpremultiplied, boolean alphaMask, @Nullable PostProcessor postProcessor,
            ImageDecoder.Source source, @Nullable ColorSpace colorSpace, boolean conserveMemory,
            @Nullable ImageDecoder.OnPartialImageListener partialListener) throws ImageDecoder.DecodeException {
        Bitmap bitmap = null;
        Bitmap result = null;
        try {
            header.finishInput();
            if ((long) width * height > MAX_OUTPUT_PIXELS) {
                throw DecodeGate.failed(true, "larger than the gate makes");
            }
            final long target = (long) width * height;
            final int box = Math.max(width, height);
            if (unpremultiplied && header.hasAlpha) {
                if (!samplesTo(header, width, height)) {
                    throw new IllegalStateException("Cannot scale unpremultiplied pixels!");
                }
                bitmap = GateStraightPixels.decode(header, width, height,
                        largeSample(header, width, height), crop, colorSpace, mutable, allocator, conserveMemory);
                GatePartialImages.imageDecoder(header.op.sourceError, partialListener, source);
                return result = bitmap;
            }
            if (target > DecodeGate.MAX_VM_PIXELS && "image/jpeg".equals(header.mimeType)
                    && !mutable && !unpremultiplied && crop == null && postProcessor == null
                    && !(alphaMask && header.bytes.singleChannel())
                    && GateLargeHardware.supportsColor(colorSpace)
                    && (allocator == ImageDecoder.ALLOCATOR_HARDWARE || allocator == ImageDecoder.ALLOCATOR_DEFAULT)) {
                bitmap = GateLargeHardware.decode(header.op, header.bytes, header.storedWidth,
                        header.storedHeight, largeSample(header, width, height), width, height,
                        header.rotation, header.mirrored, colorSpace, !conserveMemory && !header.plainJpegHeader, false,
                        allocator == ImageDecoder.ALLOCATOR_HARDWARE, header.plainJpegHeader);
                if (bitmap != null) {
                    GatePartialImages.imageDecoder(header.op.sourceError, partialListener, source);
                    return result = bitmap;
                }
            }
            if (header.bitDepth > 8) {
                header.op.checkFit(header.bytes.reserved() + GateWidePixels.peakBytes(width, height,
                        allocator == ImageDecoder.ALLOCATOR_HARDWARE || allocator == ImageDecoder.ALLOCATOR_DEFAULT));
                bitmap = GateWidePixels.decode(header.op, header.bytes, header.storedWidth, header.storedHeight,
                        largeSample(header, width, height), width, height, header.rotation, header.mirrored,
                        header.mimeType, colorSpace);
                bitmap.setHasAlpha(header.hasAlpha);
            } else {
            header.op.checkFit(header.bytes.reserved() + (target <= DecodeGate.MAX_VM_PIXELS
                    ? peakBytes(Math.min((long) box * box, DecodeGate.MAX_VM_PIXELS), target, 4)
                            + ("image/jpeg".equals(header.mimeType) ? 2 * target * 4 : 0)
                    : GateLargePixels.peakBytes(width, height, 4,
                            allocator == ImageDecoder.ALLOCATOR_HARDWARE,
                            "image/jpeg".equals(header.mimeType))));
            // As stock: no gain map with a post-processor or LOW_RAM, else the gain image at the target's scale.
            final boolean gainmap = "image/jpeg".equals(header.mimeType) && !conserveMemory && postProcessor == null;
            if ((long) width * height <= DecodeGate.MAX_VM_PIXELS) {
                final DecodeGate.Decoded decoded = DecodeGate.decode(header.op, header.bytes, box, box);
                bitmap = exactly(decoded.bitmap, width, height);
                try {
                    if (gainmap && (!header.plainJpegHeader || bitmap.hasGainmap())) {
                        GateGainmaps.replace(header.op, header.bytes, bitmap, decoded.rotation, decoded.mirrored,
                                header.storedWidth, header.storedHeight);
                    }
                } catch (DecodeGate.Failure e) {
                    bitmap.recycle();
                    throw e;
                }
            } else {
                bitmap = GateLargePixels.decode(header.op, header.bytes, 0, 0,
                        header.storedWidth, header.storedHeight, largeSample(header, width, height),
                        width, height, header.rotation, header.mirrored, colorSpace, false, header.plainJpegHeader);
                // DiamaneOS: the region-built base keeps the whole-image reply's upright gain map.
                try {
                    if (gainmap && !header.plainJpegHeader) {
                        GateGainmaps.attach(header.op, header.bytes, bitmap, false, header.storedWidth,
                                header.storedHeight);
                    }
                } catch (DecodeGate.Failure e) {
                    bitmap.recycle();
                    throw e;
                }
            }
            }
            GatePartialImages.imageDecoder(header.op.sourceError, partialListener, source);
            // As stock nDecodeBitmap (jni/ImageDecoder.cpp:298-317), low RAM and an extended target pick first.
            if (!conserveMemory && !GateImageSettings.extended(colorSpace)
                    && header.bitDepth == 10 && "image/avif".equals(header.mimeType)) {
                bitmap = GateImageSettings.convert(bitmap, colorSpace, Bitmap.Config.RGBA_1010102);
            }
            markOpaque(bitmap, header.mimeType, header.hasAlpha);
            // As stock nDecodeBitmap (decoder->opaque()): the encoded image's alpha, not its pixels.
            final boolean opaque = !header.hasAlpha;
            if (conserveMemory || postProcessor != null) {
                // As stock: a low-RAM or post-processed decode extracts no gain map.
                final Bitmap embedded = bitmap.hasGainmap() ? bitmap.getGainmap().getGainmapContents() : null;
                bitmap.setGainmap(null);
                DecodeMemory.recycle(embedded, null);
            }
            if (unpremultiplied && bitmap.hasAlpha() && !samplesTo(header, width, height)) {
                // As Android: unpremultiplied pixels of an image with alpha are never scaled by a matrix.
                throw new IllegalStateException("Cannot scale unpremultiplied pixels!");
            }
            if (crop != null) {
                final Rect r = new Rect(crop);
                if (!r.intersect(0, 0, bitmap.getWidth(), bitmap.getHeight())) {
                    throw DecodeGate.failed(true, "crop outside the image");
                }
                final Bitmap cropped = GatePixels.crop(bitmap, r.left, r.top, r.width(), r.height());
                DecodeMemory.recycle(bitmap, cropped);
                bitmap = cropped;
            }
            final boolean mask = alphaMask && header.bytes.singleChannel();
            final ColorSpace requestedColor = mask ? null : colorSpace;
            final boolean highPrecision = bitmap.getConfig() == Bitmap.Config.RGBA_F16;
            bitmap = GateImageSettings.convert(bitmap, requestedColor,
                    GateImageSettings.config(bitmap, requestedColor, conserveMemory, true, true));
            if (postProcessor != null) {
                bitmap = postProcessed(bitmap, postProcessor);
            }
            if (mask) {
                final Bitmap alpha = greyAsAlpha(bitmap, mutable);
                if (alpha != null) {
                    return result = alpha;
                }
            }
            bitmap = GateImageSettings.convert(bitmap, colorSpace,
                    GateImageSettings.config(bitmap, colorSpace, conserveMemory,
                            allocator == ImageDecoder.ALLOCATOR_HARDWARE
                                    || allocator == ImageDecoder.ALLOCATOR_DEFAULT,
                            postProcessor != null || highPrecision));
            if (unpremultiplied) {
                bitmap = unpremultiplied(bitmap);
            }
            if (lowRam565(conserveMemory, opaque, postProcessor != null, allocator, mutable)) {
                final Bitmap small = GatePixels.copy(bitmap, Bitmap.Config.RGB_565, mutable);
                DecodeMemory.recycle(bitmap, small);
                bitmap = small;
            }
            if (mutable) {
                if (bitmap.isMutable()) return result = bitmap;
                final Bitmap copy = GatePixels.copy(bitmap, bitmap.getConfig(), true);
                DecodeMemory.recycle(bitmap, copy);
                return result = copy;
            }
            if (allocator == ImageDecoder.ALLOCATOR_HARDWARE) {
                final Bitmap hardware = GatePixels.copy(bitmap, Bitmap.Config.HARDWARE, false);
                DecodeMemory.recycle(bitmap, hardware);
                return result = hardware;
            } else if (allocator == ImageDecoder.ALLOCATOR_DEFAULT && !unpremultiplied) {
                final Bitmap hardware = GatePixels.preferredHardware(bitmap);
                if (hardware != null) {
                    DecodeMemory.recycle(bitmap, hardware);
                    return result = hardware;
                }
            } else if (allocator == ImageDecoder.ALLOCATOR_SHARED_MEMORY) {
                final Bitmap immutable = immutable(bitmap);
                final Bitmap shared = GatePixels.shared(immutable);
                DecodeMemory.recycle(immutable, shared);
                return result = shared;
            }
            return result = immutable(bitmap);
        } catch (DecodeGate.Failure e) {
            throw decodeException(e, source);
        } finally {
            DecodeMemory.recycle(bitmap, result);
        }
    }

    // As stock nDecodeBitmap (libs/hwui/jni/ImageDecoder.cpp): a low-RAM decode of an opaque image with no
    // post-processor is RGB_565, unless the result could end in hardware, where 565 would save nothing.
    static boolean lowRam565(boolean conserveMemory, boolean opaque, boolean postProcessed, int allocator,
            boolean mutable) {
        return conserveMemory && opaque && !postProcessed && allocator != ImageDecoder.ALLOCATOR_HARDWARE
                && (allocator != ImageDecoder.ALLOCATOR_DEFAULT || mutable);
    }

    // The VM's sample size for the stored stripes of an image above its pixel limit at width x height upright: as
    // little as the size allows.
    private static int largeSample(Header header, int width, int height) {
        final boolean turned = header.rotation == 90 || header.rotation == 270;
        final int storedW = turned ? height : width;
        final int storedH = turned ? width : height;
        int sample = Math.max(1, Math.min(DecodeGate.MAX_REGION_SAMPLE,
                Math.min(header.storedWidth / storedW, header.storedHeight / storedH)));
        while (sample < DecodeGate.MAX_REGION_SAMPLE && (long) roundedUp(header.storedWidth, sample)
                * roundedUp(header.storedHeight, sample) > MAX_OUTPUT_PIXELS) {
            sample++;
        }
        return sample;
    }

    // Draws the post-processor's work on a mutable copy and takes its pixel format, as the decoders do: UNKNOWN keeps
    // the alpha, TRANSLUCENT and OPAQUE set it, anything else is an IllegalArgumentException.
    private static Bitmap postProcessed(Bitmap bitmap, PostProcessor postProcessor) throws DecodeGate.Failure {
        Bitmap drawn = null;
        boolean complete = false;
        try {
            // DiamaneOS: the post-processor draws in the decoded colour type, as stock nDecodeBitmap does.
            final Bitmap.Config config = bitmap.getConfig();
            drawn = bitmap.isMutable() && bitmap.getConfig() == config ? bitmap
                    : GatePixels.copy(bitmap, config, true);
            DecodeMemory.recycle(bitmap, drawn);
            final Canvas canvas = new Canvas(drawn);
            final int format;
            try {
                format = postProcessor.onPostProcess(canvas);
            } finally {
                GatePixels.releaseCanvas(canvas);
            }
            if (format == PixelFormat.OPAQUE) {
                drawn.setHasAlpha(false);
            } else if (format == PixelFormat.TRANSLUCENT) {
                drawn.setHasAlpha(true);
            } else if (format != PixelFormat.UNKNOWN) {
                throw new IllegalArgumentException("invalid return from postProcess: " + format);
            }
            complete = true;
            return drawn;
        } finally {
            if (!complete) {
                DecodeMemory.recycle(drawn, null);
                DecodeMemory.recycle(bitmap, null);
            }
        }
    }

    // Whether the codec samples the stored image to exactly width x height (upright), as SkAndroidCodec's
    // computeSampleSize finds it: else Android scales with a matrix, which it refuses for unpremultiplied pixels.
    private static boolean samplesTo(Header header, int width, int height) {
        final boolean turned = header.rotation == 90 || header.rotation == 270;
        final int w = turned ? height : width;
        final int h = turned ? width : height;
        if ("image/webp".equals(header.mimeType)) {
            // libwebp scales to any smaller size (SkAndroidCodec's supports_any_down_scale), never up.
            return w <= header.storedWidth && h <= header.storedHeight;
        }
        for (int s = 1; s <= Math.max(header.storedWidth, header.storedHeight); s++) {
            final int sw = codecSampled(header.mimeType, header.storedWidth, s);
            final int sh = codecSampled(header.mimeType, header.storedHeight, s);
            if (sw == w && sh == h) {
                return true;
            }
            if (sw < w || sh < h) {
                return false;
            }
        }
        return false;
    }

    /**
     * The animated drawable an ImageDecoder of the VM gives for a GIF, WebP, HEIF or AVIF animation: its frames
     * decoded in the VM to fit {@code width} x {@code height}, the first window now and the rest as playback reaches
     * them ({@link GateFrameWindows}), each a bitmap of its own. With a post-processor every frame is made at that
     * size and drawn on, at most {@link #MAX_ANIMATION_BYTES} for a window.
     */
    static Drawable animated(Header header, int width, int height, @Nullable Rect crop,
            @Nullable PostProcessor postProcessor, ImageDecoder.Source source, @Nullable ColorSpace colorSpace)
            throws ImageDecoder.DecodeException {
        GateImageSettings.validateColorSpace(colorSpace);
        try {
            header.finishInput();
            final Rect r = animationCrop(crop, width, height);
            // A window's answer, its copy and its frames, and with a post-processor the frames drawn at their size.
            header.op.checkFit(header.bytes.reserved() + 3 * MAX_ANIMATION_BYTES
                    + (postProcessor != null ? MAX_ANIMATION_BYTES : 0) + DecodeMemory.MAX_FRAME_OBJECT_BYTES);
            // The VM gives frames as stored: they are asked in the stored box and turned here, as stock draws an
            // animation through its codec's origin (SkAnimatedImage).
            final boolean turned = header.rotation == 90 || header.rotation == 270;
            final PostProcessor replay = GateAnimationPostProcess.record(postProcessor, width, height);
            final GateFrameWindows windows = GateFrameWindows.open(header.op, header.bytes,
                    turned ? height : width, turned ? width : height, header.storedWidth, header.storedHeight,
                    reply -> framesOf(reply, width, height, colorSpace, replay, header.rotation,
                            header.mirrored));
            return new GatedAnimation(windows, width, height, r);
        } catch (DecodeGate.Failure e) {
            throw decodeException(e, source);
        } catch (OutOfMemoryError e) {
            throw decodeException(DecodeGate.failed(false, "no memory for the frames"), source);
        }
    }

    // Every frame at once, for Movie: its time-based frame choice needs every frame and its duration.
    private static GatedAnimation heldAnimation(Header header) throws ImageDecoder.DecodeException {
        try {
            header.op.checkFit(header.bytes.reserved() + 3 * MAX_ANIMATION_BYTES
                    + DecodeMemory.MAX_FRAME_OBJECT_BYTES);
            final DecodeGate.Frames f = DecodeGate.frames(header.op, header.bytes, header.width, header.height);
            final int[] durations = f.durations.clone();
            final int loops = f.loops;
            final Bitmap[] frames = framesOf(f, header.width, header.height, null, null);
            return new GatedAnimation(frames, header.width, header.height, null, durations, loops);
        } catch (DecodeGate.Failure e) {
            throw decodeException(e, null);
        } catch (OutOfMemoryError e) {
            throw decodeException(DecodeGate.failed(false, "no memory for the frames"), null);
        }
    }

    private static Rect animationCrop(@Nullable Rect crop, int width, int height) throws DecodeGate.Failure {
        if (crop == null) return null;
        final Rect r = new Rect(crop);
        if (!r.intersect(0, 0, width, height)) {
            throw DecodeGate.failed(true, "crop outside the image");
        }
        return r;
    }

    /**
     * The frames of a checked VM reply as the drawable shows them: cut from the reply, in the target colour space
     * and, with a post-processor, drawn at width x height by it, each charged as a frame object. The reply's pixels
     * are given back on every way out.
     */
    static Bitmap[] framesOf(DecodeGate.Frames f, int width, int height, @Nullable ColorSpace colorSpace,
            @Nullable PostProcessor postProcessor) throws DecodeGate.Failure {
        return framesOf(f, width, height, colorSpace, postProcessor, 0, false);
    }

    private static Bitmap[] framesOf(DecodeGate.Frames f, int width, int height, @Nullable ColorSpace colorSpace,
            @Nullable PostProcessor postProcessor, int rotation, boolean mirrored) throws DecodeGate.Failure {
        final Bitmap atlas = f.frames;
        Bitmap current = null;
        Bitmap[] frames = null;
        DecodeMemory.Reservation objects = null;
        boolean transferred = false;
        try {
            objects = DecodeMemory.reserve((long) f.count * DecodeMemory.FRAME_OBJECT_BYTES);
            final boolean drawn = postProcessor != null;
            if (drawn && f.count > 1 && (long) f.count * width * height * 4 > MAX_ANIMATION_BYTES) {
                throw DecodeGate.failed(true, "animation larger than the gate makes");
            }
            frames = new Bitmap[f.count];
            for (int i = 0; i < f.count; i++) {
                current = GatePixels.crop(f.frames, 0, i * f.height, f.width, f.height);
                current = GateImageSettings.convert(current, colorSpace,
                        GateImageSettings.config(current, colorSpace, false, true, true));
                current = upright(current, rotation, mirrored);
                if (drawn) {
                    current = exactly(current, width, height);
                    if (!current.isMutable()) {
                        final Bitmap previous = current;
                        current = GatePixels.copy(previous, previous.getConfig(), true);
                        DecodeMemory.recycle(previous, current);
                    }
                    final Canvas canvas = new Canvas(current);
                    try {
                        postProcessor.onPostProcess(canvas);
                    } finally {
                        GatePixels.releaseCanvas(canvas);
                    }
                }
                frames[i] = immutable(current);
                current = null;
            }
            DecodeMemory.keepFrames(frames, objects);
            transferred = true;
            return frames;
        } catch (DecodeMemory.NoRoomException e) {
            throw DecodeGate.noRoom(e);
        } finally {
            if (objects != null) objects.close();
            if (!transferred) {
                DecodeMemory.recycle(current, null);
                if (frames != null) {
                    for (Bitmap frame : frames) DecodeMemory.recycle(frame, null);
                }
            }
            boolean keepsAtlas = false;
            if (transferred) {
                for (Bitmap frame : frames) keepsAtlas |= frame == atlas;
            }
            if (!keepsAtlas) DecodeMemory.recycle(atlas, null);
        }
    }

    // A stored frame as the file shows it: mirrored first, then turned, as the still decodes are.
    private static Bitmap upright(Bitmap frame, int rotation, boolean mirrored) throws DecodeGate.Failure {
        if (rotation == 0 && !mirrored) return frame;
        final Matrix matrix = new Matrix();
        if (mirrored) matrix.postScale(-1, 1);
        matrix.postRotate(rotation);
        // Drawn in the frame's own colour space: Bitmap.createBitmap would make the turned frame in the one the bitmap
        // reports after parceling, which converts a custom profile a second time.
        final RectF bounds = new RectF(0, 0, frame.getWidth(), frame.getHeight());
        matrix.mapRect(bounds);
        Bitmap turned = null;
        boolean complete = false;
        try {
            turned = GatePixels.blank(Math.round(bounds.width()), Math.round(bounds.height()),
                    frame.getConfig() == Bitmap.Config.RGBA_F16 ? Bitmap.Config.RGBA_F16 : Bitmap.Config.ARGB_8888,
                    frame.hasAlpha(), GateColorSpaces.nativeOf(frame));
            turned.setDensity(frame.getDensity());
            final Canvas canvas = new Canvas(turned);
            try {
                canvas.translate(-bounds.left, -bounds.top);
                canvas.concat(matrix);
                canvas.drawBitmap(frame, 0, 0, null);
            } finally {
                GatePixels.releaseCanvas(canvas);
            }
            DecodeMemory.recycle(frame, turned);
            complete = true;
            return turned;
        } finally {
            if (!complete) DecodeMemory.recycle(turned, null);
        }
    }

    // A header that failed: what stock throws when the source itself was missing, else a DecodeException.
    private static IOException headerException(DecodeGate.Failure e, ImageDecoder.Source source) {
        return e.sourceException != null ? e.sourceException : decodeException(e, source);
    }

    private static ImageDecoder.DecodeException decodeException(DecodeGate.Failure e,
            ImageDecoder.Source source) {
        return new ImageDecoder.DecodeException(e.sourceError != 0 ? e.sourceError
                : e.refused ? ImageDecoder.DecodeException.SOURCE_MALFORMED_DATA
                : ImageDecoder.DecodeException.SOURCE_EXCEPTION,
                "not decoded in the protected VM: " + e.getMessage(), e.getCause(), source);
    }

    // BitmapRegionDecoder

    /** The formats Android's region decoder takes (skia::BitmapRegionDecoder::Make). */
    private static final java.util.Set<String> REGION_TYPES = java.util.Set.of("image/jpeg", "image/png",
            "image/webp", "image/heif", "image/avif");

    static Region region(byte[] data, int offset, int length) throws IOException {
        return region(op -> GateInput.of(op, data, offset, length));
    }

    static Region region(InputStream in) throws IOException {
        return region(op -> GateInput.of(op, in));
    }

    static Region region(FileDescriptor fd) throws IOException {
        return region(op -> GateInput.of(op, fd, -1, -1));
    }

    // A region decoder of the bytes the call reads. The call ends with the probe, the bytes stay with the decoder.
    private static Region region(Input input) throws IOException {
        try (DecodeGate.Op op = DecodeGate.begin()) {
            return region(op, input.read(op));
        } catch (DecodeGate.Failure e) {
            throw new IOException("Image format not supported: " + e.getMessage());
        }
    }

    static Region region(String path) throws IOException {
        try (DecodeGate.Op op = DecodeGate.begin();
                GateInput.Acquired input = GateInput.acquireFile(op, new java.io.File(path), true)) {
            return region(op, input.takeBytes());
        } catch (DecodeGate.Failure e) {
            if (e.sourceException != null) throw e.sourceException; // as stock BitmapRegionDecoder.java:200
            throw new IOException("Image input unavailable", e);
        } catch (OutOfMemoryError e) {
            throw new IOException("Image allocation unavailable", e);
        }
    }

    private static Region region(DecodeGate.Op op, DecodeGate.Bytes bytes) throws IOException {
        try {
            final DecodeGate.Info info = DecodeGate.probe(op, bytes, false);
            if (!REGION_TYPES.contains(info.mimeType)) {
                // As Android's region decoder: these formats only.
                throw DecodeGate.failed(true, info.mimeType + " has no regions");
            }
            return new Region(bytes, info.width, info.height, info.mimeType, info.hasAlpha, op.owner);
        } catch (OutOfMemoryError e) {
            bytes.close();
            throw new IOException("Image allocation unavailable", e);
        } catch (DecodeGate.Failure e) {
            bytes.close();
            throw new IOException("Image format not supported: " + e.getMessage());
        }
    }

    /**
     * A region decoder of the VM: each region is decoded in the VM at full detail (the VM's region operation reads only
     * the region's rows and, for JPEG, its columns), scaled by the sample size, never turned. Answers are kept by the
     * gate's cache by rect and sample size, so a cropper panning back over a tile has it at once. Sizes, sampled
     * pixels and rects past the image's edges are Android's: a rect that starts above or left of the image gives a
     * bitmap of the rect's size with the part outside transparent, one that starts in the image only its part in it.
     */
    static final class Region {
        private final DecodeGate.Bytes mBytes;
        final int width;
        final int height;
        private final String mMimeType;
        private final boolean mEncodedAlpha;
        private final com.android.internal.diamaneos.cleancopies.GateOwner mSourceUser;
        private boolean mRecycled;

        Region(DecodeGate.Bytes bytes, int width, int height, String mimeType, boolean encodedAlpha,
                com.android.internal.diamaneos.cleancopies.GateOwner sourceUser) {
            mEncodedAlpha = encodedAlpha;
            mSourceUser = sourceUser;
            mBytes = bytes;
            this.width = width;
            this.height = height;
            mMimeType = mimeType;
        }

        synchronized Bitmap decodeRegion(Rect rect, @Nullable BitmapFactory.Options opts) {
            try (DecodeGate.Op op = DecodeGate.beginForSource(mSourceUser)) {
                if (mRecycled) {
                    throw DecodeGate.failed(false, "recycled");
                }
                // As Android's region decoder (skia::BitmapRegionDecoder): the sample size as given.
                final int sample = opts != null && opts.inSampleSize > 1 ? opts.inSampleSize : 1;
                final Rect r = new Rect(rect);
                if (!r.intersect(0, 0, width, height)) {
                    throw DecodeGate.failed(true, "region outside the image");
                }
                // A rect that starts above or left of the image is placed where it starts, the rest of it
                // transparent (adjust_subset_rect: "partially inside"). One that starts in the image gives only its
                // part in the image.
                final int skipX = r.left - rect.left;
                final int skipY = r.top - rect.top;
                final boolean partly = skipX != 0 || skipY != 0;
                if ("image/webp".equals(mMimeType)) {
                    // libwebp cuts from an even corner: Skia moves an odd one up and left, so the part is a pixel
                    // larger there.
                    r.left &= ~1;
                    r.top &= ~1;
                }
                // The part sampled: the whole image as its codec samples it, a part rounded down.
                final boolean whole = r.width() == width && r.height() == height;
                final int partW = whole ? codecSampled(mMimeType, width, sample) : roundedDown(r.width(), sample);
                final int partH = whole ? codecSampled(mMimeType, height, sample) : roundedDown(r.height(), sample);
                final int outX = partly ? skipX / sample : 0;
                final int outY = partly ? skipY / sample : 0;
                final int outWidth = !partly ? partW
                        : outX + partW + Math.max(0, rect.width() - skipX - r.width()) / sample;
                final int outHeight = !partly ? partH
                        : outY + partH + Math.max(0, rect.height() - skipY - r.height()) / sample;
                if ((long) outWidth * outHeight > MAX_OUTPUT_PIXELS) {
                    throw DecodeGate.failed(true, "larger than the gate makes");
                }
                int vmSample = Math.min(sample, DecodeGate.MAX_REGION_SAMPLE);
                while (vmSample < DecodeGate.MAX_REGION_SAMPLE && (long) roundedUp(r.width(), vmSample)
                        * roundedUp(r.height(), vmSample) > MAX_OUTPUT_PIXELS) {
                    vmSample++;
                }
                op.checkFit(mBytes.reserved() + peakBytes((long) roundedUp(r.width(), vmSample) * roundedUp(r.height(), vmSample),
                        (long) outWidth * outHeight, finalBytesPerPixel(opts)));
                // Straight pixels asked for: the VM's straight region, as the codec's own, when it is exactly the part.
                Bitmap bitmap = opts != null && !opts.inPremultiplied && mEncodedAlpha && !partly
                        ? straightRegion(op, r, vmSample, partW, partH) : null;
                final boolean straight = bitmap != null;
                if (!straight) {
                    bitmap = exactly(stored(op, mBytes, r.left, r.top, r.width(), r.height(), vmSample), partW, partH);
                }
                if (partly) {
                    // The rect starts outside the image: its part in the image placed where it is, the rest
                    // transparent.
                    final Bitmap all = GatePixels.blank(outWidth, outHeight, Bitmap.Config.ARGB_8888, true,
                            GateColorSpaces.nativeOf(bitmap));
                    final Canvas canvas = new Canvas(all);
                    canvas.drawBitmap(bitmap, outX, outY, null);
                    GatePixels.releaseCanvas(canvas);
                    bitmap.recycle();
                    bitmap = all;
                }
                markOpaque(bitmap, mMimeType, mEncodedAlpha || partly);
                if (!straight && opts != null && !opts.inPremultiplied) {
                    bitmap = unpremultiplied(bitmap);
                }
                bitmap = configured(bitmap, opts, mBytes);
                if (opts != null) {
                    opts.outWidth = outWidth;
                    opts.outHeight = outHeight;
                    opts.outMimeType = mMimeType;
                    if (bitmap != null) {
                        opts.outConfig = bitmap.getConfig();
                        opts.outColorSpace = bitmap.getColorSpace();
                    }
                }
                return bitmap;
            } catch (DecodeGate.Failure e) {
                return null;
            }
        }

        // The VM's straight 8-bit region of {@code r}, or null when it is not the part's size (the premultiplied route
        // then makes the part).
        private Bitmap straightRegion(DecodeGate.Op op, Rect r, int vmSample, int partW, int partH)
                throws DecodeGate.Failure {
            final Bitmap region = DecodeGate.region(op, mBytes, r.left, r.top, r.width(), r.height(), vmSample, 2);
            if (region.getWidth() != partW || region.getHeight() != partH
                    || region.getConfig() != Bitmap.Config.ARGB_8888 || region.isPremultiplied()) {
                DecodeMemory.recycle(region, null);
                return null;
            }
            return region;
        }

        synchronized void recycle() {
            mRecycled = true;
            mBytes.close(); // once, however often
        }
    }
}
