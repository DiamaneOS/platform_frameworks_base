package com.android.providers.settings;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.content.ComponentName;
import android.provider.Settings;
import android.util.ArrayMap;

import java.util.function.Predicate;

/**
 * Classification table and parser for {@code @Readable} {@link Settings.Secure} keys that can
 * contain package or component names of user-installed apps.
 *
 * <p>Each row declares its exact separator and entry kind so keys with differing formats
 * (colon-separated, comma-separated, space-separated, semicolon-subtyped, single package,
 * single component, or {@code pkg:value} pairs) are parsed accurately. Entries that do not parse
 * as an installed app (e.g. built-in accessibility target names like
 * {@code com.android.server.accessibility.MagnificationController}) are always preserved.
 */
final class ScopedSecureSettingKeys {

    enum EntryKind {
        /** Entry is a bare package name (e.g. {@code com.example.app}). */
        PACKAGE,
        /** Entry is a flattened ComponentName ({@code pkg/cls}). */
        COMPONENT,
        /** Entry is {@code pkg/cls;subtype1;subtype2} (prefix before first {@code ';'}). */
        COMPONENT_WITH_SUBTYPE,
        /** Entry is {@code pkg:value} (e.g. {@code tts_default_locale} entries). */
        PACKAGE_COLON_VALUE,
    }

    static final class KeyRule {
        @Nullable final String separator;
        @NonNull final EntryKind entryKind;

        KeyRule(@Nullable String separator, @NonNull EntryKind entryKind) {
            this.separator = separator;
            this.entryKind = entryKind;
        }
    }

    static final ArrayMap<String, KeyRule> FILTERED_KEYS = new ArrayMap<>();

