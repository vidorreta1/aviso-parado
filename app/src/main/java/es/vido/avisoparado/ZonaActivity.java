package es.vido.avisoparado;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.Toast;

/** Mapa para ver y ajustar la zona: arrastra los puntos, toca el mapa para añadir uno, mantén pulsado un punto para borrarlo. */
public class ZonaActivity extends Activity {

    private SharedPreferences p;

    @SuppressLint("SetJavaScriptEnabled")
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        p = getSharedPreferences("cfg", MODE_PRIVATE);
        WebView w = new WebView(this);
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        w.addJavascriptInterface(this, "App");
        String puntos = Zona.aJson(Zona.cargar(p));
        String defecto = Zona.aJson(Zona.cargar(getSharedPreferences("vacio", MODE_PRIVATE)));
        w.loadDataWithBaseURL("https://localhost/", HTML.replace("%PUNTOS%", puntos).replace("%DEFECTO%", defecto),
                "text/html", "utf-8", null);
        setContentView(w);
    }

    @JavascriptInterface public void guardar(String json) {
        runOnUiThread(() -> {
            p.edit().putString("zona", json).apply();
            try { startService(new Intent(this, ParadoService.class).setAction(ParadoService.A_REVISAR)); }
            catch (Exception ignored) { }
            Toast.makeText(this, "Zona guardada", Toast.LENGTH_SHORT).show();
            finish();
        });
    }

    private static final String HTML = "<!DOCTYPE html><html><head><meta charset='utf-8'>"
            + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
            + "<link rel='stylesheet' href='https://unpkg.com/leaflet@1.9.4/dist/leaflet.css'>"
            + "<script src='https://unpkg.com/leaflet@1.9.4/dist/leaflet.js'></script>"
            + "<style>html,body,#m{margin:0;height:100%;font-family:sans-serif}"
            + "#bar{position:absolute;left:0;right:0;bottom:0;z-index:999;display:flex;gap:8px;padding:10px;background:#fff}"
            + "#bar button{flex:1;min-height:52px;font-size:16px;border:0;border-radius:12px;background:#333;color:#fff}"
            + "#bar #g{background:#1fa35b}"
            + "#ayuda{position:absolute;top:8px;left:50px;right:8px;z-index:999;background:#fffc;padding:8px 10px;border-radius:10px;font-size:14px}"
            + ".v{width:18px;height:18px;margin:-9px 0 0 -9px;border-radius:50%;background:#e4002b;border:3px solid #fff;box-shadow:0 0 3px #000}"
            + "</style></head><body><div id='m'></div>"
            + "<div id='ayuda'>Arrastra los puntos rojos. Toca el mapa para añadir un punto. Mantén pulsado un punto para borrarlo.</div>"
            + "<div id='bar'><button id='r'>Restablecer Rondas</button><button id='g'>Guardar</button></div>"
            + "<script>"
            + "var pts=%PUNTOS%,def=%DEFECTO%;"
            + "var m=L.map('m',{zoomControl:true}).setView([41.395,2.165],12);"
            + "L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png',{maxZoom:19,attribution:'© OpenStreetMap'}).addTo(m);"
            + "var poly=L.polygon(pts,{color:'#1f6feb',weight:3,fillOpacity:.08}).addTo(m),mk=[];"
            + "var ic=L.divIcon({className:'',html:\"<div class='v'></div>\",iconSize:[0,0]});"
            + "function dibujar(){mk.forEach(function(x){m.removeLayer(x)});mk=[];poly.setLatLngs(pts);"
            + "pts.forEach(function(q,i){var k=L.marker(q,{draggable:true,icon:ic}).addTo(m);"
            + "k.on('drag',function(e){var l=e.target.getLatLng();pts[i]=[l.lat,l.lng];poly.setLatLngs(pts)});"
            + "k.on('contextmenu',function(){if(pts.length>3){pts.splice(i,1);dibujar()}});mk.push(k)})}"
            + "function dSeg(p,a,b){var dx=b[1]-a[1],dy=b[0]-a[0],l=dx*dx+dy*dy,t=l?Math.max(0,Math.min(1,((p[1]-a[1])*dx+(p[0]-a[0])*dy)/l)):0;"
            + "var x=a[1]+t*dx-p[1],y=a[0]+t*dy-p[0];return x*x+y*y}"
            + "m.on('click',function(e){var p=[e.latlng.lat,e.latlng.lng],best=0,bd=1e9;"
            + "for(var i=0;i<pts.length;i++){var d=dSeg(p,pts[i],pts[(i+1)%pts.length]);if(d<bd){bd=d;best=i}}"
            + "pts.splice(best+1,0,p);dibujar()});"
            + "document.getElementById('r').onclick=function(){pts=JSON.parse(JSON.stringify(def));dibujar()};"
            + "document.getElementById('g').onclick=function(){App.guardar(JSON.stringify(pts))};"
            + "dibujar();m.fitBounds(poly.getBounds(),{padding:[20,20]});"
            + "</script></body></html>";
}
