/*
 * Copyright (C) 2017 The Android Open Source Project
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

package com.android.systemui.shared.recents;

import android.graphics.Bitmap;
import android.graphics.Insets;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.UserHandle;
import android.view.KeyEvent;
import android.view.MotionEvent;
import com.android.internal.util.ScreenshotRequest;

import com.android.systemui.shared.recents.IStoppableAppsListener;
import com.android.systemui.shared.recents.model.Task;

/**
 * Temporary callbacks into SystemUI.
 */
interface ISystemUiProxy {

    /**
     * Begins screen pinning on the provided {@param taskId}.
     */
    oneway void startScreenPinning(int taskId) = 1;

    /**
     * Proxies motion events from the homescreen UI to the status bar. Only called when
     * swipe down is detected on WORKSPACE. The sender guarantees the following order of events on
     * the tracking pointer.
     *
     * Normal gesture: DOWN, MOVE/POINTER_DOWN/POINTER_UP)*, UP or CANCLE
     */
    oneway void onStatusBarTouchEvent(in MotionEvent event) = 9;

    /**
     * Proxies the assistant gesture's progress started from navigation bar.
     */
    oneway void onAssistantProgress(float progress) = 12;

    /**
    * Proxies the assistant gesture fling velocity (in pixels per millisecond) upon completion.
    * Velocity is 0 for drag gestures.
    */
    oneway void onAssistantGestureCompletion(float velocity) = 18;

    /**
     * Start the assistant.
     */
    oneway void startAssistant(in Bundle bundle) = 13;

    /**
     * Indicates that the given Assist invocation types should be handled by Launcher via
     * LauncherProxy#onAssistantOverrideInvoked and should not be invoked by SystemUI.
     *
     * @param invocationTypes The invocation types that will henceforth be handled via
     *         LauncherProxy (Launcher); other invocation types should be handled by SysUI.
     */
    oneway void setAssistantOverridesRequested(in int[] invocationTypes) = 53;

    /**
     * Notifies that the accessibility button in the system's navigation area has been clicked
     */
    oneway void notifyAccessibilityButtonClicked(int displayId) = 15;

    /**
     * Notifies that the accessibility button in the system's navigation area has been long clicked
     */
    oneway void notifyAccessibilityButtonLongClicked() = 16;

    /**
     * Ends the system screen pinning.
     */
    oneway void stopScreenPinning() = 17;

    /**
     * Notifies that quickstep will switch to a new task
     * @param rotation indicates which Surface.Rotation the gesture was started in
     */
    oneway void notifyPrioritizedRotation(int rotation) = 25;

    /**
     * Notifies to expand notification panel.
     */
    oneway void expandNotificationPanel() = 29;

    /**
     * Notifies SystemUI of KEYCODE_BACK. If the passed KeyEvent is not null, SystemUI may use it to
     * show a predictive back animation, otherwise it will send a ACTION_DOWN followed by ACTION_UP.
     */
    oneway void onBackEvent(in KeyEvent keyEvent, int displayId) = 44;

    /** Sets home rotation enabled. */
    oneway void setHomeRotationEnabled(boolean enabled) = 45;

    /** Notifies when taskbar status updated */
    oneway void notifyTaskbarStatus(boolean visible, boolean stashed) = 47;

    /**
     * Notifies sysui when taskbar requests autoHide to stop auto-hiding
     * If called to suspend, caller is also responsible for calling this method to un-suspend
     * @param suspend should be true to stop auto-hide, false to resume normal behavior
     */
    oneway void notifyTaskbarAutohideSuspend(boolean suspend) = 48;

    /**
     * Notifies that the IME switcher button has been pressed.
     */
    oneway void onImeSwitcherPressed() = 49;

    /**
     * Notifies to toggle notification panel.
     */
    oneway void toggleNotificationPanel() = 50;

    /**
     * Handle the screenshot request.
     */
    oneway void takeScreenshot(in ScreenshotRequest request) = 51;

