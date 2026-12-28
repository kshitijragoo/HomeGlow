package home.glow;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;
import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONObject;

/** The update feed uses the same private certificate and bearer as lighting. */
final class UpdateProtocol {
  static final long MAX_BYTES = 20 * 1024 * 1024;

  static final class Offer {
    final int build;
    final long bytes;
    final String version, hash, path;
    final JSONObject json;

    Offer(JSONObject json) throws Exception {
      this.json = json;
      build = json.getInt("buildNumber");
      bytes = json.getLong("bytes");
      version = json.getString("version");
      hash = json.getString("sha256");
      path = json.getString("url");
      if (build < 1
          || bytes < 1
          || bytes > MAX_BYTES
          || version.length() > 40
          || !hash.matches("[a-f0-9]{64}")
          || !path.equals("/v1/app/apk/" + hash)) {
        throw new IOException("The PC offered an invalid update.");
      }
    }
  }

  static HttpsURLConnection connect(Context context, String host, String path) throws Exception {
    if (!(path.equals("/v1/app/version") || path.matches("/v1/app/apk/[a-f0-9]{64}"))) {
      throw new IOException("Invalid home update address.");
    }
    String token = SecretStore.read(context);
    if (token.isEmpty()) throw new IOException("Pair with your PC first.");
    HttpsURLConnection c = ApiConnection.open(context, host, path);
    c.setConnectTimeout(6000);
    c.setReadTimeout(15000);
    c.setInstanceFollowRedirects(false);
    c.setRequestProperty("Authorization", "Bearer " + token);
    c.setRequestProperty("Accept-Encoding", "identity");
    DeviceIdentity.sign(c, "GET", path, new byte[0]);
    return c;
  }

  static String readSmall(InputStream stream) throws IOException {
    try (InputStream in = stream;
        ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      byte[] buffer = new byte[1024];
      int n;
      while ((n = in.read(buffer)) != -1) {
        if (out.size() + n > 8192) throw new IOException("Update response was too large.");
        out.write(buffer, 0, n);
      }
      return out.toString("UTF-8");
    }
  }

  static int installedBuild(Context c) throws Exception {
    return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionCode;
  }

  static File folder(Context c) {
    File folder = new File(c.getFilesDir(), "updates");
    folder.mkdirs();
    return folder;
  }

  static File ready(Context c) {
    return new File(folder(c), "ready.apk");
  }

  static File metadata(Context c) {
    return new File(folder(c), "ready.json");
  }

  static Offer saved(Context c) {
    try {
      File file = metadata(c);
      if (file.length() > 8192) return null;
      Offer offer =
          new Offer(
              new JSONObject(new String(java.nio.file.Files.readAllBytes(file.toPath()), "UTF-8")));
      if (offer.build > installedBuild(c) && ready(c).length() == offer.bytes) return offer;
    } catch (Exception ignored) {
    }
    return null;
  }

  static String sha256(File file) throws Exception {
    MessageDigest hash = MessageDigest.getInstance("SHA-256");
    try (InputStream in = new FileInputStream(file)) {
      byte[] buffer = new byte[16384];
      int n;
      while ((n = in.read(buffer)) != -1) hash.update(buffer, 0, n);
    }
    StringBuilder result = new StringBuilder();
    for (byte b : hash.digest()) result.append(String.format(Locale.ROOT, "%02x", b & 255));
    return result.toString();
  }

  static void verify(Context context, File file, Offer offer) throws Exception {
    if (file.length() != offer.bytes || !sha256(file).equals(offer.hash)) {
      throw new IOException("Update verification failed. Download it again.");
    }
    PackageManager pm = context.getPackageManager();
    int flags =
        Build.VERSION.SDK_INT >= 28
            ? PackageManager.GET_SIGNING_CERTIFICATES
            : PackageManager.GET_SIGNATURES;
    PackageInfo archive = pm.getPackageArchiveInfo(file.getAbsolutePath(), flags);
    PackageInfo installed = pm.getPackageInfo(context.getPackageName(), flags);
    if (archive == null
        || !context.getPackageName().equals(archive.packageName)
        || archive.versionCode != offer.build
        || archive.versionCode <= installed.versionCode) {
      throw new IOException("This update is not a newer Home Glow build.");
    }
    Signature[] ours =
        Build.VERSION.SDK_INT >= 28
            ? installed.signingInfo.getApkContentsSigners()
            : installed.signatures;
    Signature[] theirs =
        Build.VERSION.SDK_INT >= 28 && archive.signingInfo != null
            ? archive.signingInfo.getApkContentsSigners()
            : archive.signatures;
    if (ours == null
        || theirs == null
        || ours.length == 0
        || !new HashSet<>(Arrays.asList(ours)).equals(new HashSet<>(Arrays.asList(theirs)))) {
      throw new IOException("Update signing key does not match this app.");
    }
  }
}
