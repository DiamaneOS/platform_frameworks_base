package com.android.server.ext;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.content.pm.GosPackageState;
import android.content.pm.GosPackageStateFlag;
import android.content.pm.UserInfo;
import android.ext.AppCommunicationScopeRule;
import android.os.Process;
import android.os.UserHandle;
import android.util.ArrayMap;
import android.util.ArraySet;
import android.util.SparseArray;

import com.android.server.pm.Computer;
import com.android.server.pm.ComputerLocked;
import com.android.server.pm.PackageSetting;
import com.android.server.pm.SharedUserSetting;
import com.android.server.pm.pkg.PackageStateInternal;
import com.android.server.pm.pkg.PackageUserStateInternal;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/** Unit tests for {@link AppCommunicationScopeRule} allowlist codec and symmetric policy logic. */
public class AppCommunicationScopeTest {

    private static final int APP_A = Process.FIRST_APPLICATION_UID + 10;
    private static final int APP_B = Process.FIRST_APPLICATION_UID + 20;

    private static GosPackageState restricted(String... allowed) {
        long flags = 1L << GosPackageStateFlag.RESTRICT_APP_COMMUNICATION;
        byte[] raw = AppCommunicationScopeRule.encodeAllowlist(Arrays.asList(allowed));
        return new GosPackageState(flags, 0L, null, null, raw);
    }

    private static GosPackageState unrestricted() {
        return GosPackageState.DEFAULT;
    }

    @Test
    public void unrestrictedPairIsAllowed() {
        assertFalse(AppCommunicationScopeRule.isPairBlocked(
                APP_A, false, new String[]{"com.example.a"}, unrestricted(),
                APP_B, false, new String[]{"com.example.b"}, unrestricted()));
    }

    @Test
    public void oneSideRestrictedBlocksSymmetrically() {
        GosPackageState stateA = restricted();
        assertTrue(AppCommunicationScopeRule.isPairBlocked(
                APP_A, false, new String[]{"com.example.a"}, stateA,
                APP_B, false, new String[]{"com.example.b"}, unrestricted()));
        assertTrue(AppCommunicationScopeRule.isPairBlocked(
                APP_B, false, new String[]{"com.example.b"}, unrestricted(),
                APP_A, false, new String[]{"com.example.a"}, stateA));
    }

    @Test
    public void oneSideRestrictedAllowsListedPeerSymmetrically() {
        GosPackageState stateA = restricted("com.example.b");
        assertFalse(AppCommunicationScopeRule.isPairBlocked(
                APP_A, false, new String[]{"com.example.a"}, stateA,
                APP_B, false, new String[]{"com.example.b"}, unrestricted()));
        assertFalse(AppCommunicationScopeRule.isPairBlocked(
                APP_B, false, new String[]{"com.example.b"}, unrestricted(),
                APP_A, false, new String[]{"com.example.a"}, stateA));
    }

    @Test
    public void bothSidesRestrictedRequiresMutualAllowlist() {
        GosPackageState stateA = restricted("com.example.b");
        GosPackageState stateBEmpty = restricted();
        GosPackageState stateBMutual = restricted("com.example.a");

        assertTrue(AppCommunicationScopeRule.isPairBlocked(
                APP_A, false, new String[]{"com.example.a"}, stateA,
                APP_B, false, new String[]{"com.example.b"}, stateBEmpty));
        assertFalse(AppCommunicationScopeRule.isPairBlocked(
                APP_A, false, new String[]{"com.example.a"}, stateA,
                APP_B, false, new String[]{"com.example.b"}, stateBMutual));
    }

    @Test
    public void exemptionsHoldForSameUidSystemAndCoreUids() {
        GosPackageState stateA = restricted();
        // Same UID
        assertFalse(AppCommunicationScopeRule.isPairBlocked(
                APP_A, false, new String[]{"com.example.a"}, stateA,
                APP_A, false, new String[]{"com.example.a2"}, stateA));
        // System app
        assertFalse(AppCommunicationScopeRule.isPairBlocked(
                APP_A, false, new String[]{"com.example.a"}, stateA,
                APP_B, true, new String[]{"com.android.system"}, unrestricted()));
        // Core platform UID (< FIRST_APPLICATION_UID)
        assertFalse(AppCommunicationScopeRule.isPairBlocked(
                APP_A, false, new String[]{"com.example.a"}, stateA,
                Process.SHELL_UID, false, new String[]{"com.android.shell"}, unrestricted()));
    }

