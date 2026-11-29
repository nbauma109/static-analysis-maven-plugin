package example;

import org.junit.Test;
import static org.junit.Assert.assertEquals;

public final class TestOnlyIssues {

    @Test
    public void unnecessaryThrows() throws Exception {
        assertEquals(1, number());
    }

    private static int number() {
        return 1;
    }
}
