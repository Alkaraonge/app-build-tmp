package com.ahmed.aradio;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/**
 * خدمة أمامية تُبقي البث شغّالًا والتطبيق في الخلفية (هاتف/سيارة/تلفاز)
 * مع إشعار ثابت وقفل استيقاظ خفيف.
 */
public class PlayerService extends Service {

    public static final String ACTION_START = "com.ahmed.aradio.START";
    public static final String ACTION_STOP = "com.ahmed.aradio.STOP";
    private static final String CH = "aradio_play";
    private static final int ID = 1771;

    private PowerManager.WakeLock lock;

    @Override
    public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : String.valueOf(intent.getAction());
        if (ACTION_STOP.equals(action)) {
            release();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }

        String title = intent != null && intent.getStringExtra("title") != null
                ? intent.getStringExtra("title") : "A-Radio";
        String sub = intent != null && intent.getStringExtra("sub") != null
                ? intent.getStringExtra("sub") : "قيد البث";

        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel(CH) == null) {
                NotificationChannel c = new NotificationChannel(CH, "تشغيل الراديو",
                        NotificationManager.IMPORTANCE_LOW);
                c.setShowBadge(false);
                nm.createNotificationChannel(c);
            }
        }

        PendingIntent pi = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class),
                Build.VERSION.SDK_INT >= 23
                        ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                        : PendingIntent.FLAG_UPDATE_CURRENT);

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CH)
                : new Notification.Builder(this);
        b.setContentTitle(title)
                .setContentText(sub)
                .setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
                .setContentIntent(pi)
                .setOngoing(true);
        if (Build.VERSION.SDK_INT >= 21) b.setVisibility(Notification.VISIBILITY_PUBLIC);

        try {
            startForeground(ID, b.build());
        } catch (Exception ignored) { }

        try {
            if (lock == null) {
                PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                if (pm != null) {
                    lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "aradio:stream");
                    lock.setReferenceCounted(false);
                }
            }
            if (lock != null && !lock.isHeld()) lock.acquire(6 * 60 * 60 * 1000L);
        } catch (Exception ignored) { }

        return START_STICKY;
    }

    private void release() {
        try { if (lock != null && lock.isHeld()) lock.release(); } catch (Exception ignored) { }
    }

    @Override
    public void onDestroy() {
        release();
        super.onDestroy();
    }
}
