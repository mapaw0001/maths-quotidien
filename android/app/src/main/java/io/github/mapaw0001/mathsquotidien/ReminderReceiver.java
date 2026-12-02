package io.github.mapaw0001.mathsquotidien;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** L'heure du rappel est arrivée : on affiche la notification (non exporté : seule l'appli peut le déclencher). */
public class ReminderReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        Reminder.show(context.getApplicationContext());
    }
}
