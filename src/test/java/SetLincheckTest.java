import java.util.ArrayList;
import java.util.List;

import org.jetbrains.kotlinx.lincheck.LinChecker;
import org.jetbrains.kotlinx.lincheck.annotations.Operation;
import org.jetbrains.kotlinx.lincheck.annotations.Param;
import org.jetbrains.kotlinx.lincheck.paramgen.IntGen;
import org.jetbrains.kotlinx.lincheck.strategy.managed.modelchecking.ModelCheckingOptions;
import org.jetbrains.kotlinx.lincheck.strategy.stress.StressOptions;
import org.junit.Test;

/**
 * Linearizability tests for {@link SetImpl} with lincheck.
 * The sequential specification is the same class run sequentially.
 */
@Param(name = "key", gen = IntGen.class, conf = "1:5")
public class SetLincheckTest {

    private final SetImpl<Integer> set = new SetImpl<>();

    @Operation
    public boolean add(@Param(name = "key") int key) {
        return set.add(key);
    }

    @Operation
    public boolean remove(@Param(name = "key") int key) {
        return set.remove(key);
    }

    @Operation
    public boolean contains(@Param(name = "key") int key) {
        return set.contains(key);
    }

    @Operation
    public boolean isEmpty() {
        return set.isEmpty();
    }

    @Operation
    public List<Integer> iterate() {
        List<Integer> result = new ArrayList<>();
        set.iterator().forEachRemaining(result::add);
        return result;
    }

    @Test
    public void stressTest() {
        StressOptions options = new StressOptions()
                .iterations(100)
                .invocationsPerIteration(5_000)
                .threads(3)
                .actorsPerThread(3);
        LinChecker.check(SetLincheckTest.class, options);
    }

    @Test
    public void modelCheckingTest() {
        ModelCheckingOptions options = new ModelCheckingOptions()
                .iterations(100)
                .invocationsPerIteration(5_000)
                .threads(3)
                .actorsPerThread(3)
                .checkObstructionFreedom(true);
        LinChecker.check(SetLincheckTest.class, options);
    }
}
