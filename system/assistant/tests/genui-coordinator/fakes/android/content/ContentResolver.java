package android.content;

import android.net.Uri;
import android.os.Bundle;

/** Every provider call goes to {@link #answer}, by authority. */
public abstract class ContentResolver {
    public abstract String answer(String authority, String method, String argument);

    public final Bundle call(Uri uri, String method, String argument, Bundle extras) {
        return new Bundle(answer(uri.toString().replace("content://", ""), method, argument));
    }

    public final ContentProviderClient acquireUnstableContentProviderClient(String authority) {
        return new ContentProviderClient(this, authority);
    }
}
