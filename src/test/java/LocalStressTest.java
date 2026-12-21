import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Dependency-free checks (run with plain javac/java):
 * 1. sequential behaviour against java.util.TreeSet;
 * 2. concurrent add/remove on disjoint keys, final contents must match;
 * 3. small concurrent histories checked for linearizability by brute force
 *    over all interleavings consistent with real-time order.
 */
public class LocalStressTest {

    public static void main(String[] args) throws Exception {
        sequential();
        disjointConcurrent();
        iteratorSnapshotInvariant();
        int histories = linearizabilityFuzz(20000);
        System.out.println("OK, linearizable histories checked: " + histories);
    }

    static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    static void sequential() {
        Random rnd = new Random(1);
        SetImpl<Integer> set = new SetImpl<>();
        java.util.TreeSet<Integer> ref = new java.util.TreeSet<>();
        check(set.isEmpty(), "new set must be empty");
        for (int i = 0; i < 200000; i++) {
            int k = rnd.nextInt(100);
            switch (rnd.nextInt(4)) {
                case 0 -> check(set.add(k) == ref.add(k), "add " + k);
                case 1 -> check(set.remove(k) == ref.remove(k), "remove " + k);
                case 2 -> check(set.contains(k) == ref.contains(k), "contains " + k);
                default -> check(set.isEmpty() == ref.isEmpty(), "isEmpty");
            }
            if (i % 1000 == 0) {
                List<Integer> got = new ArrayList<>();
                set.iterator().forEachRemaining(got::add);
                check(got.equals(new ArrayList<>(ref)), "iterator " + got + " vs " + ref);
            }
        }
        System.out.println("sequential: ok");
    }

    static void disjointConcurrent() throws Exception {
        int threads = 4;
        int perThread = 50000;
        SetImpl<Integer> set = new SetImpl<>();
        CyclicBarrier barrier = new CyclicBarrier(threads);
        List<Thread> ts = new ArrayList<>();
        AtomicInteger errors = new AtomicInteger();
        for (int t = 0; t < threads; t++) {
            final int id = t;
            Thread th = new Thread(() -> {
                try {
                    barrier.await();
                    for (int i = 0; i < perThread; i++) {
                        int k = i * threads + id;
                        if (!set.add(k)) errors.incrementAndGet();
                    }
                    for (int i = 0; i < perThread; i += 2) {
                        int k = i * threads + id;
                        if (!set.remove(k)) errors.incrementAndGet();
                    }
                } catch (Exception e) {
                    errors.incrementAndGet();
                }
            });
            ts.add(th);
            th.start();
        }
        for (Thread th : ts) th.join();
        check(errors.get() == 0, "errors in disjoint run: " + errors.get());
        int count = 0;
        Integer prev = null;
        for (Iterator<Integer> it = set.iterator(); it.hasNext(); ) {
            Integer v = it.next();
            check(prev == null || prev < v, "iterator not sorted");
            check(((v / threads) % 2) == 1, "removed key present: " + v);
            prev = v;
            count++;
        }
        check(count == threads * perThread / 2, "size " + count);
        System.out.println("disjoint concurrent: ok");
    }

    /**
     * A writer moves a token between keys 0..K-1 by first adding the new key,
     * then removing the old one. Any consistent snapshot therefore contains
     * 1 or 2 keys, never 0 (a torn snapshot could miss both).
     */
    static void iteratorSnapshotInvariant() throws Exception {
        SetImpl<Integer> set = new SetImpl<>();
        set.add(0);
        int keys = 64;
        AtomicInteger bad = new AtomicInteger();
        Thread writer = new Thread(() -> {
            int cur = 0;
            Random rnd = new Random(7);
            for (int i = 0; i < 300000; i++) {
                int next;
                do { next = rnd.nextInt(keys); } while (next == cur);
                set.add(next);
                set.remove(cur);
                cur = next;
            }
        });
        Thread reader = new Thread(() -> {
            while (writer.isAlive()) {
                int n = 0;
                for (Iterator<Integer> it = set.iterator(); it.hasNext(); it.next()) n++;
                if (n < 1 || n > 2) bad.incrementAndGet();
            }
        });
        writer.start();
        reader.start();
        writer.join();
        reader.join();
        check(bad.get() == 0, "inconsistent snapshots: " + bad.get());
        System.out.println("iterator snapshot invariant: ok");
    }

