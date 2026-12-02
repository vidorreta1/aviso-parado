package es.vido.avisoparado;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.speech.tts.TextToSpeech;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

public class ParadoService extends Service implements LocationListener {

    public static final String A_PARADO = "PARADO", A_MARCHA = "MARCHA", A_ACTIVAR = "ACTIVAR",
            A_PAUSAR = "PAUSAR", A_APAGAR = "APAGAR", A_PROBAR = "PROBAR", A_REVISAR = "REVISAR";

    // Estado compartido con la pantalla principal
    public static volatile boolean vivo = false;
    public static volatile boolean activo = false;
    public static volatile long paradoDesde = 0;
    public static volatile String gps = "GPS apagado";

    private static final float MOVE_M = 30f, MOVE_SPEED = 2.2f; // metros, m/s (~8 km/h)
    private static final long QUIETO_MS = 45000;               // 45 s quieto = parado

    private SharedPreferences p;
    private Handler h;
    private LocationManager lm;
    private PowerManager.WakeLock wl;
    private TextToSpeech tts;
    private boolean ttsOk;
    private WindowManager wm;
    private View overlay;
    private TextView overlayTexto;

    private boolean hayAncla;
    private double aLat, aLon;
    private long aT;
    private boolean avisado, alarmado;
    private long ultRep, ultMirada;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            try { paso(); } catch (Exception ignored) { }
            h.postDelayed(this, 1000);
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        p = getSharedPreferences("cfg", MODE_PRIVATE);
        h = new Handler(Looper.getMainLooper());
        lm = (LocationManager) getSystemService(LOCATION_SERVICE);
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        crearCanales();
        try {
            if (Build.VERSION.SDK_INT >= 29)
                startForeground(1, notifEstado(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
            else startForeground(1, notifEstado());
        } catch (Exception e) {
            stopSelf();
            return;
        }
        vivo = true;
        tts = new TextToSpeech(this, s -> {
            ttsOk = s == TextToSpeech.SUCCESS;
            if (ttsOk) {
                tts.setLanguage(new Locale("es", "ES"));
                tts.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
            }
        });
        if (!p.getBoolean("soloMoove", true)) activar(false);
        h.post(tick);
    }

    @Override public int onStartCommand(Intent i, int flags, int startId) {
        String a = i == null ? null : i.getAction();
        if (a != null) switch (a) {
            case A_PARADO:
                if (!activo) activar(false);
                hayAncla = false;
                setParado(System.currentTimeMillis());
                break;
            case A_MARCHA:
                hayAncla = false;
                setMarcha();
                break;
            case A_ACTIVAR: activar(true); break;
            case A_PAUSAR: pausar(); break;
            case A_PROBAR: aviso(false, true); break;
            case A_REVISAR:
                if (!p.getBoolean("soloMoove", true) && !activo) activar(false);
                actualizarNotif();
                break;
            case A_APAGAR:
                pausar();
                p.edit().putBoolean("on", false).apply();
                stopForeground(true);
                stopSelf();
                break;
        }
        return START_STICKY;
    }

    @Override public void onDestroy() {
        vivo = false;
        activo = false;
        paradoDesde = 0;
        if (h != null) h.removeCallbacksAndMessages(null);
        try { lm.removeUpdates(this); } catch (Exception ignored) { }
        soltarWakeLock();
        ocultarOverlay();
        if (tts != null) tts.shutdown();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent i) { return null; }

    // ---------- Bucle principal ----------
    private void paso() {
        long now = System.currentTimeMillis();
        if (!activo) {
            if (p.getBoolean("soloMoove", true) && now - ultMirada >= 3000) {
                ultMirada = now;
                if (appConductorAbierta()) activar(true);
            }
            return;
        }
        if (paradoDesde == 0) return;
        long lim = Math.max(1, p.getInt("lim", 10)) * 60000L;
        long pre = (long) (Math.max(0f, p.getFloat("pre", 1f)) * 60000f);
        long el = now - paradoDesde;
        if (overlay != null && overlayTexto != null)
            overlayTexto.setText("Llevas " + fmt(el) + " parado (límite " + p.getInt("lim", 10) + " min)");
        if (pre > 0 && !avisado && el >= lim - pre && el < lim) {
            avisado = true;
            aviso(false, false);
        }
        if (!alarmado && el >= lim) {
            alarmado = true;
            ultRep = el;
            aviso(true, false);
        } else if (alarmado && p.getBoolean("rep", true) && el - ultRep >= 60000) {
            ultRep = el;
            aviso(true, false);
        }
    }

    private boolean appConductorAbierta() {
        String pkg = p.getString("pkg", "");
        if (pkg.isEmpty()) return false;
        try {
            UsageStatsManager um = (UsageStatsManager) getSystemService(Context.USAGE_STATS_SERVICE);
            long now = System.currentTimeMillis();
            UsageEvents ev = um.queryEvents(now - 10000, now);
            UsageEvents.Event e = new UsageEvents.Event();
            while (ev.hasNextEvent()) {
                ev.getNextEvent(e);
                if (e.getEventType() == UsageEvents.Event.MOVE_TO_FOREGROUND && pkg.equals(e.getPackageName()))
                    return true;
            }
        } catch (Exception ignored) { }
        return false;
    }

    // ---------- Activar / pausar ----------
    private void activar(boolean hablar) {
        if (activo) return;
        activo = true;
        hayAncla = false;
        paradoDesde = 0;
        resetFlags();
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            try {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 3000, 0, this, Looper.getMainLooper());
                gps = "Buscando GPS…";
            } catch (Exception e) { gps = "GPS no disponible"; }
        } else gps = "Falta permiso de ubicación";
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "avisoparado:vigilancia");
            wl.acquire(16 * 3600 * 1000L);
        } catch (Exception ignored) { }
        if (hablar) hablar("Aviso de parada activado.");
        actualizarNotif();
    }

    private void pausar() {
        activo = false;
        paradoDesde = 0;
        resetFlags();
        try { lm.removeUpdates(this); } catch (Exception ignored) { }
        gps = "GPS apagado";
        soltarWakeLock();
        ocultarOverlay();
        actualizarNotif();
    }

    private void soltarWakeLock() {
        try { if (wl != null && wl.isHeld()) wl.release(); } catch (Exception ignored) { }
        wl = null;
    }

    private void resetFlags() { avisado = false; alarmado = false; ultRep = 0; }

    private void setParado(long desde) {
        if (paradoDesde != 0) return;
        paradoDesde = desde;
        resetFlags();
        actualizarNotif();
    }

    private void setMarcha() {
        paradoDesde = 0;
        resetFlags();
        ocultarOverlay();
        actualizarNotif();
    }

    // ---------- GPS ----------
    @Override public void onLocationChanged(Location l) {
        gps = "GPS activo · " + Math.round(l.getAccuracy()) + " m";
        if (!activo || l.getAccuracy() > 80) return;
        long now = System.currentTimeMillis();
        boolean rapido = l.hasSpeed() && l.getSpeed() > MOVE_SPEED;
        if (!hayAncla) {
            hayAncla = true;
            aLat = l.getLatitude(); aLon = l.getLongitude(); aT = now;
            return;
        }
        float[] d = new float[1];
        Location.distanceBetween(aLat, aLon, l.getLatitude(), l.getLongitude(), d);
        boolean movido = d[0] > Math.max(MOVE_M, l.getAccuracy());
        if (rapido || movido) {
            aLat = l.getLatitude(); aLon = l.getLongitude(); aT = now;
            if (paradoDesde != 0) setMarcha();
        } else if (paradoDesde == 0 && now - aT >= QUIETO_MS) {
            setParado(aT);
        }
    }
    @Override public void onProviderEnabled(String s) { }
    @Override public void onProviderDisabled(String s) { gps = "GPS desactivado en el móvil"; }
    @Override public void onStatusChanged(String s, int i, Bundle b) { }

    // ---------- Avisos ----------
    private void aviso(boolean fin, boolean prueba) {
        int L = p.getInt("lim", 10);
        float pre = p.getFloat("pre", 1f);
        String titulo, texto;
        if (prueba) {
            titulo = "¡CUIDADO!";
            texto = "Prueba: así te avisará cuando estés cerca de " + L + " minutos parado.";
        } else if (!fin) {
            titulo = "¡CUIDADO, CUIDADO!";
            texto = "Vas a llegar a " + L + " minutos parado. Te queda " + num(pre) + " min.";
        } else {
            long min = (System.currentTimeMillis() - paradoDesde) / 60000;
            titulo = "¡LÍMITE SUPERADO!";
            texto = "Llevas " + min + " minutos parado.";
        }
        vibrar(fin ? new long[]{0, 700, 200, 700, 200, 700} : new long[]{0, 400, 150, 400});
        notifAlerta(titulo, texto);
        hablar(prueba || !fin ? "Cuidado, cuidado. Vas a llegar a " + L + " minutos parado." : texto);
        mostrarOverlay(titulo, texto, fin ? Color.rgb(228, 0, 43) : Color.rgb(242, 169, 0), fin);
    }

    private static String num(float f) {
        return f == Math.round(f) ? String.valueOf(Math.round(f)) : String.valueOf(f).replace('.', ',');
    }

    private void hablar(String t) {
        if (ttsOk && p.getBoolean("voz", true))
            tts.speak(t, TextToSpeech.QUEUE_FLUSH, null, "aviso" + System.currentTimeMillis());
    }

    private void vibrar(long[] patron) {
        try {
            Vibrator v = (Vibrator) getSystemService(VIBRATOR_SERVICE);
            if (v != null) v.vibrate(VibrationEffect.createWaveform(patron, -1));
        } catch (Exception ignored) { }
    }

    // ---------- Overlay sobre cualquier app ----------
    private void mostrarOverlay(String titulo, String texto, int color, boolean fin) {
        if (!Settings.canDrawOverlays(this)) return;
        ocultarOverlay();
        int pad = dp(18);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(color);
        box.setPadding(pad, dp(36), pad, pad);
        int tinta = fin ? Color.WHITE : Color.BLACK;

        TextView t1 = new TextView(this);
        t1.setText(titulo);
        t1.setTextColor(tinta);
        t1.setTextSize(30);
        t1.setTypeface(Typeface.DEFAULT_BOLD);
        t1.setGravity(Gravity.CENTER);
        box.addView(t1);

        TextView t2 = new TextView(this);
        t2.setText(texto);
        t2.setTextColor(tinta);
        t2.setTextSize(19);
        t2.setGravity(Gravity.CENTER);
        t2.setPadding(0, dp(6), 0, dp(4));
        box.addView(t2);

        overlayTexto = new TextView(this);
        overlayTexto.setTextColor(tinta);
        overlayTexto.setTextSize(16);
        overlayTexto.setGravity(Gravity.CENTER);
        box.addView(overlayTexto);

        Button ok = new Button(this);
        ok.setText("Entendido");
        ok.setTextSize(18);
        ok.setOnClickListener(v -> ocultarOverlay());
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(56));
        bp.topMargin = dp(12);
        box.addView(ok, bp);

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP;
        try {
            wm.addView(box, lp);
            overlay = box;
        } catch (Exception e) {
            overlay = null;
            overlayTexto = null;
        }
    }

    private void ocultarOverlay() {
        if (overlay != null) {
            try { wm.removeView(overlay); } catch (Exception ignored) { }
        }
        overlay = null;
        overlayTexto = null;
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    // ---------- Notificaciones ----------
    private void crearCanales() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel est = new NotificationChannel("estado", "Estado de la vigilancia",
                NotificationManager.IMPORTANCE_LOW);
        est.setShowBadge(false);
        nm.createNotificationChannel(est);

        NotificationChannel al = new NotificationChannel("alerta", "Avisos de tiempo parado",
                NotificationManager.IMPORTANCE_HIGH);
        Uri sonido = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
        if (sonido == null) sonido = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
        al.setSound(sonido, new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
        al.enableVibration(true);
        al.setVibrationPattern(new long[]{0, 500, 200, 500});
        al.setBypassDnd(true);
        nm.createNotificationChannel(al);
    }

    private PendingIntent pi(String accion, int code) {
        Intent i = new Intent(this, ParadoService.class).setAction(accion);
        return PendingIntent.getService(this, code, i,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private PendingIntent abrirApp() {
        Intent i = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE);
    }

    private Notification notifEstado() {
        Notification.Builder b = new Notification.Builder(this, "estado")
                .setSmallIcon(android.R.drawable.ic_menu_recent_history)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(abrirApp());
        if (!activo) {
            b.setContentTitle("Aviso Parado en espera")
                    .setContentText(p.getBoolean("soloMoove", true)
                            ? "Se activa al abrir " + p.getString("pkgNombre", "la app de conductor")
                            : "Pausado")
                    .addAction(new Notification.Action.Builder(null, "Activar ya", pi(A_ACTIVAR, 3)).build());
        } else if (paradoDesde == 0) {
            b.setContentTitle("En marcha")
                    .setContentText("Vigilando: límite " + p.getInt("lim", 10) + " min parado")
                    .addAction(new Notification.Action.Builder(null, "Estoy parado", pi(A_PARADO, 1)).build())
                    .addAction(new Notification.Action.Builder(null, "Pausar", pi(A_PAUSAR, 4)).build());
        } else {
            b.setContentTitle("Parado")
                    .setContentText("Límite " + p.getInt("lim", 10) + " min")
                    .setWhen(paradoDesde)
                    .setShowWhen(true)
                    .setUsesChronometer(true)
                    .addAction(new Notification.Action.Builder(null, "En marcha", pi(A_MARCHA, 2)).build())
                    .addAction(new Notification.Action.Builder(null, "Pausar", pi(A_PAUSAR, 4)).build());
        }
        return b.build();
    }

    private void actualizarNotif() {
        try { getSystemService(NotificationManager.class).notify(1, notifEstado()); } catch (Exception ignored) { }
    }

    private void notifAlerta(String titulo, String texto) {
        try {
            Notification n = new Notification.Builder(this, "alerta")
                    .setSmallIcon(android.R.drawable.ic_dialog_alert)
                    .setContentTitle(titulo)
                    .setContentText(texto)
                    .setCategory(Notification.CATEGORY_ALARM)
                    .setAutoCancel(true)
                    .setTimeoutAfter(120000)
                    .setContentIntent(abrirApp())
                    .build();
            getSystemService(NotificationManager.class).notify(2, n);
        } catch (Exception ignored) { }
    }

    static String fmt(long ms) {
        long s = Math.max(0, ms / 1000);
        return (s / 60) + ":" + String.format(Locale.ROOT, "%02d", s % 60);
    }
}
