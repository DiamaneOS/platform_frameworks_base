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

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Instrumentation;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.UiAutomation;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.Icon;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Process;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Opens three real SystemUI surfaces that show app icons decoded in the protected VM and checks the rendered pixels
 * on screen: the media output dialog, System UI Tuner's shortcut picker, and the keyboard shortcut helper.
 */
@RunWith(AndroidJUnit4.class)
public class SystemUiSurfaceIconsDeviceTest {
    private static final String CHANNEL = "sysui-surface-icons";
    private static final int MEDIA_NOTIF_ID = 4101;
    private static final String SYSUI = "com.android.systemui";
    private static final String TUNER_COMPONENT = SYSUI + "/.tuner.TunerActivity";

    private final Instrumentation mInst = InstrumentationRegistry.getInstrumentation();
    private final Context mContext = mInst.getTargetContext();
    private final UiAutomation mUi = mInst.getUiAutomation();

    @Before
    public void wakeScreen() {
        final AccessibilityServiceInfo info = mUi.getServiceInfo();
        if (info != null) {
            info.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
            mUi.setServiceInfo(info);
        }
        shell("input keyevent KEYCODE_WAKEUP");
        shell("wm dismiss-keyguard");
        SystemClock.sleep(400);
    }

    @After
    public void cleanUp() {
        final NotificationManager nm = mContext.getSystemService(NotificationManager.class);
        nm.cancel(MEDIA_NOTIF_ID);
        nm.deleteNotificationChannel(CHANNEL);
        shell("setprop log.tag.VmDecodeMade ''");
    }