    // ---------- brute-force linearizability checker ----------

    record Op(int thread, int kind, int key, Object result, long start, long end) {}

    static int linearizabilityFuzz(int rounds) throws Exception {
        Random rnd = new Random(42);
        int checked = 0;
        for (int r = 0; r < rounds; r++) {
            SetImpl<Integer> set = new SetImpl<>();
            java.util.TreeSet<Integer> initial = new java.util.TreeSet<>();
            for (int k = 0; k < 3; k++) if (rnd.nextBoolean()) { set.add(k); initial.add(k); }
            int threads = 3;
            int opsPer = 3;
            int[][] kinds = new int[threads][opsPer];
            int[][] keys = new int[threads][opsPer];
            for (int t = 0; t < threads; t++)
                for (int i = 0; i < opsPer; i++) { kinds[t][i] = rnd.nextInt(5); keys[t][i] = rnd.nextInt(3); }
            List<Op> ops = new ArrayList<>();
            List<List<Op>> perThread = new ArrayList<>();
            for (int t = 0; t < threads; t++) perThread.add(new ArrayList<>());
            CyclicBarrier barrier = new CyclicBarrier(threads);
            Thread[] ts = new Thread[threads];
            for (int t = 0; t < threads; t++) {
                final int id = t;
                ts[t] = new Thread(() -> {
                    try { barrier.await(); } catch (Exception e) { throw new RuntimeException(e); }
                    for (int i = 0; i < opsPer; i++) {
                        long s = System.nanoTime();
                        Object res = apply(set, kinds[id][i], keys[id][i]);
                        long e = System.nanoTime();
                        perThread.get(id).add(new Op(id, kinds[id][i], keys[id][i], res, s, e));
                    }
                });
                ts[t].start();
            }
            for (Thread t : ts) t.join();
            for (List<Op> l : perThread) ops.addAll(l);
            if (!linearizable(ops, new java.util.TreeSet<>(initial), new boolean[ops.size()], 0)) {
                throw new AssertionError("non-linearizable history: " + ops + " initial " + initial);
            }
            checked++;
        }
        return checked;
    }

    static Object apply(SetImpl<Integer> s, int kind, int key) {
        return switch (kind) {
            case 0 -> s.add(key);
            case 1 -> s.remove(key);
            case 2 -> s.contains(key);
            case 3 -> s.isEmpty();
            default -> { List<Integer> l = new ArrayList<>(); s.iterator().forEachRemaining(l::add); yield l; }
        };
    }

    static Object applyRef(java.util.TreeSet<Integer> s, int kind, int key) {
        return switch (kind) {
            case 0 -> s.add(key);
            case 1 -> s.remove(key);
            case 2 -> s.contains(key);
            case 3 -> s.isEmpty();
            default -> new ArrayList<>(s);
        };
    }

    static boolean linearizable(List<Op> ops, java.util.TreeSet<Integer> state, boolean[] done, int doneCount) {
        if (doneCount == ops.size()) return true;
        long minEnd = Long.MAX_VALUE;
        for (int i = 0; i < ops.size(); i++) if (!done[i]) minEnd = Math.min(minEnd, ops.get(i).end());
        for (int i = 0; i < ops.size(); i++) {
            if (done[i]) continue;
            Op op = ops.get(i);
            if (op.start() > minEnd) continue; // some pending op finished before this one started
            java.util.TreeSet<Integer> next = new java.util.TreeSet<>(state);
            Object expected = applyRef(next, op.kind(), op.key());
            if (!expected.equals(op.result())) continue;
            done[i] = true;
            if (linearizable(ops, next, done, doneCount + 1)) return true;
            done[i] = false;
        }
        return false;
    }
}
