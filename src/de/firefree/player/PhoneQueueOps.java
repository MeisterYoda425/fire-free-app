package de.firefree.player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * Queue editing of the phone's Warteschlange, as pure logic on AudioLogic.Queue (no Android). `move` works on positions in
 * upcoming() (0 = plays right after the current track); `remove` is Queue.remove. Self-test:
 * javac -d %TEMP%\pq AudioLogic.java PhoneQueueOps.java, then java -ea -cp %TEMP%\pq de.firefree.player.PhoneQueueOps
 */
final class PhoneQueueOps {
    private PhoneQueueOps() {}

    /**
     * Moves the upcoming track at position `from` to position `to` (positions in upcoming()). The current track, the tracks
     * already played and the shuffle order of everything else stay as they are. False when a position is out of range or equal.
     */
    static <T> boolean move(AudioLogic.Queue<T> q, int from, int to) {
        List<Integer> up = q.upcoming();
        int n = up.size();
        if (from < 0 || to < 0 || from >= n || to >= n || from == to) return false;
        List<T> seq = new ArrayList<>();
        for (int i : up) seq.add(q.items.get(i));
        seq.add(to, seq.remove(from));
        List<Integer> gone = new ArrayList<>(up);
        Collections.sort(gone, Collections.reverseOrder()); // highest item index first: the lower ones keep their numbers
        for (int i : gone) q.remove(i);
        for (T t : seq) q.append(t);
        return true;
    }

    /** Titles of the upcoming tracks, for the self-test. */
    private static List<String> names(AudioLogic.Queue<String> q) {
        List<String> r = new ArrayList<>();
        for (int i : q.upcoming()) r.add(q.items.get(i));
        return r;
    }

    public static void main(String[] x) {
        AudioLogic.Queue<String> q = new AudioLogic.Queue<>(new Random(3));
        q.set(new ArrayList<>(Arrays.asList("a", "b", "c", "d", "e", "f")), 1, false);
        assert names(q).equals(Arrays.asList("c", "d", "e", "f"));

        // move down, up, to the ends; the current track never changes
        assert move(q, 0, 2) && names(q).equals(Arrays.asList("d", "e", "c", "f")) && q.current().equals("b");
        assert move(q, 3, 0) && names(q).equals(Arrays.asList("f", "d", "e", "c")) && q.current().equals("b");
        assert move(q, 1, 3) && names(q).equals(Arrays.asList("f", "e", "c", "d")) && q.current().equals("b");
        assert !move(q, 2, 2) && !move(q, -1, 1) && !move(q, 0, 4) && !move(q, 4, 0);
        assert q.size() == 6 && q.items.containsAll(Arrays.asList("a", "b", "c", "d", "e", "f"));

        // playing on follows the new order, and the played "a" is still behind us
        assert q.advance(false) && q.current().equals("f") && q.advance(false) && q.current().equals("e");
        assert q.back() && q.current().equals("f") && q.back() && q.current().equals("b") && q.back() && q.current().equals("a");

        // remove: the list closes up, the current track cannot be removed
        q.jump(q.items.indexOf("b"));
        assert q.remove(q.items.indexOf("e")) && names(q).equals(Arrays.asList("f", "c", "d")) && q.current().equals("b");
        assert !q.remove(q.index()) && q.current().equals("b");
        assert q.remove(q.items.indexOf("a")) && q.current().equals("b") && names(q).equals(Arrays.asList("f", "c", "d")); // a played track
        assert q.remove(q.items.indexOf("d")) && names(q).equals(Arrays.asList("f", "c")) && q.size() == 3;
        assert move(q, 0, 1) && names(q).equals(Arrays.asList("c", "f"));

        // shuffle: moving keeps every track exactly once and the current one first
        q.set(new ArrayList<>(Arrays.asList("a", "b", "c", "d", "e", "f", "g")), 3, true);
        List<String> before = names(q);
        assert q.current().equals("d") && before.size() == 6;
        assert move(q, 5, 0);
        List<String> after = names(q);
        assert after.get(0).equals(before.get(5)) && after.get(1).equals(before.get(0)) && after.size() == 6 && q.current().equals("d");
        assert q.remove(q.items.indexOf(after.get(2))) && names(q).size() == 5 && q.current().equals("d");

        // repeat all: the wrap-around is untouched (moving only reorders what is still ahead)
        q.set(new ArrayList<>(Arrays.asList("a", "b", "c")), 0, false);
        q.repeat = AudioLogic.REPEAT_ALL;
        assert move(q, 0, 1) && names(q).equals(Arrays.asList("c", "b")) && q.advance(true) && q.advance(true) && q.advance(true) && q.current().equals("a");

        // a single upcoming track and an empty list: nothing to move
        q.set(new ArrayList<>(Arrays.asList("a", "b")), 0, false);
        assert !move(q, 0, 0) && !move(q, 0, 1);
        q.set(new ArrayList<String>(), 0, false);
        assert !move(q, 0, 1);
        System.out.println("PhoneQueueOps OK");
    }
}
