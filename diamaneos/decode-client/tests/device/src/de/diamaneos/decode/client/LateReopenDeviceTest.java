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

package de.diamaneos.decode.client;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableWrapper;
import android.graphics.drawable.Icon;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.service.autofill.Dataset;
import android.service.autofill.FillResponse;
import android.view.View;
import android.view.autofill.AutofillId;
import android.view.autofill.AutofillValue;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.RemoteViews;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import de.diamaneos.decode.client.tests.R;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The views of one autofill response, shown, closed and shown again ({@link LateImages}, {@link AutofillViews}): the
 * second show has the images at once, also after a garbage collection. They are kept no longer than the response, and
 * all together only up to a number of pixels. An image several views show is made and kept once. Needs the decode
 * service.
 */
@RunWith(AndroidJUnit4.class)
public class LateReopenDeviceTest {
    private final Context mContext = InstrumentationRegistry.getInstrumentation().getTargetContext();
    private final String mPackage = mContext.getPackageName();
    private final int mRun = (int) (SystemClock.uptimeMillis() & 0xffff);

    private static <T> T onMain(Callable<T> callable) {
        final AtomicReference<T> result = new AtomicReference<>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            try {
                result.set(callable.call());
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        return result.get();
    }

    private static Bitmap shown(View root, int id) {
        final Drawable d = ((ImageView) root.findViewById(id)).getDrawable();
        final Drawable inner = d instanceof DrawableWrapper ? ((DrawableWrapper) d).getDrawable() : d;
        final Bitmap bitmap = inner instanceof BitmapDrawable ? ((BitmapDrawable) inner).getBitmap() : null;
        return bitmap != null && bitmap.getWidth() > 1 ? bitmap : null;
    }

    // Shows views (its image view: id), waits long for the pixels when wait is set, and closes them.
    private Bitmap show(RemoteViews views, Context context, int id, boolean wait) {
        final View root = onMain(() -> views.apply(context, new FrameLayout(mContext)));
        final long end = SystemClock.uptimeMillis() + (wait ? 75_000 : 0);
        while (onMain(() -> shown(root, id)) == null && SystemClock.uptimeMillis() < end) {
            SystemClock.sleep(100);
        }
        return onMain(() -> shown(root, id));
    }

    // The first show of views. The pixels are held weakly here.
    private WeakReference<Bitmap> firstShow(RemoteViews views, Context context, int id) {
        final Bitmap bitmap = show(views, context, id, true);
        assertNotNull("not shown the first time", bitmap);
        return new WeakReference<>(bitmap);
    }

    // Whether views show the image at once. In a method of its own, so the caller's frame does not hold the bitmap.
    private boolean showsAtOnce(RemoteViews views, Context context, int id) {
        return show(views, context, id, false) != null;
    }

    // Collections until ref is cleared, or 20 of them.
    private static boolean collected(WeakReference<?> ref) {
        for (int i = 0; i < 20 && ref.get() != null; i++) {
            // The threads that worked for it do something else, so no stack frame of theirs holds it.
            for (int thread = 0; thread < 3; thread++) {
                ImageThreads.execute("late.reopen.other" + thread, () -> SystemClock.sleep(50));
            }
            onMain(() -> 0);
            Runtime.getRuntime().gc();
            SystemClock.sleep(100);
        }
        return ref.get() == null;
    }

    private LateImages started(RemoteViews views) {
        final LateImages late = new LateImages(mContext, mPackage, mContext.getUserId(),
                new Handler(Looper.getMainLooper()));
        assertTrue(late.prepareInPlace(views));
        late.start();
        return late;
    }

    private void reopenedAfterACollection(RemoteViews views, int id) {
        VmIcons.trim();
        final LateImages late = started(views);
        final Context context = late.context(mContext);
        final WeakReference<Bitmap> first = firstShow(views, context, id);
        collected(first);
        assertTrue("REOPENED EMPTY", showsAtOnce(views, context, id));
        // Without the set, nothing holds them: the check above did not pass for another reason.
        late.ended();
        assertTrue("kept by something else than the set", collected(first));
        assertFalse("shown without the set", showsAtOnce(views, context, id));
    }

    private RemoteViews uriViews(String name, int width, int height) {
        final Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        bitmap.eraseColor(0xff404040 | mRun);
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        ProbeProvider.ICONS.put(name, out.toByteArray());
        final RemoteViews views = new RemoteViews(mPackage, R.layout.vm_test_probe);
        views.setImageViewIcon(R.id.vm_image,
                Icon.createWithContentUri("content://" + ProbeProvider.AUTHORITY + "/icon/" + name));
        return views;
    }

    @After
    public void noImagesLeft() {
        ProbeProvider.ICONS.clear();
        ProbeProvider.ICON_OPENS.clear();
    }

    @Test
    public void uriImage_showsAgainAfterACollection() {
        reopenedAfterACollection(uriViews("collected" + mRun, 8, 8), R.id.vm_image);
    }

    @Test
    public void fileOfTheLayout_showsAgainAfterACollection() {
        reopenedAfterACollection(new RemoteViews(mPackage, R.layout.vm_test_layout), R.id.vm_src_png);
    }

    @Test
    public void fileInAnXmlDrawable_showsAgainAfterACollection() {
        reopenedAfterACollection(new RemoteViews(mPackage, R.layout.vm_test_layout), R.id.vm_src_bitmap_xml);
    }

    @Test
    public void theSameImageInSeveralViews_isMadeOnce() {
        VmIcons.trim();
        final String name = "same" + mRun;
        final RemoteViews first = uriViews(name, 64, 64);
        final Icon uri = Icon.createWithContentUri("content://" + ProbeProvider.AUTHORITY + "/icon/" + name);
        first.setImageViewIcon(R.id.vm_image_night, uri);
        final RemoteViews second = new RemoteViews(mPackage, R.layout.vm_test_probe);
        second.setImageViewIcon(R.id.vm_image, uri);
        final byte[] png = ProbeProvider.ICONS.get(name);
        final byte[] sameData = new byte[png.length + 1];
        System.arraycopy(png, 0, sameData, 1, png.length);
        final RemoteViews data = new RemoteViews(mPackage, R.layout.vm_test_probe);
        data.setImageViewIcon(R.id.vm_image, Icon.createWithData(png, 0, png.length));
        data.setImageViewIcon(R.id.vm_image_night, Icon.createWithData(sameData, 1, png.length));

        final LateImages late = new LateImages(mContext, mPackage, mContext.getUserId(),
                new Handler(Looper.getMainLooper()));
        for (RemoteViews views : new RemoteViews[] {first, second, data}) {
            assertTrue(late.prepareInPlace(views));
        }
        late.start();
        final Context context = late.context(mContext);
        final Bitmap made = show(first, context, R.id.vm_image, true);
        assertNotNull("not shown", made);
        assertSame("made again in the same layout", made, show(first, context, R.id.vm_image_night, true));
        assertSame("made again in another layout", made, show(second, context, R.id.vm_image, true));
        assertEquals("opened again", (Integer) 1, ProbeProvider.ICON_OPENS.get(name));
        final Bitmap fromData = show(data, context, R.id.vm_image, true);
        assertNotNull("data image not shown", fromData);
        assertSame("the same data made again", fromData, show(data, context, R.id.vm_image_night, true));
        Reference.reachabilityFence(late);
    }

    @Test
    public void whatASetKeeps_countsEachBitmapOnce() {
        // As the images from the VM are: an icon makes a copy of a bitmap that can still change.
        final Bitmap small = VmIcons.immutable(Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888));
        final Bitmap large = VmIcons.immutable(Bitmap.createBitmap(20, 10, Bitmap.Config.ARGB_8888));
        final Icon[] made = {Icon.createWithBitmap(small), Icon.createWithAdaptiveBitmap(small), null,
                Icon.createWithBitmap(large), VmIcons.emptyIcon(), Icon.createWithBitmap(large)};
        assertEquals(300, LateImages.keptPixels(made, null));
    }

