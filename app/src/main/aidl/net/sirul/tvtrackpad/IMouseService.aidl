package net.sirul.tvtrackpad;

interface IMouseService {
    void destroy() = 16777114; // Shizuku UserService destroy transaction

    /**
     * Configures direct mouse injection for targetDisplayId and attempts to attach a
     * high-layer system cursor overlay directly from the shell (UID 2000) process.
     *
     * Returns "OK|<layerName>|<width>|<height>|<detail>" on success (where layerName is
     * "TYPE_POINTER", "TYPE_SECURE_SYSTEM_OVERLAY", "TYPE_DISPLAY_OVERLAY", or "NONE"),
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
     * keeping the visual cursor overlay and injected MotionEvents pixel-synchronized.
     */
    oneway void sendDirectMouseAt(int buttons, float x, float y, int vScroll, int hScroll) = 4;

    /**
     * Injects a single KeyEvent (down + up) targeted to targetDisplayId.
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
     * Updates cursor size scale multiplier (e.g. 0.6f..2.5f) on the shell cursor overlay.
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
}
