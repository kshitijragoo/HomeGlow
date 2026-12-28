package home.glow;

import java.io.IOException;
import java.net.URI;
import java.net.URL;
import java.util.Locale;

/** A stable PC identity, with explicit support for the older private-LAN address. */
final class ApiEndpoint {
  static final String TAILSCALE_HOST = BuildConfig.HOME_GLOW_HOST;
  static final String LEGACY_TAILSCALE_HOST = BuildConfig.LEGACY_HOME_GLOW_HOST;
  static final String LEGACY_LAN_HOST = BuildConfig.HOME_GLOW_LAN_HOST;

  static String normalizeHost(String value) throws IOException {
    try {
      String text = value.trim();
      URI uri = new URI(text.contains("://") ? text : "https://" + text);
      if (!"https".equals(uri.getScheme())
          || uri.getUserInfo() != null
          || uri.getQuery() != null
          || uri.getFragment() != null
          || (uri.getPath() != null && !uri.getPath().isEmpty() && !uri.getPath().equals("/"))
          || uri.getHost() == null) {
        throw new IOException("Use the PC’s HTTPS address.");
      }
      String host = uri.getHost().toLowerCase(Locale.ROOT);
      if (host.equals(TAILSCALE_HOST) || host.equals(LEGACY_TAILSCALE_HOST)) {
        if (uri.getPort() != -1 && uri.getPort() != 443)
          throw new IOException("Use HTTPS port 443.");
        return host;
      }
      String[] parts = host.split("\\.");
      if (parts.length != 4)
        throw new IOException("Use this PC’s Tailscale address or a private home IP.");
      int[] octets = new int[4];
      for (int i = 0; i < 4; i++) {
        if (!parts[i].matches("0|[1-9][0-9]{0,2}")) throw new IOException("Invalid home IP.");
        octets[i] = Integer.parseInt(parts[i]);
        if (octets[i] > 255) throw new IOException("Invalid home IP.");
      }
      if (!(octets[0] == 10
              || (octets[0] == 192 && octets[1] == 168)
              || (octets[0] == 172 && octets[1] >= 16 && octets[1] <= 31))
          || (uri.getPort() != -1 && uri.getPort() != 8443))
        throw new IOException("Use this PC’s Tailscale address or private home IP.");
      return host;
    } catch (java.net.URISyntaxException | IllegalArgumentException e) {
      throw new IOException("Invalid PC address.", e);
    }
  }

  static URL url(String host, String path) throws IOException {
    host = normalizeHost(host);
    if (!(path.equals("/v1/phone/enroll")
        || path.equals("/v1/state")
        || path.equals("/v1/light")
        || path.equals("/v1/app/version")
        || path.matches("/v1/app/apk/[a-f0-9]{64}"))) {
      throw new IOException("Invalid API path.");
    }
    return new URL(
        "https://"
            + host
            + ((host.equals(TAILSCALE_HOST) || host.equals(LEGACY_TAILSCALE_HOST)) ? "" : ":8443")
            + path);
  }

  static String migrationHost(String host, boolean dedicatedVerified, boolean dedicatedResolves)
      throws IOException {
    host = normalizeHost(host);
    if (host.equals(TAILSCALE_HOST) && !dedicatedVerified && !dedicatedResolves)
      return LEGACY_TAILSCALE_HOST;
    return host;
  }
}