    @Test
    public void sharedUidMultiPackageMatching() {
        GosPackageState stateA = restricted("com.example.b2");
        assertFalse(AppCommunicationScopeRule.isPairBlocked(
                APP_A, false, new String[]{"com.example.a"}, stateA,
                APP_B, false, new String[]{"com.example.b1", "com.example.b2"}, unrestricted()));
    }

    @Test
    public void allowlistCodecRoundTripAndHelpers() {
        assertNull(AppCommunicationScopeRule.encodeAllowlist(Collections.emptyList()));
        byte[] encoded = AppCommunicationScopeRule.encodeAllowlist(
                Arrays.asList("com.z", "com.a", "com.z", "  "));
        Set<String> decoded = AppCommunicationScopeRule.decodeAllowlist(encoded);
        assertEquals(2, decoded.size());
        assertTrue(decoded.contains("com.a"));
        assertTrue(decoded.contains("com.z"));
        // Memoized reference identity
        assertSame(decoded, AppCommunicationScopeRule.decodeAllowlist(encoded));

        // Add / remove / peer removal detection
        byte[] added = AppCommunicationScopeRule.addPackageToAllowlist(encoded, "com.m");
        assertTrue(AppCommunicationScopeRule.decodeAllowlist(added).contains("com.m"));
        assertFalse(AppCommunicationScopeRule.wereAnyPeersRemoved(encoded, added));
        assertTrue(AppCommunicationScopeRule.wereAnyPeersRemoved(added, encoded));

        byte[] unchanged = AppCommunicationScopeRule.removePackageFromAllowlist(encoded, "com.none");
        assertSame(encoded, unchanged);

        byte[] removed = AppCommunicationScopeRule.removePackageFromAllowlist(encoded, "com.a");
        assertArrayEquals(
                AppCommunicationScopeRule.encodeAllowlist(Collections.singletonList("com.z")),
                removed);
    }

    @Test
    public void corruptAndOversizedPayloadsFailClosed() {
        assertTrue(AppCommunicationScopeRule.decodeAllowlist(null).isEmpty());
        assertTrue(AppCommunicationScopeRule.decodeAllowlist(new byte[]{0x01}).isEmpty());
        assertTrue(AppCommunicationScopeRule.decodeAllowlist(new byte[]{0x02, 0x00, 0x01, 0x00, 0x01, 'a'}).isEmpty());
        assertTrue(AppCommunicationScopeRule.decodeAllowlist(new byte[]{0x01, 0x00, 0x01, 0x00, 0x10, 'a'}).isEmpty());

        List<String> tooMany = new ArrayList<>();
        for (int i = 0; i <= AppCommunicationScopeRule.MAX_ALLOWLIST_ENTRIES; i++) {
            tooMany.add("com.pkg." + i);
        }
        boolean threw = false;
        try {
            AppCommunicationScopeRule.encodeAllowlist(tooMany);
        } catch (IllegalArgumentException expected) {
            threw = true;
        }
        assertTrue(threw);
    }

    private static final AtomicInteger sNextSnapshotVersion = new AtomicInteger(1000);

    private static PackageSetting mockPackage(
            String pkgName, int appId, boolean isSystem, int userId, GosPackageState gosPs) {
        PackageSetting ps = mock(PackageSetting.class);
        PackageUserStateInternal us = mock(PackageUserStateInternal.class);
        when(us.getGosPackageState()).thenReturn(gosPs);
        SparseArray<PackageUserStateInternal> userStates = new SparseArray<>();
        userStates.put(userId, us);
        when(ps.getPackageName()).thenReturn(pkgName);
        when(ps.getAppId()).thenReturn(appId);
        when(ps.isSystem()).thenReturn(isSystem);
        when(ps.hasSharedUser()).thenReturn(false);
        doReturn(userStates).when(ps).getUserStates();
        doCallRealMethod().when(ps).getUserStateOrDefault(anyInt());
        return ps;
    }

