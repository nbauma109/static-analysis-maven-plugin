package example;

public final class ReturnedExpression {

    private ReturnedExpression() {
    }

    public static int next(int value) {
        int result = value + 1;
        return result;
    }
}
