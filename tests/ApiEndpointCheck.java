package home.glow;

import java.io.IOException;

/** Runs on the host JVM: the endpoint policy has no Android dependencies. */
public class ApiEndpointCheck {
  private static void equal(Object expected, Object actual) {
    if (!expected.equals(actual)) throw new AssertionError(actual + " != " + expected);
  }
  public static void main(String[] args) throws Exception {
    String stable = ApiEndpoint.TAILSCALE_HOST;
    equal(stable, ApiEndpoint.normalizeHost("https://" + stable + "/"));
    equal(ApiEndpoint.LEGACY_TAILSCALE_HOST, ApiEndpoint.normalizeHost("https://" + ApiEndpoint.LEGACY_TAILSCALE_HOST));
    equal("https://" + stable + "/v1/state", ApiEndpoint.url(stable, "/v1/state").toString());
    equal("https://192.168.1.100:8443/v1/light", ApiEndpoint.url("192.168.1.100", "/v1/light").toString());
    equal("192.168.1.100", ApiEndpoint.normalizeHost("https://192.168.1.100:8443"));
    equal(ApiEndpoint.LEGACY_TAILSCALE_HOST,ApiEndpoint.migrationHost(stable,false,false));
    equal(stable,ApiEndpoint.migrationHost(stable,false,true));
    equal(stable,ApiEndpoint.migrationHost(stable,true,false));
    equal("192.168.1.100",ApiEndpoint.migrationHost("192.168.1.100",false,false));
    for (String bad : new String[]{"http://"+stable, stable+".attacker.invalid", "attacker.invalid",
        "https://user:pass@"+stable, "https://"+stable+"/other", "https://"+stable+"?token=secret",
        "https://"+stable+":8443", "https://192.168.1.100:443", "192.168.0.999", "192.168.000.67",
        "8.8.8.8", "127.0.0.1", "other-app.example.ts.net", "https://"+stable+"#other"}) {
      try { ApiEndpoint.normalizeHost(bad); throw new AssertionError("Accepted " + bad); }
      catch (IOException expected) { }
    }
    for (String path : new String[]{"https://attacker.invalid/", "//attacker.invalid", "/../private", "/v1/app/apk/not-a-hash"}) {
      try { ApiEndpoint.url(stable,path); throw new AssertionError("Accepted path " + path); }
      catch (IOException expected) { }
    }
    System.out.println("PASS: stable and LAN URLs accepted; foreign origins, cleartext, credentials, malformed IPs and unsafe paths rejected.");
  }
}
