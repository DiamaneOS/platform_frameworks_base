package com.android.providers.settings;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.fail;

import android.provider.Settings;

import androidx.test.runner.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Unit tests for {@link ScopedSecureSettingKeys}, including a rebase-time completeness check
 * ensuring every {@code @Readable} {@link Settings.Secure} key is explicitly classified.
 */
@RunWith(AndroidJUnit4.class)
public class ScopedSecureSettingKeysTest {

    private static final Set<String> NON_PACKAGE_READABLE_KEYS = new HashSet<>(Arrays.asList(
            "accessibility_autoclick_delay",
            "accessibility_autoclick_enabled",
            "accessibility_bounce_keys",
            "accessibility_captioning_background_color",
            "accessibility_captioning_easy_reader_enabled",
            "accessibility_captioning_edge_color",
            "accessibility_captioning_edge_type",
            "accessibility_captioning_enabled",
            "accessibility_captioning_font_scale",
            "accessibility_captioning_foreground_color",
            "accessibility_captioning_locale",
            "accessibility_captioning_preset",
            "accessibility_captioning_typeface",
            "accessibility_captioning_window_color",
            "accessibility_display_daltonizer",
            "accessibility_display_daltonizer_enabled",
            "accessibility_display_inversion_enabled",
            "accessibility_display_magnification_auto_update",
            "accessibility_display_magnification_enabled",
            "accessibility_display_magnification_navbar_enabled",
            "accessibility_display_magnification_scale",
            "accessibility_enabled",
            "accessibility_font_scaling_has_been_changed",
            "accessibility_force_invert_color_enabled",
            "accessibility_interactive_ui_timeout_ms",
            "accessibility_large_pointer_icon",
            "accessibility_magnification_capability",
            "accessibility_magnification_mode",
            "accessibility_mouse_keys_enabled",
            "accessibility_non_interactive_ui_timeout_ms",
            "accessibility_shortcut_dialog_shown",
            "accessibility_shortcut_on_lock_screen",
            "accessibility_slow_keys",
            "accessibility_soft_keyboard_mode",
            "accessibility_sticky_keys",
            "accessibility_text_cursor_blink_interval_ms",
            "adaptive_sleep",
            "allowed_geolocation_origins",
            "always_on_vpn_lockdown",
            "android_id",
            "anr_show_background",
            "assist_disclosure_enabled",
            "assist_gesture_enabled",
            "assist_gesture_sensitivity",
            "assist_gesture_setup_complete",
            "assist_gesture_silence_alerts_enabled",
            "assist_gesture_wake_enabled",
            "assist_screenshot_enabled",
            "assist_structure_enabled",
            "attentive_timeout",
            "auto_revoke_disabled",
            "autofill_field_classification",
            "autofill_service_search_uri",
            "autofill_user_data_max_category_count",
            "autofill_user_data_max_field_classification_size",
            "autofill_user_data_max_user_data_size",
            "autofill_user_data_max_value_length",
            "autofill_user_data_min_value_length",
            "automatic_storage_manager_bytes_cleared",
            "automatic_storage_manager_days_to_retain",
            "automatic_storage_manager_enabled",
            "automatic_storage_manager_last_run",
            "automatic_storage_manager_turned_off_by_policy",
            "aware_enabled",
            "aware_lock_enabled",
            "aware_tap_pause_gesture_count",
            "aware_tap_pause_touch_count",
            "back_gesture_inset_scale_left",
            "back_gesture_inset_scale_right",
            "background_data",
            "backup_auto_restore",
            "backup_enabled",
            "backup_local_transport_parameters",
            "backup_manager_constants",
            "backup_provisioned",
            "biometric_app_enabled",
            "biometric_debug_enabled",
            "biometric_keyguard_enabled",
            "biometric_virtual_enabled",
            "bluetooth_addr_valid",
            "bluetooth_address",
            "bluetooth_name",
            "bluetooth_on_while_driving",
            "browser_content_filters_enabled",
            "bubble_important_conversations",
            "bugreport_in_power_menu",
            "camera_double_tap_power_gesture_disabled",
            "camera_double_twist_to_flip_enabled",
            "camera_extensions_fallback",
            "camera_gesture_disabled",
            "camera_lift_trigger_enabled",
            "carrier_apps_handled",
            "charging_sounds_enabled",
            "charging_vibration_enabled",
            "com.android.server.accessibility.MagnificationController",
            "connectivity_release_pending_intent_delay_ms",
            "content_capture_enabled",
            "contextual_cursor_mouse_entrypoint",
            "contextual_cursor_speed",
            "controls_enabled",
            "cross_profile_calendar_enabled",
            "dark_mode_dialog_seen",
            "dark_theme_custom_end_time",
            "dark_theme_custom_start_time",
            "desktop-effects-blur-level",
            "desktop-effects-camera-framing",
            "desktop-effects-directional-audio-isolation",
            "desktop-effects-face-retouch",
            "desktop-effects-noise-cancellation",
            "desktop-effects-portrait-relight",
            "desktop-effects-studio-mic",
            "desktop-effects-studio-quality-mic",
            "device_paired",
            "display_density_forced",
            "display_white_balance_enabled",
            "docked_clock_face",
            "double_tap_power_button_gesture",
            "double_tap_power_button_gesture_enabled",
            "double_tap_to_wake",
            "doze_always_on",
            "doze_enabled",
            "doze_pulse_on_double_tap",
            "doze_pulse_on_long_press",
            "doze_pulse_on_pick_up",
            "doze_tap_gesture",
            "doze_wake_display_gesture",
            "doze_wake_screen_gesture",
            "dual_shade",
            "enhanced_voice_privacy_enabled",
            "face_app_enabled",
            "face_keyguard_enabled",
            "face_unlock_always_require_confirmation",
            "face_unlock_app_enabled",
            "face_unlock_attention_required",
            "face_unlock_dismisses_keyguard",
            "face_unlock_diversity_required",
            "face_unlock_keyguard_enabled",
            "face_unlock_re_enroll",
            "fingerprint_keyguard_enabled",
            "fingerprint_side_fps_auth_downtime",
            "fingerprint_side_fps_bp_power_window",
            "fingerprint_side_fps_enroll_tap_window",
            "fingerprint_side_fps_kg_power_window",
            "fingerptint_app_enabled",
            "flashlight_available",
            "flashlight_enabled",
            "font_weight_adjustment",
            "game_dashboard_always_on",
            "glanceable_hub_enabled",
            "global_actions_panel_available",
            "global_actions_panel_debug_enabled",
            "global_actions_panel_enabled",
            "high_text_contrast_enabled",
            "hush_gesture_used",
            "illumination_enabled",
            "ime_switcher_in_navbar_enabled",
            "immersive_mode_confirmations",
            "in_call_notification_enabled",
            "incall_back_button_behavior",
            "incall_power_button_behavior",
            "include_default_display_in_topology",
            "incompatible_charger_warning_disabled",
            "ineligible_to_use_contextual_cursor",
            "input_method_selector_visibility",
            "install_non_market_apps",
            "instant_apps_enabled",
            "key_repeat_delay",
            "key_repeat_enabled",
            "key_repeat_timeout",
            "keyguard_slice_uri",
            "last_setup_shown",
            "locationCoarseAccuracy",
            "location_access_check_delay_millis",
            "location_access_check_interval_millis",
            "location_changer",
            "location_mode",
            "location_permissions_upgrade_to_q_mode",
            "location_providers_allowed",
            "lock_biometric_weak_flags",
            "lock_pattern_autolock",
            "lock_pattern_tactile_feedback_enabled",
            "lock_pattern_visible_pattern",
            "lock_screen_allow_private_notifications",
            "lock_screen_allow_remote_input",
            "lock_screen_appwidget_ids",
            "lock_screen_custom_clock_face",
            "lock_screen_fallback_appwidget_id",
            "lock_screen_lock_after_timeout",
            "lock_screen_owner_info",
            "lock_screen_owner_info_enabled",
            "lock_screen_show_notifications",
            "lock_screen_show_silent_notifications",
            "lock_screen_sticky_appwidget",
            "lock_to_app_exit_locked",
            "logging_id",
            "long_press_timeout",
            "low_power_manual_activation_count",
            "low_power_warning_acknowledged",
            "managed_profile_contact_remote_search",
            "managed_provisioning_dpc_downloaded",
            "manual_ringer_toggle_count",
            "minimal_post_processing_allowed",
            "mirror_built_in_display",
            "mock_location",
            "mount_play_not_snd",
            "mount_ums_autostart",
            "mount_ums_notify_enabled",
            "mount_ums_prompt",
            "multi_press_timeout",
            "nas_settings_updated",
            "navigation_mode",
            "nfc_payment_foreground",
            "night_display_activated",
            "night_display_auto_mode",
            "night_display_color_temperature",
            "night_display_custom_end_time",
            "night_display_custom_start_time",
            "night_display_last_activated_time",
            "notification_badging",
            "notification_bubbles",
            "notification_dismiss_rtl",
            "notification_history_enabled",
            "num_rotation_suggestions_accepted",
            "odi_captions_enabled",
            "parental_control_enabled",
            "parental_control_last_update",
            "parental_control_redirect_url",
            "payment_service_search_uri",
            "people_strip",
            "personal_context_enabled",
            "personal_context_mode_enabled_default",
            "power_menu_locked_show_content",
            "preferred_tty_mode",
            "print_service_search_uri",
            "qs_auto_tiles",
            "qs_media_resumption",
            "rtt_calling_mode",
            "screen_off_udfps_enabled",
            "screen_resolution_mode",
            "screensaver_activate_on_dock",
            "screensaver_activate_on_postured",
            "screensaver_activate_on_sleep",
            "screensaver_enabled",
            "search_content_filters_enabled",
            "search_engine_choice_screen_block_enabled",
            "search_max_results_per_source",
            "search_max_results_to_display",
            "search_max_shortcuts_returned",
            "search_max_source_event_age_millis",
            "search_max_stat_age_millis",
            "search_min_clicks_for_source_ranking",
            "search_min_impressions_for_source_ranking",
            "search_num_promoted_sources",
            "search_per_source_concurrent_query_limit",
            "search_prefill_millis",
            "search_promoted_source_deadline_millis",
            "search_query_thread_core_pool_size",
            "search_query_thread_max_pool_size",
            "search_shortcut_refresh_core_pool_size",
            "search_shortcut_refresh_max_pool_size",
            "search_source_timeout_millis",
            "search_thread_keepalive_seconds",
            "search_web_results_override_limit",
            "secure_frp_mode",
            "selected_input_method_subtype",
            "selected_spell_checker_subtype",
            "settings_classname",
            "show_first_crash_dialog_dev_option",
            "show_ime_with_hard_keyboard",
            "show_media_when_bypassing",
            "show_note_about_notification_hiding",
            "show_notification_snooze",
            "show_password_physical",
            "show_password_touch",
            "show_rotation_suggestions",
            "silence_alarms_gesture_count",
            "silence_alarms_touch_count",
            "silence_call_gesture_count",
            "silence_call_touch_count",
            "silence_gesture",
            "silence_timer_gesture_count",
            "silence_timer_touch_count",
            "skip_first_use_hints",
            "skip_gesture",
            "skip_gesture_count",
            "skip_gesture_direction",
            "skip_touch_count",
            "sleep_timeout",
            "speak_password",
            "spell_checker_enabled",
            "stylus_buttons_enabled",
            "stylus_handwriting_enabled",
            "stylus_pointer_icon_enabled",
            "suggested.completed_category.",
            "suppress_auto_battery_saver_suggestion",
            "suppress_doze",
            "sync_parent_sounds",
            "system_navigation_keys_enabled",
            "sysui_qs_tiles",
            "tap_gesture",
            "theme_customization_overlay_packages",
            "touch_exploration_enabled",
            "trust_agents_initialized",
            "tts_default_country",
            "tts_default_lang",
            "tts_default_pitch",
            "tts_default_rate",
            "tts_default_variant",
            "tts_use_defaults",
            "tty_mode_enabled",
            "tv_app_uses_non_system_inputs",
            "tv_input_custom_labels",
            "tv_input_hidden_inputs",
            "tv_user_setup_complete",
            "ui_night_mode",
            "ui_night_mode_custom_type",
            "ui_night_mode_override_off",
            "ui_night_mode_override_on",
            "ui_translation_enabled",
            "unknown_sources_default_reversed",
            "unsafe_volume_music_active_ms",
            "usb_audio_automatic_routing_disabled",
            "use_contextual_cursor",
            "user_setup_complete",
            "user_setup_personalization_state",
            "volume_hush_gesture",
            "vr_display_mode",
            "wake_gesture_enabled",
            "wifi_watchdog_acceptable_packet_loss_percentage",
            "wifi_watchdog_ap_count",
            "wifi_watchdog_background_check_delay_ms",
            "wifi_watchdog_background_check_enabled",
            "wifi_watchdog_background_check_timeout_ms",
            "wifi_watchdog_initial_ignored_ping_count",
            "wifi_watchdog_max_ap_checks",
            "wifi_watchdog_on",
            "wifi_watchdog_ping_count",
            "wifi_watchdog_ping_delay_ms",
            "wifi_watchdog_ping_timeout_ms",
            "wifi_watchdog_watch_list",
            "zen_duration"
    ));

