package com.android.server.ext;

import android.annotation.Nullable;
import android.content.pm.GosPackageState;
import android.content.pm.GosPackageStateFlag;
import android.content.pm.PackageManagerInternal;
import android.content.pm.UserInfo;
import android.ext.AppCommunicationScopeRule;
import android.os.Process;
import android.os.UserHandle;
import android.util.ArrayMap;
import android.util.ArraySet;
import android.util.SparseBooleanArray;

import com.android.server.pm.Computer;
import com.android.server.pm.ComputerLocked;
import com.android.server.pm.SettingBase;
import com.android.server.pm.SharedUserSetting;
import com.android.server.pm.pkg.PackageStateInternal;
import com.android.server.pm.pkg.SharedUserApi;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Server-side snapshot adapter for App Communication Scopes.
 *
 * <p>All policy rules, exemptions, shared-UID matching, and allowlist decoding live in
 * {@link AppCommunicationScopeRule}. This class reads strictly from {@link Computer} snapshots
 * without touching {@code PackageManagerService.mLock} or {@code Binder.getCallingUid()}, so it is
 * safe under {@code AppsFilterImpl.mCacheLock}, under {@code ActivityManagerService} locks, and
 * when invoked under an app's Binder identity.
 */
public final class AppCommunicationScope {
    private static final class RestrictedUsersCache {
        final int version;
        final SparseBooleanArray restrictedByUser;

        RestrictedUsersCache(int version, SparseBooleanArray restrictedByUser) {
            this.version = version;
            this.restrictedByUser = restrictedByUser;
        }
    }

    private static final class Side {
        final int appId;
        @Nullable final String singlePkg;
        @Nullable final List<String> multiPkgs;
        @Nullable final GosPackageState gosPs;

        Side(int appId, @Nullable String singlePkg, @Nullable List<String> multiPkgs,
                @Nullable GosPackageState gosPs) {
            this.appId = appId;
            this.singlePkg = singlePkg;
            this.multiPkgs = multiPkgs;
            this.gosPs = gosPs;
        }
    }

    private static volatile RestrictedUsersCache sRestrictedUsersCache;

    private AppCommunicationScope() {}

    /**
     * Hot-path check for {@link PackageManagerHooks#shouldFilterApplication}.
     * Reads strictly from the passed {@code Computer} snapshot and setting arguments.
     */
    public static boolean shouldFilter(
            @Nullable Computer snapshot,
            @Nullable PackageStateInternal callingPkgSetting,
            @Nullable ArraySet<PackageStateInternal> callingSharedPkgSettings,
            int callingUserId,
            @Nullable PackageStateInternal targetPkgSetting,
            int targetUserId) {
        if (callingUserId != targetUserId || targetPkgSetting == null) {
            return false;
        }

        final Side target = resolvePackageSide(snapshot, targetPkgSetting, targetUserId);
        if (target == null) {
            return false;
        }

        final Side calling;
        if (callingPkgSetting != null) {
            calling = resolvePackageSide(snapshot, callingPkgSetting, callingUserId);
        } else if (callingSharedPkgSettings != null && !callingSharedPkgSettings.isEmpty()) {
            calling = resolveSharedStatesSide(callingSharedPkgSettings, callingUserId);
        } else {
            return false;
        }
        if (calling == null) {
            return false;
        }

        return AppCommunicationScopeRule.isPairBlocked(
                calling.appId, false, calling.singlePkg, calling.multiPkgs, calling.gosPs,
                target.appId, false, target.singlePkg, target.multiPkgs, target.gosPs);
    }

    /**
     * Scope-only check for {@code ComputerEngine} activity resolution paths (including
     * {@code resolveForStart == true}).
     */
    public static boolean shouldFilter(
            Computer snapshot,
            int callingUid,
            @Nullable SettingBase callingSetting,
            @Nullable PackageStateInternal targetPkgSetting,
            int targetUserId) {
        if (snapshot == null || targetPkgSetting == null || callingUid < 0) {
            return false;
        }
        final int callingUserId = UserHandle.getUserId(callingUid);
        if (callingUserId != targetUserId) {
            return false;
        }
        if (callingSetting != null) {
            final Side calling = resolveSettingBaseSide(snapshot, callingSetting, callingUserId);
            if (calling == null) {
                return false;
            }
            final Side target = resolvePackageSide(snapshot, targetPkgSetting, targetUserId);
            if (target == null) {
                return false;
            }
            return AppCommunicationScopeRule.isPairBlocked(
                    calling.appId, false, calling.singlePkg, calling.multiPkgs, calling.gosPs,
                    target.appId, false, target.singlePkg, target.multiPkgs, target.gosPs);
        }
        return shouldFilterUids(snapshot, callingUid,
                UserHandle.getUid(targetUserId, targetPkgSetting.getAppId()));
    }

