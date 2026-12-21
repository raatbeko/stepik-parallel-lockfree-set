# Lock-free set (Java 17)

Solution to the Stepik task 9.4 "Проверка корректности параллельных алгоритмов"
of the course "Параллельное программирование". GitHub Classroom, where the task
used to be submitted, was retired on 28 Aug 2026, so the solution lives here.

`SetImpl` is a sorted lock-free linked list (Harris / Michael):

- each node's `next` holds an immutable `Link` (successor + deletion mark),
  changed only by CAS; every CAS installs a fresh `Link`;
- `add` / `remove`: lock-free; a remove marks the node (linearization point) and
  any traversing writer helps unlink marked nodes;
- `contains`: wait-free single pass, no CAS and no restarts;
- `isEmpty`: lock-free pass to the first live node;
- `iterator`: double collect of link identities. Two equal collects mean no
  reachable field changed in between, so the result is a set of elements that
  existed together at one moment. A retry happens only after another thread
  completed an update, so the iterator is lock-free;
- changes happen locally around the key, with no shared counter or hot root;
- a failed CAS in `add` reuses the already allocated node, so only the small
  `Link` is allocated again.

No `java.util.concurrent` containers are used.

## Tests

- `SetLincheckTest`: lincheck stress and model-checking tests (with an
  obstruction-freedom check) for `add`, `remove`, `contains`, `isEmpty` and the
  iterator.
- `LocalStressTest`: sequential check against `TreeSet`, concurrent disjoint
  updates, an iterator snapshot invariant, and 20 000 small concurrent histories
  checked for linearizability by brute force.

```sh
gradle test
```