    @Test
    public void allReadableSecureKeysAreClassified() throws Exception {
        List<String> unclassified = new ArrayList<>();
        for (Field field : Settings.Secure.class.getDeclaredFields()) {
            int mods = field.getModifiers();
            if (!Modifier.isPublic(mods) || !Modifier.isStatic(mods) || !Modifier.isFinal(mods)
                    || field.getType() != String.class) {
                continue;
            }
            boolean isReadable = false;
            for (Annotation a : field.getAnnotations()) {
                if ("Readable".equals(a.annotationType().getSimpleName())) {
                    isReadable = true;
                    break;
                }
            }
            if (!isReadable) {
                continue;
            }
            String key = (String) field.get(null);
            if (!ScopedSecureSettingKeys.isFilteredKey(key)
                    && !NON_PACKAGE_READABLE_KEYS.contains(key)) {
                unclassified.add(field.getName() + " (\"" + key + "\")");
            }
        }
        if (!unclassified.isEmpty()) {
            fail("Unclassified @Readable Settings.Secure keys found; classify each in "
                    + "ScopedSecureSettingKeys.FILTERED_KEYS or NON_PACKAGE_READABLE_KEYS: "
                    + unclassified);
        }
    }

    @Test
    public void singlePackageAndComponentKeys() {
        assertThat(ScopedSecureSettingKeys.filterValue(
                Settings.Secure.AUTOFILL_SERVICE,
                "com.blocked.autofill/.MyAutofillService",
                "com.blocked.autofill"::equals)).isNull();

        assertThat(ScopedSecureSettingKeys.filterValue(
                Settings.Secure.AUTOFILL_SERVICE,
                "com.allowed.autofill/.MyAutofillService",
                "com.blocked.autofill"::equals))
                .isEqualTo("com.allowed.autofill/.MyAutofillService");

        assertThat(ScopedSecureSettingKeys.filterValue(
                Settings.Secure.SMS_DEFAULT_APPLICATION,
                "com.blocked.sms",
                "com.blocked.sms"::equals)).isNull();
    }