    @Test
    public void serverShouldFilterUidsIgnoresBinderFilteredGetPackagesForUid() {
        final int userId = 0;
        final int uidA = UserHandle.getUid(userId, APP_A);
        final int uidB = UserHandle.getUid(userId, APP_B);

        PackageSetting psA = mockPackage("com.example.a", APP_A, false, userId, restricted());
        PackageSetting psB = mockPackage("com.example.b", APP_B, false, userId, unrestricted());

        ArrayMap<String, PackageStateInternal> states = new ArrayMap<>();
        states.put("com.example.a", psA);
        states.put("com.example.b", psB);

        Computer snapshot = mock(Computer.class);
        when(snapshot.getVersion()).thenReturn(sNextSnapshotVersion.incrementAndGet());
        when(snapshot.getUserInfos()).thenReturn(new UserInfo[]{new UserInfo(userId, "u0", 0)});
        doReturn(states).when(snapshot).getPackageStates();
        // Simulate Binder.getCallingUid() == uidA hiding target via getPackagesForUid():
        when(snapshot.getPackagesForUid(anyInt())).thenReturn(null);
        when(snapshot.getSettingBaseForUid(uidA)).thenReturn(psA);
        when(snapshot.getSettingBaseForUid(uidB)).thenReturn(psB);

        assertTrue(AppCommunicationScope.shouldFilterUids(snapshot, uidA, uidB));
        assertTrue(AppCommunicationScope.shouldFilterUids(snapshot, uidB, uidA));
        verify(snapshot, never()).getPackagesForUid(anyInt());
    }

    @Test
    public void serverShouldFilterUidsFastPathSkipsUidLookupsWhenUnrestricted() {
        final int userId = 0;
        final int uidA = UserHandle.getUid(userId, APP_A);
        final int uidB = UserHandle.getUid(userId, APP_B);

        PackageSetting psA = mockPackage("com.example.a", APP_A, false, userId, unrestricted());
        PackageSetting psB = mockPackage("com.example.b", APP_B, false, userId, unrestricted());

        ArrayMap<String, PackageStateInternal> states = new ArrayMap<>();
        states.put("com.example.a", psA);
        states.put("com.example.b", psB);

        Computer snapshot = mock(Computer.class);
        when(snapshot.getVersion()).thenReturn(sNextSnapshotVersion.incrementAndGet());
        when(snapshot.getUserInfos()).thenReturn(new UserInfo[]{new UserInfo(userId, "u0", 0)});
        doReturn(states).when(snapshot).getPackageStates();

        assertFalse(AppCommunicationScope.shouldFilterUids(snapshot, uidA, uidB));
        verify(snapshot, never()).getSettingBaseForUid(anyInt());
    }

    @Test
    public void serverShouldFilterUidsSharedUidAndSystemMemberExemption() {
        final int userId = 0;
        final int uidA = UserHandle.getUid(userId, APP_A);
        final int uidB = UserHandle.getUid(userId, APP_B);

        PackageSetting psA = mockPackage(
                "com.example.a", APP_A, false, userId, restricted("com.example.b2"));
        PackageSetting psB1 = mockPackage("com.example.b1", APP_B, false, userId, unrestricted());
        PackageSetting psB2 = mockPackage("com.example.b2", APP_B, false, userId, unrestricted());

        SharedUserSetting susB = mock(SharedUserSetting.class);
        ArraySet<PackageStateInternal> sharedB = new ArraySet<>();
        sharedB.add(psB1);
        sharedB.add(psB2);
        doReturn(sharedB).when(susB).getPackageStates();

        ArrayMap<String, PackageStateInternal> states = new ArrayMap<>();
        states.put("com.example.a", psA);
        states.put("com.example.b1", psB1);
        states.put("com.example.b2", psB2);

        Computer snapshot = mock(Computer.class);
        when(snapshot.getVersion()).thenReturn(sNextSnapshotVersion.incrementAndGet());
        when(snapshot.getUserInfos()).thenReturn(new UserInfo[]{new UserInfo(userId, "u0", 0)});
        doReturn(states).when(snapshot).getPackageStates();
        when(snapshot.getSettingBaseForUid(uidA)).thenReturn(psA);
        when(snapshot.getSettingBaseForUid(uidB)).thenReturn(susB);

        // Allowed because sibling com.example.b2 is on A's allowlist
        assertFalse(AppCommunicationScope.shouldFilterUids(snapshot, uidA, uidB));

        // Now restrict A with empty allowlist, but mark one sibling of B as system -> exempt
        PackageSetting psAStrict = mockPackage("com.example.a", APP_A, false, userId, restricted());
        PackageSetting psBSys = mockPackage("com.example.bsys", APP_B, true, userId, unrestricted());
        SharedUserSetting susBSys = mock(SharedUserSetting.class);
        ArraySet<PackageStateInternal> sharedBSys = new ArraySet<>();
        sharedBSys.add(psB1);
        sharedBSys.add(psBSys);
        doReturn(sharedBSys).when(susBSys).getPackageStates();

        when(snapshot.getSettingBaseForUid(uidA)).thenReturn(psAStrict);
        when(snapshot.getSettingBaseForUid(uidB)).thenReturn(susBSys);
        assertFalse(AppCommunicationScope.shouldFilterUids(snapshot, uidA, uidB));
    }

