package net.sirul.tvtrackpad;

import android.os.ParcelFileDescriptor;

interface IMouseService {
    void destroy() = 16777114; // Shizuku UserService destroy transaction

    /**
     * Configures direct mouse injection for targetDisplayId and attempts to attach a
     * high-layer system cursor overlay directly from the shell (UID 2000) process.
     *
     * Returns "OK|<layerName>|<width>|<height>|<detail>" on success,
     * or "ERR:<message>" on failure.
     */
    String startMouse(int targetDisplayId, int displayWidth, int displayHeight, float cursorScale) = 1;

    /**
     * Stops mouse injection, detaches any shell cursor overlay, and resets button state.
     */
    void stopMouse() = 2;

    /**
     * Returns true if direct mouse injection is active.
     */
    boolean isMouseActive() = 3;

    /**
     * Oneway direct mouse injection at exact (x, y) coordinates on targetDisplayId,
     * with continuous float scroll axes keeping visual cursor and MotionEvents synchronized.
     */
    oneway void sendDirectMouseAt(int buttons, float x, float y, float vScroll, float hScroll) = 4;

    /**
     * Injects a single KeyEvent (down + 12ms pause + up) targeted to targetDisplayId.
     */
    boolean injectKeyEvent(int keyCode, int targetDisplayId) = 5;

    /**
     * Injects ASCII text as key events targeted to targetDisplayId.
     */
    boolean injectText(String text, int targetDisplayId) = 6;

    /**
     * Returns structured diagnostic info:
     * "uid|active|displayId|width|height|overlayLayer|overlayDetail"
     */
    String getStatusInfo() = 7;

    /**
     * Auto-grants SYSTEM_ALERT_WINDOW via shell appops (used if fallback overlay is needed).
     */
    boolean grantOverlayPermission(String packageName) = 8;

    /**
     * Updates cursor size scale multiplier (supports up to 4.2f for shake-to-find boost).
     */
    oneway void setCursorScale(float scale) = 9;

    /**
     * Shows or hides the shell cursor overlay (with optional smooth fade).
     */
    oneway void setCursorVisible(boolean visible, boolean animate) = 10;

    /**
     * Syncs the shell cursor overlay position without injecting a mouse event.
     */
    oneway void setCursorPosition(float x, float y) = 11;

    /**
     * Updates display bounds used for clamping mouse events (e.g., when fallback overlay attaches).
     */
    oneway void updateDisplaySize(int width, int height) = 12;

    /**
     * Launches an app directly onto targetDisplayId (requesting fullscreen windowing mode).
     */
    boolean launchAppOnDisplay(String packageName, int targetDisplayId) = 13;

    /**
     * Captures a PNG screenshot of targetDisplayId directly into outFd via screencap.
     * Returns "" on success or an error message on failure.
     */
    String captureDisplayScreenshot(int targetDisplayId, in ParcelFileDescriptor outFd) = 14;
}
