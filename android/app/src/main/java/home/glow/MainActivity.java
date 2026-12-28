package home.glow;

import android.app.*;
import android.content.*;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.Locale;
import java.util.concurrent.Executors;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONObject;

public class MainActivity extends Activity {
  final int bg = 0xFF14110F,
      panel = 0xFF1E1916,
      raised = 0xFF2A231F,
      line = 0xFF3A302A,
      ink = 0xFFF7EFE5,
      muted = 0xFFB8AA9A,
      faint = 0xFF8C7F72,
      accent = 0xFFF2B47E,
      good = 0xFF8ED6A5,
      warn = 0xFFF0C46C,
      bad = 0xFFF08B7B;
  static final int LINK_UNPAIRED = 0, LINK_CONNECTING = 1, LINK_OK = 2, LINK_ERROR = 3;
  static final int[] RAINBOW = {0xFFFF5555, 0xFFFFC657, 0xFF78E99D, 0xFF65B6FF, 0xFFC38AFF};
  static final String[] SCENE_NAMES = {"Sleep", "Original", "Blue", "Mint"},
      SCENE_KEYS = {"sleep", "original", "blue", "mint"},
      SCENE_COLOURS = {"FF3500", "FF6060", "407BFF", "70FFD0"},
      PALETTE = {"FF3500", "FF9A40", "FFE8B3", "70FFD0", "407BFF", "B58AFF"};
  LinearLayout content, updateSlot;
  TextView pill, nowLabel, nowTitle, nowDetail, message, badge, hex, output, percent;
  SeekBar brightness;
  ColorWheelView wheel;
  SwatchView nowSwatch, draftSwatch;
  Button apply;
  UpdateManager updates;
  final java.util.ArrayList<View> sceneViews = new java.util.ArrayList<>();
  final Typeface medium = Typeface.create("sans-serif-medium", Typeface.NORMAL),
      mono = Typeface.create("monospace", Typeface.NORMAL);
  String color = "FF3500", host = ApiEndpoint.TAILSCALE_HOST;
  double level = 9.4;
  // Draft is what the controls show; applied* is the last state the PC reported as checked.
  boolean busy = false, draftEdited = false, appliedKnown = false, stale = false;
  boolean appliedAnimated = false;
  String appliedColor = "", appliedPreset = "", appliedOutput = "", busyText = "";
  double appliedLevel = 0;
  long appliedAt = 0;
  int link = LINK_UNPAIRED;
  final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor();
  final java.util.ArrayList<View> controls = new java.util.ArrayList<>();

  int dp(float n) {
    return (int) (getResources().getDisplayMetrics().density * n + .5f);
  }

  @Override
  public void onCreate(Bundle b) {
    super.onCreate(b);
    host = getSharedPreferences("connection", 0).getString("host", host);
    if (host.equals(ApiEndpoint.LEGACY_TAILSCALE_HOST)) {
      host = ApiEndpoint.TAILSCALE_HOST;
      getSharedPreferences("connection", 0).edit().putString("host", host).apply();
    }
    if (!host.equals(ApiEndpoint.TAILSCALE_HOST)
        && !host.equals(ApiEndpoint.LEGACY_TAILSCALE_HOST)) {
      getSharedPreferences("connection", 0).edit().putString("lan_host", host).apply();
    }
    if (!getSharedPreferences("connection", 0).getBoolean("stableAddressMigrated", false)) {
      if (host.equals(ApiEndpoint.LEGACY_LAN_HOST)) host = ApiEndpoint.TAILSCALE_HOST;
      getSharedPreferences("connection", 0)
          .edit()
          .putString("host", host)
          .putBoolean("stableAddressMigrated", true)
          .apply();
    }
    if (b != null) {
      color = b.getString("color", color);
      level = b.getDouble("level", level);
      draftEdited = b.getBoolean("edited", false);
    }
    getWindow().setStatusBarColor(bg);
    getWindow().setNavigationBarColor(bg);
    ScrollView scroll = new ScrollView(this);
    scroll.setFillViewport(true);
    scroll.setBackgroundColor(bg);
    content = new LinearLayout(this);
    content.setOrientation(LinearLayout.VERTICAL);
    content.setPadding(dp(18), dp(4), dp(18), dp(24));
    scroll.addView(content);
    scroll.setOnApplyWindowInsetsListener(
        (v, insets) -> {
          if (android.os.Build.VERSION.SDK_INT >= 30) {
            android.graphics.Insets sys = insets.getInsets(WindowInsets.Type.systemBars());
            v.setPadding(sys.left, sys.top, sys.right, sys.bottom);
          } else {
            v.setPadding(
                insets.getSystemWindowInsetLeft(),
                insets.getSystemWindowInsetTop(),
                insets.getSystemWindowInsetRight(),
                insets.getSystemWindowInsetBottom());
          }
          return insets;
        });
    setContentView(scroll);
    buildTopBar();
    updateSlot = new LinearLayout(this);
    updateSlot.setOrientation(LinearLayout.VERTICAL);
    updateSlot.setVisibility(View.GONE);
    content.addView(updateSlot);
    gap(6);
    buildNowCard();
    gap(18);
    buildScenes();
    gap(18);
    buildColourCard();
    gap(18);
    TextView foot = text("FANS + RAM  ·  SECURE CONNECTION", 10, faint);
    foot.setLetterSpacing(.12f);
    foot.setGravity(Gravity.CENTER);
    content.addView(foot);
    gap(4);
    TextView note = text("Preview a colour, then apply it to your lights.", 11, faint);
    note.setGravity(Gravity.CENTER);
    content.addView(note);
    TextView updateEntry = text("App updates", 12, muted);
    updateEntry.setGravity(Gravity.CENTER);
    updateEntry.setMinimumHeight(dp(48));
    updateEntry.setFocusable(true);
    content.addView(updateEntry);
    updates = new UpdateManager(this, updateEntry);
    setDraft(color, level, true);
    renderApplied();
    try {
      if (!SecretStore.read(this).isEmpty()) request(null);
      else setMessage("Tap the settings button above to pair with your PC.", false);
    } catch (Exception e) {
      error("Please enter your pairing token again.");
    }
  }

