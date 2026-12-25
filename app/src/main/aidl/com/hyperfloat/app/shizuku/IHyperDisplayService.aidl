package com.hyperfloat.app.shizuku;

import android.view.MotionEvent;
import android.view.Surface;

interface IHyperDisplayService {
    void destroy();
    int createVirtualDisplay(String name, int width, int height, int dpi, in Surface surface);
    void resizeVirtualDisplay(int displayId, int width, int height, int dpi);
    void releaseVirtualDisplay(int displayId);
    boolean launchAppOnDisplay(String packageName, String activityName, int displayId);
    boolean launchOrMoveTaskToDisplay(String packageName, String activityName, int taskId, int displayId);
    boolean moveAppToDefaultDisplay(String packageName, String activityName);
    void injectMotionEvent(int displayId, in MotionEvent event);
    void injectKeyEvent(int displayId, int keyCode);

    // Game Turbo privileged extensions (Root UID 0 > Shizuku UID 2000)
    String runShellCommand(String command);
    String getTopPackageName();
    void injectTouchAction(int displayId, int action, float x, float y, long downTime);
}
