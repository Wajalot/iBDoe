package io.opennoodoe.app;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The street closures of the city of Granada, from the web of its traffic centre (CGIM, movilidadgranada.com; checked 4-dic): a list
 * (title, end date, kind: total, parcial, horario, puntual, procesion, reserva, ninguno) and a page per closure with its dates in the
 * text and one point on a map. There is no API: if the web changes, this stops finding closures (and says so in the log). Only http:
 * the https certificate of the site is broken. Pure Java.
 */
final class GranadaClosures {
    static final String LIST_URL = "http://www.movilidadgranada.com/tra/listacortes.php?idioma=es";

    static String detailUrl(String id) { return "http://www.movilidadgranada.com/tra_corte.php?id=" + id + "&idioma=es"; }

    /** Granada and its ring: only there are its closures downloaded. */
    static boolean covers(double lat, double lon) { return lat > 37.05 && lat < 37.28 && lon > -3.75 && lon < -3.45; }

    static final class Row {
        final String id, title, kind;
        final long until; // the end of its last day (Spanish time)

        Row(String id, String title, String kind, long until) { this.id = id; this.title = title; this.kind = kind; this.until = until; }
    }

    static final class Detail {
        final long from;              // the first date in its text, 0 if none
        final List<double[]> points;  // {lat, lon}

        Detail(long from, List<double[]> points) { this.from = from; this.points = points; }
    }

    private GranadaClosures() {}

    private static final Pattern ROW = Pattern.compile(
            "tra_corte\\.php\\?id=(\\d+)[^>]*>([^<]*)</a>\\s*</td>\\s*<td>\\s*(\\d{1,2})/(\\d{1,2})/(\\d{4})\\s*</td>((?:(?!</tr>).)*?)</tr>", Pattern.DOTALL);
    private static final Pattern KIND = Pattern.compile("alt='([a-z]*)'");

    static List<Row> parseList(String html) {
        List<Row> out = new ArrayList<>();
        Matcher m = ROW.matcher(html);
        while (m.find()) {
            Matcher k = KIND.matcher(m.group(6));
            String kind = k.find() ? k.group(1) : "";
            long until = dayStart(Integer.parseInt(m.group(3)), Integer.parseInt(m.group(4)), Integer.parseInt(m.group(5))) + 24 * 3600_000L;
            out.add(new Row(m.group(1), unescape(m.group(2)).trim(), kind, until));
        }
        return out;
    }

    private static final Pattern DATE = Pattern.compile("\\b(\\d{1,2})/(\\d{1,2})/(\\d{2}|\\d{4})\\b");
    private static final Pattern MARKER = Pattern.compile("L\\.marker\\(\\[\\s*(-?\\d+\\.\\d+)\\s*,\\s*(-?\\d+\\.\\d+)\\s*\\]");

    static Detail parseDetail(String html) {
        int a = html.indexOf("<div id=\"contenido\">"), b = html.indexOf("Localizaci", Math.max(0, a));
        String text = a >= 0 && b > a ? html.substring(a, b) : "";
        long from = 0;
        Matcher d = DATE.matcher(text);
        while (d.find()) {
            int y = Integer.parseInt(d.group(3));
            long t = dayStart(Integer.parseInt(d.group(1)), Integer.parseInt(d.group(2)), y < 100 ? 2000 + y : y);
            if (t > 0 && (from == 0 || t < from)) from = t;
        }
        Map<String, double[]> pts = new LinkedHashMap<>();
        Matcher p = MARKER.matcher(html);
        while (p.find()) {
            double lat = Double.parseDouble(p.group(1)), lon = Double.parseDouble(p.group(2));
            if (covers(lat, lon)) pts.put(String.format(java.util.Locale.US, "%.6f,%.6f", lat, lon), new double[]{lat, lon});
        }
        return new Detail(from, new ArrayList<>(pts.values()));
    }

    /** Closures that matter on the road: not the parking reservations (nor the ones without a kind). */
    static boolean matters(String kind) { return !kind.isEmpty() && !kind.equals("reserva") && !kind.equals("ninguno"); }

    /** The same, and not a parking reservation filed under another kind ("Reserva zona de estacionamiento…" as «cívico»). */
    static boolean matters(String kind, String title) {
        return matters(kind) && !(title != null && title.trim().toLowerCase(java.util.Locale.ROOT).startsWith("reserva"));
    }

    /** Only a total cut is avoided; the rest (partial, with hours, at a moment, processions) are only said. */
    static boolean avoids(String kind) { return kind.equals("total"); }

    /** The closures of one row of the list, from the points of its page. */
    static List<Closures.Closure> closures(Row r, Detail d) {
        List<Closures.Closure> out = new ArrayList<>();
        for (int i = 0; i < d.points.size(); i++) {
            double[] p = d.points.get(i);
            out.add(new Closures.Closure("gr" + r.id + "-" + i, p[0], p[1], -1, r.title, d.from, r.until, Closures.GRANADA, avoids(r.kind), r.kind));
        }
        return out;
    }

    /** A street of the city is on a route if the route passes this close to the point the city gives. */
    static final double REACH = 25;

