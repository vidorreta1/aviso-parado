package es.vido.avisoparado;

import android.content.SharedPreferences;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.List;

/** Zona de trabajo: polígono (lat, lon). Por defecto, el perímetro aproximado de las Rondas de Barcelona. */
public class Zona {

    // Ronda de Dalt (de la Trinitat hacia el Llobregat), Ronda Litoral (del Llobregat al Besòs) y río Besòs.
    // Aproximado: se puede ajustar en la pantalla del mapa.
    static final double[][] RONDAS = {
            {41.4500, 2.1925}, {41.4462, 2.1812}, {41.4410, 2.1680}, {41.4385, 2.1580},
            {41.4318, 2.1452}, {41.4235, 2.1360}, {41.4155, 2.1310}, {41.4090, 2.1200},
            {41.3985, 2.1095}, {41.3860, 2.1035}, {41.3740, 2.1080}, {41.3600, 2.1110},
            {41.3460, 2.1180}, {41.3420, 2.1300}, {41.3480, 2.1420}, {41.3590, 2.1610},
            {41.3630, 2.1700}, {41.3735, 2.1790}, {41.3800, 2.1880}, {41.3900, 2.1990},
            {41.4010, 2.2110}, {41.4110, 2.2230}, {41.4210, 2.2250}, {41.4330, 2.2130},
            {41.4440, 2.2000}
    };

    static List<double[]> cargar(SharedPreferences p) {
        List<double[]> l = new ArrayList<>();
        try {
            String s = p.getString("zona", null);
            if (s != null) {
                JSONArray a = new JSONArray(s);
                for (int i = 0; i < a.length(); i++) {
                    JSONArray q = a.getJSONArray(i);
                    l.add(new double[]{q.getDouble(0), q.getDouble(1)});
                }
            }
        } catch (Exception ignored) { l.clear(); }
        if (l.size() < 3) {
            l.clear();
            for (double[] q : RONDAS) l.add(new double[]{q[0], q[1]});
        }
        return l;
    }

    static String aJson(List<double[]> l) {
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < l.size(); i++) {
            if (i > 0) b.append(',');
            b.append('[').append(l.get(i)[0]).append(',').append(l.get(i)[1]).append(']');
        }
        return b.append(']').toString();
    }

    static boolean dentro(List<double[]> z, double lat, double lon) {
        boolean in = false;
        for (int i = 0, j = z.size() - 1; i < z.size(); j = i++) {
            double yi = z.get(i)[0], xi = z.get(i)[1], yj = z.get(j)[0], xj = z.get(j)[1];
            if ((yi > lat) != (yj > lat) && lon < (xj - xi) * (lat - yi) / (yj - yi) + xi) in = !in;
        }
        return in;
    }

    /** Distancia en metros desde el punto al borde de la zona. */
    static double distanciaBorde(List<double[]> z, double lat, double lon) {
        double kx = 111320 * Math.cos(Math.toRadians(lat)), ky = 110540;
        double best = Double.MAX_VALUE;
        for (int i = 0, j = z.size() - 1; i < z.size(); j = i++) {
            double ax = (z.get(j)[1] - lon) * kx, ay = (z.get(j)[0] - lat) * ky;
            double bx = (z.get(i)[1] - lon) * kx, by = (z.get(i)[0] - lat) * ky;
            double dx = bx - ax, dy = by - ay, len = dx * dx + dy * dy;
            double t = len == 0 ? 0 : Math.max(0, Math.min(1, -(ax * dx + ay * dy) / len));
            double px = ax + t * dx, py = ay + t * dy;
            best = Math.min(best, Math.sqrt(px * px + py * py));
        }
        return best;
    }
}
