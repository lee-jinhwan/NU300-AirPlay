import net.root2.airplay.Lrc;

/** Lrc.parse and Lrc.indexAt. Run: app/test.sh */
public final class LrcTest {
    private static int failures;

    private static void check(boolean ok, String what) {
        System.out.println((ok ? "ok   " : "FAIL ") + what);
        if (!ok) {
            failures++;
        }
    }

    public static void main(String[] args) {
        String lrc = "[ar:Somebody]\n[00:15.62] first line\r\n[00:22.44]second\n[00:29.8] tenths\n[01:02.345] millis\n"
                + "[00:40.00]\n[02:00.00][00:50.00] chorus\nno stamp here\n[03:01] no fraction\n";
        Lrc.Line[] l = Lrc.parse(lrc);
        check(l.length == 7, "7 timed lines (tag, empty and unstamped lines left out): " + l.length);
        check(l[0].ms == 15620 && l[0].text.equals("first line"), "centiseconds, text trimmed");
        check(l[1].ms == 22440 && l[1].text.equals("second"), "no space after the stamp");
        check(l[2].ms == 29800, "one fraction digit = tenths");
        check(l[3].ms == 50000 && l[3].text.equals("chorus"), "second stamp of a repeated line, sorted by time");
        check(l[4].ms == 62345, "three fraction digits = milliseconds");
        check(l[5].ms == 120000 && l[5].text.equals("chorus"), "first stamp of the repeated line");
        check(l[6].ms == 181000, "no fraction");
        check(Lrc.indexAt(l, 0) == -1 && Lrc.indexAt(l, 15619) == -1, "before the first line: none");
        check(Lrc.indexAt(l, 15620) == 0 && Lrc.indexAt(l, 22439) == 0, "a line lasts until the next one starts");
        check(Lrc.indexAt(l, 22440) == 1 && Lrc.indexAt(l, 61000) == 3, "inside");
        check(Lrc.indexAt(l, 999999) == 6, "after the last line starts: the last");
        check(Lrc.parse(null).length == 0 && Lrc.parse("just text\nmore").length == 0, "nothing timed: empty");
        check(Lrc.indexAt(new Lrc.Line[0], 5000) == -1, "empty: none");
        if (failures > 0) {
            System.out.println(failures + " FAILED");
            System.exit(1);
        }
        System.out.println("all passed");
    }
}
