package example;

import java.lang.Error;

public final class UnusedCollision {
    private UnusedCollision() {
    }

    public static Class<?> errorType() {
        return java.lang.Error.class;
    }
}
