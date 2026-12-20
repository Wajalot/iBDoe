package io.opennoodoe.app;

import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.location.Location;
import android.os.SystemClock;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * The maps on the screen (design approved on 20-dic): the page Ajustes › Mapas (what the phone has, updates, downloads, the
 * provinces by community), the card of Navegar when the phone has no route map where the rider is, the card of a route that
 * leaves the maps (it is calculated by itself when they arrive) and the offer of the streets of the provinces a route goes through.
 */
final class MapsUi {
    private static final Locale ES = new Locale("es", "ES");
    private static final int AMBER_DARK = 0xFF2B2312;

    private final MainActivity a;
    private final MapStore store;

    MapsUi(MainActivity a) {
        this.a = a;
        this.store = MapStore.get(a);
    }

    private int dp(float v) { return Ui.dp(a, v); }

    // ================================================================ the page Ajustes › Mapas

    private View page;
    private boolean shown;
    private TextView sumTitle, sumDates, sumCheck;
    private Switch wifiSwitch;
    private LinearLayout updatesBox, provincesBox;
    private final DlBox pageDownloads = new DlBox(null, true);
    private String updatesKey = "", provincesKey = "";
    private final Set<String> expanded = new HashSet<>();
    private boolean expandedChosen;

    View buildPage() {
        LinearLayout p = a.page();
        TextView back = Ui.text(a, "‹  Volver", 15, Ui.CYAN, true);
        back.setPadding(0, dp(8), 0, dp(8));
        back.setOnClickListener(v -> close());
        p.addView(back);
        p.addView(Ui.big(a, "Mapas", 30, Ui.TEXT));
        TextView intro = Ui.text(a, "Por provincias: el mapa de rutas, para calcular el camino, y las calles, para dibujar los mapas de la moto y del "
                + "móvil. Se descargan una vez y luego funcionan sin conexión.", 14, Ui.MUTED, false);
        intro.setPadding(0, dp(8), 0, 0);
        p.addView(intro);

        LinearLayout sum = Ui.card(a);
        sumTitle = Ui.big(a, "", 22, Ui.TEXT);
        sumTitle.setPadding(dp(14), dp(14), dp(14), dp(4));
        sum.addView(sumTitle);
        sumDates = Ui.text(a, "", 13, Ui.MUTED, false);
        sumDates.setPadding(dp(14), 0, dp(14), dp(2));
        sum.addView(sumDates);
        sumCheck = Ui.text(a, "", 12.5f, Ui.DIM, false);
        sumCheck.setPadding(dp(14), dp(2), dp(14), dp(10));
        sum.addView(sumCheck);
        sum.addView(Ui.divider(a));
        wifiSwitch = Ui.switchRow(a, "Descargar solo con Wi-Fi", store.wifiOnly(), (b, on) -> store.setWifiOnly(on));
        sum.addView(wifiSwitch);
        sum.addView(Ui.divider(a));
        Button check = Ui.button(a, "Comprobar si hay mapas nuevos", Ui.I_RELOAD, Ui.SECONDARY, v -> { store.checkAsync(true); refresh(); });
        sum.addView(check, Ui.margins(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48)), dp(14), dp(10), dp(14), dp(12)));
        p.addView(sum, Ui.margins(Ui.matchWrap(), 0, dp(14), 0, 0));

        updatesBox = vbox();
        p.addView(updatesBox);
        pageDownloads.box = vbox();
        p.addView(pageDownloads.box);
        p.addView(Ui.section(a, "Provincias"));
        provincesBox = vbox();
        p.addView(provincesBox);
        TextView foot = Ui.text(a, "El tamaño es lo que falta por bajar. Tocar una provincia puesta: actualizar o borrar. Los mapas vienen del servidor "
                + "de iBDoe (ibdoe.ibarra.eu); los de rutas, si ese falla, de brouter.de. Datos © colaboradores de OpenStreetMap (ODbL).", 12.5f, Ui.DIM, false);
        foot.setPadding(dp(4), dp(12), dp(4), 0);
        p.addView(foot);
        page = a.subPage(p);
        return page;
    }

    boolean shown() { return shown; }

    void show() {
        a.hidePages();
        shown = true;
        page.setVisibility(View.VISIBLE);
        store.checkAsync(false);
        provincesKey = "";
        updatesKey = "";
        pageDownloads.key = "";
        refresh();
    }

    void hide() {
        shown = false;
        if (page != null) page.setVisibility(View.GONE);
    }

    /** Back to the tab it was opened from (Ajustes, or Navegar from its card). */
    void close() { a.showTab(a.currentTab()); }

    /** The line of Ajustes: "Granada · 66 MB" or "Sin mapas". */
    String summary() {
        List<String> ids = store.installedIds();
        if (ids.isEmpty()) return store.busy() ? "Descargando…" : "Sin mapas: toca para elegir tu provincia";
        long b = store.bytesOnPhone();
        return store.installedNames() + (b > 0 ? " · " + MapStore.mb(b) : "") + (store.updates().isEmpty() ? "" : " · hay mapas nuevos");
    }

    /** Every second while the app is in front. */
    void refresh() {
        if (!shown) return;
        List<String> ids = store.installedIds();
        long bytes = store.bytesOnPhone();
        set(sumTitle, ids.isEmpty() ? "En el móvil: ninguna provincia"
                : "En el móvil: " + ids.size() + (ids.size() == 1 ? " provincia" : " provincias") + (bytes > 0 ? " · " + MapStore.mb(bytes) : ""));
        String[] d = store.dates();
        String dates;
        if (ids.isEmpty()) dates = "Elige abajo tu provincia.";
        else {
            dates = store.installedNames();
            String when = (d[0] != null ? "calles del " + MapStore.dateText(d[0]) : "") + (d[0] != null && d[1] != null ? " · " : "")
                    + (d[1] != null ? "rutas del " + MapStore.dateText(d[1]) : "");
            if (!when.isEmpty()) dates += "\n" + Character.toUpperCase(when.charAt(0)) + when.substring(1);
        }
        set(sumDates, dates);
        set(sumCheck, store.checkInfo());
        if (wifiSwitch.isChecked() != store.wifiOnly()) wifiSwitch.setChecked(store.wifiOnly());
        refreshUpdates();
        render(pageDownloads, store.progress());
        refreshProvinces();
    }

    private void refreshUpdates() {
        LinkedHashMap<MapCatalog.Province, Long> up = store.updates();
        StringBuilder k = new StringBuilder();
        for (Map.Entry<MapCatalog.Province, Long> e : up.entrySet()) k.append(e.getKey().id).append(':').append(e.getValue()).append(';');
        if (k.toString().equals(updatesKey)) return;
        updatesKey = k.toString();
        updatesBox.removeAllViews();
        if (up.isEmpty()) return;
        boolean routes = false, streets = false;
        String newest = "";
        for (MapCatalog.Province p : up.keySet()) {
            if (store.streetsOutdated(p)) streets = true;
            for (String r : p.routeMaps) if (store.routeMapOutdated(r)) {
                routes = true;
                MapCatalog.RouteMap m = store.routeMaps().get(r);
                if (m != null && m.date.compareTo(newest) > 0) newest = m.date;
            }
        }
        LinearLayout card = alertCard(Ui.AMBER, AMBER_DARK);
        TextView t = Ui.text(a, routes && streets ? "Hay mapas nuevos" : routes ? "Hay mapas de rutas nuevos" : "Hay calles nuevas", 16, Ui.AMBER, true);
        card.addView(t);
        TextView x = Ui.text(a, (routes && !newest.isEmpty() ? "Los del " + MapStore.dateText(newest) + ", con" : "Con") + " lo que ha cambiado en "
                + "OpenStreetMap. Los de ahora siguen valiendo: actualiza cuando quieras.", 13, Ui.TEXT, false);
        x.setPadding(0, dp(4), 0, dp(6));
        card.addView(x);
        for (Map.Entry<MapCatalog.Province, Long> e : up.entrySet()) {
            final MapCatalog.Province p = e.getKey();
            final long b = e.getValue();
            card.addView(Ui.button(a, "Actualizar " + p.name + " · " + MapStore.mb(b), Ui.I_RELOAD, Ui.SECONDARY, v -> startDownload(p.id, b)),
                    Ui.margins(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(46)), 0, dp(6), 0, 0));
        }
        updatesBox.addView(card, Ui.margins(Ui.matchWrap(), 0, dp(14), 0, 0));
    }

    private void refreshProvinces() {
        MapCatalog c = store.catalog();
        if (c == null) {
            String key = "none:" + store.isChecking() + store.checkInfo();
            if (key.equals(provincesKey)) return;
            provincesKey = key;
            provincesBox.removeAllViews();
            LinearLayout card = Ui.card(a);
            TextView t = Ui.text(a, store.isChecking() ? "Buscando la lista de provincias…"
                    : "No tengo todavía la lista de provincias: hace falta conexión a internet la primera vez.", 14, Ui.MUTED, false);
            t.setPadding(dp(14), dp(14), dp(14), dp(6));
            card.addView(t);
            if (!store.isChecking()) {
                card.addView(Ui.button(a, "Probar otra vez", Ui.I_RELOAD, Ui.SECONDARY, v -> { store.checkAsync(true); refresh(); }),
                        Ui.margins(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(46)), dp(14), dp(4), dp(14), dp(12)));
            }
            provincesBox.addView(card);
            return;
        }
        if (!expandedChosen) {
            expandedChosen = true;
            for (String id : store.installedIds()) { MapCatalog.Province p = c.byId(id); if (p != null) expanded.add(p.community); }
            MapCatalog.Province here = provinceHere();
            if (here != null) expanded.add(here.community);
        }
        String key = MapStore.generation() + "|" + store.progressKey() + "|" + expanded + "|" + System.identityHashCode(c) + "|" + store.routeMaps().size();
        if (key.equals(provincesKey)) return;
        provincesKey = key;
        provincesBox.removeAllViews();
        Map<String, List<MapCatalog.Province>> by = c.byCommunity();
        List<String> communities = new ArrayList<>(by.keySet());
        Collator col = Collator.getInstance(ES);
        Collections.sort(communities, col);
        LinearLayout card = Ui.card(a);
        boolean first = true;
        for (final String com : communities) {
            List<MapCatalog.Province> ps = new ArrayList<>(by.get(com));
            ps.sort((x, y) -> col.compare(x.name, y.name));
            int inst = 0;
            for (MapCatalog.Province p : ps) if (store.installed(p.id)) inst++;
            boolean open = expanded.contains(com);
            if (!first) card.addView(Ui.divider(a));
            first = false;
            String count = inst > 0 ? inst + " de " + ps.size() + (ps.size() == 1 ? " puesta" : " puestas") : ps.size() == 1 ? "1 provincia" : ps.size() + " provincias";
            LinearLayout head = Ui.listRow(a, null, 0, com, null, (open ? "▾ " : "▸ ") + count, inst > 0 ? Ui.GREEN : Ui.MUTED, v -> {
                if (!expanded.remove(com)) expanded.add(com);
                refreshProvinces();
            });
            card.addView(head);
            if (!open) continue;
            for (final MapCatalog.Province p : ps) {
                card.addView(Ui.divider(a));
                card.addView(provinceRow(p));
            }
        }
        provincesBox.addView(card);
    }

    private View provinceRow(final MapCatalog.Province p) {
        boolean inst = store.installed(p.id);
        boolean downloading = store.downloading(p.id);
        List<String> miss = store.missingOf(p);
        boolean upd = inst && (store.streetsOutdated(p) || anyOutdated(p));
        String note, right;
        int color;
        if (downloading) { note = "Descargando…"; right = ""; color = Ui.CYAN; }
        else if (inst && miss.isEmpty() && !upd) { note = "Calles y rutas puestas"; right = "Puesta"; color = Ui.GREEN; }
        else if (inst && miss.isEmpty()) { note = "Hay mapas nuevos"; right = "Actualizar"; color = Ui.AMBER; }
        else {
            long[] n = store.need(p);
            note = (inst ? "Calles puestas" : "Calles " + MapStore.mb(p.bytes))
                    + (miss.isEmpty() ? " · rutas ya puestas" : " + rutas " + zones(miss) + " " + MapStore.mb(store.routeMapBytes(miss)));
            right = MapStore.mb(n[0] + n[1]);
            color = Ui.CYAN;
        }
        LinearLayout r = Ui.listRow(a, null, 0, p.name, note, right, color, v -> provinceDialog(p));
        r.setPadding(dp(26), r.getPaddingTop(), r.getPaddingRight(), r.getPaddingBottom());
        return r;
    }

    private boolean anyOutdated(MapCatalog.Province p) {
        for (String r : p.routeMaps) if (store.routeMapOutdated(r)) return true;
        return false;
    }

    private void provinceDialog(final MapCatalog.Province p) {
        boolean inst = store.installed(p.id);
        StringBuilder m = new StringBuilder();
        m.append(inst ? "Calles (OpenStreetMap): puestas" + (store.streetsOutdated(p) ? ", hay unas nuevas (" + MapStore.mb(p.bytes) + ")" : "")
                : "Calles (OpenStreetMap): " + MapStore.mb(p.bytes)).append('\n');
        for (String r : p.routeMaps) {
            MapCatalog.RouteMap rm = store.routeMaps().get(r);
            m.append(MapStore.routeMapLabel(r)).append(": ");
            if (store.hasRouteMap(r)) m.append(store.routeMapOutdated(r) && rm != null ? "puesto, hay uno nuevo (" + MapStore.mb(rm.bytes) + ")" : "puesto");
            else m.append(rm != null ? MapStore.mb(rm.bytes) : "no está en el servidor");
            m.append('\n');
        }
        long[] n = store.need(p);
        final long total = n[0] + n[1];
        if (store.downloading(p.id)) m.append("\nSe está descargando.");
        else if (!inst) m.append(total > 0 ? "\nEn total, " + MapStore.mb(total) + "." : "\nYa está todo en el móvil o descargándose.");
        AlertDialog.Builder b = new AlertDialog.Builder(a).setTitle(p.name + " · " + p.community).setMessage(m.toString().trim());
        if (total > 0 && !store.downloading(p.id)) {
            b.setPositiveButton((inst ? (store.missingOf(p).isEmpty() ? "Actualizar" : "Completar") : "Descargar") + " · " + MapStore.mb(total),
                    (dl, w) -> startDownload(p.id, total));
        }
        if (store.downloading(p.id)) b.setPositiveButton("Cancelar la descarga", (dl, w) -> { store.cancel(p.id); a.refresh(); });
        if (inst) b.setNeutralButton("Borrar", (dl, w) -> confirmDelete(p));
        b.setNegativeButton("Cerrar", null).show();
    }

    private void confirmDelete(final MapCatalog.Province p) {
        NoodoeService s = a.service;
        if (s != null && s.isNavigating()) {
            Toast.makeText(a, "Termina antes la navegación para borrar mapas.", Toast.LENGTH_LONG).show();
            return;
        }
        MapCatalog c = store.catalog();
        List<MapCatalog.Province> others = new ArrayList<>();
        for (String id : store.installedIds()) if (!id.equals(p.id) && c != null && c.byId(id) != null) others.add(c.byId(id));
        Set<String> kept = MapCatalog.routeMapsOf(others);
        List<String> gone = new ArrayList<>();
        for (String r : p.routeMaps) if (!kept.contains(r) && store.hasRouteMap(r)) gone.add(r);
        String msg = "Se borran sus calles (las que no comparte con otra provincia puesta)"
                + (gone.isEmpty() ? ". Los mapas de rutas se quedan: los usan otras provincias puestas."
                : " y " + (gone.size() == 1 ? "el mapa de rutas " : "los mapas de rutas ") + zones(gone) + ", que no usa ninguna otra provincia puesta.")
                + " Para calcular rutas por allí habrá que volver a descargarlos.";
        new AlertDialog.Builder(a).setTitle("¿Borrar " + p.name + "?").setMessage(msg)
                .setPositiveButton("Borrar", (d, w) -> new Thread(() -> {
                    long freed = store.delete(p.id);
                    a.runOnUiThread(() -> {
                        Toast.makeText(a, p.name + " borrada: " + MapStore.mb(freed) + " libres.", Toast.LENGTH_LONG).show();
                        a.refresh();
                    });
                }, "maps-delete").start())
                .setNegativeButton("Cancelar", null).show();
    }

    // ================================================================ downloading

    /** Starts the downloads of a province, asking first about the mobile data if the phone is on it and the setting says Wi-Fi only. */
    void startDownload(final String id, long bytes) {
        askNetwork(bytes, metered -> report(store.download(id, metered)));
    }

    private void report(String error) {
        if (error != null) new AlertDialog.Builder(a).setTitle("No se puede descargar").setMessage(error).setPositiveButton("Vale", null).show();
        provincesKey = "";
        a.refresh();
    }

    /** `go(true)`: also with mobile data; `go(false)`: only with Wi-Fi (it waits for it). */
    private void askNetwork(long bytes, Consumer<Boolean> go) {
        if (!store.wifiOnly()) { go.accept(true); return; }
        if (!store.onMeteredNetwork()) { go.accept(false); return; }
        new AlertDialog.Builder(a).setTitle("Estás con datos móviles")
                .setMessage("Son " + MapStore.mb(bytes) + ". ¿Los bajo ahora con los datos o espero al Wi-Fi? Esperando, la descarga empieza sola "
                        + "cuando el móvil se conecte a un Wi-Fi.")
                .setPositiveButton("Esperar al Wi-Fi", (d, w) -> go.accept(false))
                .setNeutralButton("Ahora, con datos", (d, w) -> go.accept(true))
                .setNegativeButton("Cancelar", null).show();
    }

    /** A box of downloads: all of them (the page) or only some groups (a card). Built again only when their shape changes. */
    private static final class DlBox {
        LinearLayout box;
        Set<String> groups; // null: all
        final boolean full;  // the page: title, cancel and the note
        String key = "";
        final Map<String, GroupViews> views = new HashMap<>();

        DlBox(Set<String> groups, boolean full) { this.groups = groups; this.full = full; }
    }

    private static final class GroupViews {
        TextView amount;
        ProgressBar bar;
        final List<TextView> files = new ArrayList<>();
    }

    /** Shows the downloads of the box; returns how many groups it shows. */
    private int render(DlBox b, List<MapStore.GroupProgress> all) {
        List<MapStore.GroupProgress> gs = new ArrayList<>();
        for (MapStore.GroupProgress g : all) if (b.groups == null || b.groups.contains(g.group)) gs.add(g);
        StringBuilder k = new StringBuilder();
        for (MapStore.GroupProgress g : gs) {
            k.append(g.group).append(g.failed).append(g.waitingWifi).append(g.waitingNet).append(':');
            for (MapStore.FileProgress f : g.files) k.append(f.label).append(f.finished).append(f.failed).append(',');
            k.append(';');
        }
        if (!k.toString().equals(b.key)) {
            b.key = k.toString();
            b.box.removeAllViews();
            b.views.clear();
            if (!gs.isEmpty()) build(b, gs);
        }
        for (MapStore.GroupProgress g : gs) {
            GroupViews v = b.views.get(g.group);
            if (v == null) continue;
            set(v.amount, MapStore.mb(g.done) + " de " + MapStore.mb(g.total));
            v.bar.setProgress(g.total > 0 ? (int) Math.min(1000, g.done * 1000 / g.total) : 0);
            for (int i = 0; i < g.files.size() && i < v.files.size(); i++) set(v.files.get(i), fileLine(g.files.get(i)));
        }
        return gs.size();
    }

    private void build(DlBox b, List<MapStore.GroupProgress> gs) {
        LinearLayout card = b.full ? Ui.card(a) : b.box;
        if (b.full) {
            TextView t = Ui.section(a, "Descargando");
            t.setPadding(dp(14), dp(12), 0, 0);
            card.addView(t);
        }
        for (final MapStore.GroupProgress g : gs) {
            LinearLayout one = new LinearLayout(a);
            one.setOrientation(LinearLayout.VERTICAL);
            one.setPadding(b.full ? dp(14) : 0, dp(8), b.full ? dp(14) : 0, dp(10));
            LinearLayout top = Ui.row(a);
            top.addView(Ui.text(a, g.title, 16, Ui.TEXT, true), Ui.weight(1));
            GroupViews v = new GroupViews();
            v.amount = Ui.text(a, "", 13, Ui.MUTED, true);
            top.addView(v.amount);
            one.addView(top);
            v.bar = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
            v.bar.setMax(1000);
            v.bar.setProgressTintList(ColorStateList.valueOf(g.failed ? Ui.RED : g.waitingWifi || g.waitingNet ? Ui.AMBER : Ui.CYAN));
            v.bar.setProgressBackgroundTintList(ColorStateList.valueOf(Ui.LINE));
            one.addView(v.bar, Ui.margins(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(8)), 0, dp(6), 0, dp(4)));
            for (MapStore.FileProgress f : g.files) {
                TextView line = Ui.text(a, fileLine(f), 13, f.finished ? Ui.GREEN : f.failed ? Ui.RED : Ui.MUTED, false);
                v.files.add(line);
                one.addView(line);
            }
            if (g.failed) {
                TextView why = Ui.text(a, "No se pudo bajar: " + g.error + ".", 13, Ui.RED, true);
                why.setPadding(0, dp(4), 0, 0);
                one.addView(why);
                LinearLayout btns = Ui.row(a);
                btns.addView(Ui.button(a, "Reintentar", Ui.I_RELOAD, Ui.SECONDARY, x -> retry(g)), Ui.margins(new LinearLayout.LayoutParams(0, dp(44), 1), 0, dp(6), dp(4), 0));
                btns.addView(Ui.button(a, "Quitar", Ui.I_CLOSE, Ui.SECONDARY, x -> { store.forgetFailed(g.group); a.refresh(); }),
                        Ui.margins(new LinearLayout.LayoutParams(0, dp(44), 1), dp(4), dp(6), 0, 0));
                one.addView(btns);
            } else {
                if (g.waitingWifi || g.waitingNet) {
                    TextView w = Ui.text(a, g.waitingWifi ? "Esperando al Wi-Fi: empezará sola al conectar el móvil a un Wi-Fi." : "Esperando a tener conexión…", 13, Ui.AMBER, true);
                    w.setPadding(0, dp(4), 0, 0);
                    one.addView(w);
                }
                TextView cancel = Ui.text(a, "Cancelar", 14, Ui.CYAN, true);
                cancel.setPadding(0, dp(8), dp(12), dp(2));
                cancel.setOnClickListener(x -> { store.cancel(g.group); a.refresh(); });
                one.addView(cancel);
            }
            card.addView(one);
            b.views.put(g.group, v);
        }
        if (b.full) {
            TextView note = Ui.text(a, "Sigue aunque cierres la app: la barra está también en las notificaciones. Si se corta, sigue por donde iba. "
                    + "Antes de ponerlo, la app comprueba que el fichero ha llegado entero.", 12.5f, Ui.DIM, false);
            note.setPadding(dp(14), 0, dp(14), dp(12));
            card.addView(note);
            b.box.addView(card, Ui.margins(Ui.matchWrap(), 0, dp(14), 0, 0));
        }
    }

    private static String fileLine(MapStore.FileProgress f) {
        if (f.finished) return "✓ " + f.label + " · " + MapStore.mb(f.total);
        if (f.failed) return "✗ " + f.label;
        return f.label + " · " + MapStore.mb(f.done) + " de " + MapStore.mb(f.total);
    }

    private void retry(MapStore.GroupProgress g) {
        if (MapStore.ROUTE_GROUP.equals(g.group)) {
            List<String> names = new ArrayList<>();
            for (MapStore.FileProgress f : g.files) if (!f.finished && f.name != null) names.add(f.name);
            report(store.downloadRouteMaps(names, !store.wifiOnly() || store.onMeteredNetwork()));
        } else {
            report(store.download(g.group, !store.wifiOnly() || store.onMeteredNetwork()));
        }
    }

    // ================================================================ Navegar: the map of the zone

    private LinearLayout zoneCard;
    private final DlBox zoneDownloads = new DlBox(new HashSet<>(), false);
    private String zoneKey = "";
    private long zoneAt;
    private Location here;
    private long hereAt;

    View buildZoneCard() {
        zoneCard = Ui.card(a);
        zoneCard.setPadding(dp(16), dp(14), dp(16), dp(14));
        zoneCard.setVisibility(View.GONE);
        LinearLayout wrap = new LinearLayout(a);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.addView(zoneCard, Ui.margins(Ui.matchWrap(), 0, dp(12), 0, 0));
        return wrap;
    }

    private long askedAt;

    private MapCatalog.Province provinceHere() {
        long now = SystemClock.elapsedRealtime();
        if (here == null || now - hereAt > 30_000) {
            Location l = PlaceSearch.lastKnown(a);
            if (l != null || here == null) { here = l; hereAt = now; }
            if (here == null && now - askedAt > 60_000) { askedAt = now; askPositionOnce(); }
        }
        MapCatalog c = store.catalog();
        return here == null || c == null ? null : c.provinceAt(here.getLatitude(), here.getLongitude());
    }

    /**
     * The phone has no position at all (just switched on, or no app asked for one yet): one request, the network's if it can (fast,
     * enough for the province), else the GPS's. Without the permission nothing happens and the card asks to choose.
     */
    private void askPositionOnce() {
        try {
            android.location.LocationManager lm = (android.location.LocationManager) a.getSystemService(android.content.Context.LOCATION_SERVICE);
            if (lm == null) return;
            String prov = lm.isProviderEnabled(android.location.LocationManager.NETWORK_PROVIDER) ? android.location.LocationManager.NETWORK_PROVIDER
                    : android.location.LocationManager.GPS_PROVIDER;
            if (!lm.isProviderEnabled(prov)) return;
            Consumer<Location> got = l -> {
                if (l == null) return;
                here = l;
                hereAt = SystemClock.elapsedRealtime();
                zoneAt = 0;
            };
            if (android.os.Build.VERSION.SDK_INT >= 30) lm.getCurrentLocation(prov, null, a.getMainExecutor(), got::accept);
            else lm.requestSingleUpdate(prov, got::accept, android.os.Looper.getMainLooper());
        } catch (RuntimeException ignored) { // SecurityException without the permission
        }
    }

    /** The card of Navegar (every second while the page is in front; it looks at the maps every 3 s). */
    void refreshZone(boolean visible) {
        if (zoneCard == null) return;
        if (!visible) { zoneCard.setVisibility(View.GONE); return; }
        long now = SystemClock.elapsedRealtime();
        if (now - zoneAt < 3000 && zoneCard.getVisibility() == View.GONE) return;
        zoneAt = now;
        MapCatalog c = store.catalog();
        if (c == null) store.checkAsync(false);
        MapCatalog.Province p = provinceHere();
        boolean noneAtAll = !store.hasAnyRouteMap();
        boolean missingHere = here != null && !store.missingRouteMaps(here.getLatitude(), here.getLatitude(), here.getLongitude(), here.getLongitude()).isEmpty();
        String state;
        if (p != null && missingHere) state = "prov";
        else if (noneAtAll && c == null) state = "nolist";
        else if (noneAtAll && (here == null || p == null)) state = "choose";
        else state = "";
        boolean dl = p != null && store.downloading(p.id);
        long[] need = p != null ? store.need(p) : new long[2];
        String key = state + "|" + (p != null ? p.id : "") + "|" + dl + "|" + need[0] + "|" + need[1] + "|" + store.isChecking();
        if (state.isEmpty()) { zoneCard.setVisibility(View.GONE); zoneKey = key; return; }
        zoneCard.setVisibility(View.VISIBLE);
        if (!key.equals(zoneKey)) {
            zoneKey = key;
            zoneCard.removeAllViews();
            zoneDownloads.key = "";
            zoneDownloads.groups.clear();
            zoneCard.setBackground(Ui.round(Ui.CYAN_DARK, Ui.CYAN, dp(1), dp(14)));
            if ("nolist".equals(state)) {
                zoneCard.addView(Ui.text(a, "Te faltan los mapas", 17, Ui.TEXT, true));
                zoneCard.addView(pad(Ui.text(a, store.isChecking() ? "Buscando la lista de mapas…" : "Para calcular rutas, la app necesita el mapa de tu zona. "
                        + "La primera vez hace falta internet para ver la lista.", 13.5f, Ui.MUTED, false)));
                zoneCard.addView(Ui.button(a, "Ver los mapas", Ui.I_MAP, Ui.PRIMARY, v -> show()), fullWidth(48));
            } else if ("choose".equals(state)) {
                zoneCard.addView(Ui.text(a, "Te falta el mapa de tu zona", 17, Ui.TEXT, true));
                zoneCard.addView(pad(Ui.text(a, here == null ? "No sé dónde estás (el móvil no tiene tu ubicación). Elige tu provincia y la descargo."
                        : "Estás fuera de los mapas de iBDoe (de momento, solo España). Elige una provincia.", 13.5f, Ui.MUTED, false)));
                zoneCard.addView(Ui.button(a, "Elegir provincia", Ui.I_MAP, Ui.PRIMARY, v -> show()), fullWidth(48));
            } else {
                zoneCard.addView(Ui.text(a, "Te falta el mapa de tu zona", 17, Ui.TEXT, true));
                zoneCard.addView(pad(Ui.text(a, "Estás en la provincia de " + p.name + ". Para calcular rutas y ver las calles, la app necesita su mapa.", 13.5f, Ui.TEXT, false)));
                if (dl) {
                    zoneDownloads.groups.add(p.id);
                    zoneDownloads.box = new LinearLayout(a);
                    zoneDownloads.box.setOrientation(LinearLayout.VERTICAL);
                    zoneCard.addView(zoneDownloads.box);
                } else {
                    List<String> miss = store.missingOf(p);
                    for (String r : miss) zoneCard.addView(sizeLine("Mapa de rutas (BRouter)", store.routeMapBytes(Collections.singletonList(r))));
                    if (need[0] > 0) zoneCard.addView(sizeLine("Calles (OpenStreetMap)", need[0]));
                    final long total = need[0] + need[1];
                    final String id = p.id;
                    zoneCard.addView(Ui.button(a, "DESCARGAR " + p.name.toUpperCase(ES) + " · " + MapStore.mb(total), Ui.I_MAP, Ui.PRIMARY, v -> startDownload(id, total)),
                            fullWidth(52));
                    TextView other = Ui.text(a, "Elegir otra provincia", 14, Ui.CYAN, true);
                    other.setPadding(0, dp(10), 0, dp(4));
                    other.setOnClickListener(v -> show());
                    zoneCard.addView(other);
                    zoneCard.addView(Ui.text(a, "Mejor con Wi-Fi. Si estás con datos, te pregunto si espero al Wi-Fi.", 12.5f, Ui.DIM, false));
                }
            }
        }
        if (zoneDownloads.box != null && !zoneDownloads.groups.isEmpty()) render(zoneDownloads, store.progress());
    }

    // ================================================================ a route: maps missing, streets on the way

    private LinearLayout routeCard;
    private final DlBox routeDownloads = new DlBox(new HashSet<>(), false);
    private String routeKey = "";
    private final Set<String> dismissed = new HashSet<>();

    View buildRouteCard() {
        routeCard = Ui.card(a);
        routeCard.setPadding(dp(16), dp(14), dp(16), dp(14));
        routeCard.setVisibility(View.GONE);
        LinearLayout wrap = new LinearLayout(a);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.addView(routeCard, Ui.margins(Ui.matchWrap(), 0, dp(4), 0, dp(10)));
        return wrap;
    }

    void refreshRoute(NoodoeService.NavSnap n) {
        if (routeCard == null) return;
        boolean missing = n.phase == NoodoeService.NavPhase.ERROR && n.missingMaps != null && !n.missingMaps.isEmpty();
        List<String> along = new ArrayList<>();
        if (n.phase == NoodoeService.NavPhase.READY && n.streetsAlong != null) for (MapCatalog.Province p : n.streetsAlong) along.add(p.id);
        String what = missing ? "M" + n.missingMaps : !along.isEmpty() ? "S" + along : "";
        if (what.isEmpty() || dismissed.contains(what)) { routeCard.setVisibility(View.GONE); return; }
        if (missing && store.routeMaps().isEmpty()) store.checkAsync(false);
        boolean dl = false;
        if (missing) for (String r : n.missingMaps) dl |= store.queued("R:" + r);
        else for (String id : along) dl |= store.downloading(id);
        String key = what + "|" + dl + "|" + store.routeMaps().size();
        routeCard.setVisibility(View.VISIBLE);
        if (!key.equals(routeKey)) {
            routeKey = key;
            routeCard.removeAllViews();
            routeDownloads.key = "";
            routeDownloads.groups.clear();
            routeDownloads.box = null;
            if (missing) buildMissing(n.missingMaps, dl, what);
            else buildAlong(n.streetsAlong, dl, what);
        }
        if (routeDownloads.box != null) render(routeDownloads, store.progress());
    }

    private void buildMissing(final List<String> miss, boolean dl, final String what) {
        routeCard.setBackground(Ui.round(Ui.CYAN_DARK, Ui.CYAN, dp(1), dp(14)));
        routeCard.addView(Ui.text(a, "Esta ruta sale de tus mapas", 17, Ui.TEXT, true));
        StringBuilder t = new StringBuilder(miss.size() == 1 ? "Me falta el " : "Me faltan los ");
        for (int i = 0; i < miss.size(); i++) {
            String r = miss.get(i);
            if (i > 0) t.append(i == miss.size() - 1 ? " y el " : ", el ");
            t.append("mapa de rutas ").append(MapStore.zone(r));
            String h = MapStore.zoneHint(r);
            if (!h.isEmpty()) t.append(" (").append(h).append(")");
        }
        t.append(".");
        routeCard.addView(pad(Ui.text(a, t.toString(), 13.5f, Ui.TEXT, false)));
        if (dl) {
            routeDownloads.groups.add(MapStore.ROUTE_GROUP);
            for (String r : miss) for (MapStore.GroupProgress g : store.progress()) for (MapStore.FileProgress f : g.files) if (r.equals(f.name)) routeDownloads.groups.add(g.group);
            routeDownloads.box = new LinearLayout(a);
            routeDownloads.box.setOrientation(LinearLayout.VERTICAL);
            routeCard.addView(routeDownloads.box);
            routeCard.addView(Ui.text(a, "Cuando llegue, calculo la ruta yo solo.", 12.5f, Ui.DIM, false));
            return;
        }
        long total = 0;
        boolean known = true;
        for (String r : miss) {
            long b = store.routeMapBytes(Collections.singletonList(r));
            if (b == 0) known = false;
            total += b;
            routeCard.addView(sizeLine(MapStore.routeMapLabel(r), b));
        }
        TextView note = Ui.text(a, "Con la ruta hecha te ofrezco las calles de las provincias del camino que no tengas. Sin ellas, el minimapa de la moto "
                + "enseña solo la ruta en esos tramos.", 12.5f, Ui.MUTED, false);
        note.setPadding(0, dp(8), 0, 0);
        routeCard.addView(note);
        if (!known) {
            routeCard.addView(pad(Ui.text(a, store.isChecking() ? "Buscando la lista de mapas…" : "No tengo la lista de mapas: hace falta conexión.", 13, Ui.AMBER, true)));
            return;
        }
        final long bytes = total;
        routeCard.addView(Ui.button(a, "DESCARGAR Y CALCULAR · " + MapStore.mb(total), null, Ui.PRIMARY,
                v -> askNetwork(bytes, metered -> report(store.downloadRouteMaps(miss, metered)))), fullWidth(52));
        routeCard.addView(Ui.button(a, "Ahora no", null, Ui.SECONDARY, v -> { dismissed.add(what); routeCard.setVisibility(View.GONE); }), fullWidth(46));
    }

    private void buildAlong(final List<MapCatalog.Province> ps, boolean dl, final String what) {
        routeCard.setBackground(Ui.round(Ui.SURFACE, Ui.LINE, dp(1), dp(14)));
        routeCard.addView(Ui.text(a, "Calles del camino", 16, Ui.TEXT, true));
        List<String> names = new ArrayList<>();
        final List<String> ids = new ArrayList<>();
        long total = 0;
        for (MapCatalog.Province p : ps) { names.add(p.name); ids.add(p.id); total += p.bytes; }
        String list = names.size() == 1 ? names.get(0) : String.join(", ", names.subList(0, names.size() - 1)) + " y " + names.get(names.size() - 1);
        routeCard.addView(pad(Ui.text(a, "La ruta pasa por " + list + ", y no tienes " + (names.size() == 1 ? "sus calles" : "sus calles")
                + ": sin ellas, el minimapa de la moto enseña solo la ruta en esos tramos.", 13.5f, Ui.MUTED, false)));
        if (dl) {
            routeDownloads.groups.addAll(ids);
            routeDownloads.box = new LinearLayout(a);
            routeDownloads.box.setOrientation(LinearLayout.VERTICAL);
            routeCard.addView(routeDownloads.box);
            return;
        }
        final long bytes = total;
        LinearLayout btns = Ui.row(a);
        btns.addView(Ui.button(a, "Descargar · " + MapStore.mb(total), Ui.I_MAP, Ui.PRIMARY,
                v -> askNetwork(bytes, metered -> report(store.downloadStreets(ids, metered)))), Ui.margins(new LinearLayout.LayoutParams(0, dp(46), 2), 0, dp(8), dp(4), 0));
        btns.addView(Ui.button(a, "Ahora no", null, Ui.SECONDARY, v -> { dismissed.add(what); routeCard.setVisibility(View.GONE); }),
                Ui.margins(new LinearLayout.LayoutParams(0, dp(46), 1), dp(4), dp(8), 0, 0));
        routeCard.addView(btns);
    }

    // ================================================================ small things

    private static String zones(List<String> names) {
        List<String> z = new ArrayList<>();
        for (String n : names) z.add(MapStore.zone(n));
        if (z.size() <= 1) return z.isEmpty() ? "" : z.get(0);
        return String.join(", ", z.subList(0, z.size() - 1)) + " y " + z.get(z.size() - 1);
    }

    private LinearLayout vbox() {
        LinearLayout l = new LinearLayout(a);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private LinearLayout alertCard(int line, int fill) {
        LinearLayout c = new LinearLayout(a);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(Ui.round(fill, line, dp(1), dp(14)));
        c.setPadding(dp(14), dp(12), dp(14), dp(12));
        return c;
    }

    private View sizeLine(String label, long bytes) {
        LinearLayout r = Ui.row(a);
        r.setPadding(0, dp(3), 0, dp(3));
        r.addView(Ui.text(a, label, 14, Ui.TEXT, false), Ui.weight(1));
        r.addView(Ui.text(a, bytes > 0 ? MapStore.mb(bytes) : "—", 14, Ui.MUTED, true));
        return r;
    }

    private TextView pad(TextView t) {
        t.setPadding(0, dp(6), 0, dp(8));
        return t;
    }

    private LinearLayout.LayoutParams fullWidth(int heightDp) {
        return Ui.margins(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(heightDp)), 0, dp(8), 0, 0);
    }

    private static void set(TextView t, String s) {
        if (!s.contentEquals(t.getText())) t.setText(s);
    }
}
