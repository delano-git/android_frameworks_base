/*
 * Copyright (C) 2025 AxionOS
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

import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.app.ActivityTaskManager;
import android.app.IActivityTaskManager;
import android.app.IFreeformDisplayCallback;
import android.app.IFreeformOverlayManager;
import android.app.WindowConfiguration;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.graphics.Rect;
import android.hardware.display.DisplayManagerInternal;
import android.os.Binder;
import android.os.IBinder;
import android.os.RemoteException;
import android.os.ServiceManager;
import android.os.UserHandle;
import android.util.Slog;
import android.view.Display;
import android.view.Surface;
import com.android.server.LocalServices;
import com.android.server.SystemService;

import java.util.List;

public class FreeformOverlayManagerService extends SystemService {
    private static final String TAG = "FreeformOverlayManager";
    
    private final FreeformOverlayManagerImpl mService = new FreeformOverlayManagerImpl();

    public FreeformOverlayManagerService(Context context) {
        super(context);
    }

    @Override
    public void onStart() {
        publishBinderService("freeform_overlay", mService);
    }

    private final class FreeformOverlayManagerImpl extends IFreeformOverlayManager.Stub {
        private static final String EDGE_SERVICE_PACKAGE = "com.android.edge.bar";
        private static final String EDGE_SERVICE_CLASS = "com.android.edge.bar.EdgeService";
        private static final String ACTION_LAUNCH_FREEFORM = "com.android.edge.bar.ACTION_LAUNCH_FREEFORM";
        private static final String ACTION_BRING_ALL_TO_BACK = "com.android.edge.bar.ACTION_BRING_ALL_TO_BACK";
        private static final String ACTION_LAUNCH_DESKTOP_FREEFORM = "com.android.edge.bar.ACTION_LAUNCH_DESKTOP_FREEFORM";
        private static final String EXTRA_PACKAGE_NAME = "package_name";
        private static final String EXTRA_ACTIVITY_NAME = "activity_name";
        private static final float FREEFORM_SHORT_SCALE = 0.5f;
        private static final float FREEFORM_LONG_SCALE = 0.8f;
        private static final int FREEFORM_CASCADE_DP = 32;
        private static final int FREEFORM_CASCADE_COUNT = 5;

        private int mNextCascade = FREEFORM_CASCADE_COUNT / 2;
        
        @Override
        public void launchInFreeform(String packageName) {
            final long token = Binder.clearCallingIdentity();
            try {
                Intent intent = new Intent(ACTION_LAUNCH_FREEFORM);
                intent.setClassName(EDGE_SERVICE_PACKAGE, EDGE_SERVICE_CLASS);
                intent.putExtra(EXTRA_PACKAGE_NAME, packageName);
                getContext().startServiceAsUser(intent, UserHandle.CURRENT);
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }

        @Override
        public void launchInFreeformActivity(String packageName, String activityName) {
            final long token = Binder.clearCallingIdentity();
            try {
                final UserHandle user = UserHandle.of(ActivityManager.getCurrentUser());
                final Intent intent = getFreeformIntent(packageName, activityName, user);
                if (intent == null) {
                    Slog.w(TAG, "No launchable activity for " + packageName);
                    return;
                }
                final ActivityOptions options = ActivityOptions.makeBasic();
                options.setLaunchDisplayId(Display.DEFAULT_DISPLAY);
                options.setLaunchWindowingMode(WindowConfiguration.WINDOWING_MODE_FREEFORM);
                options.setLaunchBounds(getFreeformBounds());
                options.setTaskAlwaysOnTop(true);
                options.setReparentLeafTaskToTda(true);
                getContext().startActivityAsUser(intent, options.toBundle(), user);
            } catch (ActivityNotFoundException | SecurityException e) {
                Slog.e(TAG, "Failed to launch " + packageName + " in freeform", e);
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }

        private Intent getFreeformIntent(String packageName, String activityName,
                UserHandle user) {
            final PackageManager pm =
                    getContext().createContextAsUser(user, 0).getPackageManager();
            Intent intent = null;
            if (activityName != null) {
                final Intent activityIntent = new Intent(Intent.ACTION_MAIN)
                        .addCategory(Intent.CATEGORY_LAUNCHER)
                        .setClassName(packageName, activityName);
                final ActivityInfo info = activityIntent.resolveActivityInfo(pm, 0);
                if (info != null && info.exported) {
                    intent = activityIntent;
                }
            }
            if (intent == null) {
                intent = pm.getLaunchIntentForPackage(packageName);
            }
            if (intent != null) {
                intent.setPackage(null);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            }
            return intent;
        }

        private Rect getFreeformBounds() {
            final WindowManagerService wms =
                    (WindowManagerService) ServiceManager.getService(Context.WINDOW_SERVICE);
            final Rect area = new Rect();
            final float density;
            synchronized (wms.mGlobalLock) {
                final DisplayContent display = wms.getDefaultDisplayContentLocked();
                display.getStableRect(area);
                density = display.getDisplayMetrics().density;
            }
            final boolean landscape = area.width() > area.height();
            final int width = (int) (area.width() * (landscape
                    ? FREEFORM_SHORT_SCALE : FREEFORM_LONG_SCALE));
            final int height = (int) (area.height() * (landscape
                    ? FREEFORM_LONG_SCALE : FREEFORM_SHORT_SCALE));
            final int step = (int) (FREEFORM_CASCADE_DP * density);
            final int offset = (mNextCascade - FREEFORM_CASCADE_COUNT / 2) * step;
            mNextCascade = (mNextCascade + 1) % FREEFORM_CASCADE_COUNT;
            final int left = area.left + (area.width() - width) / 2 + offset;
            final int top = area.top + (area.height() - height) / 2 + offset;
            final Rect bounds = new Rect(left, top, left + width, top + height);
            bounds.offset(
                    Math.max(area.left - bounds.left, 0) - Math.max(bounds.right - area.right, 0),
                    Math.max(area.top - bounds.top, 0) - Math.max(bounds.bottom - area.bottom, 0));
            return bounds;
        }

        @Override
        public void bringAllWindowsToBack() {
            final long token = Binder.clearCallingIdentity();
            try {
                Intent intent = new Intent(ACTION_BRING_ALL_TO_BACK);
                intent.setClassName(EDGE_SERVICE_PACKAGE, EDGE_SERVICE_CLASS);
                getContext().startServiceAsUser(intent, UserHandle.CURRENT);
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }

        @Override
        public void createFreeform(String name, IFreeformDisplayCallback callback,
                int width, int height, int densityDpi, boolean secure,
                boolean ownContentOnly, boolean shouldShowSystemDecorations, Surface surface,
                float refreshRate, long presentationDeadlineNanos) {
            final long token = Binder.clearCallingIdentity();
            try {
                Slog.i(TAG, "createFreeform: name=" + name + ", token=" + callback.asBinder());
                DisplayManagerInternal dmi = LocalServices.getService(DisplayManagerInternal.class);
                if (dmi != null) {
                    dmi.createFreeformDisplay(name, callback, width, height, densityDpi, secure,
                            ownContentOnly, shouldShowSystemDecorations, surface, refreshRate,
                            presentationDeadlineNanos);
                }
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }
        
        @Override
        public void pauseDisplay(int displayId) {
            final long token = Binder.clearCallingIdentity();
            try {
                DisplayManagerInternal dmi = LocalServices.getService(DisplayManagerInternal.class);
                if (dmi != null) {
                    dmi.pauseFreeformDisplay(displayId);
                }
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }
        
        @Override
        public void resumeDisplay(int displayId) {
            final long token = Binder.clearCallingIdentity();
            try {
                DisplayManagerInternal dmi = LocalServices.getService(DisplayManagerInternal.class);
                if (dmi != null) {
                    dmi.resumeFreeformDisplay(displayId);
                }
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }
        
        @Override
        public void launchAppOnDisplay(String packageName, String activityName, int displayId, int userId) {
            final long token = Binder.clearCallingIdentity();
            try {
                Intent intent = new Intent();
                intent.setClassName(packageName, activityName);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                
                ActivityOptions options = ActivityOptions.makeBasic();
                options.setLaunchDisplayId(displayId);
                
                getContext().startActivityAsUser(intent, options.toBundle(), UserHandle.of(userId));
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }
        
        @Override
        public void resizeFreeform(IBinder appToken, int width, int height, int densityDpi) {
            final long token = Binder.clearCallingIdentity();
            try {
                DisplayManagerInternal dmi = LocalServices.getService(DisplayManagerInternal.class);
                if (dmi != null) {
                    dmi.resizeFreeform(appToken, width, height, densityDpi);
                }
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }
        
        @Override
        public void releaseFreeform(IBinder appToken) {
            final long token = Binder.clearCallingIdentity();
            try {
                Slog.i(TAG, "releaseFreeform: token=" + appToken);
                DisplayManagerInternal dmi = LocalServices.getService(DisplayManagerInternal.class);
                if (dmi != null) {
                    int displayId = dmi.getDisplayIdForFreeformToken(appToken);
                    if (displayId > 0) {
                        minimizeTaskOnDisplay(displayId);
                    }
                    dmi.releaseFreeform(appToken);
                }
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }
        
        private void minimizeTaskOnDisplay(int displayId) {
            try {
                IActivityTaskManager atm = ActivityTaskManager.getService();
                List<android.app.ActivityManager.RunningTaskInfo> tasks =
                        atm.getTasks(1, false, false, displayId);
                if (tasks != null && !tasks.isEmpty()) {
                    int taskId = tasks.get(0).taskId;
                    atm.moveRootTaskToDisplayOnTopOrBottom(taskId, Display.DEFAULT_DISPLAY, false);
                    Slog.i(TAG, "Minimized task " + taskId + " from display " + displayId);
                }
            } catch (RemoteException e) {
                Slog.e(TAG, "Failed to minimize task on display " + displayId, e);
            }
        }

        @Override
        public void launchDesktopApp(String packageName, String activityName) {
            launchDesktopAppOnDisplay(packageName, activityName, Display.DEFAULT_DISPLAY);
        }

        @Override
        public void launchDesktopAppOnDisplay(String packageName, String activityName,
                int displayId) {
            final long token = Binder.clearCallingIdentity();
            try {
                Intent intent = new Intent(ACTION_LAUNCH_DESKTOP_FREEFORM);
                intent.setClassName(EDGE_SERVICE_PACKAGE, EDGE_SERVICE_CLASS);
                intent.putExtra(EXTRA_PACKAGE_NAME, packageName);
                if (activityName != null) {
                    intent.putExtra(EXTRA_ACTIVITY_NAME, activityName);
                }
                intent.putExtra("target_display_id", displayId);
                getContext().startServiceAsUser(intent, UserHandle.CURRENT);
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }
    }
}
