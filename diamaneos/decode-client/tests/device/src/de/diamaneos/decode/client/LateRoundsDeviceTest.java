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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableWrapper;
import android.graphics.drawable.Icon;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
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
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Images shown before they are made ({@link LateImages}) that one turn on an image thread does not finish: what the
 * time or the decode service left out is made in a later round, what was refused is not asked for again, and nothing
 * keeps a set or an autofill response nobody shows any more. Needs the decode service.
 */
@RunWith(AndroidJUnit4.class)
public class LateRoundsDeviceTest {
    private static final String DOWN_UNTIL = "debug.diamaneos.decoder.down_until";
    private static final int HOLD_S = 14;
    // An app that spent its time quota waits up to a minute for a whole round.
    private static final long LATER_ROUNDS_MS = 75_000;

    private final Context mContext = InstrumentationRegistry.getInstrumentation().getTargetContext();
    private final String mPackage = mContext.getPackageName();
    private final Handler mMain = new Handler(Looper.getMainLooper());
    private final int mRun = (int) (SystemClock.uptimeMillis() & 0xffff);

    @Before
    public void serviceAnswers() throws Exception {
        assumeTrue("no decode service here", shell("pm path de.diamaneos.sanitizer").contains("package:"));
        final byte[] png = png(0xff000000 | mRun);
        assertNotNull("this test needs the decode VM", onImageThread(() -> VmDecode.decodeBytes(mContext, png, 0,
                png.length, mPackage, mContext.getUserId(), VmDecode.PRIORITY_USER_WAITING, 8, 8,
                VmDecode.deadlineIn(20_000))));
    }

    @After
    public void asBefore() throws Exception {
        shell("setprop " + DOWN_UNTIL + " 0");
        ProbeProvider.ICONS.clear();
        ProbeProvider.ICON_OPENS.clear();
    }

