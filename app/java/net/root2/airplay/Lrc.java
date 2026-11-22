package net.root2.airplay;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Time-stamped lyrics in the LRC format: "[mm:ss.xx] text", one line each (several stamps allowed). */
public final class Lrc {
    private Lrc() {}

    public static final class Line {
        public final long ms;
        public final String text;
        Line(long ms, String text) { this.ms = ms; this.text = text; }
    }

    private static final Pattern STAMP = Pattern.compile("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?\\]");

    /**
     * Comparator<Object>, not Comparator<Line>: a generic one gets a synthetic bridge method
     * compare(Object, Object), and d8 8.2 crashes on the bridge's MethodParameters (javac 21).
     */
    private static final class ByTime implements Comparator<Object> {
        ByTime() {}
        public int compare(Object a, Object b) {
            long x = ((Line) a).ms;
            long y = ((Line) b).ms;
            return x < y ? -1 : (x > y ? 1 : 0);
        }
    }

    /** The lines that have a time and a text, in time order. Tags such as [ar:...] and empty lines are left out. */
    public static Line[] parse(String lrc) {
        List<Line> out = new ArrayList<Line>();
        if (lrc != null) {
            String[] rows = lrc.split("\r?\n");
            for (int r = 0; r < rows.length; r++) {
                Matcher m = STAMP.matcher(rows[r]);
                List<Long> times = new ArrayList<Long>();
                int end = 0;
                while (m.find() && m.start() == end) { // stamps at the start of the line only
                    long ms = Long.parseLong(m.group(1)) * 60000L + Long.parseLong(m.group(2)) * 1000L;
                    String fraction = m.group(3);
                    if (fraction != null) {
                        long f = Long.parseLong(fraction);
                        ms += fraction.length() == 1 ? f * 100 : (fraction.length() == 2 ? f * 10 : f);
                    }
                    times.add(ms);
                    end = m.end();
                }
                String text = rows[r].substring(end).trim();
                if (times.isEmpty() || text.length() == 0) {
                    continue;
                }
                for (int i = 0; i < times.size(); i++) {
                    out.add(new Line(times.get(i), text));
                }
            }
        }
        Collections.sort(out, new ByTime());
        return out.toArray(new Line[out.size()]);
    }

    /** The line being sung at ms: the last one that has started; -1 before the first. */
    public static int indexAt(Line[] lines, long ms) {
        int lo = 0;
        int hi = lines.length - 1;
        int found = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (lines[mid].ms <= ms) {
                found = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return found;
    }
}
