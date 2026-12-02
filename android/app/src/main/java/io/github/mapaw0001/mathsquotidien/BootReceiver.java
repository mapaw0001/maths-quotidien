package io.github.mapaw0001.mathsquotidien;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Téléphone redémarré ou appli mise à jour : Android a effacé l'alarme, on remet celle en attente.
 * Fuseau horaire changé (voyage) : le rappel garde la même heure locale.
 * Ces annonces viennent du système seulement ; ici on ne fait que reprogrammer le rappel déjà prévu.
 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String a = intent == null ? null : intent.getAction();
        Context c = context.getApplicationContext();
        if (Intent.ACTION_BOOT_COMPLETED.equals(a) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)) {
            Reminder.restore(c);
        } else if (Intent.ACTION_TIMEZONE_CHANGED.equals(a)) {
            Reminder.timeZoneChanged(c);
        }
    }
}
