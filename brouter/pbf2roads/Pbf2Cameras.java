import org.openstreetmap.osmosis.osmbinary.BinaryParser;
import org.openstreetmap.osmosis.osmbinary.Osmformat;
import org.openstreetmap.osmosis.osmbinary.file.BlockInputStream;
import java.io.*;
import java.util.*;

/** Lists OSM nodes with highway=speed_camera (lat;lon;maxspeed;direction). */
public class Pbf2Cameras {
    static class P extends BinaryParser {
        protected void parse(Osmformat.HeaderBlock h) {}
        protected void parseRelations(List<Osmformat.Relation> r) {}
        protected void parseWays(List<Osmformat.Way> w) {}
        void emit(double la, double lo, Map<String,String> t) {
            if (!"speed_camera".equals(t.get("highway"))) return;
            System.out.println(la + ";" + lo + ";" + t.getOrDefault("maxspeed", "") + ";" + t.getOrDefault("direction", "") + ";" + t.getOrDefault("name", ""));
        }
        protected void parseDense(Osmformat.DenseNodes d) {
            long id = 0, la = 0, lo = 0; int kv = 0;
            for (int i = 0; i < d.getIdCount(); i++) {
                id += d.getId(i); la += d.getLat(i); lo += d.getLon(i);
                Map<String,String> t = new HashMap<>();
                if (d.getKeysValsCount() > 0) {
                    while (d.getKeysVals(kv) != 0) { t.put(getStringById(d.getKeysVals(kv)), getStringById(d.getKeysVals(kv + 1))); kv += 2; }
                    kv++;
                }
                emit(parseLat(la), parseLon(lo), t);
            }
        }
        protected void parseNodes(List<Osmformat.Node> list) {
            for (Osmformat.Node n : list) {
                Map<String,String> t = new HashMap<>();
                for (int i = 0; i < n.getKeysCount(); i++) t.put(getStringById(n.getKeys(i)), getStringById(n.getVals(i)));
                emit(parseLat(n.getLat()), parseLon(n.getLon()), t);
            }
        }
        public void complete() {}
    }
    public static void main(String[] a) throws Exception {
        new BlockInputStream(new FileInputStream(a[0]), new P()).process();
    }
}
