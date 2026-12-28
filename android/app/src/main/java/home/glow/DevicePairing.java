package home.glow;

import android.app.*;
import android.content.Context;
import android.text.InputFilter;
import android.text.InputType;
import android.widget.*;
import java.io.OutputStream;
import java.util.concurrent.Executors;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONObject;

/** One local approval step before public access is enabled for the owner's phone. */
final class DevicePairing {
  static void show(Activity activity, Runnable ready) {
    LinearLayout form = new LinearLayout(activity);
    form.setOrientation(LinearLayout.VERTICAL);
    int padding = (int) (24 * activity.getResources().getDisplayMetrics().density);
    form.setPadding(padding, padding / 2, padding, 0);
    TextView hint = new TextView(activity);
    hint.setText(
        "Join home Wi-Fi for this one-time approval. Enter the 8-digit code from your PC. After"
            + " approval, you won’t need Tailscale open on your phone.");
    form.addView(hint);
    EditText code = new EditText(activity);
    code.setSingleLine();
    code.setHint("8-digit approval code");
    code.setInputType(InputType.TYPE_CLASS_NUMBER);
    code.setFilters(new InputFilter[] {new InputFilter.LengthFilter(8)});
    form.addView(code);
    AlertDialog dialog =
        new AlertDialog.Builder(activity)
            .setTitle("Authorize this phone")
            .setView(form)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Authorize", null)
            .create();
    dialog.setOnShowListener(
        d ->
            dialog
                .getButton(-1)
                .setOnClickListener(
                    v -> {
                      String entered = code.getText().toString().trim();
                      if (!entered.matches("[0-9]{8}")) {
                        code.setError("Enter all 8 digits");
                        return;
                      }
                      dialog.dismiss();
                      submit(activity, entered, ready);
                    }));
    dialog.show();
  }

  private static void submit(Activity activity, String code, Runnable ready) {
    AlertDialog progress =
        new AlertDialog.Builder(activity)
            .setTitle("Authorizing this phone…")
            .setMessage("Checking your approval on the PC.")
            .setCancelable(false)
            .create();
    progress.show();
    var worker = Executors.newSingleThreadExecutor();
    worker.execute(
        () -> {
          HttpsURLConnection c = null;
          try {
            String host =
                activity
                    .getSharedPreferences("connection", Context.MODE_PRIVATE)
                    .getString("lan_host", ApiEndpoint.LEGACY_LAN_HOST);
            JSONObject body =
                new JSONObject().put("code", code).put("publicKey", DeviceIdentity.publicKey());
            byte[] data = body.toString().getBytes("UTF-8");
            c = (HttpsURLConnection) ApiEndpoint.url(host, "/v1/phone/enroll").openConnection();
            c.setConnectTimeout(6000);
            c.setReadTimeout(25000);
            c.setInstanceFollowRedirects(false);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setFixedLengthStreamingMode(data.length);
            c.setRequestProperty("Authorization", "Bearer " + SecretStore.read(activity));
            c.setRequestProperty("Content-Type", "application/json");
            DeviceIdentity.sign(c, "POST", "/v1/phone/enroll", data);
            try (OutputStream out = c.getOutputStream()) {
              out.write(data);
            }
            int status = c.getResponseCode();
            JSONObject reply =
                new JSONObject(
                    UpdateProtocol.readSmall(
                        status == 200 ? c.getInputStream() : c.getErrorStream()));
            if (status != 200 || !reply.optBoolean("approved"))
              throw new java.io.IOException(reply.optString("error", "Phone approval failed."));
            boolean publicReady = reply.optBoolean("publicReady");
            activity.runOnUiThread(
                () -> {
                  if (activity.isDestroyed()) return;
                  progress.dismiss();
                  if (publicReady) {
                    Toast.makeText(activity, "This phone is approved.", Toast.LENGTH_LONG).show();
                    ready.run();
                  } else
                    new AlertDialog.Builder(activity)
                        .setTitle("Phone approved")
                        .setMessage(
                            "The PC still needs to enable the secure internet address. Your phone"
                                + " key was saved.")
                        .setPositiveButton("OK", null)
                        .show();
                });
          } catch (Exception e) {
            String message =
                e instanceof java.net.ConnectException
                        || e instanceof java.net.SocketTimeoutException
                    ? "Join home Wi-Fi and check that the PC is on. Initial approval is local."
                    : e.getMessage();
            activity.runOnUiThread(
                () -> {
                  if (activity.isDestroyed()) return;
                  progress.dismiss();
                  new AlertDialog.Builder(activity)
                      .setTitle("Couldn’t authorize this phone")
                      .setMessage(
                          message == null ? "Check the approval code and home Wi-Fi." : message)
                      .setPositiveButton("OK", null)
                      .show();
                });
          } finally {
            if (c != null) c.disconnect();
            worker.shutdown();
          }
        });
  }
}
