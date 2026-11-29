package com.canvasframe.home;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.provider.Settings;
import android.util.Log;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

/**
 * The remote's gear button. On Google TV it sends KEYCODE_NOTIFICATION, and System UI hands that only to the Google TV
 * launcher's quick-settings panel (TvNotificationPanel: intent setPackage(config_notificationHandlerPackage) + the
 * STATUS_BAR_SERVICE permission). The Home takeover disables that launcher, so the button did nothing. This accessibility
 * service filters key events only (no window content, no accessibility events) and opens Settings for that one key,
 * and only while nothing else can handle the panel. Every other key passes straight through.
 * Enabled by DashboardService via {@link #ensure} (WRITE_SECURE_SETTINGS); pref "gear_key" (default on).
 */
public class GearKey extends AccessibilityService {
    static final String PANEL = "android.app.action.TOGGLE_NOTIFICATION_HANDLER_PANEL";
    private static long checkedAt;
    private static boolean handlerExists;

    @Override protected void onServiceConnected() {
        AccessibilityServiceInfo i = getServiceInfo();
        if (i != null) {
            i.flags |= AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
            i.eventTypes = 0;
            setServiceInfo(i);
        }
    }

    @Override protected boolean onKeyEvent(KeyEvent e) {
        if (e.getKeyCode() != KeyEvent.KEYCODE_NOTIFICATION) return false;
        if (!Config.prefs(this).getBoolean("gear_key", true) || otherHandler(this)) return false;
        if (e.getAction() == KeyEvent.ACTION_UP && e.getRepeatCount() == 0) {
            try {
                startActivity(new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Exception ex) {
                Log.e("CanvasFrame", "gear key: can't open Settings: " + ex);
            }
        }
        return true;
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) { }
    @Override public void onInterrupt() { }

    /** True when an enabled app (the Google TV launcher) answers the quick-settings panel itself. Checked once a minute. */
    static boolean otherHandler(Context c) {
        long now = System.currentTimeMillis();
        if (now - checkedAt > 60_000) {
            handlerExists = !c.getPackageManager().queryIntentActivities(new Intent(PANEL), 0).isEmpty();
            checkedAt = now;
        }
        return handlerExists;
    }

    /** Switches this service on (or off) in the secure settings when it's needed. Needs WRITE_SECURE_SETTINGS. */
    static void ensure(Context c) {
        try {
            String me = new ComponentName(c, GearKey.class).flattenToString();
            boolean want = Config.prefs(c).getBoolean("gear_key", true) && !otherHandler(c);
            String cur = Settings.Secure.getString(c.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            cur = cur == null ? "" : cur;
            StringBuilder out = new StringBuilder();
            boolean has = false;
            for (String s : cur.split(":")) {
                if (s.isEmpty()) continue;
                if (s.equalsIgnoreCase(me)) { has = true; if (!want) continue; }
                out.append(out.length() > 0 ? ":" : "").append(s);
            }
            if (want && !has) out.append(out.length() > 0 ? ":" : "").append(me);
            if (want == has) return;
            Settings.Secure.putString(c.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, out.toString());
            if (want) Settings.Secure.putInt(c.getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 1);
            Log.e("CanvasFrame", "gear key service " + (want ? "enabled" : "disabled"));
        } catch (Exception ex) {
            Log.e("CanvasFrame", "gear key: " + ex);
        }
    }
}