  @Override
  protected void onSaveInstanceState(Bundle out) {
    super.onSaveInstanceState(out);
    out.putString("color", color);
    out.putDouble("level", level);
    out.putBoolean("edited", draftEdited);
  }

  @Override
  protected void onResume() {
    super.onResume();
    if (updates != null) updates.resume();
  }

  @Override
  protected void onPause() {
    if (updates != null) updates.pause();
    super.onPause();
  }

  @Override
  protected void onDestroy() {
    if (updates != null) updates.close();
    super.onDestroy();
    worker.shutdownNow();
  }

  // ---- Layout ----

  void buildTopBar() {
    LinearLayout top = row();
    top.setMinimumHeight(dp(56));
    TextView brand = text("Home Glow", 21, ink);
    brand.setTypeface(medium);
    brand.setSingleLine();
    brand.setEllipsize(TextUtils.TruncateAt.END);
    top.addView(brand, new LinearLayout.LayoutParams(0, -2, 1));
    ImageButton refresh = iconButton(R.drawable.ic_refresh, "Check lighting on PC");
    refresh.setOnClickListener(v -> request(null));
    controls.add(refresh);
    top.addView(refresh, new LinearLayout.LayoutParams(dp(48), dp(48)));
    ImageButton settings = iconButton(R.drawable.ic_tune, "Connection settings");
    settings.setOnClickListener(v -> settings());
    LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(dp(48), dp(48));
    slp.leftMargin = dp(4);
    top.addView(settings, slp);
    content.addView(top);
  }

  void buildNowCard() {
    LinearLayout card = card();
    LinearLayout head = row();
    nowLabel = label("ON YOUR PC");
    head.addView(nowLabel, new LinearLayout.LayoutParams(0, -2, 1));
    pill = text("", 12, muted);
    pill.setTypeface(medium);
    pill.setPadding(dp(10), dp(4), dp(12), dp(4));
    pill.setBackground(outline(raised, 99, line));
    head.addView(pill);
    card.addView(head);
    gapIn(card, 12);
    LinearLayout body = row();
    nowSwatch = new SwatchView(false);
    body.addView(nowSwatch, new LinearLayout.LayoutParams(dp(52), dp(52)));
    LinearLayout words = column();
    words.setPadding(dp(14), 0, dp(10), 0);
    nowTitle = text("", 19, ink);
    nowTitle.setTypeface(medium);
    words.addView(nowTitle);
    nowDetail = text("", 13, muted);
    words.addView(nowDetail);
    body.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
    Button off = pillButton("Off", false);
    Drawable icon = getDrawable(R.drawable.ic_power).mutate();
    icon.setTint(ink);
    icon.setBounds(0, 0, dp(18), dp(18));
    off.setCompoundDrawablesRelative(icon, null, null, null);
    off.setCompoundDrawablePadding(dp(6));
    off.setContentDescription("Turn all lights off");
    off.setOnClickListener(v -> send(newBody("preset", "off")));
    controls.add(off);
    body.addView(off, new LinearLayout.LayoutParams(-2, -2));
    card.addView(body);
    message = text("", 12, muted);
    message.setPadding(0, dp(10), 0, 0);
    message.setVisibility(View.GONE);
    card.addView(message);
    content.addView(card);
  }