    @Test
    public void theImagesEndWithTheResponse_withoutAnotherAutofill() {
        final AutofillViews autofill = new AutofillViews(mContext, new Handler(Looper.getMainLooper()));
        final FillResponse[] response = {new FillResponse.Builder()
                .addDataset(new Dataset.Builder(uriViews("response" + mRun, 8, 8))
                        .setValue(new AutofillId(1), AutofillValue.forText("value"))
                        .build())
                .build()};
        final WeakReference<Bitmap> made = shownFor(autofill, response[0]);
        assertFalse("not kept while the response lives", collected(made));
        Reference.reachabilityFence(response[0]);
        response[0] = null;
        assertTrue("kept longer than the response", collected(made));
        Reference.reachabilityFence(autofill);
    }

    private WeakReference<Bitmap> shownFor(AutofillViews autofill, FillResponse response) {
        final Context context = onMain(
                () -> autofill.contextFor(response, mPackage, mContext.getUserId(), mContext));
        return firstShow(response.getDatasets().get(0).getFieldPresentation(0), context, R.id.vm_image);
    }

    @Test
    public void pastTheLimit_theSetShownLongestAgoLetsGo() {
        final int width = mContext.getResources().getDisplayMetrics().widthPixels;
        final List<LateImages> sets = new ArrayList<>();
        final List<WeakReference<Bitmap>> made = new ArrayList<>();
        long pixels = 0;
        long one = 0;
        while (pixels <= LateImages.MAX_KEPT_PIXELS) {
            assertTrue("the images are too small for this test", sets.size() < ImageBudget.MAX_IMAGES);
            final RemoteViews views = uriViews("large" + sets.size() + "." + mRun, width, width / 2);
            final LateImages late = started(views);
            final Bitmap bitmap = show(views, late.context(mContext), R.id.vm_image, true);
            assertNotNull("set " + sets.size() + " not shown", bitmap);
            one = (long) bitmap.getWidth() * bitmap.getHeight();
            pixels += one;
            made.add(new WeakReference<>(bitmap));
            sets.add(late);
        }
        assertTrue("one image fills the limit alone", 2 * one <= LateImages.MAX_KEPT_PIXELS);
        assertTrue("kept past the limit", collected(made.get(0)));
        assertNotNull("the one shown last let go", made.get(made.size() - 1).get());
        assertNotNull("more let go than needed", made.get(1).get());
        Reference.reachabilityFence(sets);
    }
}
