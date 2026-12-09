package android.ext;

import android.annotation.Hide;
import android.annotation.NonNull;
import android.annotation.Nullable;
import android.content.pm.ApplicationInfo;
import android.content.pm.GosPackageState;
import android.content.pm.GosPackageStateFlag;
import android.content.pm.PackageManager;
import android.os.Process;
import android.os.UserHandle;
import android.util.ArraySet;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Pure, shared policy rule and allowlist codec for App Communication Scopes.
 *
 * <p>Placed in {@code core/java/android/ext} so {@code system_server}
 * ({@code com.android.server.ext.AppCommunicationScope}), {@code SettingsProvider},
 * and {@code system:ui} ({@code ChooseTypeAndAccountActivity}) share one single
 * implementation with identical exemptions, shared-UID matching, and allowlist decoding.
 *
 * @hide
 */
@Hide
public final class AppCommunicationScopeRule {
    public static final int FORMAT_VERSION = 1;
    public static final int MAX_ALLOWLIST_ENTRIES = 512;
    public static final int MAX_ALLOWLIST_BYTES = 32 * 1024;

    private static final WeakHashMap<byte[], Set<String>> sDecodeCache = new WeakHashMap<>();

    private AppCommunicationScopeRule() {}

    /** Returns {@code true} if {@code ai} belongs to a system (or updated system) app. */
    public static boolean isSystemApplicationInfo(@Nullable ApplicationInfo ai) {
        return ai != null && (ai.flags
                & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
    }

    /**
     * Evaluates the symmetric scope-only pair rule between two packages using a privileged
     * {@link PackageManager} (e.g. {@code system:ui} account choosers). Checks shared-UID
     * siblings for system exemptions so behavior matches the server snapshot adapter exactly.
     */
    public static boolean isPackagePairBlocked(
            @NonNull PackageManager pm,
            int callingUid,
            @Nullable String callingPackage,
            int userId,
            @Nullable String targetPackage) {
        if (callingPackage == null || targetPackage == null
                || UserHandle.getAppId(callingUid) < Process.FIRST_APPLICATION_UID) {
            return false;
        }
        final ApplicationInfo callerAi;
        final ApplicationInfo targetAi;
        try {
            callerAi = pm.getApplicationInfo(callingPackage, 0);
            targetAi = pm.getApplicationInfo(targetPackage, 0);
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
        final int callingAppId = UserHandle.getAppId(callerAi.uid);
        final int targetAppId = UserHandle.getAppId(targetAi.uid);
        if (callingAppId == targetAppId
                || callingAppId < Process.FIRST_APPLICATION_UID
                || targetAppId < Process.FIRST_APPLICATION_UID
                || isSystemApplicationInfo(callerAi)
                || isSystemApplicationInfo(targetAi)) {
            return false;
        }

        String[] callerPkgs = pm.getPackagesForUid(callerAi.uid);
        if (callerPkgs == null || callerPkgs.length == 0) {
            callerPkgs = new String[]{callingPackage};
        } else if (anyPackageIsSystem(pm, callerPkgs, callingPackage)) {
            return false;
        }

        String[] targetPkgs = pm.getPackagesForUid(targetAi.uid);
        if (targetPkgs == null || targetPkgs.length == 0) {
            targetPkgs = new String[]{targetPackage};
        } else if (anyPackageIsSystem(pm, targetPkgs, targetPackage)) {
            return false;
        }

        final GosPackageState callerGosPs = GosPackageState.get(callingPackage, userId);
        final GosPackageState targetGosPs = GosPackageState.get(targetPackage, userId);
        return isPairBlocked(
                callingAppId, false, callerPkgs, callerGosPs,
                targetAppId, false, targetPkgs, targetGosPs);
    }

    private static boolean anyPackageIsSystem(PackageManager pm, String[] pkgs, String alreadyChecked) {
        for (String pkg : pkgs) {
            if (pkg == null || pkg.equals(alreadyChecked)) {
                continue;
            }
            try {
                if (isSystemApplicationInfo(pm.getApplicationInfo(pkg, 0))) {
                    return true;
                }
            } catch (PackageManager.NameNotFoundException ignored) {
                // ignore missing sibling
            }
        }
        return false;
    }

    /**
     * Evaluates the symmetric scope-only pair rule between two packages/UIDs.
     *
     * <p>Returns {@code true} if communication/visibility between the two sides is blocked by
     * App Communication Scopes. Same-UID pairs and system packages are always exempt.
     */
    public static boolean isPairBlocked(
            int callingAppId, boolean callingIsSystem,
            @Nullable String callingSinglePkg, @Nullable Collection<String> callingMultiPkgs,
            @Nullable GosPackageState callingGosPs,
            int targetAppId, boolean targetIsSystem,
            @Nullable String targetSinglePkg, @Nullable Collection<String> targetMultiPkgs,
            @Nullable GosPackageState targetGosPs) {
        if (callingAppId == targetAppId) {
            return false;
        }
        if (callingAppId < Process.FIRST_APPLICATION_UID
                || targetAppId < Process.FIRST_APPLICATION_UID) {
            return false;
        }
        if (callingIsSystem || targetIsSystem) {
            return false;
        }

        final boolean callingRestricted = callingGosPs != null
                && callingGosPs.hasFlag(GosPackageStateFlag.RESTRICT_APP_COMMUNICATION);
        final boolean targetRestricted = targetGosPs != null
                && targetGosPs.hasFlag(GosPackageStateFlag.RESTRICT_APP_COMMUNICATION);

        if (!callingRestricted && !targetRestricted) {
            return false;
        }

        if (callingRestricted) {
            Set<String> allowedByCalling = decodeAllowlist(callingGosPs.communicationScopes);
            if (!matchesAnyPackage(allowedByCalling, targetSinglePkg, targetMultiPkgs)) {
                return true;
            }
        }

        if (targetRestricted) {
            Set<String> allowedByTarget = decodeAllowlist(targetGosPs.communicationScopes);
            if (!matchesAnyPackage(allowedByTarget, callingSinglePkg, callingMultiPkgs)) {
                return true;
            }
        }

        return false;
    }

    /** Convenience overload accepting {@code String[]} package lists (e.g. from {@code getPackagesForUid}). */
    public static boolean isPairBlocked(
            int callingAppId, boolean callingIsSystem, @Nullable String[] callingPkgs,
            @Nullable GosPackageState callingGosPs,
            int targetAppId, boolean targetIsSystem, @Nullable String[] targetPkgs,
            @Nullable GosPackageState targetGosPs) {
        final String callingSingle = (callingPkgs != null && callingPkgs.length == 1)
                ? callingPkgs[0] : null;
        final Collection<String> callingMulti = (callingPkgs != null && callingPkgs.length > 1)
                ? Arrays.asList(callingPkgs) : null;
        final String targetSingle = (targetPkgs != null && targetPkgs.length == 1)
                ? targetPkgs[0] : null;
        final Collection<String> targetMulti = (targetPkgs != null && targetPkgs.length > 1)
                ? Arrays.asList(targetPkgs) : null;
        return isPairBlocked(
                callingAppId, callingIsSystem, callingSingle, callingMulti, callingGosPs,
                targetAppId, targetIsSystem, targetSingle, targetMulti, targetGosPs);
    }

    private static boolean matchesAnyPackage(Set<String> allowlist,
            @Nullable String singlePkg, @Nullable Collection<String> multiPkgs) {
        if (allowlist.isEmpty()) {
            return false;
        }
        if (singlePkg != null && allowlist.contains(singlePkg)) {
            return true;
        }
        if (multiPkgs != null) {
            for (String pkg : multiPkgs) {
                if (pkg != null && allowlist.contains(pkg)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Decodes a serialized communication scope allowlist into an unmodifiable set of package names.
     * Results are memoized by {@code byte[]} reference identity; malformed or oversized payloads
     * fail closed to an empty set.
     */
    @NonNull
    public static Set<String> decodeAllowlist(@Nullable byte[] raw) {
        if (raw == null || raw.length == 0) {
            return Collections.emptySet();
        }
        synchronized (sDecodeCache) {
            Set<String> cached = sDecodeCache.get(raw);
            if (cached != null) {
                return cached;
            }
        }

        Set<String> decoded = decodeAllowlistUncached(raw);
        synchronized (sDecodeCache) {
            sDecodeCache.put(raw, decoded);
        }
        return decoded;
    }

    @NonNull
    private static Set<String> decodeAllowlistUncached(@NonNull byte[] raw) {
        if (raw.length < 3 || raw.length > MAX_ALLOWLIST_BYTES) {
            return Collections.emptySet();
        }
        int version = raw[0] & 0xFF;
        if (version != FORMAT_VERSION) {
            return Collections.emptySet();
        }
        int count = ((raw[1] & 0xFF) << 8) | (raw[2] & 0xFF);
        if (count == 0 || count > MAX_ALLOWLIST_ENTRIES) {
            return Collections.emptySet();
        }
        ArraySet<String> set = new ArraySet<>(count);
        int pos = 3;
        for (int i = 0; i < count; i++) {
            if (pos + 2 > raw.length) {
                return Collections.emptySet();
            }
            int len = ((raw[pos] & 0xFF) << 8) | (raw[pos + 1] & 0xFF);
            pos += 2;
            if (len <= 0 || pos + len > raw.length) {
                return Collections.emptySet();
            }
            String pkg = new String(raw, pos, len, StandardCharsets.UTF_8);
            pos += len;
            if (isValidPackageEntry(pkg)) {
                set.add(pkg);
            }
        }
        if (pos != raw.length || set.isEmpty()) {
            return Collections.emptySet();
        }
        return Collections.unmodifiableSet(set);
    }

    /**
     * Encodes a collection of allowed peer package names into the compact sorted binary format.
     * Returns {@code null} when the sanitized allowlist is empty.
     *
     * @throws IllegalArgumentException if the allowlist exceeds {@link #MAX_ALLOWLIST_ENTRIES}
     *         or {@link #MAX_ALLOWLIST_BYTES}.
     */
    @Nullable
    public static byte[] encodeAllowlist(@Nullable Collection<String> packages) {
        if (packages == null || packages.isEmpty()) {
            return null;
        }
        ArraySet<String> unique = new ArraySet<>(packages.size());
        for (String pkg : packages) {
            if (pkg != null) {
                String trimmed = pkg.trim();
                if (isValidPackageEntry(trimmed)) {
                    unique.add(trimmed);
                }
            }
        }
        if (unique.isEmpty()) {
            return null;
        }
        if (unique.size() > MAX_ALLOWLIST_ENTRIES) {
            throw new IllegalArgumentException(
                    "Communication scope allowlist exceeds " + MAX_ALLOWLIST_ENTRIES + " entries");
        }

        List<String> sorted = new ArrayList<>(unique);
        Collections.sort(sorted);

        int totalBytes = 3; // version (1) + count (2)
        byte[][] encodedEntries = new byte[sorted.size()][];
        for (int i = 0; i < sorted.size(); i++) {
            byte[] utf8 = sorted.get(i).getBytes(StandardCharsets.UTF_8);
            if (utf8.length == 0 || utf8.length > 0xFFFF) {
                throw new IllegalArgumentException("Invalid package name length");
            }
            encodedEntries[i] = utf8;
            totalBytes += 2 + utf8.length;
            if (totalBytes > MAX_ALLOWLIST_BYTES) {
                throw new IllegalArgumentException(
                        "Communication scope allowlist exceeds " + MAX_ALLOWLIST_BYTES + " bytes");
            }
        }

        byte[] out = new byte[totalBytes];
        out[0] = (byte) FORMAT_VERSION;
        out[1] = (byte) ((encodedEntries.length >>> 8) & 0xFF);
        out[2] = (byte) (encodedEntries.length & 0xFF);
        int pos = 3;
        for (byte[] entry : encodedEntries) {
            out[pos++] = (byte) ((entry.length >>> 8) & 0xFF);
            out[pos++] = (byte) (entry.length & 0xFF);
            System.arraycopy(entry, 0, out, pos, entry.length);
            pos += entry.length;
        }
        return out;
    }

    /**
     * Returns an updated allowlist with {@code packageName} removed, or the exact same {@code raw}
     * reference if {@code packageName} was not present.
     */
    @Nullable
    public static byte[] removePackageFromAllowlist(@Nullable byte[] raw, @NonNull String packageName) {
        if (raw == null || raw.length == 0) {
            return raw;
        }
        Set<String> current = decodeAllowlist(raw);
        if (!current.contains(packageName)) {
            return raw;
        }
        ArrayList<String> remaining = new ArrayList<>(current.size() - 1);
        for (String pkg : current) {
            if (!packageName.equals(pkg)) {
                remaining.add(pkg);
            }
        }
        return encodeAllowlist(remaining);
    }

    /**
     * Returns an updated allowlist with {@code packageName} added, or the exact same {@code raw}
     * reference if {@code packageName} was already present.
     */
    @Nullable
    public static byte[] addPackageToAllowlist(@Nullable byte[] raw, @NonNull String packageName) {
        String trimmed = packageName.trim();
        if (!isValidPackageEntry(trimmed)) {
            return raw;
        }
        Set<String> current = decodeAllowlist(raw);
        if (current.contains(trimmed)) {
            return raw;
        }
        ArrayList<String> updated = new ArrayList<>(current.size() + 1);
        updated.addAll(current);
        updated.add(trimmed);
        return encodeAllowlist(updated);
    }

    /**
     * Returns {@code true} if {@code updatedRaw} removed at least one peer that was present in
     * {@code previousRaw}.
     */
    public static boolean wereAnyPeersRemoved(@Nullable byte[] previousRaw, @Nullable byte[] updatedRaw) {
        Set<String> prev = decodeAllowlist(previousRaw);
        if (prev.isEmpty()) {
            return false;
        }
        Set<String> next = decodeAllowlist(updatedRaw);
        for (String pkg : prev) {
            if (!next.contains(pkg)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isValidPackageEntry(@NonNull String s) {
        if (s.isEmpty()) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c <= 0x20 || c == 0x7F) {
                return false;
            }
        }
        return true;
    }
}
