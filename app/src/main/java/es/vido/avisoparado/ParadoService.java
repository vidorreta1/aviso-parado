package es.vido.avisoparado;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Person;
import android.app.RemoteInput;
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
import android.graphics.drawable.GradientDrawable;
import android.view.MotionEvent;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.ToneGenerator;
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
            A_PAUSAR = "PAUSAR", A_APAGAR = "APAGAR", A_PROBAR = "PROBAR", A_REVISAR = "REVISAR", A_PASAJERO = "PASAJERO";

    // Estado compartido con la pantalla principal
    public static volatile boolean vivo = false;
    public static volatile boolean activo = false;
    public static volatile long paradoDesde = 0;
    public static volatile String gps = "GPS apagado";
    public static volatile float velKmh = -1;
    public static volatile boolean fueraZona = false;
    public static volatile boolean pasajero = false;
    public static volatile long fueraDesde = 0;

    // Detección por velocidad
    private static final float LENTO = 1.4f;      // < 5 km/h = quieto
    private static final float RAPIDO = 2.8f;     // > 10 km/h = en marcha
    private static final float MOVE_M = 40f;      // o te has movido más de 40 m del sitio donde paraste
    private static final long QUIETO_MS = 20000;  // 20 s quieto = parado (cuenta desde que paraste)
    private static final long SIN_SENAL_MS = 40000; // sin GPS 40 s yendo despacio = parado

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
    private boolean avisado, alarmado;
    private long ultRep, ultMirada;
    private boolean primerArranque = true;

    private Location ultima;
    private long ultFix, ultFixGps, lentoDesde;
    private float ultVel = 99f;
    private int rapidas;

    private TextView piloto, pilotoFuera, pilotoPas;
    private LinearLayout pilotoBox;
    private java.util.List<double[]> zona;
    private boolean zonaConocida;
    private int cambiosZona;
    private WindowManager.LayoutParams pilotoLp;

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
        pasajero = p.getBoolean("pasajero", false);
        tts = new TextToSpeech(this, s -> {
            ttsOk = s == TextToSpeech.SUCCESS;
            if (ttsOk) {
                tts.setLanguage(new Locale("es", "ES"));
                tts.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
            }
        });
        h.post(tick);
    }

    @Override public int onStartCommand(Intent i, int flags, int startId) {
        String a = i == null ? null : i.getAction();
        if (primerArranque) {
            primerArranque = false;
            boolean desdeArranque = i != null && i.getBooleanExtra("boot", false);
            // Al encenderla a mano empieza a vigilar ya; tras reiniciar el móvil espera a Moove si así está configurado
            if (!desdeArranque || !p.getBoolean("soloMoove", true)) activar(false);
        }
        if (a != null) switch (a) {
            case A_PARADO:
                if (!activo) activar(false);
                setParado(System.currentTimeMillis());
                if (ultima != null) { hayAncla = true; aLat = ultima.getLatitude(); aLon = ultima.getLongitude(); }
                break;
            case A_MARCHA:
                lentoDesde = 0;
                setMarcha();
                break;
            case A_ACTIVAR: activar(true); break;
            case A_PAUSAR: pausar(); break;
            case A_PROBAR: aviso(false, true); break;
            case A_PASAJERO:
                pasajero = !pasajero;
                p.edit().putBoolean("pasajero", pasajero).apply();
                if (pasajero) ocultarOverlay();
                vibrar(new long[]{0, 60});
                actualizarPiloto();
                actualizarNotif();
                break;
            case A_REVISAR:
                zona = Zona.cargar(p);
                zonaConocida = false;
                if (!p.getBoolean("zonaOn", true)) reiniciarZona();
                if (!p.getBoolean("soloMoove", true) && !activo) activar(false);
                actualizarPiloto();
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
        quitarPiloto();
        reiniciarZona();
        velKmh = -1;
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
        // Respaldo por si el GPS deja de mandar posiciones
        if (paradoDesde == 0) {
            if (lentoDesde != 0 && now - lentoDesde >= QUIETO_MS) setParado(lentoDesde);
            else if (ultFix > 0 && now - ultFix >= SIN_SENAL_MS && ultVel < RAPIDO) setParado(ultFix);
        }
        if (ultFix == 0 || now - ultFix > 15000) {
            velKmh = -1;
            if (ultFix > 0) gps = "Sin señal GPS hace " + ((now - ultFix) / 1000) + " s";
        }
        actualizarPiloto();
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
            // La última app que pasó a primer plano en los últimos 30 min es la que está abierta
            UsageEvents ev = um.queryEvents(now - 30 * 60000L, now);
            UsageEvents.Event e = new UsageEvents.Event();
            String ultimaApp = null;
            while (ev.hasNextEvent()) {
                ev.getNextEvent(e);
                if (e.getEventType() == UsageEvents.Event.MOVE_TO_FOREGROUND) ultimaApp = e.getPackageName();
            }
            return pkg.equals(ultimaApp);
        } catch (Exception ignored) { }
        return false;
    }

    // ---------- Activar / pausar ----------
    private void activar(boolean hablar) {
        if (activo) return;
        activo = true;
        hayAncla = false;
        paradoDesde = 0;
        lentoDesde = 0;
        rapidas = 0;
        ultima = null;
        ultFix = 0;
        ultFixGps = 0;
        ultVel = 99f;
        resetFlags();
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            gps = "Buscando GPS…";
            boolean alguno = false;
            try {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0, this, Looper.getMainLooper());
                alguno = true;
            } catch (Exception ignored) { }
            try {
                if (Build.VERSION.SDK_INT >= 31 && lm.hasProvider(LocationManager.FUSED_PROVIDER))
                    lm.requestLocationUpdates(LocationManager.FUSED_PROVIDER, 2000, 0, this, Looper.getMainLooper());
                else if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER))
                    lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 3000, 0, this, Looper.getMainLooper());
                alguno = true;
            } catch (Exception ignored) { }
            if (!alguno) gps = "GPS no disponible";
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
        velKmh = -1;
        reiniciarZona();
        soltarWakeLock();
        ocultarOverlay();
        actualizarPiloto();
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
        hayAncla = false;
        rapidas = 0;
        resetFlags();
        ocultarOverlay();
        actualizarPiloto();
        actualizarNotif();
    }

    // ---------- GPS: decide por velocidad ----------
    @Override public void onLocationChanged(Location l) {
        if (!activo) return;
        long now = System.currentTimeMillis();
        boolean esGps = LocationManager.GPS_PROVIDER.equals(l.getProvider());
        if (esGps) ultFixGps = now;
        else if (now - ultFixGps < 5000) return; // ya hay GPS bueno: ignoro las otras fuentes

        // Velocidad: la que da el GPS, o calculada entre dos posiciones
        float v = -1;
        if (l.hasSpeed()) v = l.getSpeed();
        else if (ultima != null && l.getAccuracy() <= 60 && ultima.getAccuracy() <= 60) {
            float dt = (l.getElapsedRealtimeNanos() - ultima.getElapsedRealtimeNanos()) / 1e9f;
            if (dt >= 1f) v = l.distanceTo(ultima) / dt;
        }
        comprobarZona(l);
        ultima = l;
        ultFix = now;
        if (v < 0) {
            gps = "GPS ±" + Math.round(l.getAccuracy()) + " m · calculando velocidad";
            return;
        }
        ultVel = v;
        velKmh = v * 3.6f;
        gps = "GPS ±" + Math.round(l.getAccuracy()) + " m · " + Math.round(velKmh) + " km/h";

        if (paradoDesde == 0) {
            if (v < LENTO) {
                if (lentoDesde == 0) lentoDesde = now;
                if (now - lentoDesde >= QUIETO_MS) {
                    setParado(lentoDesde);
                    hayAncla = true;
                    aLat = l.getLatitude(); aLon = l.getLongitude();
                }
            } else if (v > LENTO * 1.5f) {
                lentoDesde = 0;
            }
        } else {
            boolean movido = false;
            if (hayAncla && l.getAccuracy() <= 60) {
                float[] d = new float[1];
                Location.distanceBetween(aLat, aLon, l.getLatitude(), l.getLongitude(), d);
                movido = d[0] > Math.max(MOVE_M, l.getAccuracy() * 1.5f);
            } else if (!hayAncla && l.getAccuracy() <= 60) {
                hayAncla = true;
                aLat = l.getLatitude(); aLon = l.getLongitude();
            }
            if (v > RAPIDO || movido) {
                if (++rapidas >= 2) { lentoDesde = 0; setMarcha(); }
            } else rapidas = 0;
        }
        actualizarPiloto();
    }
    @Override public void onProviderEnabled(String s) { }
    @Override public void onProviderDisabled(String s) { gps = "GPS desactivado en el móvil"; }
    @Override public void onStatusChanged(String s, int i, Bundle b) { }

    // ---------- Avisos ----------
    private void aviso(boolean fin, boolean prueba) {
        if (pasajero && !prueba) return; // con pasajero: sin avisos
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
        mensajeAuto(titulo + " " + texto);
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

    // ---------- Piloto flotante: verde en marcha, rojo parado; etiqueta azul si estás fuera de zona ----------
    private void actualizarPiloto() {
        boolean quiero = vivo && activo && p.getBoolean("piloto", true) && Settings.canDrawOverlays(this);
        if (!quiero) { quitarPiloto(); return; }
        if (piloto == null) crearPiloto();
        if (piloto == null) return;
        long now = System.currentTimeMillis();
        int color;
        String txt;
        int ambar = Color.rgb(242, 169, 0);
        if (paradoDesde != 0) {
            long el = now - paradoDesde;
            long lim = Math.max(1, p.getInt("lim", 10)) * 60000L;
            long pre = (long) (Math.max(0f, p.getFloat("pre", 1f)) * 60000f);
            color = el >= lim ? Color.rgb(228, 0, 43) : el >= lim - pre ? ambar : Color.rgb(228, 0, 43);
            txt = fmt(el);
        } else if (velKmh < 0) {
            color = Color.rgb(110, 110, 110);
            txt = "GPS";
        } else {
            color = Color.rgb(31, 163, 91);
            txt = Math.round(velKmh) + "";
        }
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(color);
        g.setStroke(dp(2), Color.WHITE);
        piloto.setBackground(g);
        piloto.setTextColor(color == ambar ? Color.BLACK : Color.WHITE);
        piloto.setText(txt);
        if (p.getBoolean("botonPasajero", true)) {
            GradientDrawable pg = new GradientDrawable();
            pg.setCornerRadius(dp(12));
            if (pasajero) {
                pg.setColor(Color.rgb(108, 52, 200));
                pilotoPas.setTextColor(Color.WHITE);
                pilotoPas.setText("Pasajero");
            } else {
                pg.setColor(Color.argb(200, 30, 30, 30));
                pg.setStroke(dp(1), Color.WHITE);
                pilotoPas.setTextColor(Color.WHITE);
                pilotoPas.setText("Libre");
            }
            pilotoPas.setBackground(pg);
            pilotoPas.setVisibility(View.VISIBLE);
        } else pilotoPas.setVisibility(View.GONE);
        if (fueraZona && fueraDesde > 0) {
            pilotoFuera.setText("Fuera " + fmt(now - fueraDesde));
            pilotoFuera.setVisibility(View.VISIBLE);
        } else pilotoFuera.setVisibility(View.GONE);
    }

    private void crearPiloto() {
        pilotoBox = new LinearLayout(this);
        pilotoBox.setOrientation(LinearLayout.VERTICAL);
        pilotoBox.setGravity(Gravity.CENTER_HORIZONTAL);
        piloto = new TextView(this);
        piloto.setGravity(Gravity.CENTER);
        piloto.setTypeface(Typeface.DEFAULT_BOLD);
        piloto.setTextSize(13);
        int lado = dp(58);
        pilotoBox.addView(piloto, new LinearLayout.LayoutParams(lado, lado));
        pilotoFuera = new TextView(this);
        pilotoFuera.setTextColor(Color.WHITE);
        pilotoFuera.setTextSize(11);
        pilotoFuera.setTypeface(Typeface.DEFAULT_BOLD);
        pilotoFuera.setPadding(dp(7), dp(2), dp(7), dp(2));
        GradientDrawable pg = new GradientDrawable();
        pg.setColor(Color.rgb(31, 111, 235));
        pg.setCornerRadius(dp(10));
        pilotoFuera.setBackground(pg);
        pilotoFuera.setVisibility(View.GONE);
        LinearLayout.LayoutParams fl = new LinearLayout.LayoutParams(-2, -2);
        fl.topMargin = dp(3);
        pilotoBox.addView(pilotoFuera, fl);
        pilotoPas = new TextView(this);
        pilotoPas.setTextSize(11);
        pilotoPas.setTypeface(Typeface.DEFAULT_BOLD);
        pilotoPas.setGravity(Gravity.CENTER);
        pilotoPas.setMinWidth(dp(58));
        pilotoPas.setPadding(dp(8), dp(5), dp(8), dp(5));
        pilotoPas.setOnClickListener(v -> {
            try { startService(new Intent(this, ParadoService.class).setAction(A_PASAJERO)); } catch (Exception ignored) { }
        });
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(-2, -2);
        pl.topMargin = dp(4);
        pilotoBox.addView(pilotoPas, pl);

        pilotoLp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        pilotoLp.gravity = Gravity.TOP | Gravity.START;
        int ancho = getResources().getDisplayMetrics().widthPixels;
        pilotoLp.x = p.getInt("pilotoX", ancho - lado - dp(8));
        pilotoLp.y = p.getInt("pilotoY", dp(160));
        pilotoBox.setOnTouchListener(new View.OnTouchListener() {
            int x0, y0; float rx, ry; boolean movido;
            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        x0 = pilotoLp.x; y0 = pilotoLp.y; rx = e.getRawX(); ry = e.getRawY(); movido = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        int dx = (int) (e.getRawX() - rx), dy = (int) (e.getRawY() - ry);
                        if (Math.abs(dx) > dp(6) || Math.abs(dy) > dp(6)) movido = true;
                        pilotoLp.x = x0 + dx; pilotoLp.y = y0 + dy;
                        try { wm.updateViewLayout(pilotoBox, pilotoLp); } catch (Exception ignored) { }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (movido) p.edit().putInt("pilotoX", pilotoLp.x).putInt("pilotoY", pilotoLp.y).apply();
                        else {
                            try {
                                startActivity(new Intent(ParadoService.this, MainActivity.class)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP));
                            } catch (Exception ignored) { }
                        }
                        return true;
                }
                return false;
            }
        });
        try { wm.addView(pilotoBox, pilotoLp); } catch (Exception e) { piloto = null; pilotoBox = null; }
    }

    private void quitarPiloto() {
        if (pilotoBox != null) {
            try { wm.removeView(pilotoBox); } catch (Exception ignored) { }
        }
        pilotoBox = null;
        piloto = null;
        pilotoFuera = null;
        pilotoPas = null;
    }

    // ---------- Zona (Rondas): un pitido discreto al salir y al volver, y contador de tiempo fuera ----------
    private void comprobarZona(Location l) {
        if (!p.getBoolean("zonaOn", true)) { reiniciarZona(); return; }
        if (l.getAccuracy() > 60) return;
        if (zona == null) zona = Zona.cargar(p);
        boolean in = Zona.dentro(zona, l.getLatitude(), l.getLongitude());
        double d = Zona.distanciaBorde(zona, l.getLatitude(), l.getLongitude());
        long now = System.currentTimeMillis();
        if (zonaConocida && !in && d <= 150) { cambiosZona = 0; return; } // margen: circulando por la propia Ronda
        boolean objetivo = !in;
        if (!zonaConocida) {
            zonaConocida = true;
            if (!objetivo && fueraZona && fueraDesde > 0) sumarFuera(now - fueraDesde);
            if (objetivo) fueraDesde = fueraZona && fueraDesde > 0 ? fueraDesde : now;
            else fueraDesde = 0;
            fueraZona = objetivo;
            cambiosZona = 0;
            return;
        }
        if (objetivo == fueraZona) { cambiosZona = 0; return; }
        if (++cambiosZona < 3) return; // 3 lecturas seguidas para no dar falsas alarmas
        cambiosZona = 0;
        if (objetivo) {
            fueraZona = true;
            fueraDesde = now;
            if (!pasajero) {
                pitido(true);
                hablar("Fuera de zona.");
                mensajeAuto("Fuera de zona.");
            }
        } else {
            long dur = now - fueraDesde;
            sumarFuera(dur);
            fueraZona = false;
            fueraDesde = 0;
            if (!pasajero) pitido(false);
            long min = dur / 60000;
            String msg = "Dentro de zona." + (min >= 1 ? " Has estado fuera " + min + (min == 1 ? " minuto." : " minutos.") : "");
            if (!pasajero) { hablar(msg); mensajeAuto(msg); }
        }
        actualizarPiloto();
    }

    private void reiniciarZona() {
        if (fueraZona && fueraDesde > 0) sumarFuera(System.currentTimeMillis() - fueraDesde);
        fueraZona = false;
        fueraDesde = 0;
        zonaConocida = false;
        cambiosZona = 0;
    }

    private void sumarFuera(long ms) {
        String hoy = new java.text.SimpleDateFormat("yyyyMMdd", Locale.ROOT).format(new java.util.Date());
        long previo = hoy.equals(p.getString("fueraDia", "")) ? p.getLong("fueraHoy", 0) : 0;
        p.edit().putString("fueraDia", hoy).putLong("fueraHoy", previo + Math.max(0, ms)).apply();
    }

    /** Tiempo total fuera de zona hoy (incluido el tramo actual). */
    static long fueraHoy(SharedPreferences p) {
        String hoy = new java.text.SimpleDateFormat("yyyyMMdd", Locale.ROOT).format(new java.util.Date());
        long t = hoy.equals(p.getString("fueraDia", "")) ? p.getLong("fueraHoy", 0) : 0;
        if (fueraZona && fueraDesde > 0) t += System.currentTimeMillis() - fueraDesde;
        return t;
    }

    private void pitido(boolean doble) {
        try {
            ToneGenerator tg = new ToneGenerator(AudioManager.STREAM_NOTIFICATION, 90);
            tg.startTone(doble ? ToneGenerator.TONE_PROP_BEEP2 : ToneGenerator.TONE_PROP_BEEP, 500);
            h.postDelayed(tg::release, 1200);
        } catch (Exception ignored) { }
        vibrar(doble ? new long[]{0, 120, 120, 120} : new long[]{0, 120});
    }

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

        NotificationChannel au = new NotificationChannel("auto", "Avisos en Android Auto",
                NotificationManager.IMPORTANCE_HIGH);
        au.setSound(null, null);
        au.enableVibration(false);
        nm.createNotificationChannel(au);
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
            b.setContentTitle(pasajero ? "En marcha · con pasajero (avisos en silencio)" : "En marcha")
                    .setContentText("Vigilando: límite " + p.getInt("lim", 10) + " min parado")
                    .addAction(new Notification.Action.Builder(null, "Estoy parado", pi(A_PARADO, 1)).build())
                    .addAction(new Notification.Action.Builder(null, pasajero ? "Libre" : "Con pasajero", pi(A_PASAJERO, 5)).build())
                    .addAction(new Notification.Action.Builder(null, "Pausar", pi(A_PAUSAR, 4)).build());
        } else {
            b.setContentTitle(pasajero ? "Parado · con pasajero" : "Parado")
                    .setContentText("Límite " + p.getInt("lim", 10) + " min")
                    .setWhen(paradoDesde)
                    .setShowWhen(true)
                    .setUsesChronometer(true)
                    .addAction(new Notification.Action.Builder(null, "En marcha", pi(A_MARCHA, 2)).build())
                    .addAction(new Notification.Action.Builder(null, pasajero ? "Libre" : "Con pasajero", pi(A_PASAJERO, 5)).build())
                    .addAction(new Notification.Action.Builder(null, "Pausar", pi(A_PAUSAR, 4)).build());
        }
        return b.build();
    }

    /** Aviso como mensaje: Android Auto lo muestra en la pantalla del coche y lo lee en voz alta. */
    private void mensajeAuto(String texto) {
        if (Build.VERSION.SDK_INT < 28 || pasajero || !p.getBoolean("auto", true)) return;
        try {
            Person yo = new Person.Builder().setName("Yo").build();
            Person app = new Person.Builder().setName("Aviso Parado").build();
            Notification.MessagingStyle st = new Notification.MessagingStyle(yo)
                    .setConversationTitle("Aviso Parado");
            st.addMessage(new Notification.MessagingStyle.Message(texto, System.currentTimeMillis(), app));
            int mutable = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
            PendingIntent rpi = PendingIntent.getBroadcast(this, 10,
                    new Intent(this, AutoReceiver.class).setAction("RESPONDER"),
                    mutable | PendingIntent.FLAG_UPDATE_CURRENT);
            PendingIntent lpi = PendingIntent.getBroadcast(this, 11,
                    new Intent(this, AutoReceiver.class).setAction("LEIDO"),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            Notification.Action responder = new Notification.Action.Builder(null, "Responder", rpi)
                    .addRemoteInput(new RemoteInput.Builder("respuesta").setLabel("Responder").build())
                    .setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY)
                    .setShowsUserInterface(false).build();
            Notification.Action leido = new Notification.Action.Builder(null, "Leído", lpi)
                    .setSemanticAction(Notification.Action.SEMANTIC_ACTION_MARK_AS_READ)
                    .setShowsUserInterface(false).build();
            Notification n = new Notification.Builder(this, "auto")
                    .setSmallIcon(android.R.drawable.ic_dialog_alert)
                    .setStyle(st)
                    .setCategory(Notification.CATEGORY_MESSAGE)
                    .addAction(responder)
                    .addAction(leido)
                    .setAutoCancel(true)
                    .setTimeoutAfter(90000)
                    .build();
            getSystemService(NotificationManager.class).notify(3, n);
        } catch (Exception ignored) { }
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
