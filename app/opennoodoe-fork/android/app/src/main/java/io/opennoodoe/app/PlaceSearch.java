package io.opennoodoe.app;

import android.content.Context;
import android.location.Address;
import android.location.Geocoder;
import android.os.Build;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds places by name or address. First the geocoder of Android (Google's service through the system: a public API made for apps),
 * then OpenStreetMap's Nominatim as a fallback (public service: at most one request per second, identified app, no search-as-you-type,
 * results (c) OpenStreetMap contributors, ODbL). Results prefer the area around the rider (the last position the phone knows; it was the
 * province of Granada until 20-dic, when the app went to riders elsewhere). Network: call it off the main thread.
 */
final class PlaceSearch {
    private PlaceSearch() {}

    static final class Place {
        final String title, detail;
        final double lat, lon;
        final boolean osm;

        Place(String title, String detail, double lat, double lon, boolean osm) {
            this.title = title; this.detail = detail; this.lat = lat; this.lon = lon; this.osm = osm;
        }
    }

    /** Half the size of the area preferred around the rider: about 130 × 130 km, a province. */
    static final double BOX_DLAT = 0.6, BOX_DLON = 0.75;

    /** The area around a position: south, west, north, east. */
    static double[] boxAround(double lat, double lon) {
        return new double[]{lat - BOX_DLAT, lon - BOX_DLON, lat + BOX_DLAT, lon + BOX_DLON};
    }

    /** The area around the last position the phone knows (any provider), or null without one or without the permission. */
    static double[] boxNearRider(Context ctx) {
        android.location.Location best = lastKnown(ctx);
        return best == null ? null : boxAround(best.getLatitude(), best.getLongitude());
    }

    /** The newest position the phone knows (any provider), without asking for a new one; null without it or without the permission. */
    static android.location.Location lastKnown(Context ctx) {
        try {
            android.location.LocationManager lm = (android.location.LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE);
            android.location.Location best = null;
            for (String prov : lm.getProviders(false)) {
                android.location.Location l = lm.getLastKnownLocation(prov);
                if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
            }
            return best;
        } catch (RuntimeException e) { // SecurityException without the permission
            return null;
        }
    }
    private static final String USER_AGENT = "iBDoe/1.0 (Android navigation app)"; // the same generic name as every other request
    private static long lastOsm;

    /** What the rider typed: Google around the rider, Google anywhere, then OpenStreetMap. */
    static List<Place> search(Context ctx, String query, int max) {
        double[] box = boxNearRider(ctx);
        List<Place> out = box != null ? google(ctx, query, max, box) : new ArrayList<>();
        if (out.isEmpty()) out = google(ctx, query, max, null);
        if (out.isEmpty()) out = osm(query, max, box);
        return out;
    }

    /** The text of a business link ("name, address"): each simplified form with Google first, then with OpenStreetMap. */
    static List<Place> searchAddress(Context ctx, String placeText, int max) {
        List<String> queries = Destination.addressQueries(placeText);
        double[] box = boxNearRider(ctx);
        for (String q : queries) {
            List<Place> r = google(ctx, q, max, box);
            if (!r.isEmpty()) return r;
        }
        for (String q : queries) {
            List<Place> r = osm(q, max, box);
            if (!r.isEmpty()) return r;
        }
        return new ArrayList<>();
    }