    @Test
    public void commaSeparatedScreensaverComponents() {
        String value = "com.blocked.dream/.DreamA,com.allowed.dream/.DreamB";
        assertThat(ScopedSecureSettingKeys.filterValue(
                Settings.Secure.SCREENSAVER_COMPONENTS,
                value,
                "com.blocked.dream"::equals))
                .isEqualTo("com.allowed.dream/.DreamB");

        assertThat(ScopedSecureSettingKeys.filterValue(
                Settings.Secure.ALWAYS_ON_VPN_LOCKDOWN_WHITELIST,
                "com.blocked.vpn,com.allowed.vpn",
                "com.blocked.vpn"::equals))
                .isEqualTo("com.allowed.vpn");
    }

    @Test
    public void spaceDelimitedTtsEnabledPlugins() {
        String value = "com.blocked.tts com.allowed.tts";
        assertThat(ScopedSecureSettingKeys.filterValue(
                Settings.Secure.TTS_ENABLED_PLUGINS,
                value,
                "com.blocked.tts"::equals))
                .isEqualTo("com.allowed.tts");
    }

    @Test
    public void colonDelimitedPackagesAndSubtypedImes() {
        assertThat(ScopedSecureSettingKeys.filterValue(
                Settings.Secure.ENABLED_NOTIFICATION_POLICY_ACCESS_PACKAGES,
                "com.blocked.dnd:com.allowed.dnd",
                "com.blocked.dnd"::equals))
                .isEqualTo("com.allowed.dnd");

        assertThat(ScopedSecureSettingKeys.filterValue(
                Settings.Secure.ENABLED_INPUT_METHODS,
                "com.blocked.ime/.ImeService;123;456:com.system.ime/.SysIme;789",
                "com.blocked.ime"::equals))
                .isEqualTo("com.system.ime/.SysIme;789");

        assertThat(ScopedSecureSettingKeys.filterValue(
                Settings.Secure.TTS_DEFAULT_LOCALE,
                "com.blocked.tts:en-US,com.allowed.tts:de-DE",
                "com.blocked.tts"::equals))
                .isEqualTo("com.allowed.tts:de-DE");
    }

    @Test
    public void preservesNonAppAccessibilityEntries() {
        String value = "com.android.server.accessibility.MagnificationController"
                + ":com.blocked.a11y/.Service";
        assertThat(ScopedSecureSettingKeys.filterValue(
                Settings.Secure.ACCESSIBILITY_BUTTON_TARGETS,
                value,
                "com.blocked.a11y"::equals))
                .isEqualTo("com.android.server.accessibility.MagnificationController");
    }
}
