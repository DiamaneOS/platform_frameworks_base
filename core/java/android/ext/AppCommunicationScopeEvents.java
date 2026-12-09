package android.ext;

import android.annotation.Hide;
import android.annotation.Nullable;

/**
 * In-process notification hook for App Communication Scope updates inside {@code system_server}.
 *
 * <p>Kept separate from {@link AppCommunicationScopeRule} so the rule and allowlist codec remain
 * strictly pure and stateless.
 *
 * @hide
 */
@Hide
public final class AppCommunicationScopeEvents {
    @Nullable
    private static volatile Runnable sOnScopeChangedListener;

    private AppCommunicationScopeEvents() {}

    /**
     * Registers an in-process listener (used by {@code SettingsProvider} in {@code system_server})
     * to invalidate scoped {@code Settings.Secure} client caches whenever any scope changes.
     */
    public static void setOnScopeChangedListener(@Nullable Runnable listener) {
        sOnScopeChangedListener = listener;
    }

    /** Notifies the registered scope-change listener, if any. */
    public static void notifyScopeChanged() {
        final Runnable listener = sOnScopeChangedListener;
        if (listener != null) {
            listener.run();
        }
    }
}