    static {
        // Single package name keys
        FILTERED_KEYS.put(Settings.Secure.SMS_DEFAULT_APPLICATION,
                new KeyRule(null, EntryKind.PACKAGE));
        FILTERED_KEYS.put(Settings.Secure.DIALER_DEFAULT_APPLICATION,
                new KeyRule(null, EntryKind.PACKAGE));
        FILTERED_KEYS.put(Settings.Secure.EMERGENCY_ASSISTANCE_APPLICATION,
                new KeyRule(null, EntryKind.PACKAGE));
        FILTERED_KEYS.put(Settings.Secure.TTS_DEFAULT_SYNTH,
                new KeyRule(null, EntryKind.PACKAGE));
        FILTERED_KEYS.put(Settings.Secure.CMAS_ADDITIONAL_BROADCAST_PKG,
                new KeyRule(null, EntryKind.PACKAGE));
        FILTERED_KEYS.put(Settings.Secure.CONTEXTUAL_SEARCH_PACKAGE,
                new KeyRule(null, EntryKind.PACKAGE));

        // Delimited package list keys
        FILTERED_KEYS.put(Settings.Secure.ALWAYS_ON_VPN_LOCKDOWN_WHITELIST,
                new KeyRule(",", EntryKind.PACKAGE));
        FILTERED_KEYS.put(Settings.Secure.TTS_ENABLED_PLUGINS,
                new KeyRule(" ", EntryKind.PACKAGE));
        FILTERED_KEYS.put(Settings.Secure.ENABLED_NOTIFICATION_POLICY_ACCESS_PACKAGES,
                new KeyRule(":", EntryKind.PACKAGE));
        FILTERED_KEYS.put(Settings.Secure.PACKAGES_TO_CLEAR_DATA_BEFORE_FULL_RESTORE,
                new KeyRule(":", EntryKind.PACKAGE));
        FILTERED_KEYS.put(Settings.Secure.TTS_DEFAULT_LOCALE,
                new KeyRule(",", EntryKind.PACKAGE_COLON_VALUE));

        // Single component keys (pkg/cls)
        FILTERED_KEYS.put(Settings.Secure.AUTOFILL_SERVICE,
                new KeyRule(null, EntryKind.COMPONENT));
        FILTERED_KEYS.put(Settings.Secure.DEFAULT_INPUT_METHOD,
                new KeyRule(null, EntryKind.COMPONENT));
        FILTERED_KEYS.put(Settings.Secure.VOICE_INTERACTION_SERVICE,
                new KeyRule(null, EntryKind.COMPONENT));
        FILTERED_KEYS.put(Settings.Secure.ASSISTANT,
                new KeyRule(null, EntryKind.COMPONENT));
        FILTERED_KEYS.put(Settings.Secure.VOICE_RECOGNITION_SERVICE,
                new KeyRule(null, EntryKind.COMPONENT));
        FILTERED_KEYS.put(Settings.Secure.SELECTED_SPELL_CHECKER,
                new KeyRule(null, EntryKind.COMPONENT));
        FILTERED_KEYS.put(Settings.Secure.SEARCH_GLOBAL_SEARCH_ACTIVITY,
                new KeyRule(null, EntryKind.COMPONENT));
        FILTERED_KEYS.put(Settings.Secure.CALL_SCREENING_DEFAULT_COMPONENT,
                new KeyRule(null, EntryKind.COMPONENT));
        FILTERED_KEYS.put(Settings.Secure.SCREENSAVER_ACTIVE_COMPONENT,
                new KeyRule(null, EntryKind.COMPONENT));
        FILTERED_KEYS.put(Settings.Secure.SCREENSAVER_DEFAULT_COMPONENT,
                new KeyRule(null, EntryKind.COMPONENT));
        FILTERED_KEYS.put(Settings.Secure.ACCESSIBILITY_BUTTON_TARGET_COMPONENT,
                new KeyRule(null, EntryKind.COMPONENT));
        FILTERED_KEYS.put(Settings.Secure.BACKUP_TRANSPORT,
                new KeyRule(null, EntryKind.COMPONENT));
        FILTERED_KEYS.put(Settings.Secure.NEARBY_SHARING_COMPONENT,
                new KeyRule(null, EntryKind.COMPONENT));
        FILTERED_KEYS.put(Settings.Secure.TAP_EVENT_SERVICE_COMPONENT,
                new KeyRule(null, EntryKind.COMPONENT));
        FILTERED_KEYS.put(Settings.Secure.TAP_SHARE_FULFILLMENT_ACTIVITY_COMPONENT,
                new KeyRule(null, EntryKind.COMPONENT));

        // Delimited component list keys (separator varies per key!)
        FILTERED_KEYS.put(Settings.Secure.SCREENSAVER_COMPONENTS,
                new KeyRule(",", EntryKind.COMPONENT));
        FILTERED_KEYS.put(Settings.Secure.ENABLED_INPUT_METHODS,
                new KeyRule(":", EntryKind.COMPONENT_WITH_SUBTYPE));
        FILTERED_KEYS.put(Settings.Secure.DISABLED_SYSTEM_INPUT_METHODS,
                new KeyRule(":", EntryKind.COMPONENT_WITH_SUBTYPE));
        FILTERED_KEYS.put(Settings.Secure.INPUT_METHODS_SUBTYPE_HISTORY,
                new KeyRule(":", EntryKind.COMPONENT_WITH_SUBTYPE));
        FILTERED_KEYS.put(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                new KeyRule(":", EntryKind.COMPONENT));
        FILTERED_KEYS.put(Settings.Secure.NOTIFIED_NON_ACCESSIBILITY_CATEGORY_SERVICES,
                new KeyRule(":", EntryKind.COMPONENT));
        FILTERED_KEYS.put(Settings.Secure.TOUCH_EXPLORATION_GRANTED_ACCESSIBILITY_SERVICES,
                new KeyRule(":", EntryKind.COMPONENT));
        FILTERED_KEYS.put(Settings.Secure.ACCESSIBILITY_SHORTCUT_TARGET_SERVICE,
                new KeyRule(":", EntryKind.COMPONENT));
        FILTERED_KEYS.put(Settings.Secure.ACCESSIBILITY_BUTTON_TARGETS,
                new KeyRule(":", EntryKind.COMPONENT));
        FILTERED_KEYS.put(Settings.Secure.ACCESSIBILITY_GESTURE_TARGETS,
                new KeyRule(":", EntryKind.COMPONENT));
        FILTERED_KEYS.put(Settings.Secure.ENABLED_PRINT_SERVICES,
                new KeyRule(":", EntryKind.COMPONENT));
        FILTERED_KEYS.put(Settings.Secure.DISABLED_PRINT_SERVICES,
                new KeyRule(":", EntryKind.COMPONENT));
        FILTERED_KEYS.put(Settings.Secure.ENABLED_NOTIFICATION_LISTENERS,
                new KeyRule(":", EntryKind.COMPONENT));
        FILTERED_KEYS.put(Settings.Secure.ENABLED_NOTIFICATION_ASSISTANT,
                new KeyRule(":", EntryKind.COMPONENT));
        FILTERED_KEYS.put(Settings.Secure.ENABLED_VR_LISTENERS,
                new KeyRule(":", EntryKind.COMPONENT));
    }

