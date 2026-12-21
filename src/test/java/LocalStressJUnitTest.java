import org.junit.Test;

/** Runs the dependency-free stress and brute-force linearizability checks. */
public class LocalStressJUnitTest {
    @Test
    public void localStress() throws Exception {
        LocalStressTest.main(new String[0]);
    }
}
