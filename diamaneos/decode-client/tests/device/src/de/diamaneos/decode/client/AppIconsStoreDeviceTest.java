/* Copyright (C) 2026 DiamaneOS */
package de.diamaneos.decode.client;

import static org.junit.Assert.*;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * An app resource icon of a notification, the media output dialog, the shortcut helper and the other icons of
 * {@link AppIcons} and {@link ForeignIcons} comes at once from a clean copy the system server made, and a missing copy
 * is asked for, with no decode here.
 */
@RunWith(AndroidJUnit4.class)
public class AppIconsStoreDeviceTest {
    private final Context mContext = InstrumentationRegistry.getInstrumentation().getTargetContext();

    private static final class Copies implements CleanCopies {
        final Bitmap bitmap;
        final Set<String> missed = ConcurrentHashMap.newKeySet();

        Copies(Bitmap bitmap) {
            this.bitmap = bitmap;
        }

        @Override public Entry load(String key) {
            return bitmap == null ? null : new Entry(bitmap, null);
        }

        @Override public void missed(String key, String apk, String file, int density, int w, int h,
                String resource, int user) {
            missed.add(file);
        }
    }

    @Before public void fresh() {
        AppIcons.trim();
    }

    @After public void restore() {
        AppIcons.setStore(null);
        AppIcons.trim();
    }

    private Icon icon() {
        return Icon.createWithResource(mContext.getPackageName(),
                de.diamaneos.decode.client.tests.R.drawable.vm_test_green);
    }

    @Test public void aMadeCopyShowsAtOnce() {
        final Bitmap copy = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888);
        copy.eraseColor(Color.RED);
        final Copies copies = new Copies(copy);
        AppIcons.setStore(copies);
        final Icon shown = AppIcons.forViewOrNull(mContext, icon(), mContext.getUserId(), mContext.getPackageName(), null);
        assertNotNull("the copy of the store was not used", shown);
        final Drawable drawable = shown.loadDrawable(mContext);
        assertTrue(drawable instanceof BitmapDrawable);
        assertEquals(Color.RED, ((BitmapDrawable) drawable).getBitmap().getPixel(0, 0));
        assertTrue("nothing to ask for", copies.missed.isEmpty());
    }

    @Test public void aMissingCopyIsAskedForAndTheIconComesLater() {
        final Copies copies = new Copies(null);
        AppIcons.setStore(copies);
        final Icon shown = AppIcons.forViewOrNull(mContext, icon(), mContext.getUserId(), mContext.getPackageName(), null);
        assertNull(shown);
        assertFalse("the missing copy was not asked for", copies.missed.isEmpty());
    }

    @Test public void backgroundStoreDoesNotAskUrgently() {
        assertTrue("urgent store asks urgently", CleanImages.get(mContext).isUrgent());
        assertFalse("background store stays out of the urgent lane", CleanImages.background(mContext).isUrgent());
    }
}