    private ScopedSecureSettingKeys() {}

    static boolean isFilteredKey(@Nullable String name) {
        return name != null && FILTERED_KEYS.containsKey(name);
    }

    @Nullable
    static KeyRule getRule(@Nullable String name) {
        return name != null ? FILTERED_KEYS.get(name) : null;
    }

    /**
     * Filters {@code value} for {@code name} using {@code isPackageBlocked}.
     *
     * <p>For single-entry keys, returns {@code null} if the parsed package is blocked.
     * For delimited lists, strips only entries whose parsed package is blocked, preserving
     * non-app entries (such as {@code com.android.server.accessibility.MagnificationController})
     * and returning {@code ""} if all entries were stripped.
     */
    @Nullable
    static String filterValue(@NonNull String name, @Nullable String value,
            @NonNull Predicate<String> isPackageBlocked) {
        if (value == null || value.isEmpty()) {
            return value;
        }
        final KeyRule rule = FILTERED_KEYS.get(name);
        if (rule == null) {
            return value;
        }
        if (rule.separator == null) {
            final String pkg = extractPackageName(value, rule.entryKind);
            if (pkg != null && isPackageBlocked.test(pkg)) {
                return null;
            }
            return value;
        }

        final String sep = rule.separator;
        final StringBuilder out = new StringBuilder(value.length());
        boolean changed = false;
        int start = 0;
        final int len = value.length();
        while (start <= len) {
            int next = value.indexOf(sep, start);
            final String entry = (next < 0) ? value.substring(start) : value.substring(start, next);
            if (!entry.isEmpty()) {
                final String pkg = extractPackageName(entry, rule.entryKind);
                if (pkg != null && isPackageBlocked.test(pkg)) {
                    changed = true;
                } else {
                    if (out.length() > 0) {
                        out.append(sep);
                    }
                    out.append(entry);
                }
            }
            if (next < 0) {
                break;
            }
            start = next + sep.length();
        }
        return changed ? out.toString() : value;
    }

    /**
     * Extracts the package name from a single entry according to {@code kind}, or returns
     * {@code null} if the entry does not parse as a package/component name (so non-app entries
     * are preserved intact).
     */
    @Nullable
    static String extractPackageName(@NonNull String rawEntry, @NonNull EntryKind kind) {
        final String entry = rawEntry.trim();
        if (entry.isEmpty()) {
            return null;
        }
        switch (kind) {
            case PACKAGE:
                return isPlausiblePackageName(entry) ? entry : null;
            case COMPONENT: {
                final ComponentName cn = ComponentName.unflattenFromString(entry);
                return cn != null ? cn.getPackageName() : null;
            }
            case COMPONENT_WITH_SUBTYPE: {
                final int semi = entry.indexOf(';');
                final String compPart = (semi >= 0) ? entry.substring(0, semi) : entry;
                final ComponentName cn = ComponentName.unflattenFromString(compPart);
                return cn != null ? cn.getPackageName() : null;
            }
            case PACKAGE_COLON_VALUE: {
                final int colon = entry.indexOf(':');
                final String pkgPart = (colon >= 0) ? entry.substring(0, colon) : entry;
                return isPlausiblePackageName(pkgPart) ? pkgPart : null;
            }
            default:
                return null;
        }
    }

    private static boolean isPlausiblePackageName(@NonNull String s) {
        if (s.isEmpty() || s.indexOf('/') >= 0 || s.indexOf(' ') >= 0) {
            return false;
        }
        return s.indexOf('.') > 0;
    }
}
