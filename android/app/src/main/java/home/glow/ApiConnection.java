package home.glow;

import android.content.Context;
import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import javax.net.ssl.HttpsURLConnection;

/** Keeps the signed old route usable only while the new node's public DNS starts. */
final class ApiConnection {
  static HttpsURLConnection open(Context context, String host, String path) throws IOException {
    host = ApiEndpoint.normalizeHost(host);
    boolean verified =
        context.getSharedPreferences("connection", 0).getBoolean("dedicatedVerified", false);
    boolean resolves = true;
    if (host.equals(ApiEndpoint.TAILSCALE_HOST) && !verified) {
      try {
        InetAddress.getAllByName(host);
      } catch (UnknownHostException e) {
        resolves = false;
      }
    }
    String target = ApiEndpoint.migrationHost(host, verified, resolves);
    return (HttpsURLConnection) ApiEndpoint.url(target, path).openConnection();
  }

  static void noteDedicated(Context context, HttpsURLConnection connection) {
    if (connection.getURL().getHost().equals(ApiEndpoint.TAILSCALE_HOST)
        && "dedicated".equals(connection.getHeaderField("X-Home-Glow-Endpoint"))) {
      context
          .getSharedPreferences("connection", 0)
          .edit()
          .putBoolean("dedicatedVerified", true)
          .apply();
    }
  }
}
