package home.glow;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.os.*;
import java.io.*;
import java.nio.file.*;
import java.util.concurrent.Executors;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONObject;

/** Download continues if the screen locks. Completed files survive process death. */
public class UpdateService extends Service {
  static volatile String stage = "idle", detail = "";
  static volatile int progress = 0;
  private volatile boolean cancelled;
  private volatile boolean running;
  private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor();
  static final String CHANNEL = "home_glow_updates";
  static final int NOTICE = 4101, RESULT = 4102;

  @Override
  public IBinder onBind(Intent intent) {
    return null;
  }

  @Override
  public void onCreate() {
    super.onCreate();
    getSystemService(NotificationManager.class)
        .createNotificationChannel(
            new NotificationChannel(CHANNEL, "App updates", NotificationManager.IMPORTANCE_LOW));
  }

  private PendingIntent open() {
    return PendingIntent.getActivity(
        this,
        0,
        new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
  }

  private Notification notification(String text, boolean active) {
    Notification.Builder n =
        new Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Home Glow update")
            .setContentText(text)
            .setContentIntent(open())
            .setOnlyAlertOnce(true)
            .setOngoing(active);
    if (active) {
      PendingIntent stop =
          PendingIntent.getService(
              this,
              1,
              new Intent(this, UpdateService.class).setAction("cancel"),
              PendingIntent.FLAG_IMMUTABLE);
      n.setProgress(100, progress, false)
          .addAction(new Notification.Action.Builder(null, "Cancel", stop).build());
    } else n.setAutoCancel(true);
    return n.build();
  }

  private void notifySafely(int id, Notification notification) {
    if (Build.VERSION.SDK_INT < 33
        || checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
            == android.content.pm.PackageManager.PERMISSION_GRANTED) {
      getSystemService(NotificationManager.class).notify(id, notification);
    }
  }

  @Override
  public int onStartCommand(Intent intent, int flags, int id) {
    if (intent == null) {
      stopSelf();
      return START_NOT_STICKY;
    }
    if ("cancel".equals(intent.getAction())) {
      cancelled = true;
      if (!running) stopSelf();
      return START_NOT_STICKY;
    }
    if (running) return START_NOT_STICKY;
    running = true;
    cancelled = false;
    progress = 0;
    stage = "downloading";
    Notification n = notification("Downloading securely from your PC…", true);
    if (Build.VERSION.SDK_INT >= 29)
      startForeground(NOTICE, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
    else startForeground(NOTICE, n);
    String offer = intent.getStringExtra("offer");
    worker.execute(
        () -> {
          try {
            if (offer == null || offer.length() > 8192)
              throw new IOException("Invalid update offer.");
            UpdateProtocol.Offer next = new UpdateProtocol.Offer(new JSONObject(offer));
            String host =
                getSharedPreferences("connection", 0).getString("host", ApiEndpoint.TAILSCALE_HOST);
            download(host, next);
            stage = "ready";
            detail = "Version " + next.version + " is ready to install.";
          } catch (Exception e) {
            stage = "failed";
            detail =
                cancelled
                    ? "Download paused. Retry to resume."
                    : "Update download failed. Check your PC connection, then retry.";
          } finally {
            stopForeground(STOP_FOREGROUND_REMOVE);
            try {
              notifySafely(RESULT, notification(detail, false));
            } catch (SecurityException ignored) {
            }
            running = false;
            stopSelf();
          }
        });
    return START_NOT_STICKY;
  }

  private void download(String host, UpdateProtocol.Offer next) throws Exception {
    File part = new File(UpdateProtocol.folder(this), next.hash + ".part");
    // At most one partial download and one checked APK are retained.
    for (File f : UpdateProtocol.folder(this).listFiles()) {
      if (f.getName().endsWith(".part") && !f.equals(part)) f.delete();
    }
    long offset = part.length();
    if (offset > next.bytes) {
      part.delete();
      offset = 0;
    }
    if (offset < next.bytes) {
      HttpsURLConnection c = UpdateProtocol.connect(this, host, next.path);
      try {
        if (offset > 0) c.setRequestProperty("Range", "bytes=" + offset + "-");
        int code = c.getResponseCode();
        if (code == 200) offset = 0;
        else if (code != 206
            || offset == 0
            || !("bytes " + offset + "-" + (next.bytes - 1) + "/" + next.bytes)
                .equals(c.getHeaderField("Content-Range"))) {
          throw new IOException("Update server did not return the requested file.");
        }
        if (c.getContentLengthLong() != next.bytes - offset)
          throw new IOException("Unexpected update size.");
        long done = offset, last = 0;
        try (InputStream in = c.getInputStream();
            FileOutputStream out = new FileOutputStream(part, offset > 0)) {
          byte[] buffer = new byte[16384];
          int count;
          while ((count = in.read(buffer)) != -1) {
            if (cancelled || Thread.currentThread().isInterrupted())
              throw new IOException("Paused");
            done += count;
            if (done > next.bytes) throw new IOException("Too many update bytes.");
            out.write(buffer, 0, count);
            progress = (int) (done * 100 / next.bytes);
            if (SystemClock.elapsedRealtime() - last > 500) {
              last = SystemClock.elapsedRealtime();
              notifySafely(NOTICE, notification("Downloading… " + progress + "%", true));
            }
          }
          out.getFD().sync();
        }
      } finally {
        c.disconnect();
      }
    }
    stage = "verifying";
    try {
      UpdateProtocol.verify(this, part, next);
    } catch (Exception e) {
      part.delete();
      throw e;
    }
    if (cancelled) throw new IOException("Paused");
    Files.move(
        part.toPath(), UpdateProtocol.ready(this).toPath(), StandardCopyOption.REPLACE_EXISTING);
    File metadata = new File(UpdateProtocol.folder(this), "ready.json.tmp");
    try (FileOutputStream out = new FileOutputStream(metadata)) {
      out.write(next.json.toString().getBytes("UTF-8"));
      out.getFD().sync();
    }
    Files.move(
        metadata.toPath(),
        UpdateProtocol.metadata(this).toPath(),
        StandardCopyOption.REPLACE_EXISTING);
  }

  @Override
  public void onTimeout(int startId, int type) {
    cancelled = true;
    stopForeground(STOP_FOREGROUND_REMOVE);
    stopSelf();
  }

  @Override
  public void onDestroy() {
    cancelled = true;
    worker.shutdownNow();
    super.onDestroy();
  }
}
