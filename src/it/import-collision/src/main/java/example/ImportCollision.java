package example;

import java.lang.Error;
import java.lang.String;
import java.util.List;

public final class ImportCollision {
    private ImportCollision() {
    }

    public static Class<Error> errorType() {
        return java.lang.Error.class;
    }

    public static String name() {
        return "error";
    }
}
