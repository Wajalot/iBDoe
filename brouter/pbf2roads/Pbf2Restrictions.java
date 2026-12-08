import org.openstreetmap.osmosis.osmbinary.BinaryParser;
import org.openstreetmap.osmosis.osmbinary.Osmformat;
import org.openstreetmap.osmosis.osmbinary.file.BlockInputStream;
import java.io.*;
import java.util.*;

/** Lists type=restriction relations that touch any of the given way ids (args: pbf wayId,wayId,...). */
public class Pbf2Restrictions {
    static Set<Long> ways = new HashSet<>();
    static class P extends BinaryParser {
        protected void parse(Osmformat.HeaderBlock h) {}
        protected void parseWays(List<Osmformat.Way> w) {}
        protected void parseDense(Osmformat.DenseNodes d) {}
        protected void parseNodes(List<Osmformat.Node> list) {}
        protected void parseRelations(List<Osmformat.Relation> rels) {
            for (Osmformat.Relation r : rels) {
                Map<String,String> t = new LinkedHashMap<>();
                for (int i = 0; i < r.getKeysCount(); i++) t.put(getStringById(r.getKeys(i)), getStringById(r.getVals(i)));
                String type = t.get("type");
                if (type == null || !type.startsWith("restriction")) continue;
                StringBuilder sb = new StringBuilder(); boolean hit = false; long mid = 0;
                for (int i = 0; i < r.getMemidsCount(); i++) {
                    mid += r.getMemids(i);
                    String role = getStringById(r.getRolesSid(i));
                    String mt = r.getTypes(i).toString().substring(0, 1).toLowerCase();
                    if (mt.equals("w") && ways.contains(mid)) hit = true;
                    sb.append(role).append('=').append(mt).append(mid).append(' ');
                }
                if (hit) System.out.println("relation " + r.getId() + " " + t + " | " + sb);
            }
        }
        public void complete() {}
    }
    public static void main(String[] a) throws Exception {
        for (String s : a[1].split(",")) ways.add(Long.parseLong(s.trim()));
        new BlockInputStream(new FileInputStream(a[0]), new P()).process();
    }
}
