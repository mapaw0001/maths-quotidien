package io.github.mapaw0001.mathsquotidien;

import android.Manifest;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;

import java.util.Calendar;

/**
 * Rappel de la séance : UNE seule notification programmée à la fois (l'appli la remplace ou l'annule).
 * La page décide de l'heure (ex. 21 h si la séance du jour n'est pas faite, sinon le lendemain) ; ici on programme, on annule,
 * on affiche, et on reprogramme après un redémarrage, un changement de fuseau, ou si l'appli n'est pas rouverte (au plus MAX_CHAIN jours).
 * Rien d'autre n'est gardé que l'heure et la phrase du rappel (aucun cours, aucune donnée personnelle).
 */
final class Reminder {
    static final String CHANNEL = "rappel_seance";
    static final int NOTIF_ID = 2101;
    static final String PREFS = "rappel";
    static final String TITLE = "Maths Quotidien";
    static final String GENERIC = "Ta séance du jour t'attend.";
    static final long DAY_MS = 24L * 3600L * 1000L;
    static final long MAX_AHEAD_MS = 8L * DAY_MS;
    static final long LATE_OK_MS = 3600L * 1000L;        // téléphone éteint à l'heure du rappel : on l'affiche s'il a moins d'1 h de retard
    static final int MAX_CHAIN = 6;

    /** Vrai quand l'appli est à l'écran : pas de sonnerie pendant qu'on s'en sert (la page gère). */
    static volatile boolean foreground = false;

    private Reminder() {}

