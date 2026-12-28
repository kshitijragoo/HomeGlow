package home.glow;

import android.content.Context;
import android.graphics.*;
import android.os.Build;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.SeekBar;
import java.util.Locale;

/** Hue/saturation disc at full value. Brightness is handled separately by the caller. */
public class ColorWheelView extends View {
  public interface Listener {
    /** Called on the UI thread with an opaque RGB colour; done is true when a gesture ends. */
    void onColorPicked(int rgb, boolean done);
  }

  static final int[] HUES = {
    0xFFFF0000, 0xFFFFFF00, 0xFF00FF00, 0xFF00FFFF, 0xFF0000FF, 0xFFFF00FF, 0xFFFF0000
  };
  final Paint wheel = new Paint(Paint.ANTI_ALIAS_FLAG),
      white = new Paint(Paint.ANTI_ALIAS_FLAG),
      p = new Paint(Paint.ANTI_ALIAS_FLAG);
  float hue = 12, sat = 1, cx, cy, radius;
  boolean dragging;
  int ring = 0xFF3A302A, scrim = 0xAA14110F;
  Listener listener;

  public ColorWheelView(Context c) {
    super(c);
    setFocusable(true);
    setClickable(true);
    setContentDescription("Colour wheel");
    describe();
  }

  float dp(float n) {
    return getResources().getDisplayMetrics().density * n;
  }

  public void setListener(Listener l) {
    listener = l;
  }

  public void setColors(int ringColor, int disabledScrim) {
    ring = ringColor;
    scrim = disabledScrim;
    invalidate();
  }

  /** Moves the marker to match an exact colour without notifying the listener. */
  public void setColor(int rgb) {
    float[] hsv = new float[3];
    Color.colorToHSV(rgb, hsv);
    if (hsv[1] > 0.004f && hsv[2] > 0.004f) hue = hsv[0];
    sat = hsv[2] > 0.004f ? hsv[1] : sat;
    describe();
    invalidate();
  }

  public int getColor() {
    return Color.HSVToColor(new float[] {hue, sat, 1f});
  }

  @Override
  protected void onMeasure(int w, int h) {
    int width = MeasureSpec.getSize(w);
    int screen = getResources().getDisplayMetrics().heightPixels;
    int size = (int) Math.min(width, Math.min(dp(250), screen * .36f));
    size = Math.max(size, (int) Math.min(width, dp(150)));
    setMeasuredDimension(width, resolveSize(size, h));
  }