    private static String shell(String command) throws IOException {
        try (ParcelFileDescriptor out = InstrumentationRegistry.getInstrumentation().getUiAutomation()
                .executeShellCommand(command);
                InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(out)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static <T> T onImageThread(Callable<T> callable) throws Exception {
        final FutureTask<T> task = new FutureTask<>(callable);
        ImageThreads.execute("late.rounds.test", task);
        return task.get(60, TimeUnit.SECONDS);
    }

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

    private static byte[] png(int argb) {
        final Bitmap bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888);
        bitmap.eraseColor(argb);
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        return out.toByteArray();
    }

    // Views showing one image of the test provider: path/name opens bytes.
    private RemoteViews viewsOf(String path, String name, byte[] bytes) {
        ProbeProvider.ICONS.put(name, bytes);
        final RemoteViews views = new RemoteViews(mPackage, R.layout.vm_test_probe);
        views.setImageViewIcon(R.id.vm_image,
                Icon.createWithContentUri("content://" + ProbeProvider.AUTHORITY + "/" + path + "/" + name));
        return views;
    }

    private static Icon iconOf(RemoteViews views) {
        final List<Icon> icons = RemoteViewsImages.icons(views);
        assertEquals(1, icons.size());
        return icons.get(0);
    }

    // The pixels d shows now, or null while it is empty. On the main thread.
    private static Bitmap shown(Drawable d) {
        final Drawable inner = d instanceof DrawableWrapper ? ((DrawableWrapper) d).getDrawable() : d;
        return inner instanceof BitmapDrawable ? ((BitmapDrawable) inner).getBitmap() : null;
    }

    private static Bitmap filledWithin(Drawable d, long ms) {
        final long end = SystemClock.uptimeMillis() + ms;
        while (SystemClock.uptimeMillis() < end) {
            final Bitmap bitmap = onMain(() -> shown(d));
            if (bitmap != null) {
                return bitmap;
            }
            SystemClock.sleep(100);
        }
        return null;
    }

    @Test
    public void whatTheTimeLeftOut_isMadeInALaterRound_whatWasRefusedIsNotAskedForAgain() throws Exception {
        // Each slow open takes half a round, so a round makes one of the two at most.
        final int red = 0xffff0000 | mRun;
        final int blue = 0xff0000ff | (mRun << 8 & 0xffff00);
        final RemoteViews broken = viewsOf("icon", "broken" + mRun, "not an image".getBytes(StandardCharsets.UTF_8));
        final RemoteViews first = viewsOf("icon-slow", "first" + mRun, png(red));
        final RemoteViews second = viewsOf("icon-slow", "second" + mRun, png(blue));
        final LateImages late = new LateImages(mContext, mPackage, mContext.getUserId(), mMain);
        for (RemoteViews views : new RemoteViews[] {broken, first, second}) {
            assertTrue(late.prepareInPlace(views));
        }
        final Context context = late.context(mContext);
        final Drawable brokenShown = onMain(() -> iconOf(broken).loadDrawable(context));
        final Drawable firstShown = onMain(() -> iconOf(first).loadDrawable(context));
        final Drawable secondShown = onMain(() -> iconOf(second).loadDrawable(context));

        // What the UI finds each time it is told: which images are there, and which show at once in a UI opened then.
        final List<String> found = new ArrayList<>();
        final AtomicReference<Drawable> secondOpenedLater = new AtomicReference<>();
        final Object ui = new Object();
        late.whenFilled(ui, u -> {
            final Drawable firstAgain = iconOf(first).loadDrawable(context);
            if (secondOpenedLater.get() == null) {
                secondOpenedLater.set(iconOf(second).loadDrawable(context));
            }
            found.add((shown(firstShown) != null) + " " + (shown(firstAgain) != null) + " "
                    + (shown(secondShown) != null));
        });
        late.start();

        final Bitmap made = filledWithin(secondShown, LATER_ROUNDS_MS);
        assertNotNull("the image the time left out was never made, told: " + onMain(() -> found.toString()), made);
        assertEquals(blue, made.getPixel(4, 4));
        assertEquals(red, onMain(() -> shown(firstShown)).getPixel(4, 4));
        assertNotNull("a UI opened between the rounds got no image", onMain(() -> shown(secondOpenedLater.get())));
        final List<String> told = onMain(() -> new ArrayList<>(found));
        assertTrue("told once only: " + told, told.size() > 1);
        assertTrue("the second image came in the first round: " + told, told.get(0).endsWith("false"));
        for (String t : told) {
            assertFalse("made, but not shown at once: " + t, t.startsWith("true false"));
        }
        assertEquals("true true true", told.get(told.size() - 1));
        assertNull("not an image, yet shown", onMain(() -> shown(brokenShown)));
        assertEquals("a refused image was asked for again", Integer.valueOf(1),
                ProbeProvider.ICON_OPENS.get("broken" + mRun));
        Reference.reachabilityFence(ui);
    }

    // The image view of views in a UI opened now.
    private ImageView opened(RemoteViews views, Context context) {
        return onMain(() -> views.apply(context, new FrameLayout(mContext)).findViewById(R.id.vm_image));
    }

    @Test
    public void anImageMadeAlready_showsAtOnceInAUiOpenedAgain() throws Exception {
        // As a form does whose user goes to another field and back: the same views, applied again.
        final int yellow = 0xffffff00 | mRun;
        final RemoteViews views = viewsOf("icon", "again" + mRun, png(yellow));
        final LateImages late = new LateImages(mContext, mPackage, mContext.getUserId(), mMain);
        assertTrue(late.prepareInPlace(views));
        final Context context = late.context(mContext);
        final ImageView first = opened(views, context);
        late.start();
        final Bitmap made = filledWithin(onMain(first::getDrawable), LATER_ROUNDS_MS);
        assertNotNull("never made", made);

        final Drawable again = onMain(opened(views, context)::getDrawable);
        final Bitmap atOnce = onMain(() -> shown(again));
        assertNotNull("made and still shown, yet missing in the UI opened again", atOnce);
        assertEquals(yellow, atOnce.getPixel(4, 4));
        assertEquals("another size than the first time", onMain(first.getDrawable()::getIntrinsicWidth),
                onMain(again::getIntrinsicWidth));
        Reference.reachabilityFence(made);
    }

    @Test
    public void anOutage_fillsInOnceTheServiceIsBack_andKeepsNothingNobodyShows() throws Exception {
        assumeTrue("needs a debuggable build", "1".equals(shell("getprop ro.debuggable").trim()));
        // The files of the layout come from the VM, not from an earlier test.
        VmIcons.trim();
        final long until = System.currentTimeMillis() / 1000 + HOLD_S;
        shell("setprop " + DOWN_UNTIL + " " + until);

        final LateImages late = new LateImages(mContext, mPackage, mContext.getUserId(), mMain);
        final int green = 0xff00ff00 | mRun;
        final RemoteViews icon = viewsOf("icon", "outage" + mRun, png(green));
        final RemoteViews layout = new RemoteViews(mPackage, R.layout.vm_test_layout);
        assertTrue(late.prepareInPlace(icon));
        assertTrue(late.prepareInPlace(layout));
        final Context context = late.context(mContext);
        final Drawable shown = onMain(() -> iconOf(icon).loadDrawable(context));
        final View root = onMain(() -> layout.apply(context, new FrameLayout(mContext)));
        late.start();
        final AutofillViews autofill = new AutofillViews(mContext, mMain);
        final WeakReference<LateImages> closed = closedSet();
        final WeakReference<FillResponse> ended = endedResponse(autofill);

        // The turns are over before the hold is, so only the service's return can bring another round.
        SystemClock.sleep(9_000);
        assertNull("made while the service was held down", onMain(() -> shown(shown)));
        assertCleared("the images of a closed UI are kept", closed);
        assertCleared("the response of an ended autofill session is kept", ended);
        assertTrue("the hold ended before the checks", System.currentTimeMillis() / 1000 < until);

        final Bitmap made = filledWithin(shown, HOLD_S * 1000 + LATER_ROUNDS_MS);
        assertNotNull("the image an outage left out was never made", made);
        assertEquals(green, made.getPixel(4, 4));
        for (int id : new int[] {R.id.vm_src_png, R.id.vm_src_bitmap_xml}) {
            assertNotNull("a file of the layout was never made",
                    onMain(() -> shown(((ImageView) root.findViewById(id)).getDrawable())));
        }
        Reference.reachabilityFence(autofill);
    }

    // Waits until the app's quota has the time of a whole round.
    private void waitForTheQuota() {
        final long end = SystemClock.uptimeMillis() + LATER_ROUNDS_MS;
        while (NotificationImageGate.roundWaitMs(mPackage) > 0) {
            assertTrue("the quota never came back", SystemClock.uptimeMillis() < end);
            SystemClock.sleep(200);
        }
    }

    @Test
    public void aSetWhoseResponseEnded_takesNoMoreRounds() throws Exception {
        // Two slow images: a round makes one of them at most. No drawable waits for them.
        waitForTheQuota();
        final RemoteViews first = viewsOf("icon-slow", "gone1" + mRun, png(0xff404040 | mRun));
        final RemoteViews second = viewsOf("icon-slow", "gone2" + mRun, png(0xff505050 | mRun));
        final LateImages late = new LateImages(mContext, mPackage, mContext.getUserId(), mMain);
        assertTrue(late.prepareInPlace(first));
        assertTrue(late.prepareInPlace(second));
        final AtomicInteger told = new AtomicInteger();
        final Object ui = new Object();
        late.whenFilled(ui, u -> {
            told.incrementAndGet();
            late.ended();
        });
        late.start();
        final long end = SystemClock.uptimeMillis() + 20_000;
        while (told.get() == 0 && SystemClock.uptimeMillis() < end) {
            SystemClock.sleep(50);
        }
        assertEquals("no first round", 1, told.get());
        final Integer opens = ProbeProvider.ICON_OPENS.get("gone2" + mRun);
        SystemClock.sleep(NotificationImageGate.roundWaitMs(mPackage) + 6_000);
        assertEquals("another round for nobody", 1, told.get());
        assertEquals("opened again for nobody", opens, ProbeProvider.ICON_OPENS.get("gone2" + mRun));
        Reference.reachabilityFence(ui);
        Reference.reachabilityFence(late);
    }

    @Test
    public void theServiceIsBack_noRoundBeforeTheQuotaHasTheTime() throws Exception {
        assumeTrue("needs a debuggable build", "1".equals(shell("getprop ro.debuggable").trim()));
        waitForTheQuota();
        final long until = System.currentTimeMillis() / 1000 + HOLD_S;
        shell("setprop " + DOWN_UNTIL + " " + until);
        final int violet = 0xff800080 | (mRun << 8 & 0xff00);
        final RemoteViews views = viewsOf("icon", "quota" + mRun, png(violet));
        final LateImages late = new LateImages(mContext, mPackage, mContext.getUserId(), mMain);
        assertTrue(late.prepareInPlace(views));
        final Context context = late.context(mContext);
        final Drawable shown = onMain(() -> iconOf(views).loadDrawable(context));
        final AtomicInteger told = new AtomicInteger();
        final Object ui = new Object();
        late.whenFilled(ui, u -> told.incrementAndGet());
        late.start();
        // The turns are over before the hold is. Then the app's other work spends its quota, for longer than the hold.
        SystemClock.sleep(9_000);
        assertNull("made while the service was held down", onMain(() -> shown(shown)));
        final long[] now = {0};
        final ImageBudget spent = new ImageBudget(0, 0, 0, () -> now[0], null, null);
        now[0] = 7_000;
        NotificationImageGate.settle(mPackage, spent, false);
        final int before = told.get();
        final long left = until * 1000 - System.currentTimeMillis();
        assertTrue("the hold ended before the checks", left > 0);
        assertTrue("the quota is back before the service", NotificationImageGate.roundWaitMs(mPackage) > left + 5_000);

        final Bitmap made = filledWithin(shown, HOLD_S * 1000 + LATER_ROUNDS_MS);
        assertNotNull("the image an outage left out was never made", made);
        assertEquals(violet, made.getPixel(4, 4));
        assertEquals("a round with no time", before + 1, told.get());
        Reference.reachabilityFence(ui);
    }

    // The images of views nobody shows, left out for the service.
    private WeakReference<LateImages> closedSet() {
        final LateImages late = new LateImages(mContext, mPackage, mContext.getUserId(), mMain);
        assertTrue(late.prepareInPlace(viewsOf("icon", "closed" + mRun, png(0xff101010 | mRun))));
        late.start();
        return new WeakReference<>(late);
    }

    // A response of an autofill service whose session ended while its images were left out for the service. The UI
    // told of them holds the response, as the dataset picker does.
    private WeakReference<FillResponse> endedResponse(AutofillViews autofill) {
        final FillResponse response = new FillResponse.Builder()
                .addDataset(new Dataset.Builder(viewsOf("icon", "ended" + mRun, png(0xff202020 | mRun)))
                        .setValue(new AutofillId(1), AutofillValue.forText("value"))
                        .build())
                .build();
        onMain(() -> autofill.contextFor(response, mPackage, mContext.getUserId(), mContext));
        final Object[] ui = {response};
        onMain(() -> {
            autofill.whenFilled(response, ui, u -> { });
            return null;
        });
        return new WeakReference<>(response);
    }

    private static void assertCleared(String what, WeakReference<?> ref) throws Exception {
        final AtomicInteger n = new AtomicInteger();
        for (int i = 0; i < 10 && ref.get() != null; i++) {
            // The threads that worked for it do something else, so no stack frame of theirs holds it.
            for (int thread = 0; thread < 3; thread++) {
                ImageThreads.execute("late.rounds.other" + thread, () -> SystemClock.sleep(50));
            }
            onMain(n::incrementAndGet);
            SystemClock.sleep(100);
            Runtime.getRuntime().gc();
        }
        assertNull(what, ref.get());
    }

    @Test
    public void anImageAskedForInAnotherWindowOfTheCache_isStillTheSameImage() throws Exception {
        // The cache key of a URI changes with every 30 s window. A round that crosses one must not count the image
        // twice: here the caps allow one image.
        final Icon icon = Icon.createWithContentUri(
                "content://" + ProbeProvider.AUTHORITY + "/icon/window" + mRun);
        final int grey = 0xff303030 | mRun;
        ProbeProvider.ICONS.put("window" + mRun, png(grey));
        final ImageBudget budget = new ImageBudget(0, 1, ImageBudget.MAX_PIXELS);
        final NotificationImageGate gate = NotificationImageGate.forNotification(mContext, mPackage,
                mContext.getUserId(), 64, 64, 64, budget);
        final String window = VmIcons.cacheKey(icon, mContext, mPackage, "64x64");
        final Icon none = onImageThread(() -> gate.layoutIcon(icon));
        assertEquals("made with no time", 1, none.getBitmap().getWidth());
        while (window.equals(VmIcons.cacheKey(icon, mContext, mPackage, "64x64"))) {
            SystemClock.sleep(200);
        }
        budget.nextRound(10_000);
        final Icon made = onImageThread(() -> gate.layoutIcon(icon));
        assertEquals("not made in the next window", 8, made.getBitmap().getWidth());
        assertEquals(grey, made.getBitmap().getPixel(4, 4));
        assertEquals(1, budget.images());
    }
}
