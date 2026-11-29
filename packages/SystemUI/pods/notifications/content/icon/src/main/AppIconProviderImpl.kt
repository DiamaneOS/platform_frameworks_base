/*
 * Copyright (C) 2024 The Android Open Source Project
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

package com.android.systemui.notifications.content.icon

import android.annotation.WorkerThread
import android.app.Flags.notificationsRedesignThemedAppIcons
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.UserHandle
import com.android.internal.R
import com.android.internal.diamaneos.cleancopies.CleanCopyGate
import com.android.launcher3.icons.BaseIconFactory
import com.android.launcher3.icons.BaseIconFactory.IconOptions
import com.android.launcher3.icons.BitmapInfo
import com.android.launcher3.icons.IconThemeController
import com.android.launcher3.icons.mono.ColorList
import com.android.launcher3.icons.mono.MonoIconThemeController
import com.android.launcher3.icons.tally.TallyAppKeys
import com.android.launcher3.icons.tally.TallyColourIconThemeController
import com.android.launcher3.util.UserIconInfo
import com.android.systemui.Dumpable
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dump.DumpManager
import com.android.systemui.dump.util.asIndenting
import com.android.systemui.dump.util.printSection
import com.android.systemui.shade.ShadeDisplayAware
import com.android.systemui.util.dimens.dpToPx
import com.android.systemui.tally.icons.TallyIconStyle
import com.android.systemui.tally.icons.TallyIconStyleRepository
import com.android.systemui.util.time.SystemClock
import de.diamaneos.systemui.Flags as DiamaneosFlags
import de.diamaneos.tally.R as TallyR
import java.io.PrintWriter
import javax.inject.Inject
import kotlin.math.ceil

@SysUISingleton
class AppIconProviderImpl
@Inject
constructor(
    @ShadeDisplayAware private val sysuiContext: Context,
    dumpManager: DumpManager,
    private val systemClock: SystemClock,
    private val appIconHelper: AppIconHelper,
    private val tallyIconStyle: TallyIconStyleRepository,
) : AppIconProvider, Dumpable {
    init {
        dumpManager.registerNormalDumpable(TAG, this)
    }

    private val iconSize: Int
        get() = sysuiContext.resources.getDimensionPixelSize(R.dimen.notification_small_icon_size)

    private val densityDpi: Int
        get() = sysuiContext.resources.configuration.densityDpi

    private val standardIconFactory: BaseIconFactory
        get() =
            standardIconFactory(
                themeController =
                    if (notificationsRedesignThemedAppIcons()) themedController() else null
            )

    /** The factory for standard-appearance icons, themed by [themeController]. */
    private fun standardIconFactory(themeController: IconThemeController?) =
        BaseIconFactory(
            context = sysuiContext,
            fullResIconDpi = densityDpi,
            iconBitmapSize = iconSize,
            // Initialize the controller so that we can support themed icons.
            themeController = themeController,
        )

    /** Themed icons: every app's monochrome glyph on the theme's primary colour. */
    private fun themedController(): IconThemeController =
        MonoIconThemeController(
            shouldForceThemeIcon = true,
            colorProvider = { ctx ->
                val res = ctx.resources
                val bgColor = res.getColor(R.color.materialColorPrimary, null)
                val foregroundColor =
                    res.getColor(R.color.materialColorSurfaceContainerHigh, null)
                ColorList(
                    iconBackgroundColor = bgColor,
                    iconForegroundColor = foregroundColor,
                    iconAdaptiveBackgroundColor = bgColor,
                    badgeBackgroundColor = bgColor,
                    badgeForegroundColor = foregroundColor,
                )
            },
        )

    /** The icon style to draw in, or null when Tally is off. */
    private val tallyStyle: TallyIconStyle?
        get() = if (DiamaneosFlags.tallyShell()) tallyIconStyle.style.value else null

    /** DiamaneOS Tally: the Colour style's keys, from the Tally tokens. */
    private val colourController by lazy {
        TallyColourIconThemeController(
            TallyAppKeys.load(
                sysuiContext.resources,
                TallyR.array.tally_app_key_packages,
                TallyR.array.tally_app_key_plates,
                TallyR.array.tally_app_key_glyphs,
            )
        )
    }

    @WorkerThread
    private fun standardIconFactoryFor(
        style: TallyIconStyle?,
        packageName: String,
    ): BaseIconFactory =
        when (style) {
            null -> standardIconFactory
            TallyIconStyle.MINIMAL -> standardIconFactory(themedController())
            TallyIconStyle.COLOUR ->
                standardIconFactory(colourController.forPackage(sysuiContext, packageName))
            TallyIconStyle.NONE -> standardIconFactory(themeController = null)
        }

    private fun isStandardIconThemed(style: TallyIconStyle?): Boolean =
        when (style) {
            null -> notificationsRedesignThemedAppIcons()
            TallyIconStyle.NONE -> false
            else -> true
        }

    private val skeletonIconFactory: BaseIconFactory
        get() =
            BaseIconFactory(
                context = sysuiContext,
                fullResIconDpi = densityDpi,
                iconBitmapSize = iconSize,
                themeController =
                    MonoIconThemeController(
                        shouldForceThemeIcon = true,
                        colorProvider = { _ ->
                            ColorList(
                                iconBackgroundColor = Color.BLACK,
                                iconForegroundColor = Color.WHITE,
                                iconAdaptiveBackgroundColor = Color.BLACK,
                                badgeBackgroundColor = Color.BLACK,
                                badgeForegroundColor = Color.WHITE,
                            )
                        },
                    ),
            )

    private val transparentIconFactory: BaseIconFactory
        get() =
            BaseIconFactory(
                context = sysuiContext,
                fullResIconDpi = densityDpi,
                iconBitmapSize = iconSize,
                themeController =
                    MonoIconThemeController(
                        shouldForceThemeIcon = true,
                        colorProvider = { ctx ->
                            val res = ctx.resources
                            val foregroundColor = res.getColor(R.color.materialColorOnSurface, null)
                            ColorList(
                                iconBackgroundColor = Color.TRANSPARENT,
                                iconForegroundColor = foregroundColor,
                                iconAdaptiveBackgroundColor = Color.TRANSPARENT,
                                badgeBackgroundColor = Color.TRANSPARENT,
                                badgeForegroundColor = foregroundColor,
                            )
                        },
                    ),
            )

    private class LookCaches(val look: IconLook, systemClock: SystemClock) {
        /** Cache of standard-appearance icons as used in the notification row and guts */
        val standard = AppIconCache(systemClock = systemClock)

        /** Cache of black and white icons for use on AOD */
        val skeleton = AppIconCache(systemClock = systemClock)

        /** Cache of transparent icons for use on bridged notifications */
        val transparent = AppIconCache(systemClock = systemClock)
    }

    @Volatile private var caches: LookCaches? = null

    private data class IconLook(
        val densityDpi: Int,
        val iconSize: Int,
        val background: Int,
        val foreground: Int,
        val tallyStyle: TallyIconStyle?,
    )

    private fun cachesForCurrentLook(): LookCaches {
        val res = sysuiContext.resources
        val look =
            IconLook(
                densityDpi = res.configuration.densityDpi,
                iconSize = iconSize,
                background = res.getColor(R.color.materialColorPrimary, null),
                foreground = res.getColor(R.color.materialColorSurfaceContainerHigh, null),
                tallyStyle = tallyStyle,
            )
        caches?.let { if (it.look == look) return it }
        synchronized(this) {
            caches?.let { if (it.look == look) return it }
            return LookCaches(look, systemClock).also { caches = it }
        }
    }

    override fun getOrFetchAppIcon(
        packageName: String,
        userHandle: UserHandle,
        instanceKey: String,
    ): Drawable {
        // One look for the whole request: its caches, its factory and how its drawable is drawn.
        val currentCaches = cachesForCurrentLook()
        val style = currentCaches.look.tallyStyle
        val createDrawable: (BitmapInfo) -> Drawable = {
            it.createIconDrawable(themed = isStandardIconThemed(style))
        }
        // DiamaneOS: an icon whose app image has no clean copy yet is not kept (NotMade), it fills in.
        return try {
            currentCaches.standard.getOrFetchAppIcon(
                packageName = packageName,
                userHandle = userHandle,
                drawableInstanceKey = instanceKey,
                createDrawable = createDrawable,
                stamp = appIconStamp(sysuiContext, packageName, userHandle), // DiamaneOS
            ) {
                fetchAppIconBitmapInfo(
                    standardIconFactoryFor(style, packageName),
                    packageName,
                    userHandle,
                )
            }
        } catch (e: NotMade) {
            FillingAppIcon.of(createDrawable(e.info), packageName, userHandle.identifier) {
                getOrFetchAppIcon(packageName, userHandle, instanceKey)
            }
        }
    }

    override fun getOrFetchSkeletonAppIcon(packageName: String, userHandle: UserHandle): Drawable {
        val createDrawable: (BitmapInfo) -> Drawable = {
            it.createIconDrawable(themed = true, outlined = true)
        }
        return try {
            cachesForCurrentLook().skeleton.getOrFetchAppIcon(
                packageName = packageName,
                // DiamaneOS: by user, as the clean copy its pixels come from is made for one user.
                userHandle = userHandle,
                drawableInstanceKey = "SKELETON",
                createDrawable = createDrawable,
                stamp = appIconStamp(sysuiContext, packageName, userHandle), // DiamaneOS
            ) {
                fetchAppIconBitmapInfo(skeletonIconFactory, packageName, userHandle)
            }
        } catch (e: NotMade) {
            FillingAppIcon.of(createDrawable(e.info), packageName, userHandle.identifier) {
                getOrFetchSkeletonAppIcon(packageName, userHandle)
            }
        }
    }

    override fun getOrFetchTransparentAppIcon(
        packageName: String,
        userHandle: UserHandle,
        instanceKey: String,
    ): Drawable {
        val createDrawable: (BitmapInfo) -> Drawable = {
            it.createIconDrawable(themed = true, outlined = false)
        }
        return try {
            cachesForCurrentLook().transparent.getOrFetchAppIcon(
                packageName = packageName,
                userHandle = null, // these aren't badged, so they don't need to be sharded by user
                drawableInstanceKey =
                    if (isDarkMode(sysuiContext)) {
                        "${instanceKey}_TRANSPARENT_DARK"
                    } else {
                        "${instanceKey}_TRANSPARENT_LIGHT"
                    },
                createDrawable = createDrawable,
                // DiamaneOS: shared by all users, so stamped without the per-user enabled state.
                stamp = appIconStamp(sysuiContext, packageName, userHandle, perUser = false),
            ) {
                fetchAppIconBitmapInfo(transparentIconFactory, packageName, userHandle)
            }
        } catch (e: NotMade) {
            FillingAppIcon.of(createDrawable(e.info), packageName, userHandle.identifier) {
                getOrFetchTransparentAppIcon(packageName, userHandle, instanceKey)
            }
        }
    }

    private fun isDarkMode(context: Context): Boolean {
        val currentNightMode =
            context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return currentNightMode == Configuration.UI_MODE_NIGHT_YES
    }

    @WorkerThread
    private fun fetchAppIconBitmapInfo(
        iconFactory: BaseIconFactory,
        packageName: String,
        userHandle: UserHandle,
    ): BitmapInfo {
        // DiamaneOS: an app image without a clean copy yet (the decode service down or slow) loads as Android's
        // default icon (CleanCopyGate), one from an older copy as that. Such an icon is drawn but not kept in the
        // caches.
        val misses = CleanCopyGate.misses()
        val provisional = CleanCopyGate.provisional()
        val icon = appIconHelper.getUnbadgedIcon(packageName, userHandle)
        val options = iconOptions(appIconHelper.getUserIconInfo(userHandle))
        val info = iconFactory.createBadgedIconBitmap(icon, options)
        if (CleanCopyGate.misses() != misses || CleanCopyGate.provisional() != provisional) {
            throw NotMade(info)
        }
        return info
    }

    /** DiamaneOS: the icon of an app image that has no clean copy yet: shown, not kept. */
    private class NotMade(val info: BitmapInfo) : RuntimeException(null, null, false, false)

    private fun BitmapInfo.createIconDrawable(
        themed: Boolean,
        outlined: Boolean = false,
    ): Drawable {
        val icon =
            newIcon(
                    context = sysuiContext,
                    creationFlags = if (themed) BitmapInfo.FLAG_THEMED else 0,
                )
                .apply { isAnimationEnabled = false }

        if (outlined) {
            val outline =
                GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setStroke(
                        // This should look similar to the Compose border from
                        // AODPromotedNotification, so we're using ceil to emulate how Compose
                        // makes this conversion.
                        ceil(0.5.dpToPx(sysuiContext)).toInt().coerceAtLeast(1),
                        Color.argb((255 * 0.32f).toInt(), 255, 255, 255),
                    )
                }
            val outlinedIcon = LayerDrawable(arrayOf(outline, icon))

            // Add a 1dp inset to the ring so that it better matches the size of the app icon
            // circle. Launcher adds a bit of space around the icon we need to account for.
            val padding = 1.dpToPx(sysuiContext).toInt()
            // The outline is at index 0, so set the inset on the right layer.
            outlinedIcon.setLayerInset(0, padding, padding, padding, padding)
            return outlinedIcon
        } else {
            return icon
        }
    }

    private fun iconOptions(userIconInfo: UserIconInfo): IconOptions {
        return IconOptions().apply {
            setUser(userIconInfo)
            setBitmapGenerationMode(BaseIconFactory.MODE_HARDWARE)
            // This color will not be used, but we're just setting it so that the icon factory
            // doesn't try to extract colors from our bitmap (since it won't work, given it's a
            // hardware bitmap).
            setExtractedColor(Color.BLUE)
        }
    }

    override fun purgeCache(wantedPackages: Collection<String>) {
        caches?.standard?.purgeCache(wantedPackages)
        caches?.skeleton?.purgeCache(wantedPackages)
        caches?.transparent?.purgeCache(wantedPackages)
    }

    override fun dump(pwOrig: PrintWriter, args: Array<out String>) {
        val pw = pwOrig.asIndenting()
        pw.printSection("standard cache") { (caches?.standard ?: AppIconCache(systemClock)).dump(pw, args) }
        pw.printSection("skeleton cache") { (caches?.skeleton ?: AppIconCache(systemClock)).dump(pw, args) }
        pw.printSection("icon factory info") {
            val standardIconFactory = standardIconFactory
            pw.println("fullResIconDpi = ${standardIconFactory.fullResIconDpi}")
            pw.println("iconSize = ${standardIconFactory.iconBitmapSize}")
        }
    }

    companion object {
        const val TAG = "AppIconProviderImpl"
    }
}
