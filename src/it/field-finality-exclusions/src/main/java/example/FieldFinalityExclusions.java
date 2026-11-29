package example;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater;

public final class FieldFinalityExclusions {

    private static final AtomicReferenceFieldUpdater<FieldFinalityExclusions, String> UPDATER =
            AtomicReferenceFieldUpdater.newUpdater(FieldFinalityExclusions.class, String.class, "value");

    private volatile String value = "initial";

    @Parameter
    private List<String> inputs = new ArrayList<>();

    private static String shared = "shared";

    private String eligible = "eligible";
    private int constructed;
    private String mutable = "initial";

    public FieldFinalityExclusions(int initial) {
        constructed = initial;
    }

    public boolean update(String expected, String replacement) {
        return UPDATER.compareAndSet(this, expected, replacement);
    }

    public List<String> getInputs() {
        return inputs;
    }

    public static String getShared() {
        return shared;
    }

    public String getEligible() {
        return eligible;
    }

    public int getConstructed() {
        return constructed;
    }

    public String getMutable() {
        return mutable;
    }

    public void setMutable(String replacement) {
        mutable = replacement;
    }

    @interface Parameter {
    }
}
