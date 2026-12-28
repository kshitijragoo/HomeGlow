package home.glow;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.FileNotFoundException;

/** Only one verified internal APK can ever be shared with Android's installer. */
public class UpdateFileProvider extends ContentProvider {
  @Override
  public boolean onCreate() {
    return true;
  }

  private void check(Uri uri) {
    if (!uri.getAuthority().equals(getContext().getPackageName() + ".updates")
        || !"/ready.apk".equals(uri.getPath())
        || uri.getQuery() != null) {
      throw new IllegalArgumentException("Unknown update file");
    }
  }

  @Override
  public String getType(Uri uri) {
    check(uri);
    return "application/vnd.android.package-archive";
  }

  @Override
  public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
    check(uri);
    if (!"r".equals(mode)) throw new FileNotFoundException("Read only");
    return ParcelFileDescriptor.open(
        UpdateProtocol.ready(getContext()), ParcelFileDescriptor.MODE_READ_ONLY);
  }

  @Override
  public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
    check(uri);
    if (projection == null)
      projection = new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
    MatrixCursor cursor = new MatrixCursor(projection);
    Object[] row = new Object[projection.length];
    for (int i = 0; i < projection.length; i++) {
      if (OpenableColumns.DISPLAY_NAME.equals(projection[i])) row[i] = "HomeGlow.apk";
      if (OpenableColumns.SIZE.equals(projection[i]))
        row[i] = UpdateProtocol.ready(getContext()).length();
    }
    cursor.addRow(row);
    return cursor;
  }

  @Override
  public Uri insert(Uri uri, ContentValues v) {
    throw new UnsupportedOperationException();
  }

  @Override
  public int delete(Uri uri, String s, String[] a) {
    throw new UnsupportedOperationException();
  }

  @Override
  public int update(Uri uri, ContentValues v, String s, String[] a) {
    throw new UnsupportedOperationException();
  }
}