  void buildScenes() {
    LinearLayout head = row();
    head.addView(label("SCENES"), new LinearLayout.LayoutParams(0, -2, 1));
    head.addView(text("Applies instantly", 12, faint));
    content.addView(head);
    gap(8);
    float scale = getResources().getConfiguration().fontScale;
    int width = getResources().getConfiguration().screenWidthDp;
    int perRow = scale >= 1.3f || width < 340 ? 2 : 4;
    LinearLayout r = null;
    for (int i = 0; i < SCENE_KEYS.length; i++) {
      if (i % perRow == 0) {
        if (r != null) gap(8);
        r = row();
        content.addView(r);
      }
      final String key = SCENE_KEYS[i];
      Button chip = pillButton(SCENE_NAMES[i], false);
      chip.setPadding(dp(8), dp(8), dp(8), dp(8));
      chip.setTextSize(13);
      chip.setSingleLine(true);
      chip.setTag(key);
      chip.setMinHeight(dp(52));
      GradientDrawable dot = new GradientDrawable();
      dot.setShape(GradientDrawable.OVAL);
      dot.setColor(Color.parseColor("#" + SCENE_COLOURS[i]));
      if (key.equals("original")) {
        dot.setOrientation(GradientDrawable.Orientation.LEFT_RIGHT);
        dot.setColors(RAINBOW);
      }
      dot.setStroke(dp(1), 0x33FFFFFF);
      dot.setBounds(0, 0, dp(12), dp(12));
      chip.setCompoundDrawablesRelative(dot, null, null, null);
      chip.setCompoundDrawablePadding(dp(6));
      chip.setContentDescription(
          key.equals("original") ? "Original rainbow scene" : SCENE_NAMES[i] + " scene");
      LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
      if (i % perRow > 0) lp.leftMargin = dp(8);
      r.addView(chip, lp);
      controls.add(chip);
      sceneViews.add(chip);
      chip.setOnClickListener(v -> send(newBody("preset", key)));
    }
  }

  void buildColourCard() {
    LinearLayout card = card();
    LinearLayout head = row();
    head.addView(label("CUSTOM COLOUR"), new LinearLayout.LayoutParams(0, -2, 1));
    badge = text("", 11, warn);
    badge.setTypeface(medium);
    badge.setPadding(dp(10), dp(3), dp(10), dp(3));
    head.addView(badge);
    card.addView(head);
    gapIn(card, 8);

    LinearLayout picker = row();
    wheel = new ColorWheelView(this);
    wheel.setColors(line, (panel & 0xFFFFFF) | 0xAA000000);
    wheel.setListener(
        (rgb, done) -> {
          color = String.format(Locale.ROOT, "%06X", rgb & 0xFFFFFF);
          draftEdited = true;
          preview();
        });
    controls.add(wheel);
    picker.addView(wheel, new LinearLayout.LayoutParams(0, -2, 1));

    LinearLayout side = column();
    side.setGravity(Gravity.CENTER_HORIZONTAL);
    side.setMinimumWidth(dp(108));
    draftSwatch = new SwatchView(true);
    side.addView(draftSwatch, new LinearLayout.LayoutParams(-1, dp(56)));
    gapIn(side, 8);
    hex = new Button(this);
    hex.setAllCaps(false);
    hex.setTextSize(16);
    hex.setTypeface(mono);
    hex.setTextColor(ink);
    hex.setMinHeight(dp(44));
    hex.setMinimumHeight(dp(44));
    hex.setMinWidth(0);
    hex.setMinimumWidth(0);
    hex.setPadding(dp(8), 0, dp(8), 0);
    hex.setStateListAnimator(null);
    hex.setBackground(ripple(outline(raised, 12, line)));
    hex.setOnClickListener(v -> customColor());
    controls.add(hex);
    side.addView(hex, new LinearLayout.LayoutParams(-1, -2));
    output = text("", 11, faint);
    output.setGravity(Gravity.CENTER);
    output.setPadding(0, dp(4), 0, dp(8));
    side.addView(output, new LinearLayout.LayoutParams(-1, -2));
    for (int rowStart = 0; rowStart < PALETTE.length; rowStart += 3) {
      LinearLayout dots = row();
      dots.setGravity(Gravity.CENTER);
      for (int i = rowStart; i < rowStart + 3; i++) {
        final String c = PALETTE[i];
        View sw = new View(this);
        sw.setContentDescription("Use colour " + c);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(Color.parseColor("#" + c));
        d.setStroke(dp(2), panel);
        sw.setBackground(new RippleDrawable(ColorStateList.valueOf(0x55FFFFFF), d, null));
        sw.setFocusable(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(32), dp(32));
        lp.setMargins(dp(2), dp(2), dp(2), dp(2));
        dots.addView(sw, lp);
        controls.add(sw);
        sw.setOnClickListener(
            v -> {
              draftEdited = true;
              setDraft(c, level, true);
            });
      }
      side.addView(dots);
    }
    LinearLayout.LayoutParams sideLp = new LinearLayout.LayoutParams(-2, -2);
    sideLp.leftMargin = dp(10);
    picker.addView(side, sideLp);
    card.addView(picker);
    gapIn(card, 12);

    LinearLayout br = row();
    br.addView(text("Brightness", 14, muted), new LinearLayout.LayoutParams(0, -2, 1));
    percent = text("", 16, ink);
    percent.setTypeface(medium);
    br.addView(percent);
    card.addView(br);
    LinearLayout slide = row();
    Button less = pillButton("−", false), more = pillButton("+", false);
    less.setTextSize(18);
    more.setTextSize(18);
    less.setContentDescription("Dimmer");
    more.setContentDescription("Brighter");
    less.setOnClickListener(v -> stepLevel(-1));
    more.setOnClickListener(v -> stepLevel(1));
    controls.add(less);
    controls.add(more);
    brightness = new SeekBar(this);
    brightness.setMax(1000);
    brightness.setContentDescription("Brightness");
    brightness.setProgressTintList(ColorStateList.valueOf(accent));
    brightness.setProgressBackgroundTintList(ColorStateList.valueOf(line));
    brightness.setThumbTintList(ColorStateList.valueOf(accent));
    controls.add(brightness);
    brightness.setOnSeekBarChangeListener(
        new SeekBar.OnSeekBarChangeListener() {
          public void onProgressChanged(SeekBar s, int p, boolean user) {
            if (user) {
              level = p / 10.0;
              draftEdited = true;
              preview();
            }
          }

          public void onStartTrackingTouch(SeekBar s) {}

          public void onStopTrackingTouch(SeekBar s) {}
        });
    slide.addView(less, new LinearLayout.LayoutParams(dp(48), dp(48)));
    slide.addView(brightness, new LinearLayout.LayoutParams(0, dp(48), 1));
    slide.addView(more, new LinearLayout.LayoutParams(dp(48), dp(48)));
    card.addView(slide);
    gapIn(card, 10);

    apply = pillButton("Apply to PC", true);
    apply.setMinHeight(dp(54));
    apply.setTextSize(15);
    card.addView(apply, new LinearLayout.LayoutParams(-1, -2));
    controls.add(apply);
    apply.setOnClickListener(
        v -> {
          try {
            JSONObject o = new JSONObject();
            o.put("color", color);
            o.put("brightness", level);
            send(o);
          } catch (Exception e) {
            error("Could not prepare colour.");
          }
        });
    content.addView(card);
  }

