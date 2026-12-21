import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater;

/**
 * Lock-free sorted linked list set (Harris / Michael).
 *
 * <p>Each node's {@code next} field holds an immutable {@link Link}: the successor
 * plus a logical-deletion mark. Every successful CAS installs a fresh {@code Link}
 * object, so the identity of a link changes on every modification of that field.
 * Changes touch only the neighbourhood of the key (there is no shared counter or
 * single hot node besides the read-only head pointer chain), so modifications in
 * different parts of the list do not contend.
 *
 * <ul>
 *   <li>{@code add}/{@code remove}: lock-free, physical removal is helped by any
 *       traversing writer.</li>
 *   <li>{@code contains}: wait-free (a single pass, no CAS, no restarts).</li>
 *   <li>{@code isEmpty}: lock-free (a pass until the first live node).</li>
 *   <li>{@code iterator}: double collect of link identities; a retry happens only
 *       when another thread completed a modification, so the system makes
 *       progress (lock-free). The returned snapshot is a set of elements that
 *       existed together at one moment.</li>
 * </ul>
 */
public class SetImpl<T extends Comparable<T>> implements Set<T> {

    private static final class Link<T> {
        final Node<T> node;   // successor, null = end of list
        final boolean marked; // owner node is logically deleted

        Link(Node<T> node, boolean marked) {
            this.node = node;
            this.marked = marked;
        }
    }

    private static final class Node<T> {
        @SuppressWarnings("rawtypes")
        static final AtomicReferenceFieldUpdater<Node, Link> NEXT =
                AtomicReferenceFieldUpdater.newUpdater(Node.class, Link.class, "next");

        final T value; // null only for head
        volatile Link<T> next;

        Node(T value, Link<T> next) {
            this.value = value;
            this.next = next;
        }

        boolean cas(Link<T> expected, Link<T> update) {
            return NEXT.compareAndSet(this, expected, update);
        }
    }

    /** Result of {@link #find}: pred.next == predLink, predLink.node == curr. */
    private static final class Window<T> {
        Node<T> pred;
        Link<T> predLink;
        Node<T> curr;
    }

    private final Node<T> head = new Node<>(null, new Link<>(null, false));

    public SetImpl() {
    }

    /**
     * Finds pred and curr with pred.value < value <= curr.value (curr may be null),
     * physically unlinking marked nodes on the way.
     */
    private Window<T> find(T value, Window<T> w) {
        retry:
        for (;;) {
            Node<T> pred = head;
            Link<T> predLink = pred.next;
            Node<T> curr = predLink.node;
            for (;;) {
                if (curr == null) {
                    w.pred = pred;
                    w.predLink = predLink;
                    w.curr = null;
                    return w;
                }
                Link<T> currLink = curr.next;
                if (currLink.marked) {
                    Link<T> unlinked = new Link<>(currLink.node, false);
                    if (!pred.cas(predLink, unlinked)) {
                        continue retry;
                    }
                    predLink = unlinked;
                    curr = currLink.node;
                    continue;
                }
                if (curr.value.compareTo(value) >= 0) {
                    w.pred = pred;
                    w.predLink = predLink;
                    w.curr = curr;
                    return w;
                }
                pred = curr;
                predLink = currLink;
                curr = currLink.node;
            }
        }
    }

    @Override
    public boolean add(T value) {
        checkValue(value);
        Window<T> w = new Window<>();
        Node<T> node = null; // allocated once, reused across failed CAS attempts
        for (;;) {
            find(value, w);
            if (w.curr != null && w.curr.value.compareTo(value) == 0) {
                return false;
            }
            Link<T> toNext = new Link<>(w.curr, false);
            if (node == null) {
                node = new Node<>(value, toNext);
            } else {
                node.next = toNext; // node is still private to this thread
            }
            if (w.pred.cas(w.predLink, new Link<>(node, false))) {
                return true;
            }
        }
    }

    @Override
    public boolean remove(T value) {
        checkValue(value);
        Window<T> w = new Window<>();
        for (;;) {
            find(value, w);
            Node<T> curr = w.curr;
            if (curr == null || curr.value.compareTo(value) != 0) {
                return false;
            }
            Link<T> currLink = curr.next;
            if (currLink.marked) {
                continue; // someone else is removing it; find() will clean up
            }
            Link<T> markedLink = new Link<>(currLink.node, true);
            if (!curr.cas(currLink, markedLink)) {
                continue;
            }
            // Linearization point is the mark above; try to unlink once.
            w.pred.cas(w.predLink, new Link<>(currLink.node, false));
            return true;
        }
    }

    @Override
    public boolean contains(T value) {
        checkValue(value);
        Node<T> curr = head.next.node;
        while (curr != null && curr.value.compareTo(value) < 0) {
            curr = curr.next.node;
        }
        return curr != null && curr.value.compareTo(value) == 0 && !curr.next.marked;
    }

    /**
     * Walks from head; any live node means "not empty". If the walk reaches the
     * end, it is valid only if head.next is still the same link: then every node
     * on the path was already marked (marks are permanent and a marked link never
     * changes), so at that moment the set was empty. Otherwise a node was linked
     * in at the front meanwhile and the walk is repeated; that happens only when
     * another thread completed an update, so this is lock-free.
     */
    @Override
    public boolean isEmpty() {
        for (;;) {
            Link<T> first = head.next;
            Node<T> curr = first.node;
            boolean live = false;
            while (curr != null) {
                Link<T> link = curr.next;
                if (!link.marked) {
                    live = true;
                    break;
                }
                curr = link.node;
            }
            if (live) {
                return false;
            }
            if (head.next == first) {
                return true;
            }
        }
    }

    @Override
    public Iterator<T> iterator() {
        return Collections.unmodifiableList(snapshot()).iterator();
    }

    /** Double collect: repeat until two passes saw the very same link objects. */
    private List<T> snapshot() {
        List<Link<T>> previous = collect();
        for (;;) {
            List<Link<T>> current = collect();
            if (sameLinks(previous, current)) {
                List<T> result = new ArrayList<>();
                // Link i points to node i; node i's own link is link i+1, whose
                // mark tells whether node i was live at the snapshot moment.
                for (int i = 0; i + 1 < current.size(); i++) {
                    Node<T> node = current.get(i).node;
                    if (!current.get(i + 1).marked) {
                        result.add(node.value);
                    }
                }
                return result;
            }
            previous = current;
        }
    }

    /** All link objects reachable from head, in order (head.next first). */
    private List<Link<T>> collect() {
        List<Link<T>> links = new ArrayList<>();
        Link<T> link = head.next;
        links.add(link);
        while (link.node != null) {
            link = link.node.next;
            links.add(link);
        }
        return links;
    }

    private static <T> boolean sameLinks(List<Link<T>> a, List<Link<T>> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            if (a.get(i) != b.get(i)) {
                return false;
            }
        }
        return true;
    }

    private static void checkValue(Object value) {
        if (value == null) {
            throw new NullPointerException("null keys are not supported");
        }
    }
}
