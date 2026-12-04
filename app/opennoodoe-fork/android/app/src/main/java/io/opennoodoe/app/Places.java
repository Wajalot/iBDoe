package io.opennoodoe.app;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Favourite places (Casa, Trabajo and others) and the recent destinations and routes, kept as text in the preferences:
 * one line per place, fields separated by tabs. Pure Java.
 */
final class Places {
    static final String HOME = "casa", WORK = "trabajo", FAV = "fav", DEST = "dest", ROUTE = "ruta";

    static final class Place {
        final String kind;  // HOME, WORK, FAV (favourites); DEST, ROUTE (recents)
        final String name;
        final double lat, lon;
        final String file;  // ROUTE: the GPX in the saved routes

        Place(String kind, String name, double lat, double lon, String file) {
            this.kind = kind;
            this.name = clean(name);
            this.lat = lat;
            this.lon = lon;
            this.file = file == null ? "" : clean(file);
        }

        boolean samePlace(Place o) {
            if (!kind.equals(ROUTE) && !o.kind.equals(ROUTE)) return metres(lat, lon, o.lat, o.lon) < 30;
            return kind.equals(o.kind) && file.equals(o.file);
        }

        String coords() { return String.format(Locale.US, "%.6f, %.6f", lat, lon); }
    }

    private Places() {}

    private static String clean(String s) {
        return s == null ? "" : s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim();
    }

    static String encode(List<Place> list) {
        StringBuilder b = new StringBuilder();
        for (Place p : list) {
            b.append(p.kind).append('\t').append(p.name).append('\t')
                    .append(String.format(Locale.US, "%.7f\t%.7f", p.lat, p.lon)).append('\t').append(p.file).append('\n');
        }
        return b.toString();
    }

    static List<Place> decode(String text) {
        List<Place> out = new ArrayList<>();
        if (text == null) return out;
        for (String line : text.split("\n")) {
            String[] f = line.split("\t", -1);
            if (f.length < 4) continue;
            try {
                out.add(new Place(f[0], f[1], Double.parseDouble(f[2]), Double.parseDouble(f[3]), f.length > 4 ? f[4] : ""));
            } catch (NumberFormatException ignored) {
                // a damaged line is dropped, the rest stays
            }
        }
        return out;
    }

    /** The place goes first; the same place further down goes away; at most `max`. */
    static List<Place> addRecent(List<Place> list, Place p, int max) {
        List<Place> out = new ArrayList<>();
        out.add(p);
        for (Place o : list) if (!o.samePlace(p) && out.size() < max) out.add(o);
        return out;
    }

    /** Casa and Trabajo are one each (a new one replaces the old); other favourites are replaced if they have the same name. */
    static List<Place> putFavourite(List<Place> list, Place p) {
        List<Place> out = new ArrayList<>();
        boolean placed = false;
        for (Place o : list) {
            boolean same = p.kind.equals(FAV) ? o.kind.equals(FAV) && o.name.equalsIgnoreCase(p.name) : o.kind.equals(p.kind);
            if (same && !placed) { out.add(p); placed = true; }
            else if (!same) out.add(o);
        }
        if (!placed) out.add(p);
        // Casa first, then Trabajo, then the others in the order they were added
        List<Place> sorted = new ArrayList<>();
        for (String k : new String[]{HOME, WORK}) for (Place o : out) if (o.kind.equals(k)) sorted.add(o);
        for (Place o : out) if (!o.kind.equals(HOME) && !o.kind.equals(WORK)) sorted.add(o);
        return sorted;
    }

    static List<Place> remove(List<Place> list, Place p) {
        List<Place> out = new ArrayList<>();
        for (Place o : list) if (!(o.kind.equals(p.kind) && o.name.equals(p.name) && o.samePlace(p))) out.add(o);
        return out;
    }

    static Place find(List<Place> list, String kind) {
        for (Place o : list) if (o.kind.equals(kind)) return o;
        return null;
    }

    static double metres(double lat1, double lon1, double lat2, double lon2) {
        double r = 6371000, p1 = Math.toRadians(lat1), p2 = Math.toRadians(lat2);
        double dp = p2 - p1, dl = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dp / 2) * Math.sin(dp / 2) + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2);
        return 2 * r * Math.asin(Math.min(1, Math.sqrt(a)));
    }
}
