package com.prayerlock.app;

import android.accessibilityservice.AccessibilityService;
import android.app.Notification;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Parcelable;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class AppLockService extends AccessibilityService {

    private static final String AUTO_REPLY_MSG =
            "حيّاك الله، أنا الآن في صلاة الجماعة 🤲، والهاتف مغلق مؤقتاً. سأعاود الاتصال والرد عليك بعد الصلاة بإذن الله.";

    private long lastAutoReplyTime = 0;

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || event.getPackageName() == null) return;

        SharedPreferences prefs = getSharedPreferences("PrayerPrefs", Context.MODE_PRIVATE);
        long lockEndTime = prefs.getLong("lock_end_time", 0);
        boolean isLockedNow = System.currentTimeMillis() < lockEndTime;

        if (!isLockedNow) return;

        String pkg = event.getPackageName().toString();
        int eventType = event.getEventType();

        // 1. الرد التلقائي على إشعارات واتساب أثناء وقت الصلاة
        if (eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) {
            if (pkg.equals("com.whatsapp") || pkg.equals("com.whatsapp.w4b")) {
                if (System.currentTimeMillis() - lastAutoReplyTime > 10000) {
                    replyToNotification(event);
                }
            }
            return;
        }

        // 2. قفل التطبيقات المختارة + حماية التطبيق من الإيقاف في الإعدادات وقت الصلاة
        if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                || eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {

            // منع فتح صفحة معلومات التطبيق لإيقافه أو حذفه أثناء وقت الصلاة
            if (pkg.equals("com.android.settings")) {
                AccessibilityNodeInfo root = getRootInActiveWindow();
                if (root != null) {
                    List<AccessibilityNodeInfo> list1 = root.findAccessibilityNodeInfosByText("صلاتي");
                    List<AccessibilityNodeInfo> list2 = root.findAccessibilityNodeInfosByText("PrayerLock");
                    if ((list1 != null && !list1.isEmpty()) || (list2 != null && !list2.isEmpty())) {
                        performGlobalAction(GLOBAL_ACTION_BACK);
                        openLockScreen();
                        return;
                    }
                }
            }

            // قفل التطبيقات المختارة فوراً
            if (!pkg.equals(getPackageName())) {
                Set<String> lockedApps = prefs.getStringSet("locked_apps", new HashSet<>());
                if (lockedApps.contains(pkg)) {
                    openLockScreen();
                }
            }
        }
    }

    private void replyToNotification(AccessibilityEvent event) {
        try {
            Parcelable data = event.getParcelableData();
            if (!(data instanceof Notification)) return;

            Notification notification = (Notification) data;
            if (notification.actions == null) return;

            for (Notification.Action action : notification.actions) {
                if (action.getRemoteInputs() != null) {
                    for (RemoteInput remoteInput : action.getRemoteInputs()) {
                        Intent intent = new Intent();
                        Bundle bundle = new Bundle();
                        bundle.putCharSequence(remoteInput.getResultKey(), AUTO_REPLY_MSG);
                        RemoteInput.addResultsToIntent(new RemoteInput[]{remoteInput}, intent, bundle);
                        action.actionIntent.send(this, 0, intent);
                        lastAutoReplyTime = System.currentTimeMillis();
                        return;
                    }
                }
            }
        } catch (Exception ignored) {}
    }

    private void openLockScreen() {
        try {
            Intent lockIntent = new Intent(this, MainActivity.class);
            lockIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(lockIntent);
        } catch (Exception ignored) {}
    }

    @Override
    public void onInterrupt() {}
}