  // ---- Update hook (wired by UpdateManager) ----

  /**
   * Shows a compact banner under the top bar, e.g. "Update 1.2 ready" with an "Install" action.
   * Pass a null action label to show status text only. Safe to call from any thread.
   */
  public void showUpdateBanner(
      CharSequence status, CharSequence actionLabel, View.OnClickListener action) {
    runOnUiThread(
        () -> {
          if (updateSlot == null || isDestroyed()) return;
          updateSlot.removeAllViews();
          LinearLayout bar = row();
          bar.setPadding(dp(14), dp(8), dp(8), dp(8));
          bar.setBackground(outline(raised, 16, line));
          TextView t = text(status == null ? "" : status.toString(), 13, ink);
          bar.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
          if (actionLabel != null && action != null) {
            Button b = pillButton(actionLabel.toString(), true);
            b.setOnClickListener(action);
            bar.addView(b, new LinearLayout.LayoutParams(-2, -2));
          }
          updateSlot.addView(bar);
          updateSlot.setVisibility(View.VISIBLE);
        });
  }

  /** Hides the update banner. Safe to call from any thread. */
  public void hideUpdateBanner() {
    runOnUiThread(
        () -> {
          if (updateSlot == null) return;
          updateSlot.removeAllViews();
          updateSlot.setVisibility(View.GONE);
        });
  }

  /** Container below the top bar for a custom update view; GONE until something is shown. */
  public LinearLayout getUpdateSlot() {
    return updateSlot;
  }

  // ---- State ----

  JSONObject newBody(String k, String v) {
    JSONObject o = new JSONObject();
    try {
      o.put(k, v);
    } catch (Exception ignored) {
    }
    return o;
  }

  void setDraft(String c, double l, boolean syncWheel) {
    color = c.toUpperCase(Locale.ROOT);
    level = Math.max(0, Math.min(100, l));
    brightness.setProgress((int) Math.round(level * 10));
    if (syncWheel) wheel.setColor(rgb(color));
    preview();
  }

  void stepLevel(int direction) {
    double step = direction < 0 ? (level <= 10 ? .5 : 1) : (level < 10 ? .5 : 1);
    double next = Math.round((level + direction * step) * 10) / 10.0;
    draftEdited = true;
    setDraft(color, next, false);
  }

  boolean appliedOff() {
    return appliedKnown && !appliedAnimated && ("off".equals(appliedPreset) || appliedLevel == 0);
  }

  boolean dirty() {
    return !appliedKnown
        || appliedAnimated
        || appliedOff()
        || !color.equals(appliedColor)
        || Math.abs(level - appliedLevel) > .049;
  }

  void preview() {
    hex.setText("#" + color);
    hex.setContentDescription("Hex colour " + color + ". Tap to type an exact colour.");
    percent.setText(pct(level));
    output.setText(ColorWheelView.hueName(hsv(color)[0], hsv(color)[1]));
    draftSwatch.setContentDescription(
        "Draft "
            + ColorWheelView.hueName(hsv(color)[0], hsv(color)[1]).toLowerCase(Locale.ROOT)
            + " at "
            + pct(level)
            + (dirty() && appliedKnown ? ", different from the PC" : ""));
    draftSwatch.invalidate();
    renderDraftState();
  }

