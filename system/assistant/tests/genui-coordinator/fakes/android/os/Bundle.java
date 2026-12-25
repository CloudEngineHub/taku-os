package android.os;

/** A provider's reply: its {@code result} string. */
public final class Bundle {
    private final String result;

    public Bundle(String result) {
        this.result = result;
    }

    public String getString(String key) {
        return key.equals("result") ? result : null;
    }
}