    /**
     * Dispatches trackpad status bar motion event to the notification shade. Currently these events
     * are from the input monitor in {@link TouchInteractionService}. This is different from
     * {@link #onStatusBarTouchEvent} above in that, this directly dispatches motion events to the
     * notification shade, while {@link #onStatusBarTouchEvent} relies on setting the launcher
     * window slippery to allow the frameworks to route those events after passing the initial
     * threshold.
     */
    oneway void onStatusBarTrackpadEvent(in MotionEvent event) = 52;

    /**
     * Animate the nav bar being long-pressed.
     *
     * @param isTouchDown {@code true} if the button is starting to be pressed ({@code false} if
     *                                released or canceled)
     * @param shrink {@code true} if the handle should shrink, {@code false} if it should grow
     * @param durationMs how long the animation should take (for the {@code isTouchDown} case, this
     *                   should be the same as the amount of time to trigger a long-press)
     */
    oneway void animateNavBarLongPress(boolean isTouchDown, boolean shrink, long durationMs) = 54;

    /**
     * Set the override value for home button long press duration in ms and slop multiplier and
     * haptic.
     */
    oneway void setOverrideHomeButtonLongPress(long duration, float slopMultiplier, boolean haptic)
            = 55;

    /**
     * Notifies to toggle quick settings panel.
     */
    oneway void toggleQuickSettingsPanel() = 56;

    /**
     * Notifies that the IME Switcher button has been long pressed.
     */
    oneway void onImeSwitcherLongPress() = 57;

    /**
     * Updates contextual education stats when target gesture type is triggered.
     */
    oneway void updateContextualEduStats(boolean isTrackpadGesture, String gestureType) = 58;

    /**
     * Sent after layout is performed for the "recents" button and it is visible on screen.
     */
    oneway void notifyRecentsButtonPositionChanged(in Rect position) = 59;

    /**
     * Notifies SystemUI of a KeyEvent of the specified type (e.g. KEYCODE_BACK, KEYCODE_HOME).
     */
    oneway void onKeyEvent(int keycode, int displayId) = 60;

    /**
     * Notifies SystemUI that Overview is shown in the given display.
     */
    oneway void onOverviewShown(int displayId) = 61;

    /**
     * Notifies SystemUI that Overview is shown in the given display.
     */
    oneway void onOverviewHidden(int displayId) = 62;

    /**
     * Notifies SystemUI that the IME switcher button position has changed.
     * @param buttonGravity Gravity value describing the position (e.g. Gravity.BOTTOM | Gravity.END).
     */
    oneway void notifyImeSwitcherButtonPositionChanged(int buttonGravity) = 63;

    /**
     * Notifies SystemUI whether the cue bar is showing or hidden.
     *
     * @param visible {@code true} if the cue bar is showing, {@code false} if hidden.
     */
    oneway void onCueBarVisibilityChanged(boolean visible) = 64;

    /**
     * Notifies SystemUI of a double tap to sleep gesture and the spatial coordinates of the origin.
     */
    oneway void notifyDoubleTapToSleep(int x, int y) = 65;

    // Next id = 66

    // DiamaneOS, Tally shell: Recents' "Still running · Stop". These ids start at 1000, so that
    // upstream's next ids never collide with them.

    /**
     * Sets the listener that learns which apps Recents may offer to stop, or removes it (null).
     * SystemUI tells it the current set at once and again whenever the set changes, only while the
     * caller is the current user's recents app and only while the Tally shell is on. SystemUI drops
     * the listener when it lets go of Launcher. Setting the listener again (for example when
     * Recents opens) makes SystemUI check every app's policy and tell the whole set again.
     */
    oneway void setStoppableAppsListener(IStoppableAppsListener listener) = 1000;

    /**
     * Stops an app for Recents' Stop button, as the Stop button of SystemUI's Active apps dialog
     * does, and like that dialog only once the lock screen is gone. SystemUI first checks again
     * that the app is one it would report to the listener above. If not, or while the lock screen
     * shows, it ignores the call and brings the listener up to date. Does nothing unless the Tally
     * shell is on.
     */
    oneway void stopApp(String packageName, int userId) = 1001;

    /**
     * Turns the screen off for Home's double tap, as a press of the power button does, so the
     * phone locks as the power button would lock it. Does nothing unless the Tally shell is on.
     */
    oneway void goToSleep() = 1002;
}

