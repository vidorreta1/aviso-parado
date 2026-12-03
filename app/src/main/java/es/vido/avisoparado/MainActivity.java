package es.vido.avisoparado;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.AppOpsManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class MainActivity extends Activity {

    private static final int VERDE = Color.rgb(31, 163, 91), ROJO = Color.rgb(228, 0, 43),
            AMBAR = Color.rgb(242, 169, 0), GRIS = Color.rgb(60, 60, 60);

    private SharedPreferences p;
    private TextView tEstado, tTiempo, tGps, tApp, tZona;
    private Button bServicio, bPas;
    private LinearLayout permisos;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Runnable refresco = new Runnable() {
        @Override public void run() { pintar(); h.postDelayed(this, 1000); }
    };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        p = getSharedPreferences("cfg", MODE_PRIVATE);
        if (!p.contains("pkg")) detectarApp();

        ScrollView sv = new ScrollView(this);
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(18), dp(24), dp(18), dp(40));
        sv.addView(c);

        TextView titulo = texto("Aviso Parado", 26, true);
        c.addView(titulo);
        c.addView(texto("Te avisa antes de llegar al límite de tiempo con el coche parado.", 15, false));

        tEstado = texto("", 22, true);
        tEstado.setGravity(Gravity.CENTER);
        tEstado.setPadding(0, dp(20), 0, 0);
        c.addView(tEstado);
        tTiempo = texto("0:00", 64, true);
        tTiempo.setGravity(Gravity.CENTER);
        c.addView(tTiempo);
        tGps = texto("", 14, false);
        tGps.setGravity(Gravity.CENTER);
        c.addView(tGps);
        tZona = texto("", 15, true);
        tZona.setGravity(Gravity.CENTER);
        tZona.setPadding(0, dp(4), 0, 0);
        c.addView(tZona);

        bServicio = boton("", VERDE, v -> {
            if (ParadoService.vivo) enviar(ParadoService.A_APAGAR);
            else encender();
        });
        c.addView(bServicio, lpBoton(64));

        LinearLayout fila = new LinearLayout(this);
        fila.setOrientation(LinearLayout.HORIZONTAL);
        Button bp = boton("Estoy parado", ROJO, v -> { if (asegurarServicio()) enviar(ParadoService.A_PARADO); });
        Button bm = boton("En marcha", VERDE, v -> { if (asegurarServicio()) enviar(ParadoService.A_MARCHA); });
        LinearLayout.LayoutParams l1 = new LinearLayout.LayoutParams(0, dp(56), 1);
        l1.setMarginEnd(dp(6));
        LinearLayout.LayoutParams l2 = new LinearLayout.LayoutParams(0, dp(56), 1);
        l2.setMarginStart(dp(6));
        fila.addView(bp, l1);
        fila.addView(bm, l2);
        LinearLayout.LayoutParams lf = new LinearLayout.LayoutParams(-1, -2);
        lf.topMargin = dp(10);
        c.addView(fila, lf);
        bPas = boton("", GRIS, v -> { if (asegurarServicio()) enviar(ParadoService.A_PASAJERO); });
        c.addView(bPas, lpBoton(52));

        // Ajustes
        c.addView(seccion("Ajustes"));
        c.addView(campoNumero("Límite parado (minutos)", "lim", false));
        c.addView(campoNumero("Avisar antes (minutos)", "pre", true));
        c.addView(interruptor("Activar solo al abrir la app de conductor", "soloMoove", true));
        tApp = texto("", 16, false);
        tApp.setPadding(0, dp(6), 0, dp(6));
        c.addView(tApp);
        c.addView(boton("Elegir app de conductor", GRIS, v -> elegirApp()), lpBoton(48));
        c.addView(interruptor("Piloto en pantalla (verde en marcha, rojo parado)", "piloto", true));
        c.addView(interruptor("Pitido al salir de zona (Rondas)", "zonaOn", true));
        c.addView(boton("Ver / ajustar la zona en el mapa", GRIS,
                v -> startActivity(new Intent(this, ZonaActivity.class))), lpBoton(48));
        c.addView(interruptor("Botón «Libre / Pasajero» bajo el piloto", "botonPasajero", true));
        c.addView(interruptor("Avisos también en Android Auto", "auto", true));
        c.addView(interruptor("Aviso por voz", "voz", true));
        c.addView(interruptor("Repetir cada minuto pasado el límite", "rep", true));
        c.addView(boton("Probar aviso (sale en 5 s)", AMBAR, v -> probar()), lpBoton(52));

        // Permisos
        c.addView(seccion("Permisos (todos en verde)"));
        permisos = new LinearLayout(this);
        permisos.setOrientation(LinearLayout.VERTICAL);
        c.addView(permisos);

        c.addView(texto("\nAndroid Auto: como la app no viene de Play Store, abre Android Auto › Ajustes, "
                + "toca 10 veces «Versión» para activar el modo desarrollador y, en el menú ⋮ › Ajustes de desarrollador, "
                + "activa «Fuentes desconocidas». Los avisos saldrán como mensajes y te los leerá.", 13, false));
        c.addView(texto("\nEn Xiaomi, Huawei, Oppo o Samsung activa también «Inicio automático» "
                + "y pon la batería de esta app en «Sin restricciones», o el sistema puede cerrarla.", 13, false));

        setContentView(sv);
    }

    @Override protected void onResume() {
        super.onResume();
        pintarPermisos();
        h.post(refresco);
    }

    @Override protected void onPause() {
        super.onPause();
        h.removeCallbacks(refresco);
    }

    // ---------- Estado ----------
    private void pintar() {
        String app = p.getString("pkgNombre", "");
        tApp.setText("App de conductor: " + (app.isEmpty() ? "sin elegir" : app));
        long el = ParadoService.paradoDesde == 0 ? 0 : System.currentTimeMillis() - ParadoService.paradoDesde;
        long lim = Math.max(1, p.getInt("lim", 10)) * 60000L;
        long pre = (long) (p.getFloat("pre", 1f) * 60000f);
        tTiempo.setText(ParadoService.fmt(el));
        if (!ParadoService.vivo) {
            tEstado.setText("Apagado");
            tEstado.setTextColor(Color.GRAY);
            bServicio.setText("Encender vigilancia");
            fondo(bServicio, VERDE);
        } else {
            bServicio.setText("Apagar del todo");
            fondo(bServicio, GRIS);
            if (!ParadoService.activo) {
                tEstado.setText(p.getBoolean("soloMoove", true)
                        ? "Esperando a que abras " + (app.isEmpty() ? "la app" : app) : "En pausa");
                tEstado.setTextColor(Color.GRAY);
            } else if (ParadoService.paradoDesde == 0) {
                tEstado.setText("En marcha");
                tEstado.setTextColor(VERDE);
            } else if (el >= lim) {
                tEstado.setText("¡Límite superado!");
                tEstado.setTextColor(ROJO);
            } else {
                tEstado.setText("Parado · quedan " + ParadoService.fmt(lim - el));
                tEstado.setTextColor(el >= lim - pre ? AMBAR : ROJO);
            }
        }
        tGps.setText(ParadoService.vivo && ParadoService.activo ? ParadoService.gps : "");
        boolean pas = ParadoService.vivo ? ParadoService.pasajero : p.getBoolean("pasajero", false);
        bPas.setText(pas ? "Con pasajero (avisos en silencio) · tocar al dejarlo" : "Libre · tocar al recoger pasajero");
        fondo(bPas, pas ? Color.rgb(108, 52, 200) : GRIS);
        long fh = ParadoService.fueraHoy(p);
        String z = "";
        if (ParadoService.fueraZona && ParadoService.fueraDesde > 0)
            z = "Fuera de zona: " + ParadoService.fmt(System.currentTimeMillis() - ParadoService.fueraDesde);
        else if (ParadoService.vivo && ParadoService.activo && p.getBoolean("zonaOn", true)) z = "Dentro de zona";
        if (fh >= 60000) z += (z.isEmpty() ? "" : " · ") + "Hoy fuera: " + ParadoService.fmt(fh);
        tZona.setText(z);
        tZona.setTextColor(ParadoService.fueraZona ? Color.rgb(31, 111, 235) : Color.GRAY);
    }

    private void pintarPermisos() {
        permisos.removeAllViews();
        fila("1. Ubicación", tiene(Manifest.permission.ACCESS_FINE_LOCATION), () ->
                requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION}, 1));
        if (Build.VERSION.SDK_INT >= 29)
            fila("2. Ubicación «Permitir todo el tiempo»", tiene(Manifest.permission.ACCESS_BACKGROUND_LOCATION), () -> {
                if (!tiene(Manifest.permission.ACCESS_FINE_LOCATION)) {
                    Toast.makeText(this, "Primero el permiso 1", Toast.LENGTH_SHORT).show();
                    return;
                }
                requestPermissions(new String[]{Manifest.permission.ACCESS_BACKGROUND_LOCATION}, 2);
            });
        if (Build.VERSION.SDK_INT >= 33)
            fila("3. Notificaciones", tiene(Manifest.permission.POST_NOTIFICATIONS), () ->
                    requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 3));
        fila("4. Mostrar sobre otras apps (alarma en pantalla)", Settings.canDrawOverlays(this), () ->
                abrir(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName()))));
        fila("5. Acceso de uso (detectar la app de conductor)", accesoUso(), () ->
                abrir(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)));
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        fila("6. Batería sin restricciones", pm.isIgnoringBatteryOptimizations(getPackageName()), () ->
                abrir(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:" + getPackageName()))));
    }

    private void fila(String txt, boolean ok, Runnable accion) {
        Button b = boton((ok ? "✓  " : "✗  ") + txt, ok ? VERDE : ROJO, v -> accion.run());
        b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        b.setTextSize(15);
        permisos.addView(b, lpBoton(52));
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        boolean ok = res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED;
        if (!ok && (code == 1 || code == 2)) {
            Toast.makeText(this, "Ve a Permisos › Ubicación › «Permitir todo el tiempo»", Toast.LENGTH_LONG).show();
            abrir(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
        }
        pintarPermisos();
    }

    private boolean tiene(String perm) {
        return checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean accesoUso() {
        try {
            AppOpsManager ao = (AppOpsManager) getSystemService(APP_OPS_SERVICE);
            int m = Build.VERSION.SDK_INT >= 29
                    ? ao.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), getPackageName())
                    : ao.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), getPackageName());
            return m == AppOpsManager.MODE_ALLOWED;
        } catch (Exception e) { return false; }
    }

    private void abrir(Intent i) {
        try { startActivity(i); } catch (Exception e) {
            try { startActivity(new Intent(Settings.ACTION_SETTINGS)); } catch (Exception ignored) { }
        }
    }

    // ---------- Servicio ----------
    private void encender() {
        if (!tiene(Manifest.permission.ACCESS_FINE_LOCATION)) {
            Toast.makeText(this, "Necesito el permiso de ubicación", Toast.LENGTH_SHORT).show();
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION}, 1);
            return;
        }
        p.edit().putBoolean("on", true).apply();
        try { startForegroundService(new Intent(this, ParadoService.class)); }
        catch (Exception e) { Toast.makeText(this, "No se pudo iniciar: " + e.getMessage(), Toast.LENGTH_LONG).show(); }
    }

    private boolean asegurarServicio() {
        if (!ParadoService.vivo) encender();
        return tiene(Manifest.permission.ACCESS_FINE_LOCATION);
    }

    private void enviar(String accion) {
        try { startService(new Intent(this, ParadoService.class).setAction(accion)); } catch (Exception ignored) { }
        h.postDelayed(this::pintar, 300);
    }

    private void probar() {
        if (!asegurarServicio()) return;
        if (!Settings.canDrawOverlays(this))
            Toast.makeText(this, "Sin el permiso 4 no saldrá la alarma en pantalla", Toast.LENGTH_LONG).show();
        else Toast.makeText(this, "Cambia a otra app: en 5 s salta el aviso", Toast.LENGTH_LONG).show();
        h.postDelayed(() -> enviar(ParadoService.A_PROBAR), 5000);
    }

    // ---------- App de conductor ----------
    private List<ResolveInfo> appsInstaladas() {
        Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> l = new ArrayList<>(getPackageManager().queryIntentActivities(i, 0));
        PackageManager pm = getPackageManager();
        Collections.sort(l, (a, b) -> a.loadLabel(pm).toString().compareToIgnoreCase(b.loadLabel(pm).toString()));
        return l;
    }

    private void detectarApp() {
        PackageManager pm = getPackageManager();
        for (ResolveInfo r : appsInstaladas()) {
            String nom = r.loadLabel(pm).toString();
            String pkg = r.activityInfo.packageName;
            if (nom.toLowerCase().contains("moove") || pkg.toLowerCase().contains("moove")) {
                p.edit().putString("pkg", pkg).putString("pkgNombre", nom).apply();
                return;
            }
        }
    }

    private void elegirApp() {
        PackageManager pm = getPackageManager();
        List<ResolveInfo> l = appsInstaladas();
        String[] nombres = new String[l.size()];
        for (int i = 0; i < l.size(); i++) nombres[i] = l.get(i).loadLabel(pm).toString();
        new AlertDialog.Builder(this)
                .setTitle("¿Qué app usas para conducir?")
                .setItems(nombres, (d, w) -> {
                    p.edit().putString("pkg", l.get(w).activityInfo.packageName)
                            .putString("pkgNombre", nombres[w]).apply();
                    enviar(ParadoService.A_REVISAR);
                    pintar();
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    // ---------- Piezas de interfaz ----------
    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private TextView texto(String s, int sp, boolean negrita) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        if (negrita) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private TextView seccion(String s) {
        TextView t = texto(s, 19, true);
        t.setPadding(0, dp(26), 0, dp(6));
        return t;
    }

    private void fondo(View v, int color) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(14));
        v.setBackground(g);
    }

    private Button boton(String s, int color, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(17);
        b.setTextColor(color == AMBAR ? Color.BLACK : Color.WHITE);
        b.setPadding(dp(14), 0, dp(14), 0);
        fondo(b, color);
        b.setOnClickListener(l);
        return b;
    }

    private LinearLayout.LayoutParams lpBoton(int alto) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(alto));
        lp.topMargin = dp(10);
        return lp;
    }

    private View campoNumero(String etiqueta, String clave, boolean decimal) {
        LinearLayout f = new LinearLayout(this);
        f.setOrientation(LinearLayout.HORIZONTAL);
        f.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = texto(etiqueta, 16, false);
        f.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        EditText e = new EditText(this);
        e.setInputType(InputType.TYPE_CLASS_NUMBER | (decimal ? InputType.TYPE_NUMBER_FLAG_DECIMAL : 0));
        e.setGravity(Gravity.END);
        e.setTextSize(18);
        if (decimal) {
            float v = p.getFloat(clave, 1f);
            e.setText(v == Math.round(v) ? String.valueOf(Math.round(v)) : String.valueOf(v));
        } else e.setText(String.valueOf(p.getInt(clave, 10)));
        e.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            public void onTextChanged(CharSequence s, int a, int b, int c) { }
            public void afterTextChanged(Editable s) {
                try {
                    String v = s.toString().replace(',', '.').trim();
                    if (v.isEmpty()) return;
                    if (decimal) {
                        float x = Float.parseFloat(v);
                        if (x >= 0 && x <= 60) p.edit().putFloat(clave, x).apply();
                    } else {
                        int x = Integer.parseInt(v);
                        if (x >= 1 && x <= 240) p.edit().putInt(clave, x).apply();
                    }
                } catch (NumberFormatException ignored) { }
            }
        });
        f.addView(e, new LinearLayout.LayoutParams(dp(90), dp(52)));
        return f;
    }

    private View interruptor(String etiqueta, String clave, boolean def) {
        Switch s = new Switch(this);
        s.setText(etiqueta);
        s.setTextSize(16);
        s.setChecked(p.getBoolean(clave, def));
        s.setMinHeight(dp(52));
        s.setOnCheckedChangeListener((v, on) -> {
            p.edit().putBoolean(clave, on).apply();
            if (ParadoService.vivo) enviar(ParadoService.A_REVISAR);
        });
        return s;
    }
}