  void renderDraftState() {
    boolean changed = dirty();
    if (!appliedKnown) {
      badge.setText(link == LINK_OK ? "PC state unknown" : "Draft");
      badge.setTextColor(muted);
      badge.setBackground(outline(raised, 99, line));
    } else if (changed) {
      badge.setText("● Draft · not applied");
      badge.setTextColor(warn);
      badge.setBackground(
          outline((warn & 0xFFFFFF) | 0x1A000000, 99, (warn & 0xFFFFFF) | 0x55000000));
    } else {
      badge.setText(stale ? "Last applied" : "● Applied to PC");
      badge.setTextColor(good);
      badge.setBackground(
          outline((good & 0xFFFFFF) | 0x1A000000, 99, (good & 0xFFFFFF) | 0x55000000));
    }
    if (busy) apply.setText(busyText);
    else if (appliedOff()) apply.setText("Turn on with this colour");
    else if (!changed) apply.setText("✓  Applied · tap to resend");
    else apply.setText("Apply to PC");
    boolean primary = changed || busy;
    apply.setTextColor(primary ? bg : muted);
    apply.setBackground(ripple(primary ? shape(accent, 99) : outline(panel, 99, line)));
    apply.setContentDescription(
        busy ? busyText : apply.getText() + ", #" + color + " at " + pct(level));
  }

