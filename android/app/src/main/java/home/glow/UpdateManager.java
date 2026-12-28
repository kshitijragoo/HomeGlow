package home.glow;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.widget.*;
import java.util.HashSet;
import java.util.concurrent.Executors;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONObject;

/** Quiet automatic checks/downloads, visible install action and manual retry. */
final class UpdateManager {
  private final Activity activity;
  private final TextView entry;
  private final Handler handler = new Handler(Looper.getMainLooper());
  private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor();
  private final HashSet<String> attempted = new HashSet<>();
  private UpdateProtocol.Offer offer;
  private boolean checking, resumed, destroyed, reached;
  private long lastCheck;
  private String message = "";
  private String lastBanner = "";
  private final Runnable pulse =
      new Runnable() {
        public void run() {
          if (!resumed || destroyed) return;
          render();
          handler.postDelayed(this, 1000);
        }
      };

  UpdateManager(Activity activity, TextView entry) {
    this.activity = activity;
    this.entry = entry;
    entry.setOnClickListener(v -> show());
    render();
  }

  private android.content.SharedPreferences prefs() {
    return activity.getSharedPreferences("updates", 0);
  }

  private void ui(Runnable task) {
    activity.runOnUiThread(
        () -> {
          if (!destroyed && !activity.isDestroyed()) task.run();
        });
  }

  void resume() {
    resumed = true;
    handler.removeCallbacks(pulse);
    pulse.run();
    if (prefs().getBoolean("waitingInstall", false)) {
      prefs().edit().putBoolean("waitingInstall", false).apply();
      if (activity.getPackageManager().canRequestPackageInstalls()) install();
    }
    check(false);
  }

  void pause() {
    resumed = false;
    handler.removeCallbacks(pulse);
  }

  void close() {
    destroyed = true;
    pause();
    worker.shutdownNow();
  }

  void connected() {
    if (!reached) {
      reached = true;
      lastCheck = 0;
      check(false);
    }
  }

  private boolean active() {
    return UpdateService.stage.equals("downloading") || UpdateService.stage.equals("verifying");
  }

  private void render() {
    if (active())
      entry.setText(
          UpdateService.stage.equals("verifying")
              ? "Verifying update…"
              : "Downloading update · " + UpdateService.progress + "%");
    else if (UpdateProtocol.saved(activity) != null) entry.setText("Update ready · Tap to install");
    else if (!message.isEmpty()) entry.setText(message);
    else if (UpdateService.stage.equals("failed")) entry.setText("Update paused · Tap to retry");
    else if (offer != null) entry.setText("Update available · " + offer.version);
    else {
      try {
        entry.setText(
            "Home Glow "
                + activity
                    .getPackageManager()
                    .getPackageInfo(activity.getPackageName(), 0)
                    .versionName
                + " · Updates");
      } catch (Exception ignored) {
        entry.setText("App updates");
      }
    }
    entry.setContentDescription(entry.getText() + ". Open update settings");
    String banner =
        active()
                || UpdateProtocol.saved(activity) != null
                || offer != null
                || UpdateService.stage.equals("failed")
            ? entry.getText().toString()
            : "";
    if (activity instanceof MainActivity && !banner.equals(lastBanner)) {
      lastBanner = banner;
      MainActivity main = (MainActivity) activity;
      if (banner.isEmpty()) main.hideUpdateBanner();
      else
        main.showUpdateBanner(
            banner,
            UpdateProtocol.saved(activity) != null ? "Install" : "Updates",
            v -> {
              if (UpdateProtocol.saved(activity) != null) install();
              else show();
            });
    }
  }

  void check(boolean manual) {
    if (checking
        || active()
        || (!manual && SystemClock.elapsedRealtime() - lastCheck < 600000 && lastCheck != 0))
      return;
    checking = true;
    lastCheck = SystemClock.elapsedRealtime();
    if (manual) {
      message = "Checking for updates…";
      render();
    }
    final String host =
        activity
            .getSharedPreferences("connection", 0)
            .getString("host", ApiEndpoint.TAILSCALE_HOST);
    worker.execute(
        () -> {
          HttpsURLConnection c = null;
          try {
            c = UpdateProtocol.connect(activity, host, "/v1/app/version");
            if (c.getResponseCode() != 200) throw new java.io.IOException("Cannot check updates");
            JSONObject manifest = new JSONObject(UpdateProtocol.readSmall(c.getInputStream()));
            ApiConnection.noteDedicated(activity, c);
            UpdateProtocol.Offer next =
                manifest.optBoolean("available") ? new UpdateProtocol.Offer(manifest) : null;
            if (next != null && next.build <= UpdateProtocol.installedBuild(activity)) next = null;
            final UpdateProtocol.Offer found = next;
            ui(
                () -> {
                  checking = false;
                  offer = found;
                  message =
                      manual && found == null
                          ? (manifest.optBoolean("available")
                              ? "You’re up to date"
                              : "No update has been published")
                          : "";
                  render();
                  if (found != null
                      && prefs().getBoolean("automatic", true)
                      && resumed
                      && !attempted.contains(found.hash)
                      && (UpdateProtocol.saved(activity) == null
                          || UpdateProtocol.saved(activity).build < found.build)) {
                    startDownload(false);
                  }
                });
          } catch (Exception e) {
            ui(
                () -> {
                  checking = false;
                  if (manual) {
                    message = "Couldn’t check · Check PC connection";
                    render();
                    Toast.makeText(
                            activity,
                            "Check your PC connection and pairing token to check for" + " updates.",
                            Toast.LENGTH_LONG)
                        .show();
                  }
                });
          } finally {
            if (c != null) c.disconnect();
          }
        });
  }

