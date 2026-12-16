package app.umi.folio;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import java.io.File;
import java.io.FileNotFoundException;

/** Test APK only. Runs under the separate test UID; framework classes only.
 * The instrumentation itself runs as Umi. Never expose a directory or accept
 * an arbitrary path from a caller, even if the caller holds a URI grant. */
public final class JourneyFixtureProvider extends ContentProvider {
    @Override public boolean onCreate() { return true; }

    private File fixture(Uri uri) {
        final PackageManager pm = getContext().getPackageManager();
        final int caller = Binder.getCallingUid();
        final String harness = getContext().getPackageName();
        if (!harness.endsWith(".test")) throw new SecurityException("Invalid test package");
        final String target = harness.substring(0, harness.length() - ".test".length());
        try {
            if (Build.VERSION.SDK_INT >= 29 || caller != pm.getPackageUid(target, 0)
                    || pm.checkSignatures(caller, Process.myUid()) != PackageManager.SIGNATURE_MATCH) {
                throw new SecurityException("Not a legacy Umi test");
            }
        } catch (PackageManager.NameNotFoundException e) {
            throw new SecurityException("No target", e);
        }
        String name = uri.getLastPathSegment();
        if (uri.getPathSegments().size() != 1 || name == null ||
                !name.matches("[a-f0-9]{32}\\.(png|pdf)")) throw new SecurityException("Invalid fixture");
        return new File(getContext().getCacheDir(), "journey-" + name);
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"w".equals(mode) && !"r".equals(mode)) throw new SecurityException("Invalid fixture mode");
        return ParcelFileDescriptor.open(fixture(uri), ParcelFileDescriptor.parseMode(mode));
    }

    @Override public int delete(Uri uri, String selection, String[] args) {
        return fixture(uri).delete() ? 1 : 0;
    }

    @Override public String getType(Uri uri) {
        String name = uri.getLastPathSegment();
        if (name == null) return null;
        if (name.endsWith(".pdf")) return "application/pdf";
        return name.endsWith(".png") ? "image/png" : null;
    }

    @Override public Cursor query(Uri uri, String[] fields, String where, String[] args, String order) {
        throw new UnsupportedOperationException();
    }

    @Override public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException();
    }

    @Override public int update(Uri uri, ContentValues values, String where, String[] args) {
        throw new UnsupportedOperationException();
    }
}