    static void createChannel(Context c) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Rappel de la séance", NotificationManager.IMPORTANCE_HIGH);
        ch.setDescription("Sonne si ta séance du jour (révisions + 1 leçon) n'est pas faite.");
        ch.enableVibration(true);
        nm.createNotificationChannel(ch);
    }

    /** Texte sûr : sans caractères de contrôle ni de mise en forme, 200 caractères au plus. */
    static String clean(String s, String dflt) {
        if (s == null) return dflt;
        String t = s.replaceAll("[\\p{Cntrl}\\p{Cf}]", " ").trim();
        if (t.isEmpty()) return dflt;
        return t.length() > 200 ? t.substring(0, 200) : t;
    }

    static int cleanHour(int h) {
        return (h >= 0 && h <= 23) ? h : 21;
    }

    /** Prochain « hh:00 » (heure locale, changements d'heure compris) au moins 1 minute après maintenant. */
    static long nextAt(int hour) {
        Calendar k = Calendar.getInstance();
        long min = System.currentTimeMillis() + 60_000L;
        k.set(Calendar.HOUR_OF_DAY, cleanHour(hour));
        k.set(Calendar.MINUTE, 0);
        k.set(Calendar.SECOND, 0);
        k.set(Calendar.MILLISECOND, 0);
        while (k.getTimeInMillis() < min) k.add(Calendar.DAY_OF_MONTH, 1);
        return k.getTimeInMillis();
    }

    private static PendingIntent firePI(Context c) {
        Intent i = new Intent(c, ReminderReceiver.class);
        return PendingIntent.getBroadcast(c, 1, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Appelé par la page. hour = heure choisie dans le profil (pour les jours suivants). */
    static void schedule(Context c, long at, int hour, String text) {
        long now = System.currentTimeMillis();
        if (at < now + 30_000L || at > now + MAX_AHEAD_MS) return;                       // heure absurde : on ignore
        save(c, at, cleanHour(hour), clean(text, GENERIC), 0);
        arm(c, at);
    }

    /** Garde aussi l'heure « murale » (jour + heure locale) pour la retrouver après un changement de fuseau. */
    private static void save(Context c, long at, int hour, String text, int chain) {
        Calendar k = Calendar.getInstance();
        k.setTimeInMillis(at);
        prefs(c).edit().putLong("at", at).putInt("hour", hour).putString("text", text).putInt("chain", chain)
                .putInt("wY", k.get(Calendar.YEAR)).putInt("wD", k.get(Calendar.DAY_OF_YEAR))
                .putInt("wH", k.get(Calendar.HOUR_OF_DAY)).putInt("wM", k.get(Calendar.MINUTE)).apply();
    }

    private static void arm(Context c, long at) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        PendingIntent pi = firePI(c);
        am.cancel(pi);
        try {
            if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);               // sans permission d'heure exacte : à quelques minutes près
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            }
        } catch (SecurityException e) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
        }
    }

    /** Retire la notification déjà affichée (l'appli est ouverte : elle n'a plus lieu d'être). */
    static void clearShown(Context c) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.cancel(NOTIF_ID);
    }

    static void cancel(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am != null) am.cancel(firePI(c));
        prefs(c).edit().remove("at").apply();
        clearShown(c);
    }

    /** Après un redémarrage (ou une mise à jour de l'appli) : Android a effacé l'alarme, on la remet. */
    static void restore(Context c) {
        SharedPreferences p = prefs(c);
        long at = p.getLong("at", 0L), now = System.currentTimeMillis();
        if (at <= 0L) return;
        if (at > now + 30_000L) { arm(c, at); return; }
        if (now - at < LATE_OK_MS) { show(c); return; }                                   // rappel manqué de peu : on l'affiche (et la suite se programme)
        chainNext(c, p);                                                                   // manqué depuis longtemps : prochain jour
    }

    /** Fuseau horaire changé (voyage) : même heure locale qu'avant, sinon prochain « hh:00 ». */
    static void timeZoneChanged(Context c) {
        SharedPreferences p = prefs(c);
        if (p.getLong("at", 0L) <= 0L) return;
        Calendar k = Calendar.getInstance();
        k.set(Calendar.YEAR, p.getInt("wY", k.get(Calendar.YEAR)));
        k.set(Calendar.DAY_OF_YEAR, p.getInt("wD", k.get(Calendar.DAY_OF_YEAR)));
        k.set(Calendar.HOUR_OF_DAY, p.getInt("wH", 21));
        k.set(Calendar.MINUTE, p.getInt("wM", 0));
        k.set(Calendar.SECOND, 0);
        k.set(Calendar.MILLISECOND, 0);
        long at = k.getTimeInMillis(), now = System.currentTimeMillis();
        if (at < now + 30_000L || at > now + MAX_AHEAD_MS) at = nextAt(p.getInt("hour", 21));
        save(c, at, p.getInt("hour", 21), p.getString("text", GENERIC), p.getInt("chain", 0));
        arm(c, at);
    }

    /** Appli pas rouverte : nouveau rappel au prochain « hh:00 » (au plus MAX_CHAIN jours de suite). */
    private static void chainNext(Context c, SharedPreferences p) {
        int chain = p.getInt("chain", 0);
        if (chain >= MAX_CHAIN) { p.edit().remove("at").apply(); return; }
        long next = nextAt(p.getInt("hour", 21));
        save(c, next, p.getInt("hour", 21), GENERIC, chain + 1);
        arm(c, next);
    }

    static boolean canNotify(Context c) {
        if (Build.VERSION.SDK_INT >= 33 && c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false;
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null || !nm.areNotificationsEnabled()) return false;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = nm.getNotificationChannel(CHANNEL);
            if (ch != null && ch.getImportance() == NotificationManager.IMPORTANCE_NONE) return false;   // seul le canal « Rappel » est coupé
        }
        return true;
    }

    @SuppressWarnings("deprecation")
    static void show(Context c) {
        SharedPreferences p = prefs(c);
        String text = p.getString("text", GENERIC);
        chainNext(c, p);                                                                   // la suite d'abord : demain, même heure
        if (foreground || !canNotify(c)) return;                                           // appli à l'écran : pas de sonnerie
        createChannel(c);
        Intent open = new Intent(c, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent tap = PendingIntent.getActivity(c, 2, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(c, CHANNEL) : new Notification.Builder(c);
        b.setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle(TITLE)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(tap)
                .setCategory(Notification.CATEGORY_REMINDER);
        if (Build.VERSION.SDK_INT < 26) b.setPriority(Notification.PRIORITY_HIGH).setDefaults(Notification.DEFAULT_ALL);
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.notify(NOTIF_ID, b.build());
    }
}
