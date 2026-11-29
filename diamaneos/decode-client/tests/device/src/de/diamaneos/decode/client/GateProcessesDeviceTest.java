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
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.Process;
import android.os.UserHandle;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.android.internal.diamaneos.cleancopies.CleanCopyGate;

import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Which processes get the clean copy gate ({@link CleanCopyGate#gatesProcess}, what installForApp asks at bind):
 * every process of a gated system app, in any user, as the system uid and as any uid outside the isolated ranges, and
 * no isolated one (an isolated service, also one an app zygote starts). Apps outside the system image and the exempt
 * decode service and shell get no gate. A change that lets more processes go without the gate fails here.
 */
@RunWith(AndroidJUnit4.class)
public class GateProcessesDeviceTest {
    private final Context mContext = InstrumentationRegistry.getInstrumentation().getTargetContext();

    // System apps with isolated services of their own (the camera's processing, WebView's renderers) and without.
    private static final String[] SYSTEM_APPS = {
        "com.android.systemui", "com.android.settings", "app.grapheneos.camera", "app.vanadium.webview",
    };

    // The bounds of both isolated uid ranges, in the first user and in another.
    private static final int[] ISOLATED_UIDS = {
        Process.FIRST_ISOLATED_UID, Process.FIRST_ISOLATED_UID + 1, Process.LAST_ISOLATED_UID,
        Process.FIRST_APP_ZYGOTE_ISOLATED_UID, Process.LAST_APP_ZYGOTE_ISOLATED_UID,
        UserHandle.getUid(10, Process.FIRST_ISOLATED_UID), UserHandle.getUid(10, Process.LAST_APP_ZYGOTE_ISOLATED_UID),
    };

    private ApplicationInfo app(String packageName) throws Exception {
        return mContext.getPackageManager().getApplicationInfo(packageName, 0);
    }

    @Test
    public void everyProcessOfASystemAppButAnIsolatedOneIsGated() throws Exception {
        for (String name : SYSTEM_APPS) {
            final ApplicationInfo ai = app(name);
            assertTrue(name + " is a system app", ai.isSystemApp());
            final int appId = UserHandle.getAppId(ai.uid);
            final int[] gated = {
                ai.uid, UserHandle.getUid(10, appId), UserHandle.getUid(150, appId), Process.toSdkSandboxUid(ai.uid),
                Process.SYSTEM_UID, Process.FIRST_APPLICATION_UID, Process.LAST_APPLICATION_UID,
                // Just outside the isolated ranges.
                Process.FIRST_APP_ZYGOTE_ISOLATED_UID - 1, UserHandle.getUid(1, 0),
            };
            for (int uid : gated) {
                assertTrue(name + " as uid " + uid + " must be gated", CleanCopyGate.gatesProcess(ai, name, uid));
            }
            for (int uid : ISOLATED_UIDS) {
                assertFalse(name + " as isolated uid " + uid + " decodes as before",
                        CleanCopyGate.gatesProcess(ai, name, uid));
            }
        }
        assertEquals("Settings runs as the system uid", Process.SYSTEM_UID, app("com.android.settings").uid);
    }

    @Test
    public void onlyTheTwoIsolatedRangesAreExempt() throws Exception {
        final ApplicationInfo ai = app("app.grapheneos.camera");
        for (int user : new int[] {0, 10}) {
            for (int appId = 0; appId < UserHandle.PER_USER_RANGE; appId++) {
                final boolean isolated = (appId >= Process.FIRST_ISOLATED_UID && appId <= Process.LAST_ISOLATED_UID)
                        || (appId >= Process.FIRST_APP_ZYGOTE_ISOLATED_UID
                                && appId <= Process.LAST_APP_ZYGOTE_ISOLATED_UID);
                final int uid = UserHandle.getUid(user, appId);
                if (CleanCopyGate.gatesProcess(ai, ai.packageName, uid) == isolated) {
                    fail("uid " + uid + (isolated ? " is isolated and must decode as before" : " must be gated"));
                }
            }
        }
    }

    @Test
    public void appsOutsideTheSystemImageAndTheExemptOnesAreNotGated() throws Exception {
        final ApplicationInfo own = mContext.getApplicationInfo();
        assertFalse("the test APK is not a system app", own.isSystemApp());
        assertFalse(CleanCopyGate.gatesProcess(own, own.packageName, own.uid));
        assertFalse("this process", CleanCopyGate.gatesProcess(own, own.packageName, Process.myUid()));
        for (String name : new String[] {"com.android.shell", "de.diamaneos.sanitizer"}) {
            final ApplicationInfo ai = app(name);
            assertTrue(name + " is a system app", ai.isSystemApp());
            assertFalse(name + " is exempt", CleanCopyGate.gatesProcess(ai, name, ai.uid));
        }
        assertFalse("no application info", CleanCopyGate.gatesProcess(null, "com.android.systemui", 10_000));
    }
}
