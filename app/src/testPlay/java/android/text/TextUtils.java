package android.text;

// FirebaseOptions.Builder calls this, and local unit tests have no Android implementation of it.
public final class TextUtils {
    private TextUtils() {}

    public static boolean isEmpty(CharSequence text) {
        return text == null || text.length() == 0;
    }
}