    /**
     * Lock-free scope-only UID-pair check for AMS, AccountManager, CredentialManager,
     * and AutofillManager. Never consults {@code Binder.getCallingUid()}.
     */
    public static boolean shouldFilterUids(@Nullable PackageManagerInternal pmi,
            int callingUid, int targetUid) {
        if (pmi == null || callingUid <= 0 || targetUid <= 0) {
            return false;
        }
        if (UserHandle.isSameApp(callingUid, targetUid)) {
            return false;
        }
        if (UserHandle.getUserId(callingUid) != UserHandle.getUserId(targetUid)) {
            return false;
        }
        if (UserHandle.getAppId(callingUid) < Process.FIRST_APPLICATION_UID
                || UserHandle.getAppId(targetUid) < Process.FIRST_APPLICATION_UID) {
            return false;
        }
        final Computer snapshot = (Computer) pmi.snapshot();
        return shouldFilterUids(snapshot, callingUid, targetUid);
    }

    /**
     * Snapshot-only UID-pair check (also used under {@code AppsFilterImpl.mCacheLock}).
     * Resolves packages by UID via {@link Computer#getSettingBaseForUid(int)} so it never depends
     * on {@code Binder.getCallingUid()} and never re-enters {@code AppsFilter}.
     */
    public static boolean shouldFilterUids(@Nullable Computer snapshot,
            int callingUid, int targetUid) {
        if (snapshot == null || callingUid <= 0 || targetUid <= 0) {
            return false;
        }
        if (UserHandle.isSameApp(callingUid, targetUid)) {
            return false;
        }
        final int userId = UserHandle.getUserId(callingUid);
        if (userId != UserHandle.getUserId(targetUid)) {
            return false;
        }
        if (UserHandle.getAppId(callingUid) < Process.FIRST_APPLICATION_UID
                || UserHandle.getAppId(targetUid) < Process.FIRST_APPLICATION_UID) {
            return false;
        }
        // Fast path for unrestricted users: skip per-UID lookups entirely.
        if (!hasAnyRestrictedApp(snapshot, userId)) {
            return false;
        }

        final Side calling = resolveSettingBaseSide(snapshot,
                snapshot.getSettingBaseForUid(callingUid), userId);
        if (calling == null) {
            return false;
        }
        final Side target = resolveSettingBaseSide(snapshot,
                snapshot.getSettingBaseForUid(targetUid), userId);
        if (target == null) {
            return false;
        }

        return AppCommunicationScopeRule.isPairBlocked(
                calling.appId, false, calling.singlePkg, calling.multiPkgs, calling.gosPs,
                target.appId, false, target.singlePkg, target.multiPkgs, target.gosPs);
    }

    /**
     * Whether an app with this UID is installed for its user. If not, there is no scope to look
     * up, and {@link #shouldFilterUids} says {@code false}. Core UIDs always count as installed.
     */
    public static boolean isInstalled(@Nullable PackageManagerInternal pmi, int uid) {
        if (pmi == null || UserHandle.getAppId(uid) < Process.FIRST_APPLICATION_UID) {
            return true;
        }
        return isInstalled((Computer) pmi.snapshot(), uid);
    }

