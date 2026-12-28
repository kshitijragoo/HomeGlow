package home.glow;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.os.Bundle;
import java.io.File;
import java.io.IOException;
import org.json.JSONObject;

/** Device tests use build 1 plus build 2 fixtures signed by matching/different keys. */
public class UpdaterSecurityTests extends Instrumentation {
  @Override
  public void onCreate(Bundle arguments) {
    super.onCreate(arguments);
    start();
  }

  interface Check {
    void run() throws Exception;
  }

  private void rejects(Check check, String label) throws Exception {
    try {
      check.run();
    } catch (IOException expected) {
      return;
    }
    throw new AssertionError(label + " was accepted");
  }

  private UpdateProtocol.Offer offer(File file, int build) throws Exception {
    String digest = UpdateProtocol.sha256(file);
    JSONObject json = new JSONObject();
    json.put("buildNumber", build)
        .put("version", "test")
        .put("bytes", file.length())
        .put("sha256", digest)
        .put("url", "/v1/app/apk/" + digest);
    return new UpdateProtocol.Offer(json);
  }

  @Override
  public void onStart() {
    Bundle report = new Bundle();
    try {
      Context c = getTargetContext();
      File valid = new File(c.getFilesDir(), "valid-update.apk");
      File foreign = new File(c.getFilesDir(), "foreign-update.apk");
      UpdateProtocol.Offer good = offer(valid, 2);
      UpdateProtocol.verify(c, valid, good);
      rejects(() -> UpdateProtocol.verify(c, foreign, offer(foreign, 2)), "Different signing key");
      rejects(() -> UpdateProtocol.verify(c, valid, offer(valid, 3)), "Wrong build number");
      JSONObject tampered = new JSONObject(good.json.toString());
      String zeros = new String(new char[64]).replace('\0', '0');
      tampered.put("sha256", zeros).put("url", "/v1/app/apk/" + zeros);
      rejects(
          () -> UpdateProtocol.verify(c, valid, new UpdateProtocol.Offer(tampered)),
          "Wrong SHA-256");
      JSONObject redirect =
          new JSONObject(good.json.toString()).put("url", "https://attacker.invalid/app.apk");
      rejects(() -> new UpdateProtocol.Offer(redirect), "Cross-origin download");
      JSONObject oversized =
          new JSONObject(good.json.toString()).put("bytes", UpdateProtocol.MAX_BYTES + 1);
      rejects(() -> new UpdateProtocol.Offer(oversized), "Oversized download");
      report.putString(
          "stream",
          "PASS: valid signed update; rejected foreign signer, wrong version, hash mismatch,"
              + " cross-origin URL and oversized payload.\n");
      finish(Activity.RESULT_OK, report);
    } catch (Throwable e) {
      report.putString("stream", "FAIL: " + e + "\n");
      finish(Activity.RESULT_CANCELED, report);
    }
  }
}
