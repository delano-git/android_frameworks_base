/*
 * Copyright (C) 2020 The Android Open Source Project
 *               2021 AOSP-Krypton Project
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
 * limitations under the License
 */

package com.android.systemui.qs.tiles

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.database.ContentObserver
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings.System.MIN_REFRESH_RATE
import android.provider.Settings.System.PEAK_REFRESH_RATE
import android.service.quicksettings.Tile
import android.view.Display

import com.android.internal.logging.nano.MetricsProto.MetricsEvent
import com.android.internal.logging.MetricsLogger
import com.android.systemui.animation.Expandable
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.plugins.qs.QSTile.Icon
import com.android.systemui.plugins.qs.QSTile.State
import com.android.systemui.plugins.statusbar.StatusBarStateController
import com.android.systemui.plugins.ActivityStarter
import com.android.systemui.plugins.FalsingManager
import com.android.systemui.qs.logging.QSLogger
import com.android.systemui.qs.tileimpl.QSTileImpl
import com.android.systemui.qs.tileimpl.QSTileImpl.DrawableIcon
import com.android.systemui.qs.QSHost
import com.android.systemui.qs.QsEventLogger
import com.android.systemui.res.R
import com.android.systemui.util.settings.SystemSettings

import javax.inject.Inject

import kotlin.math.abs
import kotlin.math.roundToInt

import lineageos.providers.LineageSettings

class RefreshRateTile @Inject constructor(
    host: QSHost,
    uiEventLogger: QsEventLogger,
    @Background backgroundLooper: Looper,
    @Main private val mainHandler: Handler,
    falsingManager: FalsingManager,
    metricsLogger: MetricsLogger,
    statusBarStateController: StatusBarStateController,
    activityStarter: ActivityStarter,
    qsLogger: QSLogger,
    private val systemSettings: SystemSettings,
): QSTileImpl<State>(
    host,
    uiEventLogger,
    backgroundLooper,
    mainHandler,
    falsingManager,
    metricsLogger,
    statusBarStateController,
    activityStarter,
    qsLogger,
) {

    private val settingsObserver: SettingsObserver
    private val tileLabel: String = mContext.getString(R.string.refresh_rate_tile_label)
    private val rates: List<Int>

    init {
        val display: Display? = mContext.getSystemService(
                DisplayManager::class.java)!!.getDisplay(Display.DEFAULT_DISPLAY)
        val highest = display?.supportedModes?.maxOfOrNull { it.refreshRate.roundToInt() } ?: 0
        rates = RATES.filter { it <= highest }
        settingsObserver = SettingsObserver()
    }

    override fun newTileState() =
        State().also {
            it.icon = fallbackIcon
            it.state = Tile.STATE_ACTIVE
        }

    override fun getLongClickIntent() = displaySettingsIntent

    override fun isAvailable(): Boolean = rates.size > 1

    override fun getTileLabel(): CharSequence = tileLabel

    override protected fun handleInitialize() {
        settingsObserver.observe()
    }

    override protected fun handleClick(expandable: Expandable?) {
        if (rates.size < 2) return
        val next = rates[(rates.indexOf(getCurrentRate()) + 1) % rates.size]
        // A minimum above the new peak would keep the panel at the old rate.
        if (systemSettings.getFloat(MIN_REFRESH_RATE, 0f) > next) {
            systemSettings.putFloat(MIN_REFRESH_RATE, next.toFloat())
        }
        systemSettings.putFloat(PEAK_REFRESH_RATE, next.toFloat())
        overridePowerSaveOnFirstUse()
        refreshState()
    }

    override protected fun handleUpdateState(state: State, arg: Any?) {
        val rate = getCurrentRate()
        state.label = tileLabel
        state.icon = rateIcon(rate)
        state.secondaryLabel = "$rate Hz"
        state.contentDescription = "$tileLabel, ${state.secondaryLabel}"
    }

    override fun getMetricsCategory(): Int = MetricsEvent.VIEW_UNKNOWN

    override fun destroy() {
        settingsObserver.unobserve()
        super.destroy()
    }

    /** The step closest to the peak setting; an unset peak means the highest. */
    private fun getCurrentRate(): Int {
        val peak = systemSettings.getFloat(PEAK_REFRESH_RATE, Float.POSITIVE_INFINITY)
        val highest = rates.lastOrNull() ?: return 0
        return if (peak >= highest) highest else rates.minBy { abs(it - peak) }
    }

    /** Let an explicit choice win over battery saver, unless the user already decided. */
    private fun overridePowerSaveOnFirstUse() {
        val resolver = mContext.contentResolver
        val key = LineageSettings.System.REFRESH_RATE_OVERRIDE_POWER_SAVE
        if (LineageSettings.System.getIntForUser(
                resolver, key, -1, UserHandle.USER_CURRENT) == -1) {
            LineageSettings.System.putIntForUser(resolver, key, 1, UserHandle.USER_CURRENT)
        }
    }

    private fun rateIcon(rate: Int): Icon =
        if (rate > 0) DrawableIcon(RateDrawable(mContext, rate)) else fallbackIcon

    private class RateDrawable(private val context: Context, private val rate: Int) : Drawable() {
        private val ring: Drawable = context.getDrawable(R.drawable.ic_refresh_rate_ring)!!.mutate()
        private val text = rate.toString()
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        private val textBounds = Rect()

        override fun draw(canvas: Canvas) {
            val b = bounds
            ring.bounds = b
            ring.draw(canvas)
            paint.textSize = b.height() * 0.42f
            val maxWidth = b.width() * 0.56f
            paint.getTextBounds(text, 0, text.length, textBounds)
            if (textBounds.width() > maxWidth) {
                paint.textSize *= maxWidth / textBounds.width()
                paint.getTextBounds(text, 0, text.length, textBounds)
            }
            canvas.drawText(text, b.exactCenterX(), b.exactCenterY() - textBounds.exactCenterY(),
                paint)
        }

        override fun setAlpha(alpha: Int) {
            ring.alpha = alpha
            paint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            ring.colorFilter = colorFilter
            paint.colorFilter = colorFilter
        }

        override fun setTintList(tint: ColorStateList?) {
            ring.setTintList(tint)
            paint.color = tint?.defaultColor ?: Color.BLACK
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

        override fun getIntrinsicWidth(): Int = ring.intrinsicWidth

        override fun getIntrinsicHeight(): Int = ring.intrinsicHeight

        override fun getConstantState(): ConstantState = RateState(context, rate)

        private class RateState(val context: Context, val rate: Int) : ConstantState() {
            override fun newDrawable(): Drawable = RateDrawable(context, rate)

            override fun getChangingConfigurations(): Int = 0
        }
    }

    private inner class SettingsObserver: ContentObserver(mainHandler) {
        private var isObserving = false

        override fun onChange(selfChange: Boolean, uri: Uri?) {
            refreshState()
        }

        fun observe() {
            if (isObserving) return
            isObserving = true
            systemSettings.registerContentObserverSync(MIN_REFRESH_RATE, this)
            systemSettings.registerContentObserverSync(PEAK_REFRESH_RATE, this)
        }

        fun unobserve() {
            if (!isObserving) return
            isObserving = false
            systemSettings.unregisterContentObserverSync(this)
        }
    }

    companion object {
        const val TILE_SPEC = "refresh_rate"

        private val RATES = listOf(60, 90, 120, 144)
        private val fallbackIcon: Icon = ResourceIcon.get(R.drawable.ic_refresh_rate)
        private val displaySettingsIntent = Intent().setComponent(ComponentName("com.android.settings",
            "com.android.settings.Settings\$DisplaySettingsActivity"))
    }
}
