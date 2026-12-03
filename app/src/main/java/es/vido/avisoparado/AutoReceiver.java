package es.vido.avisoparado;

import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Acciones del mensaje en Android Auto (responder / marcar leído): solo lo quita. */
public class AutoReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        try { c.getSystemService(NotificationManager.class).cancel(3); } catch (Exception ignored) { }
    }
}