    @Test
    public void serverIsInstalledFollowsTheUserAndSharedUid() {
        final int uid0 = UserHandle.getUid(0, APP_B);
        final int uid10 = UserHandle.getUid(10, APP_B);
        PackageSetting ps = mockPackage("com.example.b", APP_B, false, 0, unrestricted());
        PackageSetting sibling = mockPackage("com.example.b2", APP_B, false, 0, unrestricted());
        SharedUserSetting sus = mock(SharedUserSetting.class);
        doReturn(new ArraySet<>(Arrays.asList(ps, sibling))).when(sus).getPackageStates();
        Computer snapshot = mock(Computer.class);

        // No app has this UID any more
        assertFalse(AppCommunicationScope.isInstalled(snapshot, uid0));

        when(snapshot.getSettingBaseForUid(uid0)).thenReturn(ps);
        assertFalse(AppCommunicationScope.isInstalled(snapshot, uid0));
        when(ps.getUserStates().get(0).isInstalled()).thenReturn(true);
        assertTrue(AppCommunicationScope.isInstalled(snapshot, uid0));

        // Installed for user 0 only
        PackageSetting psFor10 = mockPackage("com.example.b", APP_B, false, 10, unrestricted());
        when(snapshot.getSettingBaseForUid(uid10)).thenReturn(psFor10);
        assertFalse(AppCommunicationScope.isInstalled(snapshot, uid10));

        // One app of a shared UID is enough
        when(snapshot.getSettingBaseForUid(uid0)).thenReturn(sus);
        assertTrue(AppCommunicationScope.isInstalled(snapshot, uid0));
        when(ps.getUserStates().get(0).isInstalled()).thenReturn(false);
        assertFalse(AppCommunicationScope.isInstalled(snapshot, uid0));
    }

    @Test
    public void serverMayFilterForStartSkipsCacheForComputerLockedAndMissingUser() {
        final int user0 = 0;
        final int user10 = 10;
        final int uidA0 = UserHandle.getUid(user0, APP_A);
        final int uidA10 = UserHandle.getUid(user10, APP_A);

        PackageSetting psLive = mockPackage("com.example.a", APP_A, false, user0, unrestricted());
        PackageUserStateInternal usLive = psLive.getUserStates().get(user0);

        ArrayMap<String, PackageStateInternal> liveStates = new ArrayMap<>();
        liveStates.put("com.example.a", psLive);

        ComputerLocked locked = mock(ComputerLocked.class);
        when(locked.getVersion()).thenReturn(42);
        when(locked.getUserInfos()).thenReturn(new UserInfo[]{new UserInfo(user0, "u0", 0)});
        doReturn(liveStates).when(locked).getPackageStates();
        when(locked.getSettingBaseForUid(uidA0)).thenReturn(psLive);

        assertFalse(AppCommunicationScope.mayFilterForStart(locked, uidA0, user0));
        // Mutate state in place with identical version: ComputerLocked must never cache false.
        when(usLive.getGosPackageState()).thenReturn(restricted());
        assertTrue(AppCommunicationScope.mayFilterForStart(locked, uidA0, user0));

        // Immutable snapshot whose getUserInfos() omits user 10: must scan user 10, not return false.
        PackageSetting psUser10 = mockPackage("com.example.a", APP_A, false, user10, restricted());
        ArrayMap<String, PackageStateInternal> u10States = new ArrayMap<>();
        u10States.put("com.example.a", psUser10);

        Computer snapshot = mock(Computer.class);
        when(snapshot.getVersion()).thenReturn(sNextSnapshotVersion.incrementAndGet());
        when(snapshot.getUserInfos()).thenReturn(new UserInfo[]{new UserInfo(user0, "u0", 0)});
        doReturn(u10States).when(snapshot).getPackageStates();
        when(snapshot.getSettingBaseForUid(uidA10)).thenReturn(psUser10);

        assertTrue(AppCommunicationScope.mayFilterForStart(snapshot, uidA10, user10));
    }
}