    static boolean isInstalled(Computer snapshot, int uid) {
        final int userId = UserHandle.getUserId(uid);
        final SettingBase setting = snapshot.getSettingBaseForUid(uid);
        if (setting instanceof PackageStateInternal ps) {
            return ps.getUserStateOrDefault(userId).isInstalled();
        }
        if (setting instanceof SharedUserSetting sus) {
            for (PackageStateInternal ps : sus.getPackageStates()) {
                if (ps.getUserStateOrDefault(userId).isInstalled()) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Returns {@code true} if a start query by {@code filterCallingUid} in {@code userId}
     * could have had candidates removed by App Communication Scopes.
     *
     * <p>Used by {@code ResolveIntentHelper.resolveIntentInternal} so saved preferred activities
     * ("always open with" defaults) are never mutated or dropped when a start query is scope-filtered.
     */
    public static boolean mayFilterForStart(@Nullable Computer snapshot,
            int filterCallingUid, int userId) {
        if (snapshot == null || filterCallingUid < 0) {
            return false;
        }
        if (UserHandle.getAppId(filterCallingUid) < Process.FIRST_APPLICATION_UID) {
            return false;
        }
        if (!hasAnyRestrictedApp(snapshot, userId)) {
            return false;
        }
        // System callers are always exempt from App Communication Scopes.
        final Side calling = resolveSettingBaseSide(snapshot,
                snapshot.getSettingBaseForUid(filterCallingUid), userId);
        return calling != null;
    }

    /**
     * Resolves a {@link SettingBase} into a non-exempt {@link Side}, or returns {@code null}
     * if the side is missing, a core UID, or includes any system package.
     */
    @Nullable
    private static Side resolveSettingBaseSide(@Nullable Computer snapshot,
            @Nullable SettingBase setting, int userId) {
        if (setting instanceof PackageStateInternal psi) {
            return resolvePackageSide(snapshot, psi, userId);
        }
        if (setting instanceof SharedUserSetting sus) {
            return resolveSharedStatesSide(sus.getPackageStates(), userId);
        }
        return null;
    }

    @Nullable
    private static Side resolvePackageSide(@Nullable Computer snapshot,
            @Nullable PackageStateInternal ps, int userId) {
        if (ps == null || ps.isSystem()) {
            return null;
        }
        final int appId = ps.getAppId();
        if (appId < Process.FIRST_APPLICATION_UID) {
            return null;
        }
        if (snapshot != null && ps.hasSharedUser()) {
            SharedUserApi sharedUser = snapshot.getSharedUser(appId);
            if (sharedUser != null) {
                return resolveSharedStatesSide(sharedUser.getPackageStates(), userId);
            }
        }
        final GosPackageState gosPs = ps.getUserStateOrDefault(userId).getGosPackageState();
        return new Side(appId, ps.getPackageName(), null, gosPs);
    }

    @Nullable
    private static Side resolveSharedStatesSide(
            @Nullable Collection<? extends PackageStateInternal> states, int userId) {
        if (states == null || states.isEmpty()) {
            return null;
        }
        int appId = -1;
        GosPackageState gosPs = null;
        ArrayList<String> names = new ArrayList<>(states.size());
        for (PackageStateInternal ps : states) {
            if (ps == null) {
                continue;
            }
            if (ps.isSystem()) {
                return null;
            }
            if (appId < 0) {
                appId = ps.getAppId();
                if (appId < Process.FIRST_APPLICATION_UID) {
                    return null;
                }
            }
            if (gosPs == null) {
                gosPs = ps.getUserStateOrDefault(userId).getGosPackageState();
            }
            names.add(ps.getPackageName());
        }
        if (appId < Process.FIRST_APPLICATION_UID || names.isEmpty()) {
            return null;
        }
        return new Side(appId, null, names, gosPs);
    }

    private static boolean hasAnyRestrictedApp(Computer snapshot, int userId) {
        // ComputerLocked is a single long-lived mutable instance when mLock is held: never cache it.
        if (snapshot instanceof ComputerLocked) {
            return scanHasRestrictedApp(snapshot, userId);
        }

        final int version = snapshot.getVersion();
        RestrictedUsersCache cache = sRestrictedUsersCache;
        if (cache == null || cache.version != version) {
            cache = buildRestrictedUsersCache(snapshot, version);
            sRestrictedUsersCache = cache;
        }

        final int idx = cache.restrictedByUser.indexOfKey(userId);
        if (idx >= 0) {
            return cache.restrictedByUser.valueAt(idx);
        }
        // Never default to false for a user missing from the holder.
        return scanHasRestrictedApp(snapshot, userId);
    }

    private static RestrictedUsersCache buildRestrictedUsersCache(Computer snapshot, int version) {
        final UserInfo[] users = snapshot.getUserInfos();
        final SparseBooleanArray map = new SparseBooleanArray(users != null ? users.length : 0);
        if (users != null) {
            for (UserInfo user : users) {
                map.put(user.id, false);
            }
        }

        final ArrayMap<String, ? extends PackageStateInternal> states = snapshot.getPackageStates();
        if (states != null && users != null) {
            for (int i = states.size() - 1; i >= 0; i--) {
                final PackageStateInternal ps = states.valueAt(i);
                if (ps == null || ps.isSystem() || ps.getAppId() < Process.FIRST_APPLICATION_UID) {
                    continue;
                }
                for (UserInfo user : users) {
                    if (map.get(user.id)) {
                        continue;
                    }
                    GosPackageState gosPs = ps.getUserStateOrDefault(user.id).getGosPackageState();
                    if (gosPs != null
                            && gosPs.hasFlag(GosPackageStateFlag.RESTRICT_APP_COMMUNICATION)) {
                        map.put(user.id, true);
                    }
                }
            }
        }
        return new RestrictedUsersCache(version, map);
    }

    private static boolean scanHasRestrictedApp(Computer snapshot, int userId) {
        final ArrayMap<String, ? extends PackageStateInternal> states = snapshot.getPackageStates();
        if (states == null) {
            return false;
        }
        for (int i = states.size() - 1; i >= 0; i--) {
            final PackageStateInternal ps = states.valueAt(i);
            if (ps == null || ps.isSystem() || ps.getAppId() < Process.FIRST_APPLICATION_UID) {
                continue;
            }
            GosPackageState gosPs = ps.getUserStateOrDefault(userId).getGosPackageState();
            if (gosPs != null && gosPs.hasFlag(GosPackageStateFlag.RESTRICT_APP_COMMUNICATION)) {
                return true;
            }
        }
        return false;
    }
}
