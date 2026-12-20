package io.opennoodoe.app;

import java.net.URLDecoder;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads a destination from whatever the rider pastes or shares: "lat,lon" (dot or comma decimals), a geo: URI, a Google Maps link with
 * coordinates, or a short link (maps.app.goo.gl, goo.gl/maps), which needs {@link #resolveShortLink} (one web request).
 */
final class Destination {
    private Destination() {}

    private static final String NUM = "(-?\\d{1,3}(?:\\.\\d+)?)";
    private static final Pattern[] PATTERNS = {
            Pattern.compile("!3d" + NUM + "!4d" + NUM),                                  // Google place data
            Pattern.compile("[?&](?:q|query|destination|daddr|ll|center)=" + NUM + "(?:,|%2C)\\s*" + NUM), // q=lat,lon
            Pattern.compile("geo:" + NUM + "," + NUM),                                   // geo:lat,lon (0,0 with ?q= is handled below)
            Pattern.compile("@" + NUM + "," + NUM),                                      // .../@lat,lon,17z
            Pattern.compile("^\\s*" + NUM + "\\s*[,; ]\\s*" + NUM + "\\s*$"),            // plain, dot decimals
    };
    /** Comma decimals: "37,1761 -3,5881", "37,1761; -3,5881" or "37,1761, -3,5881". */
    private static final Pattern COMMA_DECIMALS = Pattern.compile("^\\s*(-?\\d{1,3}),(\\d+)\\s*(?:[;\\s]|,\\s*)\\s*(-?\\d{1,3}),(\\d+)\\s*$");
    private static final Pattern URL = Pattern.compile("https?://[^\\s<>\"']+");
    private static final Pattern SHORT = Pattern.compile("https?://(?:maps\\.app\\.goo\\.gl|goo\\.gl/maps|g\\.co/kgs|share\\.google)[^\\s<>\"']*", Pattern.CASE_INSENSITIVE);

    /** {lat, lon} or null. */
    static double[] parse(String text) {
        if (text == null) return null;
        String t = text.trim();
        Matcher cd = COMMA_DECIMALS.matcher(t);
        if (cd.find()) {
            double lat = Double.parseDouble(cd.group(1) + "." + cd.group(2)), lon = Double.parseDouble(cd.group(3) + "." + cd.group(4));
            if (Math.abs(lat) <= 90 && Math.abs(lon) <= 180 && !(lat == 0 && lon == 0)) return new double[]{lat, lon};
        }
        String decoded = t;
        try { decoded = URLDecoder.decode(t.replace("+", "%2B"), "UTF-8"); } catch (Exception ignored) { /* keep raw */ }
        for (String candidate : new String[]{t, decoded}) {
            for (Pattern p : PATTERNS) {
                Matcher m = p.matcher(candidate);
                if (!m.find()) continue;
                double lat = Double.parseDouble(m.group(1)), lon = Double.parseDouble(m.group(2));
                if (lat == 0 && lon == 0) continue; // geo:0,0?q=... carries the real point in q
                if (Math.abs(lat) <= 90 && Math.abs(lon) <= 180) return new double[]{lat, lon};
            }
        }
        return null;
    }

    /** The first short Google Maps link inside a text (a WhatsApp message, for instance), or null. */
    static String shortLinkIn(String text) {
        if (text == null) return null;
        Matcher m = SHORT.matcher(text);
        return m.find() ? m.group() : null;
    }

    /** The first http(s) link inside a text, or null. */
    static String linkIn(String text) {
        if (text == null) return null;
        Matcher m = URL.matcher(text);
        return m.find() ? m.group() : null;
    }

    /** Coordinates from a text that may carry a message plus a link: tries the whole text, then the link in it. */
    static double[] parseLoose(String text) {
        double[] d = parse(text);
        if (d != null) return d;
        String link = linkIn(text);
        return link == null ? null : parse(link);
    }

    /** What a map link leads to: coordinates when the link carries them, else the name/address of the place (for a search). */
    static final class Resolved {
        double[] coords;
        String placeText;
        /** True when the link could not be followed to its end (no network, a timeout, an error of Google): worth trying again. */
        boolean networkFailed;
        /** For the log, never the link itself: how many hops and where it stopped ("hop 2: HTTP 200", "hop 1: SocketTimeoutException"). */
        String trace = "";
    }

    /** One request of a redirect chain: the HTTP code and the Location header (null when there is none). */
    static final class Hop {
        final int code;
        final String location;
        Hop(int code, String location) { this.code = code; this.location = location; }
    }

    /** How a hop is fetched: the network in the app, a fake in the tests. */
    interface Fetcher { Hop fetch(String url) throws java.io.IOException; }

    static final Fetcher NETWORK = url -> {
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        try {
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36");
            c.setRequestProperty("Accept-Language", "es-ES,es;q=0.9");
            return new Hop(c.getResponseCode(), c.getHeaderField("Location"));
        } finally {
            c.disconnect();
        }
    };

    /** Attempts of the whole chain when the network fails (a short link in the street, with a weak signal: 17-dic). */
    static final int ATTEMPTS = 3;

    /**
     * Follows the redirects of a Google Maps link (at most 8 hops, 8 s each) without downloading the pages. Coordinates in any of the
     * URLs win. A business ("place") link carries no coordinates, only "name, address": that text comes back for a search. Stops at the
     * cookie-consent page of Google (it would only loop) after reading the link it would continue to. If the network fails on the way,
     * the chain starts again, up to {@link #ATTEMPTS} times. Needs the network: call it off the main thread. Sends only the link itself.
     */
    static Resolved resolveLink(String link) {
        return resolveLink(link, NETWORK, 1500);
    }

    static Resolved resolveLink(String link, Fetcher fetcher, long pauseMs) {
        Resolved out = null;
        StringBuilder trace = new StringBuilder();
        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            out = followOnce(link, fetcher);
            trace.append(trace.length() == 0 ? "" : "; ").append(out.trace);
            if (out.coords != null || out.placeText != null || !out.networkFailed) break;
            if (attempt < ATTEMPTS && pauseMs > 0) {
                try { Thread.sleep(pauseMs * attempt); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
            }
        }
        out.trace = trace.toString();
        return out;
    }

    private static Resolved followOnce(String link, Fetcher fetcher) {
        Resolved out = new Resolved();
        String url = link;
        for (int hop = 1; hop <= 8 && url != null; hop++) {
            double[] d = parse(url);
            if (d != null) { out.coords = d; out.trace = "hop " + hop + ": coordinates"; return out; }
            String place = placeTextOf(url);
            if (place != null) out.placeText = place;
            if (url.contains("consent.google.")) { out.trace = "hop " + hop + ": consent page"; return out; }
            Hop h;
            try {
                h = fetcher.fetch(url);
            } catch (java.io.IOException | RuntimeException e) {
                out.networkFailed = true;
                out.trace = "hop " + hop + ": " + e.getClass().getSimpleName();
                return out;
            }
            if (h.code >= 300 && h.code < 400 && h.location != null) {
                String next;
                try {
                    next = new java.net.URL(new java.net.URL(url), h.location).toString();
                } catch (java.net.MalformedURLException e) {
                    out.trace = "hop " + hop + ": bad redirect";
                    return out;
                }
                if (next.contains("consent.google.")) {
                    Matcher m = Pattern.compile("[?&]continue=([^&]+)").matcher(next);
                    if (m.find()) {
                        try {
                            String cont = URLDecoder.decode(m.group(1), "UTF-8");
                            double[] cd = parse(cont);
                            if (cd != null) { out.coords = cd; out.trace = "hop " + hop + ": coordinates behind the consent page"; return out; }
                            String cp = placeTextOf(cont);
                            if (cp != null) out.placeText = cp;
                        } catch (java.io.UnsupportedEncodingException | IllegalArgumentException ignored) { /* nothing more to read */ }
                    }
                    out.trace = "hop " + hop + ": consent page" + (out.placeText != null ? ", address read" : "");
                    return out;
                }
                url = next;
            } else {
                // A page instead of a redirect: Google answers 5xx/429 when it is busy or wary (worth another try), 200/404 when the link
                // simply leads nowhere useful.
                out.networkFailed = h.code >= 500 || h.code == 429;
                out.trace = "hop " + hop + ": HTTP " + h.code;
                return out;
            }
        }
        if (out.trace.isEmpty()) out.trace = "too many redirects";
        return out;
    }

    /** Only the coordinates of a link (null when it has none). */
    static double[] resolveShortLink(String link) {
        return resolveLink(link).coords;
    }

    /** "Name, street, postcode town" from /maps/place/<text>/ or /maps/search/<text>/ or a non-numeric q=; null when there is none. */
    static String placeTextOf(String url) {
        if (url == null) return null;
        String raw = null;
        Matcher m = Pattern.compile("/maps/(?:place|search)/([^/?#]+)").matcher(url);
        if (m.find()) raw = m.group(1);
        else {
            Matcher q = Pattern.compile("[?&](?:q|query|destination|daddr)=([^&#]+)").matcher(url);
            if (q.find()) raw = q.group(1);
        }
        if (raw == null) return null;
        try {
            String t = URLDecoder.decode(raw.replace("+", " "), "UTF-8").trim();
            if (t.isEmpty() || parse(t) != null || t.startsWith("data=")) return null;
            return t;
        } catch (Exception e) {
            return null;
        }
    }

    private static final String[][] ABBREVIATIONS = {
            {"(?i)\\bC/\\s*", "Calle "}, {"(?i)\\bC\\.\\s*", "Calle "}, {"(?i)\\bAvda?\\.\\s*", "Avenida "}, {"(?i)\\bCtra\\.\\s*", "Carretera "},
            {"(?i)\\bP(?:za|l)\\.\\s*", "Plaza "}, {"(?i)\\bCmno\\.\\s*|(?i)\\bCam\\.\\s*", "Camino "}, {"(?i)\\bPje\\.\\s*", "Pasaje "},
            {"(?i)\\bUrb\\.\\s*", "Urbanización "}, {"(?i)\\bPol\\.\\s*", "Polígono "}, {"(?i)\\bPº\\s*", "Paseo "},
    };
    /** Parts of an address that a map search does not know: plot, unit, floor... */
    private static final Pattern NOISE = Pattern.compile("(?i)^(parcela|nave|local|bajo|piso|planta|puerta|portal|bloque|esc\\.?|escalera|apdo\\.?|km\\.?|edificio)\\b.*");
    private static final Pattern AREA = Pattern.compile("(?i)^(polígono|poligono|p\\.\\s*i\\.|parque empresarial|parque tecnológico|centro comercial|urbanización)\\b.*");
    private static final Pattern STREET = Pattern.compile("(?i)^(calle|avenida|carretera|plaza|camino|paseo|pasaje|ronda|travesía|glorieta|callejón|cuesta|carrera)\\b.*");

    /**
     * Searches to try for the text of a place link, from the most precise to the least: the whole text; the address without the name;
     * street + postcode/town without plot or estate; postcode/town. Abbreviations ("C.", "Avda.") are written out.
     */
    static java.util.List<String> addressQueries(String placeText) {
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        if (placeText == null) return new java.util.ArrayList<>(out);
        String t = placeText.trim();
        for (String[] ab : ABBREVIATIONS) t = t.replaceAll(ab[0], ab[1]);
        String[] parts = t.split("\\s*,\\s*");
        out.add(String.join(", ", parts));
        if (parts.length > 2) out.add(String.join(", ", java.util.Arrays.copyOfRange(parts, 1, parts.length)));
        java.util.List<String> clean = new java.util.ArrayList<>();
        String street = null;
        for (int i = 0; i < parts.length; i++) {
            String p = parts[i];
            if (NOISE.matcher(p).matches() || AREA.matcher(p).matches()) continue;
            if (i == 0 && parts.length > 2 && !STREET.matcher(p).matches()) continue; // the business name
            if (street == null && STREET.matcher(p).matches()) street = p;
            clean.add(p);
        }
        if (!clean.isEmpty()) out.add(String.join(", ", clean));
        if (street != null && clean.size() > 1) {
            java.util.List<String> st = new java.util.ArrayList<>();
            String last = clean.get(clean.size() - 1);
            for (String p : clean) if (p.equals(street) || p.matches(".*\\d{5}.*") || p.equals(last)) st.add(p);
            out.add(String.join(", ", st));
        }
        // the town: the part with the postcode, else the last but one
        for (String p : parts) if (p.matches(".*\\b\\d{5}\\b.*")) { out.add(p.replaceAll("\\b\\d{5}\\b", "").trim() + ", " + parts[parts.length - 1]); break; }
        out.removeIf(String::isEmpty);
        return new java.util.ArrayList<>(out);
    }
}