    private String shell(String cmd) {
        try (InputStream in = new android.os.ParcelFileDescriptor.AutoCloseInputStream(
                mUi.executeShellCommand(cmd))) {
            final ByteArrayOutputStream out = new ByteArrayOutputStream();
            final byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
            return out.toString(StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new RuntimeException("shell failed: " + cmd, e);
        }
    }

    private static boolean isStrongRed(int argb) {
        final int r = Color.red(argb);
        final int g = Color.green(argb);
        final int b = Color.blue(argb);
        return r >= 180 && g <= 80 && b <= 80;
    }

    private static boolean isSaturated(int argb) {
        final int r = Color.red(argb);
        final int g = Color.green(argb);
        final int b = Color.blue(argb);
        final int max = Math.max(r, Math.max(g, b));
        final int min = Math.min(r, Math.min(g, b));
        return (max - min) >= 60 && max >= 90;
    }

    private static int countPixels(Bitmap shot, Rect bounds, boolean redOnly) {
        final int left = Math.max(0, bounds.left);
        final int top = Math.max(0, bounds.top);
        final int right = Math.min(shot.getWidth(), bounds.right);
        final int bottom = Math.min(shot.getHeight(), bounds.bottom);
        int count = 0;
        for (int y = top; y < bottom; y += 2) {
            for (int x = left; x < right; x += 2) {
                final int c = shot.getPixel(x, y);
                if (redOnly ? isStrongRed(c) : isSaturated(c)) {
                    count++;
                }
            }
        }
        return count;
    }

    /** SystemUI's own text for a string resource, in the phone's language. */
    private String sysuiString(String name) {
        try {
            final Resources res = mContext.getPackageManager().getResourcesForApplication(SYSUI);
            final int id = res.getIdentifier(name, "string", SYSUI);
            assertTrue("SystemUI has no string " + name, id != 0);
            return res.getString(id);
        } catch (PackageManager.NameNotFoundException e) {
            throw new AssertionError("no " + SYSUI, e);
        }
    }

    private AccessibilityNodeInfo findNodeByText(String needle, boolean exact) {
        final List<AccessibilityWindowInfo> windows = mUi.getWindows();
        for (AccessibilityWindowInfo w : windows) {
            final AccessibilityNodeInfo root = w.getRoot();
            if (root == null) {
                continue;
            }
            final AccessibilityNodeInfo hit = findInTree(root, needle, exact);
            if (hit != null) {
                return hit;
            }
        }
        final AccessibilityNodeInfo active = mUi.getRootInActiveWindow();
        return active == null ? null : findInTree(active, needle, exact);
    }

    private static AccessibilityNodeInfo findInTree(AccessibilityNodeInfo node, String needle, boolean exact) {
        if (node == null) {
            return null;
        }
        final CharSequence text = node.getText();
        final CharSequence desc = node.getContentDescription();
        if (matches(text, needle, exact) || matches(desc, needle, exact)) {
            return node;
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            final AccessibilityNodeInfo hit = findInTree(node.getChild(i), needle, exact);
            if (hit != null) {
                return hit;
            }
        }
        return null;
    }

    private static boolean matches(CharSequence value, String needle, boolean exact) {
        if (value == null) {
            return false;
        }
        final String s = value.toString().trim();
        return exact ? s.equalsIgnoreCase(needle) : s.toLowerCase(Locale.ROOT).contains(needle.toLowerCase(Locale.ROOT));
    }

    private boolean clickText(String needle, boolean exact, long timeoutMs) {
        final long end = SystemClock.uptimeMillis() + timeoutMs;
        while (SystemClock.uptimeMillis() < end) {
            final AccessibilityNodeInfo node = findNodeByText(needle, exact);
            if (node != null) {
                AccessibilityNodeInfo target = node;
                while (target != null && !target.isClickable()) {
                    target = target.getParent();
                }
                if (target != null && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return true;
                }
                final Rect r = new Rect();
                node.getBoundsInScreen(r);
                if (!r.isEmpty()) {
                    shell("input tap " + r.centerX() + " " + r.centerY());
                    return true;
                }
            }
            SystemClock.sleep(250);
        }
        return false;
    }

    private static void collectVisibleIconRects(AccessibilityNodeInfo node, List<Rect> out, int maxRight) {
        if (node == null) {
            return;
        }
        final CharSequence cls = node.getClassName();
        final String id = node.getViewIdResourceName();
        if ((cls != null && cls.toString().endsWith("ImageView"))
                || (id != null && id.endsWith(":id/icon"))) {
            final Rect r = new Rect();
            node.getBoundsInScreen(r);
            if (!r.isEmpty() && r.width() >= 24 && r.height() >= 24 && r.left < maxRight) {
                out.add(r);
            }
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            collectVisibleIconRects(node.getChild(i), out, maxRight);
        }
    }

    private Rect findSystemUiDialogBounds() {
        for (AccessibilityWindowInfo w : mUi.getWindows()) {
            final AccessibilityNodeInfo root = w.getRoot();
            if (root != null && SYSUI.equals(String.valueOf(root.getPackageName()))) {
                final Rect r = new Rect();
                w.getBoundsInScreen(r);
                if (r.height() > 300 && r.width() > 300) {
                    return r;
                }
            }
        }
        final AccessibilityNodeInfo active = mUi.getRootInActiveWindow();
        if (active != null && SYSUI.equals(String.valueOf(active.getPackageName()))) {
            final Rect r = new Rect();
            active.getBoundsInScreen(r);
            if (r.height() > 300 && r.width() > 300) {
                return r;
            }
        }
        return null;
    }

    private String describeWindows() {
        final StringBuilder sb = new StringBuilder();
        for (AccessibilityWindowInfo w : mUi.getWindows()) {
            final AccessibilityNodeInfo root = w.getRoot();
            final Rect r = new Rect();
            w.getBoundsInScreen(r);
            sb.append('[').append(w.getType()).append(':').append(w.getTitle()).append(':')
                    .append(root == null ? "null" : root.getPackageName()).append(':').append(r).append("] ");
        }
        final AccessibilityNodeInfo active = mUi.getRootInActiveWindow();
        sb.append("active=").append(active == null ? "null" : active.getPackageName());
        return sb.toString();
    }

    /**
     * Media output dialog: posts a silent MediaStyle notification whose large icon is this test's solid red bitmap
     * resource, opens SystemUI's media output dialog for this package, and checks that the red icon pixels render
     * inside the dialog.
     */
    @Test
    public void mediaOutputDialogShowsDecodedIconPixels() throws Exception {
        final NotificationManager nm = mContext.getSystemService(NotificationManager.class);
        final NotificationChannel ch = new NotificationChannel(CHANNEL, "Surface icon check",
                NotificationManager.IMPORTANCE_LOW);
        ch.setSound(null, null);
        ch.enableVibration(false);
        nm.createNotificationChannel(ch);

        final AtomicReference<MediaSession> made = new AtomicReference<>();
        mInst.runOnMainSync(() -> {
            final MediaSession session = new MediaSession(mContext, "surface-icon-proof");
            session.setMetadata(new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, "Surface Icon Proof")
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, "DiamaneOS test")
                    .build());
            session.setPlaybackState(new PlaybackState.Builder()
                    .setState(PlaybackState.STATE_PLAYING, 0, 1f)
                    .setActions(PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_PAUSE)
                    .build());
            session.setActive(true);
            made.set(session);
        });
        final MediaSession session = made.get();
        final String sysuiPid = shell("pidof " + SYSUI).trim();
        try {
            shell("setprop log.tag.VmDecodeMade DEBUG");
            shell("logcat -b all -c");
            SystemClock.sleep(1_200);
            nm.notify(MEDIA_NOTIF_ID, new Notification.Builder(mContext, CHANNEL)
                    .setSmallIcon(Icon.createWithResource(mContext,
                            de.diamaneos.decode.client.tests.R.drawable.vm_test_green))
                    .setLargeIcon(Icon.createWithResource(mContext,
                            de.diamaneos.decode.client.tests.R.drawable.vm_test_red))
                    .setContentTitle("Surface Icon Proof")
                    .setContentText("Media output dialog icon check")
                    .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken()))
                    .build());
            SystemClock.sleep(2_000);

            // SystemUI's receiver takes only senders that hold MODIFY_AUDIO_ROUTING, and only its internal
            // action names the user.
            DeviceShell.sendBroadcastWithAudioRouting(mContext,
                    new Intent("com.android.systemui.action.LAUNCH_MEDIA_OUTPUT_DIALOG_INTERNAL")
                    .setPackage(SYSUI)
                    .putExtra("package_name", mContext.getPackageName())
                    .putExtra("user_handle", Process.myUserHandle()));

            Rect dialogBounds = null;
            int redPixels = 0;
            final long end = SystemClock.uptimeMillis() + 10_000;
            while (SystemClock.uptimeMillis() < end) {
                final Rect bounds = findSystemUiDialogBounds();
                if (bounds != null) {
                    dialogBounds = bounds;
                    final Bitmap shot = mUi.takeScreenshot();
                    if (shot != null) {
                        redPixels = countPixels(shot, dialogBounds, true);
                        shot.recycle();
                        if (redPixels >= 40) {
                            break;
                        }
                    }
                }
                SystemClock.sleep(400);
            }
            assertNotNull("media output dialog window did not open: " + describeWindows(), dialogBounds);
            assertTrue("expected decoded red icon pixels in media output dialog " + dialogBounds
                    + ", saw " + redPixels + " (" + describeWindows() + ")", redPixels >= 40);
            final String log = shell("logcat -d -b main");
            assertFalse("placeholder shown in SystemUI during media output dialog",
                    hasSystemUiPlaceholder(log, sysuiPid));
        } finally {
            shell("input keyevent KEYCODE_BACK");
            SystemClock.sleep(400);
            nm.cancel(MEDIA_NOTIF_ID);
            mInst.runOnMainSync(session::release);
        }
    }

    /**
     * System UI Tuner: enables TunerActivity, opens Lock screen -> Left shortcut (ShortcutPicker), and checks that
     * installed app icons rendered via ForeignIcons.loadOrNeutral show real coloured pixels rather than neutral
     * placeholders.
     */
    @Test
    public void systemUiTunerShortcutPickerShowsDecodedAppIconPixels() {
        final String before = shell("pm list packages -d").trim();
        final boolean wasDisabled = !shell("dumpsys package " + SYSUI + " | grep -A2 TunerActivity")
                .contains("enabled=1");
        final String sysuiPid = shell("pidof " + SYSUI).trim();
        try {
            shell("setprop log.tag.VmDecodeMade DEBUG");
            shell("logcat -b all -c");
            // The shell may change a component only of a test package: root enables the Tuner.
            shell("su 0 pm enable " + TUNER_COMPONENT);
            shell("am start -W -n " + TUNER_COMPONENT);
            SystemClock.sleep(1_000);
            // Dismiss the one-time System UI Tuner warning dialog if it appears.
            clickText(sysuiString("got_it"), true, 2_000);
            SystemClock.sleep(500);
            assertTrue("could not open Lock screen in System UI Tuner",
                    clickText(sysuiString("tuner_lock_screen"), false, 5_000));
            SystemClock.sleep(700);
            assertTrue("could not open Left shortcut in System UI Tuner",
                    clickText(sysuiString("lockscreen_shortcut_left"), false, 5_000));
            SystemClock.sleep(1_500);

            int colouredIcons = 0;
            int totalIcons = 0;
            final long end = SystemClock.uptimeMillis() + 8_000;
            while (SystemClock.uptimeMillis() < end) {
                final AccessibilityNodeInfo root = mUi.getRootInActiveWindow();
                final Bitmap shot = mUi.takeScreenshot();
                if (root != null && shot != null) {
                    final List<Rect> icons = new ArrayList<>();
                    collectVisibleIconRects(root, icons, shot.getWidth() / 3);
                    totalIcons = icons.size();
                    colouredIcons = 0;
                    for (Rect r : icons) {
                        if (countPixels(shot, r, false) >= 20) {
                            colouredIcons++;
                        }
                    }
                    shot.recycle();
                    if (colouredIcons >= 2) {
                        break;
                    }
                }
                SystemClock.sleep(400);
            }
            assertTrue("expected at least 2 coloured app icons in System UI Tuner ShortcutPicker, saw "
                    + colouredIcons + " of " + totalIcons + " icon views", colouredIcons >= 2);
            final String log = shell("logcat -d -b main");
            assertFalse("placeholder shown in SystemUI during System UI Tuner",
                    hasSystemUiPlaceholder(log, sysuiPid));
        } finally {
            shell("input keyevent KEYCODE_HOME");
            SystemClock.sleep(400);
            if (wasDisabled) {
                shell("su 0 pm disable " + TUNER_COMPONENT);
            }
            shell("am force-stop " + SYSUI + ":tuner");
        }
    }

    /**
     * Keyboard shortcut helper: broadcasts ACTION_SHOW_KEYBOARD_SHORTCUTS, expands "App shortcuts" (whose icons are
     * loaded by ShortcutIcon via loadShortcutHelperImage / ForeignIcons.SHORTCUT_HELPER), and checks that coloured
     * decoded app icon pixels render inside the shortcut helper window.
     */
    @Test
    public void keyboardShortcutHelperShowsDecodedIconPixels() {
        final String sysuiPid = shell("pidof " + SYSUI).trim();
        final String appShortcutsLabel = sysuiString("shortcut_helper_category_app_shortcuts");
        try {
            shell("setprop log.tag.VmDecodeMade DEBUG");
            shell("logcat -b all -c");
            SystemClock.sleep(1_200);
            mContext.sendBroadcast(new Intent(Intent.ACTION_SHOW_KEYBOARD_SHORTCUTS));
            SystemClock.sleep(1_200);
            // Hide the soft keyboard if it opened over the shortcut helper's search bar.
            for (AccessibilityWindowInfo w : mUi.getWindows()) {
                if (w.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                    shell("input keyevent KEYCODE_BACK");
                    SystemClock.sleep(600);
                    break;
                }
            }
            assertTrue("could not expand App shortcuts in keyboard shortcut helper: " + describeWindows(),
                    clickText(appShortcutsLabel, false, 5_000));
            SystemClock.sleep(1_500);

            Rect helperBounds = null;
            int colouredPixels = 0;
            final long end = SystemClock.uptimeMillis() + 10_000;
            while (SystemClock.uptimeMillis() < end) {
                final Rect winBounds = findSystemUiDialogBounds();
                final AccessibilityNodeInfo appShortcuts = findNodeByText(appShortcutsLabel, false);
                if (winBounds != null) {
                    helperBounds = winBounds;
                    final Bitmap shot = mUi.takeScreenshot();
                    if (shot != null) {
                        // Scan the left icon column below the "App shortcuts" header where ShortcutIcon draws.
                        final int top = appShortcuts != null
                                ? rectOf(appShortcuts).bottom : winBounds.top + winBounds.height() / 4;
                        final Rect iconStrip = new Rect(
                                winBounds.left, top, winBounds.left + winBounds.width() / 4, winBounds.bottom);
                        colouredPixels = countPixels(shot, iconStrip, false);
                        shot.recycle();
                        if (colouredPixels >= 80) {
                            break;
                        }
                    }
                }
                SystemClock.sleep(400);
            }
            assertNotNull("keyboard shortcut helper did not open: " + describeWindows(), helperBounds);
            assertTrue("expected decoded coloured app icon pixels in keyboard shortcut helper App shortcuts "
                    + helperBounds + ", saw " + colouredPixels + " (" + describeWindows() + ")", colouredPixels >= 80);
            final String log = shell("logcat -d -b main");
            assertFalse("placeholder shown in SystemUI during keyboard shortcut helper",
                    hasSystemUiPlaceholder(log, sysuiPid));
        } finally {
            mContext.sendBroadcast(new Intent(Intent.ACTION_DISMISS_KEYBOARD_SHORTCUTS));
            SystemClock.sleep(400);
        }
    }

    private static Rect rectOf(AccessibilityNodeInfo node) {
        final Rect r = new Rect();
        node.getBoundsInScreen(r);
        return r;
    }

    private static boolean hasSystemUiPlaceholder(String log, String sysuiPid) {
        if (sysuiPid == null || sysuiPid.isEmpty()) {
            return false;
        }
        for (String line : log.split("\n")) {
            if (line.contains("placeholder shown") && line.contains(" " + sysuiPid + " ")) {
                return true;
            }
        }
        return false;
    }
}