  private void startDownload(boolean manual) {
    if (offer == null || active() || !resumed) return;
    attempted.add(offer.hash);
    message = "";
    if (manual
        && Build.VERSION.SDK_INT >= 33
        && activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED) {
      activity.requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, 4101);
    }
    try {
      activity.startForegroundService(
          new Intent(activity, UpdateService.class).putExtra("offer", offer.json.toString()));
    } catch (RuntimeException e) {
      message = "Download paused · Tap to retry";
    }
    render();
  }

  void show() {
    LinearLayout form = new LinearLayout(activity);
    form.setOrientation(LinearLayout.VERTICAL);
    int padding = (int) (24 * activity.getResources().getDisplayMetrics().density);
    form.setPadding(padding, padding / 2, padding, 0);
    TextView description = new TextView(activity);
    UpdateProtocol.Offer ready = UpdateProtocol.saved(activity);
    String text =
        ready != null
            ? "Version "
                + ready.version
                + " is downloaded and verified. Install it when you’re ready."
            : active()
                ? "Downloading securely from your PC. You can keep using the lights."
                : UpdateService.stage.equals("failed")
                    ? UpdateService.detail
                    : offer != null
                        ? "Version " + offer.version + " is available from your PC."
                        : "Checks happen when you open the app. Downloads are"
                            + " verified before Android asks you to install.";
    description.setText(text);
    form.addView(description);
    CheckBox auto = new CheckBox(activity);
    auto.setText("Download updates automatically");
    auto.setChecked(prefs().getBoolean("automatic", true));
    form.addView(auto);
    auto.setOnCheckedChangeListener(
        (button, checked) -> {
          prefs().edit().putBoolean("automatic", checked).apply();
          if (checked) {
            if (offer != null) startDownload(true);
            else check(true);
          }
        });
    AlertDialog.Builder dialog =
        new AlertDialog.Builder(activity)
            .setTitle("App updates")
            .setView(form)
            .setNegativeButton("Close", null)
            .setNeutralButton("Check now", (d, w) -> check(true));
    if (ready != null) dialog.setPositiveButton("Install update", (d, w) -> install());
    else if (offer != null && !active())
      dialog.setPositiveButton("Download update", (d, w) -> startDownload(true));
    else if (active())
      dialog.setPositiveButton(
          "Pause download",
          (d, w) ->
              activity.startService(new Intent(activity, UpdateService.class).setAction("cancel")));
    dialog.show();
  }

  private void install() {
    if (active()) return;
    UpdateProtocol.Offer ready = UpdateProtocol.saved(activity);
    if (ready == null) {
      message = "Update file missing · Download again";
      render();
      return;
    }
    message = "Checking update…";
    render();
    worker.execute(
        () -> {
          try {
            UpdateProtocol.verify(activity, UpdateProtocol.ready(activity), ready);
            ui(
                () -> {
                  if (!resumed) {
                    message = "Update ready · Tap to install";
                    render();
                    return;
                  }
                  if (!activity.getPackageManager().canRequestPackageInstalls()) {
                    prefs().edit().putBoolean("waitingInstall", true).apply();
                    activity.startActivity(
                        new Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + activity.getPackageName())));
                    return;
                  }
                  Uri uri =
                      Uri.parse("content://" + activity.getPackageName() + ".updates/ready.apk");
                  Intent installer =
                      new Intent(Intent.ACTION_VIEW)
                          .setDataAndType(uri, "application/vnd.android.package-archive")
                          .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                  installer.setClipData(ClipData.newRawUri("Home Glow update", uri));
                  try {
                    activity.startActivity(installer);
                  } catch (RuntimeException e) {
                    message = "Android installer could not open";
                    render();
                  }
                });
          } catch (Exception e) {
            UpdateProtocol.metadata(activity).delete();
            UpdateProtocol.ready(activity).delete();
            ui(
                () -> {
                  message = "Verification failed · Download again";
                  render();
                });
          }
        });
  }
}