  void renderApplied() {
    String[] dot = {"○", "◌", "●", "●"},
        words = {"Not paired", "Connecting", "Connected", "Not connected"};
    int[] tones = {faint, muted, good, bad};
    SpannableString s = new SpannableString(dot[link] + "  " + words[link]);
    s.setSpan(new ForegroundColorSpan(tones[link]), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    pill.setText(s);
    pill.setContentDescription("Connection: " + words[link]);
    nowLabel.setText(stale && appliedKnown ? "LAST KNOWN" : "ON YOUR PC");
    if (appliedKnown) {
      if (appliedAnimated) {
        nowTitle.setText("Original · Rainbow");
        nowDetail.setText("Fans + RAM · Colour cycling" + time());
      } else if (appliedOff()) {
        nowTitle.setText("Lights off");
        nowDetail.setText("Fans and RAM set to black" + time());
      } else {
        nowTitle.setText(sceneName(appliedPreset) + " · " + pct(appliedLevel));
        nowDetail.setText("Fans + RAM" + time());
      }
    } else if (link == LINK_UNPAIRED) {
      nowTitle.setText("Not paired yet");
      nowDetail.setText("Connect to control fans and RAM.");
    } else if (link == LINK_OK) {
      nowTitle.setText("State unknown");
      nowDetail.setText("Choose a scene or apply a colour.");
    } else if (link == LINK_CONNECTING) {
      nowTitle.setText("Checking…");
      nowDetail.setText("Reaching your PC securely.");
    } else {
      nowTitle.setText("Let’s reconnect");
      nowDetail.setText("Check your connection, then refresh.");
    }
    nowSwatch.setContentDescription(nowTitle.getText() + ". " + nowDetail.getText());
    nowSwatch.invalidate();
    for (View v : sceneViews) {
      boolean on = appliedKnown && v.getTag().equals(appliedPreset);
      v.setBackground(ripple(on ? outline(raised, 16, accent) : outline(panel, 16, line)));
      v.setSelected(on);
    }
    preview();
  }

  void setMessage(String text, boolean problem) {
    message.setText(text == null ? "" : text);
    message.setTextColor(problem ? bad : muted);
    message.setVisibility(text == null || text.isEmpty() ? View.GONE : View.VISIBLE);
  }

  void onState(JSONObject state, boolean command) {
    if (updates != null) updates.connected();
    link = LINK_OK;
    stale = false;
    String c = state.optString("color", "");
    boolean animated = state.optBoolean("animated") && state.optString("preset").equals("original");
    if (state.optBoolean("known") && (animated || c.matches("[A-Fa-f0-9]{6}"))) {
      appliedKnown = true;
      appliedAnimated = animated;
      appliedColor = animated ? "" : c.toUpperCase(Locale.ROOT);
      appliedLevel = animated ? 0 : state.optDouble("brightness", 0);
      appliedPreset = state.optString("preset", "custom");
      appliedOutput = state.optString("output", "");
      appliedAt = state.optLong("updated", 0);
      // Keep the user's draft on plain refreshes; adopt the PC state after a command or on first
      // load.
      // "Off" reports black, which would be a useless draft, so the previous colour is kept.
      if (!appliedOff() && !appliedAnimated && (command || !draftEdited)) {
        draftEdited = false;
        setDraft(appliedColor, appliedLevel, true);
      }
      setMessage(null, false);
    } else {
      appliedKnown = false;
      appliedAnimated = false;
      setMessage(
          state.optString("message", "Current lights unknown. Choose a scene to begin."), false);
    }
    renderApplied();
  }

  void send(JSONObject body) {
    request(body);
  }

  void request(JSONObject body) {
    if (busy) return;
    final String token;
    try {
      token = SecretStore.read(this);
    } catch (Exception e) {
      error("Could not read token. Pair again in Connection.");
      return;
    }
    if (token.isEmpty()) {
      settings();
      return;
    }
    busy = true;
    busyText = body == null ? "Checking…" : "Applying…";
    setControlsEnabled(false);
    link = LINK_CONNECTING;
    if (body != null) setMessage("Setting the mood… checking all fans and both RAM sticks.", false);
    renderApplied();
    final String serverHost = host;
    worker.execute(
        () -> {
          HttpsURLConnection c = null;
          try {
            c = ApiConnection.open(this, serverHost, "/v1/" + (body == null ? "state" : "light"));
            c.setConnectTimeout(6000);
            c.setReadTimeout(55000);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("Authorization", "Bearer " + token);
            byte[] data = body == null ? new byte[0] : body.toString().getBytes("UTF-8");
            if (body != null) {
              c.setRequestMethod("POST");
              c.setDoOutput(true);
              c.setRequestProperty("Content-Type", "application/json");
              c.setFixedLengthStreamingMode(data.length);
            }
            DeviceIdentity.sign(
                c,
                body == null ? "GET" : "POST",
                "/v1/" + (body == null ? "state" : "light"),
                data);
            if (body != null) {
              try (OutputStream out = c.getOutputStream()) {
                out.write(data);
              }
            }
            int code = c.getResponseCode();
            InputStream stream = code == 200 ? c.getInputStream() : c.getErrorStream();
            String result = "";
            if (stream != null) {
              try (InputStream in = stream;
                  ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[1024];
                int n;
                while ((n = in.read(buffer)) != -1) {
                  if (output.size() + n > 8192) throw new IOException("Unexpected response size.");
                  output.write(buffer, 0, n);
                }
                result = output.toString("UTF-8");
              }
            }
            if (code != 200) {
              String message =
                  code == 401
                      ? "Pairing token rejected. Update it in Connection."
                      : "PC returned an error (" + code + ").";
              try {
                message = new JSONObject(result).optString("error", message);
              } catch (Exception ignored) {
              }
              throw new IOException(message);
            }
            JSONObject state = new JSONObject(result);
            ApiConnection.noteDedicated(this, c);
            runOnUiThread(
                () -> {
                  if (!isDestroyed()) onState(state, body != null);
                });
          } catch (Exception e) {
            String message =
                e instanceof javax.net.ssl.SSLException
                    ? "PC certificate could not be verified. Check the server address."
                    : e instanceof java.net.SocketTimeoutException
                            || e instanceof java.net.ConnectException
                        ? "PC unreachable. Check your connection, Tailscale and the PC service."
                        : e.getMessage();
            runOnUiThread(
                () -> {
                  if (!isDestroyed()) error(message == null ? "Connection failed." : message);
                });
          } finally {
            if (c != null) c.disconnect();
            runOnUiThread(
                () -> {
                  if (isDestroyed()) return;
                  busy = false;
                  setControlsEnabled(true);
                  renderDraftState();
                });
          }
        });
  }

  void setControlsEnabled(boolean on) {
    for (View v : controls) {
      v.setEnabled(on);
      if (v != apply) v.setAlpha(on ? 1 : .45f);
    }
    wheel.invalidate();
  }

  void error(String message) {
    link = LINK_ERROR;
    stale = true;
    setMessage(message, true);
    renderApplied();
  }

  // ---- Dialogs ----

  boolean validHost(String s) {
    try {
      ApiEndpoint.normalizeHost(s);
      return true;
    } catch (Exception e) {
      return false;
    }
  }

  void settings() {
    LinearLayout form = new LinearLayout(this);
    form.setOrientation(LinearLayout.VERTICAL);
    form.setPadding(dp(24), dp(8), dp(24), 0);
    TextView hint = text("Use the stable PC address. Your saved token still works.", 14, muted);
    form.addView(hint);
    EditText address = new EditText(this);
    address.setSingleLine();
    address.setHint("PC address or HTTPS URL");
    address.setText(host);
    address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
    form.addView(address);
    Button stableAddress = pillButton("Use stable Tailscale address", false);
    stableAddress.setOnClickListener(v -> address.setText(ApiEndpoint.TAILSCALE_HOST));
    form.addView(stableAddress);
    EditText token = new EditText(this);
    token.setSingleLine();
    token.setHint("Paste pairing token");
    token.setInputType(129);
    token.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
    form.addView(token);
    Button approvePhone = pillButton("Authorize this phone", true);
    form.addView(approvePhone);
    try {
      if (!SecretStore.read(this).isEmpty()) token.setHint("Token saved · leave blank to keep");
    } catch (Exception ignored) {
    }
    AlertDialog dialog =
        new AlertDialog.Builder(this)
            .setTitle("Connect to your PC")
            .setView(form)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save & connect", null)
            .create();
    approvePhone.setOnClickListener(
        v -> {
          try {
            String entered = token.getText().toString().trim();
            if (entered.isEmpty()) entered = SecretStore.read(this);
            if (!entered.matches("[A-Za-z0-9_-]{40,}")) {
              token.setError("Paste the pairing token first");
              return;
            }
            SecretStore.save(this, entered);
            String selected = ApiEndpoint.normalizeHost(address.getText().toString());
            if (!selected.equals(ApiEndpoint.TAILSCALE_HOST)
                && !selected.equals(ApiEndpoint.LEGACY_TAILSCALE_HOST))
              getSharedPreferences("connection", 0).edit().putString("lan_host", selected).apply();
            dialog.dismiss();
            DevicePairing.show(
                this,
                () -> {
                  host = ApiEndpoint.TAILSCALE_HOST;
                  getSharedPreferences("connection", 0).edit().putString("host", host).apply();
                  setMessage("This phone is approved. Your secure connection is ready.", false);
                  request(null);
                });
          } catch (Exception e) {
            token.setError("Check the address and pairing token");
          }
        });
    dialog.setOnShowListener(
        d ->
            dialog
                .getButton(-1)
                .setOnClickListener(
                    v -> {
                      try {
                        String h = address.getText().toString().trim(),
                            t = token.getText().toString().trim();
                        if (!validHost(h)) {
                          address.setError("Use this PC’s Tailscale address or a private home IP");
                          return;
                        }
                        if (t.isEmpty()) t = SecretStore.read(this);
                        if (!t.matches("[A-Za-z0-9_-]{40,}")) {
                          token.setError("Paste the full pairing token");
                          return;
                        }
                        SecretStore.save(this, t);
                        host = ApiEndpoint.normalizeHost(h);
                        getSharedPreferences("connection", 0)
                            .edit()
                            .putString("host", host)
                            .apply();
                        dialog.dismiss();
                        request(null);
                      } catch (Exception e) {
                        token.setError("Could not save token securely");
                      }
                    }));
    dialog.show();
  }

  void customColor() {
    LinearLayout box = column();
    box.setPadding(dp(24), dp(8), dp(24), 0);
    box.addView(text("Six hex digits, sent exactly as typed (e.g. FF3500).", 13, muted));
    EditText input = new EditText(this);
    input.setSingleLine();
    input.setText(color);
    input.setTypeface(mono);
    input.setTextSize(20);
    input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
    input.setFilters(new InputFilter[] {new InputFilter.LengthFilter(7)});
    input.setSelectAllOnFocus(true);
    input.setContentDescription("Hex colour");
    box.addView(input);
    AlertDialog d =
        new AlertDialog.Builder(this)
            .setTitle("Exact colour")
            .setView(box)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Use colour", null)
            .create();
    d.setOnShowListener(
        x ->
            d.getButton(-1)
                .setOnClickListener(
                    v -> {
                      String c = input.getText().toString().replace("#", "").trim();
                      if (!c.matches("[A-Fa-f0-9]{6}")) {
                        input.setError("Use six hex digits, e.g. FF3500");
                        return;
                      }
                      draftEdited = true;
                      setDraft(c, level, true);
                      d.dismiss();
                    }));
    d.show();
  }

  // ---- Formatting ----

  int rgb(String hex) {
    try {
      return Color.parseColor("#" + hex);
    } catch (Exception e) {
      return Color.BLACK;
    }
  }

  float[] hsv(String hex) {
    float[] out = new float[3];
    Color.colorToHSV(rgb(hex), out);
    return out;
  }

  String pct(double l) {
    return Math.abs(l - Math.rint(l)) < .05
        ? String.format(Locale.US, "%d%%", Math.round(l))
        : String.format(Locale.US, "%.1f%%", l);
  }

  /** Mirrors the bridge's channel scaling so the user sees what will actually be sent. */
  String scaled(String hex, double l) {
    StringBuilder s = new StringBuilder();
    for (int i = 0; i < 6; i += 2) {
      int v = (int) (Integer.parseInt(hex.substring(i, i + 2), 16) * l / 100 + .5);
      s.append(String.format(Locale.ROOT, "%02X", Math.min(255, v)));
    }
    return s.toString();
  }

  String sceneName(String key) {
    for (int i = 0; i < SCENE_KEYS.length; i++)
      if (SCENE_KEYS[i].equals(key)) return SCENE_NAMES[i];
    return "Custom";
  }

  String time() {
    if (appliedAt <= 0) return "";
    return " · "
        + android.text.format.DateFormat.getTimeFormat(this)
            .format(new java.util.Date(appliedAt * 1000));
  }

  /**
   * Approximates how the LEDs read at a given brightness; real 9% LEDs look far brighter than 9% on
   * screen.
   */
  int shown(String hex, double l) {
    float f = (float) (.22 + .78 * Math.sqrt(Math.max(0, Math.min(100, l)) / 100));
    int c = rgb(hex);
    return Color.rgb(
        (int) (Color.red(panel) + (Color.red(c) - Color.red(panel)) * f),
        (int) (Color.green(panel) + (Color.green(c) - Color.green(panel)) * f),
        (int) (Color.blue(panel) + (Color.blue(c) - Color.blue(panel)) * f));
  }

  // ---- View helpers ----

  TextView text(String s, int size, int c) {
    TextView t = new TextView(this);
    t.setText(s);
    t.setTextSize(size);
    t.setTextColor(c);
    t.setLineSpacing(dp(2), 1);
    return t;
  }

  TextView label(String s) {
    TextView t = text(s, 11, muted);
    t.setTypeface(medium);
    t.setLetterSpacing(.14f);
    return t;
  }

  LinearLayout row() {
    LinearLayout l = new LinearLayout(this);
    l.setGravity(Gravity.CENTER_VERTICAL);
    return l;
  }

  LinearLayout column() {
    LinearLayout l = new LinearLayout(this);
    l.setOrientation(LinearLayout.VERTICAL);
    return l;
  }

  LinearLayout card() {
    LinearLayout l = column();
    l.setPadding(dp(16), dp(14), dp(16), dp(16));
    l.setBackground(outline(panel, 22, 0xFF2C2520));
    return l;
  }

  void gap(int n) {
    gapIn(content, n);
  }

  void gapIn(LinearLayout l, int n) {
    l.addView(new View(this), new LinearLayout.LayoutParams(1, dp(n)));
  }

  GradientDrawable shape(int c, int r) {
    GradientDrawable d = new GradientDrawable();
    d.setColor(c);
    d.setCornerRadius(dp(r));
    return d;
  }

  GradientDrawable outline(int c, int r, int stroke) {
    GradientDrawable d = shape(c, r);
    d.setStroke(dp(1), stroke);
    return d;
  }

  RippleDrawable ripple(Drawable d) {
    return new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), d, null);
  }

  Button pillButton(String s, boolean main) {
    Button b = new Button(this);
    b.setText(s);
    b.setTextSize(14);
    b.setTypeface(medium);
    b.setAllCaps(false);
    b.setTextColor(main ? bg : ink);
    b.setBackground(ripple(main ? shape(accent, 99) : outline(raised, 99, line)));
    b.setStateListAnimator(null);
    b.setPadding(dp(16), 0, dp(16), 0);
    b.setMinHeight(dp(48));
    b.setMinimumHeight(dp(48));
    b.setMinWidth(0);
    b.setMinimumWidth(0);
    return b;
  }

  ImageButton iconButton(int icon, String description) {
    ImageButton b = new ImageButton(this);
    b.setImageResource(icon);
    b.setImageTintList(ColorStateList.valueOf(muted));
    b.setContentDescription(description);
    GradientDrawable d = new GradientDrawable();
    d.setShape(GradientDrawable.OVAL);
    d.setColor(panel);
    b.setBackground(ripple(d));
    return b;
  }

  /** Glowing swatch. The draft variant splits into PC | NEW halves while the draft differs. */
  class SwatchView extends View {
    final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    final boolean draft;
    final RectF box = new RectF();
    final Path clip = new Path();
    LinearGradient rainbow;

    SwatchView(boolean draft) {
      super(MainActivity.this);
      this.draft = draft;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
      rainbow = new LinearGradient(0, 0, Math.max(1, w), h, RAINBOW, null, Shader.TileMode.CLAMP);
    }

    protected void onDraw(Canvas canvas) {
      float w = getWidth(), h = getHeight();
      if (!draft) {
        float x = w / 2, y = h / 2, r = Math.min(w, h) / 2;
        boolean lit = appliedKnown && !appliedOff();
        int c = lit && !appliedAnimated ? shown(appliedColor, appliedLevel) : raised;
        if (lit && !appliedAnimated) {
          p.setShader(
              new RadialGradient(
                  x, y, r, (c & 0xFFFFFF) | 0x88000000, c & 0xFFFFFF, Shader.TileMode.CLAMP));
          canvas.drawCircle(x, y, r, p);
          p.setShader(null);
        }
        p.setStyle(Paint.Style.FILL);
        p.setColor(c);
        if (lit && appliedAnimated) p.setShader(rainbow);
        canvas.drawCircle(x, y, r * .62f, p);
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(dp(1.5f));
        p.setColor(lit ? 0x44FFFFFF : line);
        canvas.drawCircle(x, y, r * .62f, p);
        p.setStyle(Paint.Style.FILL);
        return;
      }
      box.set(0, 0, w, h);
      clip.reset();
      clip.addRoundRect(box, dp(14), dp(14), Path.Direction.CW);
      canvas.save();
      canvas.clipPath(clip);
      int now = shown(color, level);
      boolean split = appliedKnown && dirty();
      p.setStyle(Paint.Style.FILL);
      if (split) {
        p.setColor(appliedOff() || appliedAnimated ? raised : shown(appliedColor, appliedLevel));
        if (appliedAnimated) p.setShader(rainbow);
        canvas.drawRect(0, 0, w / 2, h, p);
        p.setShader(null);
        p.setColor(now);
        canvas.drawRect(w / 2, 0, w, h, p);
        p.setColor(panel);
        canvas.drawRect(w / 2 - dp(1), 0, w / 2 + dp(1), h, p);
      } else {
        p.setColor(now);
        canvas.drawRect(box, p);
      }
      canvas.restore();
      if (split) {
        p.setTextSize(dp(9));
        p.setTypeface(medium);
        p.setLetterSpacing(.1f);
        p.setTextAlign(Paint.Align.CENTER);
        p.setColor(
            appliedAnimated
                ? bg
                : contrast(appliedOff() ? raised : shown(appliedColor, appliedLevel)));
        canvas.drawText("PC", w / 4, h - dp(8), p);
        p.setColor(contrast(now));
        canvas.drawText("NEW", w * .75f, h - dp(8), p);
      }
      p.setStyle(Paint.Style.STROKE);
      p.setStrokeWidth(dp(1));
      p.setColor(0x33FFFFFF);
      box.inset(dp(.5f), dp(.5f));
      canvas.drawRoundRect(box, dp(14), dp(14), p);
      p.setStyle(Paint.Style.FILL);
    }

    int contrast(int c) {
      double lum = .299 * Color.red(c) + .587 * Color.green(c) + .114 * Color.blue(c);
      return lum > 150 ? 0xCC14110F : 0xDDFFFFFF;
    }
  }
}
