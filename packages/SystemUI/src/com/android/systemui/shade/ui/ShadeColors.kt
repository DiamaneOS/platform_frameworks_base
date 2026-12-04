/*
 * Copyright (C) 2025 The Android Open Source Project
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

package com.android.systemui.shade.ui

import android.content.Context
import com.android.internal.graphics.ColorUtils
import com.android.systemui.common.shared.colors.BlurPanelColors.panelColor
import com.android.systemui.res.R
import com.android.systemui.tally.TallyShell
import de.diamaneos.tally.R as TallyR

object ShadeColors {
    /**
     * Calculate notification shade panel color.
     *
     * @param context Context to resolve colors.
     * @param blurSupported Whether blur is enabled (can be off due to battery saver)
     * @param withScrim Whether to composite a scrim when blur is enabled (used by legacy shade).
     * @return color for the shade panel.
     */
    @JvmStatic
    fun shadePanel(context: Context, blurSupported: Boolean, withScrim: Boolean): Int {
        // Tally: the shade is always one sheet in the page background, whatever the blur state.
        if (TallyShell.isEnabled) {
            return context.getColor(TallyR.color.tally_background)
        }
        return if (blurSupported) {
            if (withScrim) {
                ColorUtils.compositeColors(
                    panelColor(context, true),
                    shadePanelScrimBehind(context),
                )
            } else {
                panelColor(context, true)
            }
        } else {
            panelColor(context, false)
        }
    }

    @JvmStatic
    fun notificationScrim(context: Context, blurSupported: Boolean): Int {
        // Tally: notifications sit on the same sheet as the tiles, whatever the blur state.
        if (TallyShell.isEnabled) {
            return context.getColor(TallyR.color.tally_background)
        }
        return if (blurSupported) {
            notificationScrimStandard(context)
        } else {
            notificationScrimFallback(context)
        }
    }

    @JvmStatic
    fun shadePanelScrimBehind(context: Context): Int {
        return context.resources.getColor(
            com.android.internal.R.color.shade_panel_scrim,
            context.theme,
        )
    }

    @JvmStatic
    private fun notificationScrimStandard(context: Context): Int {
        return ColorUtils.setAlphaComponent(
            context.getColor(R.color.notification_scrim_base),
            (0.5f * 255).toInt(),
        )
    }

    @JvmStatic
    private fun notificationScrimFallback(context: Context): Int {
        // Tally: the notifications sit on the same sheet as the tiles, with no panel of their own.
        if (TallyShell.isEnabled) return context.getColor(TallyR.color.tally_background)
        return context.getColor(R.color.notification_scrim_fallback)
    }
}