    @SuppressWarnings("deprecation")
    /** box: south, west, north, east to prefer, or null for anywhere. */
    static List<Place> google(Context ctx, String query, int max, double[] box) {
        List<Place> out = new ArrayList<>();
        if (!Geocoder.isPresent()) return out;
        Geocoder g = new Geocoder(ctx, new Locale("es", "ES"));
        List<Address> list = null;
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                final List<List<Address>> got = new ArrayList<>();
                final CountDownLatch done = new CountDownLatch(1);
                Geocoder.GeocodeListener l = new Geocoder.GeocodeListener() {
                    @Override public void onGeocode(List<Address> addresses) { got.add(addresses); done.countDown(); }
                    @Override public void onError(String message) { done.countDown(); }
                };
                if (box != null) g.getFromLocationName(query, max, box[0], box[1], box[2], box[3], l);
                else g.getFromLocationName(query, max, l);
                done.await(12, TimeUnit.SECONDS);
                if (!got.isEmpty()) list = got.get(0);
            } else {
                list = box != null ? g.getFromLocationName(query, max, box[0], box[1], box[2], box[3]) : g.getFromLocationName(query, max);
            }
        } catch (Exception e) {
            return out;
        }
        if (list == null) return out;
        for (Address a : list) {
            if (!a.hasLatitude() || !a.hasLongitude()) continue;
            // Android's geocoder knows addresses, not shops: for an unknown name it returns just the town. That is not what was asked.
            if (a.getThoroughfare() == null && a.getSubThoroughfare() == null
                    && asksForMore(query, a.getFeatureName(), a.getLocality(), a.getSubAdminArea(), a.getAdminArea(), a.getCountryName())) continue;
            String line = a.getMaxAddressLineIndex() >= 0 ? a.getAddressLine(0) : null;
            String feature = a.getFeatureName();
            boolean useful = feature != null && !feature.matches("\\d+[a-zA-Z]?") && (line == null || !line.startsWith(feature + ","));
            String title = useful ? feature : (line != null ? line : query);
            out.add(new Place(title, line != null ? line : "", a.getLatitude(), a.getLongitude(), false));
        }
        return out;
    }

    private static final java.util.Set<String> SMALL_WORDS = new java.util.HashSet<>(java.util.Arrays.asList(
            "de", "del", "la", "las", "el", "los", "y", "en", "a", "al", "e", "calle", "c", "avenida", "av", "plaza", "provincia", "espana"));

    /** True when the query has real words besides the names of the place found (town, province, country): a town alone is too vague. */
    static boolean asksForMore(String query, String... placeNames) {
        java.util.Set<String> known = new java.util.HashSet<>();
        for (String n : placeNames) if (n != null) known.addAll(words(n));
        int extra = 0;
        for (String w : words(query)) {
            if (w.length() < 3 || SMALL_WORDS.contains(w) || known.contains(w) || w.matches("\\d+")) continue;
            extra++;
        }
        return extra >= 1;
    }

    private static List<String> words(String text) {
        String plain = java.text.Normalizer.normalize(text.toLowerCase(Locale.ROOT), java.text.Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        List<String> out = new ArrayList<>();
        for (String w : plain.split("[^a-z0-9]+")) if (!w.isEmpty()) out.add(w);
        return out;
    }

    static List<Place> osm(String query, int max, double[] box) {
        List<Place> out = new ArrayList<>();
        try {
            synchronized (PlaceSearch.class) { // Nominatim: at most one request per second
                long wait = lastOsm + 1100 - System.currentTimeMillis();
                if (wait > 0) Thread.sleep(wait);
                lastOsm = System.currentTimeMillis();
            }
            String url = "https://nominatim.openstreetmap.org/search?format=jsonv2&countrycodes=es&accept-language=es&limit=" + max
                    + (box == null ? "" : String.format(Locale.US, "&viewbox=%.2f,%.2f,%.2f,%.2f", box[1], box[2], box[3], box[0]))
                    + "&q=" + URLEncoder.encode(query, "UTF-8");
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(10000);
            c.setRequestProperty("User-Agent", USER_AGENT);
            if (c.getResponseCode() != 200) { c.disconnect(); return out; }
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            try (InputStream in = c.getInputStream()) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0 && body.size() < 512 * 1024) body.write(buf, 0, n);
            }
            c.disconnect();
            return parseNominatim(new String(body.toByteArray(), StandardCharsets.UTF_8));
        } catch (Exception e) {
            return out;
        }
    }

    /** The results of a Nominatim jsonv2 search (flat objects: lat, lon, name, display_name). */
    static List<Place> parseNominatim(String json) {
        List<Place> out = new ArrayList<>();
        Matcher obj = Pattern.compile("\\{[^{}]*\\}").matcher(json);
        while (obj.find()) {
            String o = obj.group();
            String lat = field(o, "lat"), lon = field(o, "lon"), name = field(o, "name"), display = field(o, "display_name");
            if (lat == null || lon == null) continue;
            try {
                String title = name != null && !name.isEmpty() ? name : (display != null ? display.split(",")[0] : "?");
                out.add(new Place(title, display != null ? display : "", Double.parseDouble(lat), Double.parseDouble(lon), true));
            } catch (NumberFormatException ignored) {
                // skip
            }
        }
        return out;
    }

    private static String field(String obj, String key) {
        Matcher m = Pattern.compile("\"" + key + "\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(obj);
        return m.find() ? unescape(m.group(1)) : null;
    }

    private static String unescape(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch != '\\' || i + 1 >= s.length()) { b.append(ch); continue; }
            char nx = s.charAt(++i);
            switch (nx) {
                case 'n': b.append('\n'); break;
                case 't': b.append('\t'); break;
                case 'u':
                    if (i + 4 < s.length()) { b.append((char) Integer.parseInt(s.substring(i + 1, i + 5), 16)); i += 4; }
                    break;
                default: b.append(nx);
            }
        }
        return b.toString();
    }
}
