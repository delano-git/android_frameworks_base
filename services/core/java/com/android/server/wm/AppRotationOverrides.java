/*
 * Copyright (C) 2026 AxionOS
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

package com.android.server.wm;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.annotation.UserIdInt;
import android.provider.Settings;
import android.util.ArrayMap;
import android.util.ArraySet;
import android.view.Surface;

import com.android.internal.view.RotationPolicy;

final class AppRotationOverrides {

    static final String SETTING_APP_ALLOWED_ROTATIONS = "app_allowed_rotations";

    static final int FOLLOW_APP = 0;

    private static final int ALL_ANGLES = 1 | 2 | 4 | 8;

    private static final int[] FALLBACK_ORDER = {
            Surface.ROTATION_0, Surface.ROTATION_90, Surface.ROTATION_270, Surface.ROTATION_180};

    private final WindowManagerService mService;

    @NonNull
    private volatile ArrayMap<String, Integer> mAngles = new ArrayMap<>();

    AppRotationOverrides(@NonNull WindowManagerService service) {
        mService = service;
    }

    void load(@UserIdInt int userId) {
        mAngles = parse(Settings.Secure.getStringForUser(mService.mContext.getContentResolver(),
                SETTING_APP_ALLOWED_ROTATIONS, userId));
    }

    void reload(@UserIdInt int userId) {
        final ArrayMap<String, Integer> previous = mAngles;
        load(userId);
        final ArrayMap<String, Integer> current = mAngles;
        final ArraySet<String> changed = new ArraySet<>();
        collectChanged(previous, current, changed);
        collectChanged(current, previous, changed);
        if (changed.isEmpty()) {
            return;
        }
        mService.mRoot.forAllActivities(r -> {
            if (changed.contains(r.packageName) && r.isActivityTypeStandard()) {
                r.mAppCompatController.getSizeCompatModePolicy().clearSizeCompatMode();
            }
        });
        mService.mRoot.forAllDisplays(dc -> {
            if (dc.updateOrientation()) {
                dc.sendNewConfiguration();
            }
        });
        mService.mRoot.forAllActivities(r -> {
            if (changed.contains(r.packageName) && r.isVisibleRequested()) {
                r.ensureActivityConfiguration();
            }
        });
    }

    int getAngles(@Nullable ActivityRecord r) {
        final ArrayMap<String, Integer> angles = mAngles;
        if (r == null || angles.isEmpty()) {
            return FOLLOW_APP;
        }
        final Integer value = angles.get(r.packageName);
        if (value == null || !r.isActivityTypeStandardOrUndefined() || r.inMultiWindowMode()) {
            return FOLLOW_APP;
        }
        final DisplayContent dc = r.getDisplayContent();
        if (dc != null && (!dc.isDefaultDisplay || dc.getDisplayPolicy().isAxPcModeEnabled())) {
            return FOLLOW_APP;
        }
        return value;
    }

    static boolean isAllowed(@Surface.Rotation int rotation, int angles) {
        return RotationPolicy.isRotationAllowed(rotation, angles, true /* allowAllRotations */);
    }

    @Surface.Rotation
    static int constrain(@Surface.Rotation int rotation, @Surface.Rotation int lastRotation,
            int angles) {
        if (isAllowed(rotation, angles)) {
            return rotation;
        }
        if (isAllowed(lastRotation, angles)) {
            return lastRotation;
        }
        for (int fallback : FALLBACK_ORDER) {
            if (isAllowed(fallback, angles)) {
                return fallback;
            }
        }
        return rotation;
    }

    private static void collectChanged(ArrayMap<String, Integer> from,
            ArrayMap<String, Integer> to, ArraySet<String> changed) {
        for (int i = from.size() - 1; i >= 0; i--) {
            if (!from.valueAt(i).equals(to.get(from.keyAt(i)))) {
                changed.add(from.keyAt(i));
            }
        }
    }

    @NonNull
    private static ArrayMap<String, Integer> parse(@Nullable String setting) {
        final ArrayMap<String, Integer> result = new ArrayMap<>();
        if (setting == null) {
            return result;
        }
        for (String entry : setting.split(",")) {
            final int separator = entry.indexOf('=');
            if (separator <= 0) {
                continue;
            }
            try {
                final int angles = Integer.parseInt(entry.substring(separator + 1)) & ALL_ANGLES;
                if (angles != FOLLOW_APP) {
                    result.put(entry.substring(0, separator), angles);
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return result;
    }
}