    /** What the voice says about each kind of closure. */
    static String what(String kind) {
        switch (kind) {
            case "total": return "corte total de tráfico";
            case "parcial": return "corte parcial de tráfico";
            case "horario": return "corte de tráfico con horario";
            case "puntual": return "corte de tráfico puntual";
            case "procesion": return "procesión";
            default: return "corte de tráfico";
        }
    }

    private static final Pattern STREET = Pattern.compile(
            "\\b(?:en|por|de)\\s+((?:la |el )?(?:calle|c/|avenida|avda\\.?|plaza|pza\\.?|paseo|camino|carretera|ctra\\.?|glorieta|cuesta|carrera|placeta|ronda|callej[oó]n|traves[ií]a|puente|v[ií]a|bulevar|boulevard|t[uú]nel|acera|rotonda|cruce|polígono|barrio|calles|avenidas)(?![\\p{L}\\p{N}]).*)$",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern PLACE = Pattern.compile("\\ben\\s+(\\p{Lu}[^,]*)$");

    /** "Corte de tráfico en avenida Don Bosco" -> "avenida Don Bosco", "... en Gran Vía de Colón" -> "Gran Vía de Colón"; "" if it names no place. */
    static String street(String title) {
        Matcher m = STREET.matcher(title);
        String s = m.find() ? m.group(1).trim() : "";
        if (s.isEmpty()) {
            Matcher p = PLACE.matcher(title.trim());
            if (p.find()) return p.group(1).trim().replaceAll("[.\\s]+$", "");
        }
        if (s.startsWith("la ") || s.startsWith("el ")) s = s.substring(3);
        s = s.replaceAll("[.\\s]+$", "");
        if (!s.isEmpty() && Character.isUpperCase(s.charAt(0))) s = Character.toLowerCase(s.charAt(0)) + s.substring(1);
        return s;
    }

    /** The closures of the city as incidents of the route (warnings by voice and on the phone): every kind, the avoided ones too. */
    static List<Incidents.Incident> incidents(List<Closures.Closure> list, long now) {
        List<Incidents.Incident> out = new ArrayList<>();
        if (list == null) return out;
        for (Closures.Closure c : list) {
            if (c.source != Closures.GRANADA || !c.activeAt(now)) continue;
            String street = street(c.name);
            out.add(new Incidents.Incident(c.id, street.isEmpty() ? whatOf(c.kind, c.name) : what(c.kind), street, "Granada",
                    new double[]{c.lat}, new double[]{c.lon}, c.avoid, REACH));
        }
        return out;
    }

    /**
     * What the voice says when the title names no street (an event: "Cabalgata Papá Noel Zaidín", a race, a procession):
     * the title itself, so it is not a bare "corte de tráfico a 200 metros". "Cabalgata Papá Noel Zaidín, corte de tráfico".
     */
    static String whatOf(String kind, String title) {
        String w = what(kind), t = title == null ? "" : title.trim().replaceAll("\\s+-\\s+", ", ").replaceAll("[.\\s]+$", "");
        if (t.isEmpty()) return w;
        return t.toLowerCase(java.util.Locale.ROOT).contains(w) ? t : t + ", " + w;
    }

    /** "gr6579-0" -> "6579". */
    static String cityId(String closureId) {
        int dash = closureId.indexOf('-');
        return closureId.startsWith("gr") && dash > 2 ? closureId.substring(2, dash) : null;
    }

    /** Midnight (Spanish time) of a day, in ms since 1970; 0 if the date is not a date. */
    static long dayStart(int day, int month, int year) {
        if (day < 1 || day > 31 || month < 1 || month > 12 || year < 2000 || year > 2100) return 0;
        Calendar c = Calendar.getInstance(TimeZone.getTimeZone("Europe/Madrid"));
        c.clear();
        c.set(year, month - 1, day, 0, 0, 0);
        return c.getTimeInMillis();
    }

    private static final String[][] ENTITIES = {
            {"aacute", "á"}, {"eacute", "é"}, {"iacute", "í"}, {"oacute", "ó"}, {"uacute", "ú"}, {"Aacute", "Á"}, {"Eacute", "É"},
            {"Iacute", "Í"}, {"Oacute", "Ó"}, {"Uacute", "Ú"}, {"ntilde", "ñ"}, {"Ntilde", "Ñ"}, {"uuml", "ü"}, {"Uuml", "Ü"},
            {"ordf", "ª"}, {"ordm", "º"}, {"nbsp", " "}, {"quot", "\""}, {"lt", "<"}, {"gt", ">"}, {"amp", "&"}};

    static String unescape(String s) {
        if (s.indexOf('&') < 0) return s;
        for (String[] e : ENTITIES) s = s.replace("&" + e[0] + ";", e[1]);
        Matcher m = Pattern.compile("&#(\\d+);").matcher(s);
        StringBuffer b = new StringBuffer();
        while (m.find()) m.appendReplacement(b, Matcher.quoteReplacement(String.valueOf((char) Integer.parseInt(m.group(1)))));
        m.appendTail(b);
        return b.toString();
    }
}
