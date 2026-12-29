package neel.nex.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/** The name order has to be consistent: Collections.sort throws on a
 *  long list otherwise, and that closed All videos on a real phone. */
public class NaturalCompareTest {
    private static int cmp(String a, String b) {
        return Integer.signum(ItemSource.naturalCompare(a, b));
    }

    @Test public void upperAndLowerCaseStillCompareTheRest() {
        assertEquals(-1, cmp("VID_1.mp4", "vid_2.mp4"));
        assertEquals(1, cmp("VID_2.mp4", "vid_1.mp4"));
        assertEquals(0, cmp("VID_1.mp4", "vid_1.mp4"));
    }

    @Test public void episodesStayInNumberOrder() {
        assertEquals(-1, cmp("E2", "E10"));
        assertEquals(-1, cmp("e2", "E10"));
        assertEquals(0, cmp("E02", "E2"));
        assertEquals(-1, cmp("Show", "Show 2"));
    }

    @Test public void orderNeverContradictsItself() {
        String[] n = {"", "a", "A", "b", "B", "a1", "A2", "a10", "A01", "1a", "10", "9",
                "_", "a_b", "A_B", "aB1", "Ab2", "\u0663", "\u0661\u0660", "a\u0663", ":", "\u00e9"};
        for (String a : n) for (String b : n) {
            assertEquals(a + "|" + b, cmp(a, b), -cmp(b, a));
            for (String c : n) {
                if (cmp(a, b) <= 0 && cmp(b, c) <= 0)
                    assertTrue(a + "|" + b + "|" + c, cmp(a, c) <= 0);
                if (cmp(a, b) == 0) assertEquals(a + "|" + b + "|" + c, cmp(a, c), cmp(b, c));
            }
        }
    }

    @Test public void longMixedListsSort() {
        for (int seed = 0; seed < 50; seed++) {
            Random r = new Random(seed);
            List<String> l = new ArrayList<>();
            for (int i = 0; i < 1000; i++) {
                StringBuilder s = new StringBuilder();
                for (int k = 0; k < 6; k++) s.append("aAbB12_".charAt(r.nextInt(7)));
                l.add(s.toString());
            }
            Collections.sort(l, ItemSource::naturalCompare);
        }
    }
}
