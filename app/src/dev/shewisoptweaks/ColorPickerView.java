package dev.shewisoptweaks;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.LinearLayout;
import java.util.function.IntConsumer;

final class ColorPickerView extends LinearLayout {
    private static final int[] RAINBOW = {
            Color.RED, Color.YELLOW, Color.GREEN, Color.CYAN, Color.BLUE, Color.MAGENTA, Color.RED,
    };

    private final float[] hsv = new float[3];
    private final PickerArea plane;
    private final PickerArea hue;
    private final IntConsumer listener;

    ColorPickerView(Context context, int color, IntConsumer listener) {
        super(context);
        this.listener = listener;
        Color.colorToHSV(color, hsv);

        setOrientation(HORIZONTAL);
        plane = new PickerArea(false);
        addView(plane, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1));
        hue = new PickerArea(true);
        var hueLayout = new LayoutParams(dp(48), LayoutParams.MATCH_PARENT);
        hueLayout.setMarginStart(dp(6));
        addView(hue, hueLayout);
        update(false);
    }

    void setColor(int color) {
        Color.colorToHSV(color, hsv);
        update(false);
    }

    private void update(boolean notify) {
        plane.invalidate();
        hue.invalidate();
        plane.setContentDescription("Saturation " + Math.round(hsv[1] * 100)
                + " percent, brightness " + Math.round(hsv[2] * 100) + " percent");
        hue.setContentDescription("Hue " + Math.round(hsv[0]) + " degrees");
        if (notify) {
            listener.accept(Color.HSVToColor(hsv));
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private static float unit(float value) {
        return Math.max(0, Math.min(1, value));
    }

    private final class PickerArea extends View {
        private final boolean hueStrip;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF area = new RectF();
        private LinearGradient blackGradient;
        private LinearGradient hueGradient;
        private LinearGradient saturationGradient;
        private float drawnHue = -1;

        PickerArea(boolean hueStrip) {
            super(ColorPickerView.this.getContext());
            this.hueStrip = hueStrip;
            setFocusable(true);
            setClickable(true);
        }

        @Override
        protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
            float horizontal = dp(hueStrip ? 10 : 9);
            area.set(horizontal, dp(9), width - horizontal, height - dp(9));
            if (area.isEmpty()) {
                return;
            }

            hueGradient = new LinearGradient(0, area.top, 0, area.bottom,
                    RAINBOW, null, Shader.TileMode.CLAMP);
            blackGradient = new LinearGradient(0, area.top, 0, area.bottom,
                    Color.TRANSPARENT, Color.BLACK, Shader.TileMode.CLAMP);
            drawnHue = -1;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (area.isEmpty()) {
                return;
            }

            if (hueStrip) {
                gradient(canvas, hueGradient);
                float y = area.top + area.height() * hsv[0] / 360;
                marker(canvas, area.centerX(), y, dp(17), dp(4));
            } else {
                if (drawnHue != hsv[0]) {
                    int pureHue = Color.HSVToColor(new float[] { hsv[0], 1, 1 });
                    saturationGradient = new LinearGradient(area.left, 0, area.right, 0,
                            Color.WHITE, pureHue, Shader.TileMode.CLAMP);
                    drawnHue = hsv[0];
                }
                gradient(canvas, saturationGradient);
                gradient(canvas, blackGradient);
                float x = area.left + area.width() * hsv[1];
                float y = area.top + area.height() * (1 - hsv[2]);
                marker(canvas, x, y, dp(7), dp(7));
            }
        }

        private void gradient(Canvas canvas, LinearGradient gradient) {
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(gradient);
            canvas.drawRoundRect(area, dp(4), dp(4), paint);
            paint.setShader(null);
        }

        private void marker(Canvas canvas, float x, float y, float halfWidth, float halfHeight) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(Color.BLACK);
            paint.setStrokeWidth(dp(4));
            canvas.drawRoundRect(x - halfWidth, y - halfHeight, x + halfWidth, y + halfHeight,
                    halfHeight, halfHeight, paint);
            paint.setColor(Color.WHITE);
            paint.setStrokeWidth(dp(2));
            canvas.drawRoundRect(x - halfWidth, y - halfHeight, x + halfWidth, y + halfHeight,
                    halfHeight, halfHeight, paint);
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> getParent().requestDisallowInterceptTouchEvent(true);
                case MotionEvent.ACTION_MOVE -> {
                }
                case MotionEvent.ACTION_UP -> {
                    getParent().requestDisallowInterceptTouchEvent(false);
                    performClick();
                }
                case MotionEvent.ACTION_CANCEL -> {
                    getParent().requestDisallowInterceptTouchEvent(false);
                    return true;
                }
                default -> {
                    return super.onTouchEvent(event);
                }
            }

            if (!area.isEmpty()) {
                float vertical = unit((event.getY() - area.top) / area.height());
                if (hueStrip) {
                    hsv[0] = Math.min(359.99f, 360 * vertical);
                } else {
                    hsv[1] = unit((event.getX() - area.left) / area.width());
                    hsv[2] = 1 - vertical;
                }
                update(true);
            }
            return true;
        }

        @Override
        public boolean performClick() {
            return super.performClick();
        }

        @Override
        public boolean onKeyDown(int keyCode, KeyEvent event) {
            boolean up = keyCode == KeyEvent.KEYCODE_DPAD_UP;
            boolean down = keyCode == KeyEvent.KEYCODE_DPAD_DOWN;
            if (hueStrip && (up || down)) {
                hsv[0] = Math.max(0, Math.min(359, hsv[0] + (up ? -5 : 5)));
            } else if (!hueStrip && (up || down)) {
                hsv[2] = unit(hsv[2] + (up ? 0.05f : -0.05f));
            } else if (!hueStrip && keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                hsv[1] = unit(hsv[1] - 0.05f);
            } else if (!hueStrip && keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                hsv[1] = unit(hsv[1] + 0.05f);
            } else {
                return super.onKeyDown(keyCode, event);
            }
            update(true);
            return true;
        }
    }
}
