package com.prayerlock.app;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.telephony.SmsManager;
import android.telephony.SmsMessage;
import android.telephony.TelephonyManager;
import java.util.Calendar;
import java.util.HashSet;
import java.util.Set;

public class PrayerAlarmReceiver extends BroadcastReceiver {

    public static MediaPlayer globalAthanPlayer;
    public static Ringtone globalFallbackRingtone;
    private static BroadcastReceiver screenOffReceiver;

    private static final String AUTO_REPLY_MSG =
            "حيّاك الله، أنا الآن في صلاة الجماعة 🤲، والهاتف مغلق مؤقتاً. سأعاود الاتصال والرد عليك بعد الصلاة بإذن الله.";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        SharedPreferences prefs = context.getSharedPreferences("PrayerPrefs", Context.MODE_PRIVATE);

        // 1. إعادة جدولة الصلوات تلقائياً عند إعادة تشغيل الهاتف
        if (Intent.ACTION_BOOT_COMPLETED.equals(action) || "android.intent.action.QUICKBOOT_POWERON".equals(action)) {
            rescheduleAllSavedPrayers(context, prefs);
            return;
        }

        // 2. الرد التلقائي على المكالمات الواردة أثناء وقت الصلاة
        if (TelephonyManager.ACTION_PHONE_STATE_CHANGED.equals(action)) {
            long lockEndTime = prefs.getLong("lock_end_time", 0);
            if (System.currentTimeMillis() < lockEndTime) {
                String state = intent.getStringExtra(TelephonyManager.EXTRA_STATE);
                if (TelephonyManager.EXTRA_STATE_RINGING.equals(state)) {
                    String incomingNumber = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER);
                    sendAutoSmsOnce(context, prefs, incomingNumber);
                }
            }
            return;
        }

        // 3. الرد التلقائي على الرسائل النصية (SMS) الواردة أثناء وقت الصلاة
        if ("android.provider.Telephony.SMS_RECEIVED".equals(action)) {
            long lockEndTime = prefs.getLong("lock_end_time", 0);
            if (System.currentTimeMillis() < lockEndTime) {
                Bundle bundle = intent.getExtras();
                if (bundle != null) {
                    Object[] pdus = (Object[]) bundle.get("pdus");
                    if (pdus != null && pdus.length > 0) {
                        String format = bundle.getString("format");
                        SmsMessage sms = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
                                ? SmsMessage.createFromPdu((byte[]) pdus[0], format)
                                : SmsMessage.createFromPdu((byte[]) pdus[0]);
                        if (sms != null) {
                            sendAutoSmsOnce(context, prefs, sms.getOriginatingAddress());
                        }
                    }
                }
            }
            return;
        }

        // 4. وقت الأذان: تفعيل القفل وتشغيل الصوت في وضع الصامت وإعادة جدولة الغد
        PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            PowerManager.WakeLock wl = pm.newWakeLock(
                    PowerManager.FULL_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP | PowerManager.ON_AFTER_RELEASE,
                    "PrayerLock:AthanWakeLock");
            wl.acquire(15000);
        }

        int durationMinutes = prefs.getInt("lock_duration", 15);
        long endTime = System.currentTimeMillis() + (durationMinutes * 60 * 1000L);

        prefs.edit()
                .putLong("lock_end_time", endTime)
                .putBoolean("play_athan_now", false)
                .putStringSet("replied_numbers", new HashSet<>())
                .apply();

        // إعادة جدولة نفس الصلاة لليوم التالي تلقائياً
        int requestCode = intent.getIntExtra("request_code", -1);
        int hour = intent.getIntExtra("hour", -1);
        int minute = intent.getIntExtra("minute", -1);
        if (requestCode >= 0 && hour >= 0 && minute >= 0) {
            scheduleExactPrayer(context, hour, minute, requestCode, true);
        }

        // تشغيل الأذان عبر قناة المنبه (يعمل حتى لو الهاتف صامت)
        startAthanEvenInSilent(context);

        // إرسال إشعار منبه عالي الأولوية لفتح شاشة الصلاة
        showFullScreenPrayerNotification(context);

        try {
            Intent lockIntent = new Intent(context, MainActivity.class);
            lockIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            context.startActivity(lockIntent);
        } catch (Exception ignored) {}
    }

    public static void startAthanEvenInSilent(Context context) {
        stopGlobalAthan();
        registerScreenOffStopper(context.getApplicationContext());
        try {
            AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                am.setStreamVolume(AudioManager.STREAM_ALARM,
                        am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0);
            }
            globalAthanPlayer = new MediaPlayer();
            globalAthanPlayer.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build());
            Uri athanUri = Uri.parse("android.resource://" + context.getPackageName() + "/" + R.raw.athan);
            globalAthanPlayer.setDataSource(context, athanUri);
            globalAthanPlayer.prepare();
            globalAthanPlayer.start();
        } catch (Exception e) {
            try {
                Uri alarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
                globalFallbackRingtone = RingtoneManager.getRingtone(context, alarmUri);
                if (globalFallbackRingtone != null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        globalFallbackRingtone.setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_ALARM)
                                .build());
                    }
                    globalFallbackRingtone.play();
                }
            } catch (Exception ignored) {}
        }
    }

    public static void stopGlobalAthan() {
        try {
            if (globalAthanPlayer != null) {
                if (globalAthanPlayer.isPlaying()) globalAthanPlayer.stop();
                globalAthanPlayer.release();
                globalAthanPlayer = null;
            }
            if (globalFallbackRingtone != null && globalFallbackRingtone.isPlaying()) {
                globalFallbackRingtone.stop();
            }
        } catch (Exception ignored) {}
    }

    private static void registerScreenOffStopper(Context appContext) {
        if (screenOffReceiver != null) return;
        screenOffReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context ctx, Intent i) {
                if (Intent.ACTION_SCREEN_OFF.equals(i.getAction())) {
                    stopGlobalAthan();
                }
            }
        };
        try {
            IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
            appContext.registerReceiver(screenOffReceiver, filter);
        } catch (Exception ignored) {}
    }

    private void sendAutoSmsOnce(Context context, SharedPreferences prefs, String number) {
        if (number == null || number.trim().isEmpty()) return;
        Set<String> replied = new HashSet<>(prefs.getStringSet("replied_numbers", new HashSet<>()));
        if (replied.contains(number)) return;

        try {
            SmsManager smsManager = SmsManager.getDefault();
            smsManager.sendTextMessage(number, null, AUTO_REPLY_MSG, null, null);
            replied.add(number);
            prefs.edit().putStringSet("replied_numbers", replied).apply();
        } catch (Exception ignored) {}
    }

    private void showFullScreenPrayerNotification(Context context) {
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;

        String channelId = "prayer_alarm_channel";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    channelId, "منبه الصلاة والأذان", NotificationManager.IMPORTANCE_HIGH);
            channel.setBypassDnd(true);
            channel.enableVibration(true);
            nm.createNotificationChannel(channel);
        }

        Intent fullScreenIntent = new Intent(context, MainActivity.class);
        fullScreenIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent fullScreenPendingIntent = PendingIntent.getActivity(
                context, 99, fullScreenIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder builder = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                ? new Notification.Builder(context, channelId)
                : new Notification.Builder(context);

        builder.setSmallIcon(R.drawable.app_icon)
                .setContentTitle("🕌 حان الآن وقت الصلاة")
                .setContentText("الهاتف في وضع الخلوة للصلاة والذكر")
                .setPriority(Notification.PRIORITY_MAX)
                .setCategory(Notification.CATEGORY_ALARM)
                .setFullScreenIntent(fullScreenPendingIntent, true)
                .setAutoCancel(true);

        nm.notify(1001, builder.build());
    }

    public static void scheduleExactPrayer(Context context, int hourOfDay, int minute, int requestCode, boolean forceNextDay) {
        AlarmManager alarmManager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (alarmManager == null) return;

        Intent intent = new Intent(context, PrayerAlarmReceiver.class);
        intent.putExtra("request_code", requestCode);
        intent.putExtra("hour", hourOfDay);
        intent.putExtra("minute", minute);

        PendingIntent pendingIntent = PendingIntent.getBroadcast(
                context, requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Calendar calendar = Calendar.getInstance();
        calendar.set(Calendar.HOUR_OF_DAY, hourOfDay);
        calendar.set(Calendar.MINUTE, minute);
        calendar.set(Calendar.SECOND, 0);
        calendar.set(Calendar.MILLISECOND, 0);

        if (forceNextDay || calendar.getTimeInMillis() <= System.currentTimeMillis()) {
            calendar.add(Calendar.DAY_OF_YEAR, 1);
        }

        AlarmManager.AlarmClockInfo info = new AlarmManager.AlarmClockInfo(calendar.getTimeInMillis(), pendingIntent);
        alarmManager.setAlarmClock(info, pendingIntent);
    }

    public static void rescheduleAllSavedPrayers(Context context, SharedPreferences prefs) {
        String[] prayers = {"الفجر", "الظهر", "العصر", "المغرب", "العشاء"};
        for (int i = 0; i < prayers.length; i++) {
            int h = prefs.getInt(prayers[i] + "_h", -1);
            int m = prefs.getInt(prayers[i] + "_m", -1);
            if (h >= 0 && m >= 0) {
                scheduleExactPrayer(context, h, m, i, false);
            }
        }
    }
}