  @Override
  protected void onSizeChanged(int w, int h, int ow, int oh) {
    cx = w / 2f;
    cy = h / 2f;
    radius = Math.min(w, h) / 2f - dp(19);
    if (radius <= 0) return;
    wheel.setShader(new SweepGradient(cx, cy, HUES, null));
    white.setShader(
        new RadialGradient(cx, cy, radius, 0xFFFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
  }

  @Override
  protected void onDraw(Canvas canvas) {
    if (radius <= 0) return;
    p.setStyle(Paint.Style.STROKE);
    p.setStrokeWidth(dp(6));
    p.setColor(ring);
    canvas.drawCircle(cx, cy, radius + dp(4), p);
    canvas.drawCircle(cx, cy, radius, wheel);
    canvas.drawCircle(cx, cy, radius, white);
    if (!isEnabled()) {
      p.setStyle(Paint.Style.FILL);
      p.setColor(scrim);
      canvas.drawCircle(cx, cy, radius + dp(1), p);
    }
    double a = Math.toRadians(hue);
    float mx = cx + (float) Math.cos(a) * sat * radius,
        my = cy + (float) Math.sin(a) * sat * radius,
        r = dp(dragging ? 17 : 13);
    p.setStyle(Paint.Style.FILL);
    p.setColor(0x55000000);
    canvas.drawCircle(mx, my + dp(1.5f), r + dp(3), p);
    p.setColor(getColor());
    canvas.drawCircle(mx, my, r, p);
    p.setStyle(Paint.Style.STROKE);
    p.setStrokeWidth(dp(3));
    p.setColor(Color.WHITE);
    canvas.drawCircle(mx, my, r, p);
    p.setStrokeWidth(dp(1));
    p.setColor(0x66000000);
    canvas.drawCircle(mx, my, r + dp(2), p);
    if (isFocused()) {
      p.setColor(0xFFFFFFFF);
      p.setStrokeWidth(dp(2));
      canvas.drawCircle(cx, cy, radius + dp(10), p);
    }
  }

  @Override
  public boolean onTouchEvent(MotionEvent e) {
    if (!isEnabled()) return false;
    float dx = e.getX() - cx, dy = e.getY() - cy;
    switch (e.getActionMasked()) {
      case MotionEvent.ACTION_DOWN:
        // Touches outside the disc fall through so the page can still scroll.
        if (Math.hypot(dx, dy) > radius + dp(18)) return false;
        dragging = true;
        getParent().requestDisallowInterceptTouchEvent(true);
        pick(dx, dy, false);
        return true;
      case MotionEvent.ACTION_MOVE:
        if (dragging) pick(dx, dy, false);
        return dragging;
      case MotionEvent.ACTION_UP:
        if (!dragging) return false;
        dragging = false;
        pick(dx, dy, true);
        performClick();
        return true;
      case MotionEvent.ACTION_CANCEL:
        if (dragging) {
          dragging = false;
          notifyPick(true);
        }
        return true;
    }
    return false;
  }

  @Override
  public boolean performClick() {
    return super.performClick();
  }

  void pick(float dx, float dy, boolean done) {
    float h = (float) Math.toDegrees(Math.atan2(dy, dx));
    hue = h < 0 ? h + 360 : h;
    sat = (float) Math.min(1, Math.hypot(dx, dy) / radius);
    notifyPick(done);
  }

  void notifyPick(boolean done) {
    describe();
    invalidate();
    if (listener != null) listener.onColorPicked(getColor(), done);
  }

  void nudge(float dh, float ds) {
    hue = ((hue + dh) % 360 + 360) % 360;
    sat = Math.max(0, Math.min(1, sat + ds));
    notifyPick(true);
  }

  @Override
  public boolean onKeyDown(int code, KeyEvent e) {
    if (isEnabled()) {
      switch (code) {
        case KeyEvent.KEYCODE_DPAD_LEFT:
          nudge(-5, 0);
          return true;
        case KeyEvent.KEYCODE_DPAD_RIGHT:
          nudge(5, 0);
          return true;
        case KeyEvent.KEYCODE_DPAD_UP:
          nudge(0, .05f);
          return true;
        case KeyEvent.KEYCODE_DPAD_DOWN:
          nudge(0, -.05f);
          return true;
      }
    }
    return super.onKeyDown(code, e);
  }

  @Override
  protected void onFocusChanged(boolean focused, int direction, Rect previous) {
    super.onFocusChanged(focused, direction, previous);
    invalidate();
  }

  static String hueName(float h, float s) {
    if (s < .12f) return "White";
    String[] names = {
      "Red", "Orange", "Amber", "Yellow", "Lime", "Green", "Green", "Teal", "Cyan", "Cyan", "Azure",
      "Blue", "Blue", "Violet", "Purple", "Magenta", "Pink", "Rose"
    };
    String n = names[Math.min(names.length - 1, (int) (h / 20))];
    return s < .45f ? "Pale " + n.toLowerCase(Locale.ROOT) : n;
  }

  String stateText() {
    return String.format(
        Locale.US,
        "%s, hue %d degrees, saturation %d percent",
        hueName(hue, sat),
        Math.round(hue) % 360,
        Math.round(sat * 100));
  }

  void describe() {
    if (Build.VERSION.SDK_INT >= 30) setStateDescription(stateText());
    else setContentDescription("Colour wheel. " + stateText());
  }

  @Override
  public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
    super.onInitializeAccessibilityNodeInfo(info);
    info.setClassName(SeekBar.class.getName());
    info.setRangeInfo(
        AccessibilityNodeInfo.RangeInfo.obtain(
            AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_FLOAT, 0, 359, hue));
    if (!isEnabled()) return;
    info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
    info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
    info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS);
    info.addAction(
        new AccessibilityNodeInfo.AccessibilityAction(
            R.id.action_more_saturation, "More saturated"));
    info.addAction(
        new AccessibilityNodeInfo.AccessibilityAction(R.id.action_less_saturation, "Paler colour"));
  }

  @Override
  public boolean performAccessibilityAction(int action, Bundle args) {
    if (isEnabled()) {
      if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) {
        nudge(10, 0);
        return true;
      }
      if (action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) {
        nudge(-10, 0);
        return true;
      }
      if (action == android.R.id.accessibilityActionSetProgress && args != null) {
        hue =
            Math.max(
                0,
                Math.min(
                    359.9f,
                    args.getFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, hue)));
        notifyPick(true);
        return true;
      }
      if (action == R.id.action_more_saturation) {
        nudge(0, .1f);
        return true;
      }
      if (action == R.id.action_less_saturation) {
        nudge(0, -.1f);
        return true;
      }
    }
    return super.performAccessibilityAction(action, args);
  }
}
