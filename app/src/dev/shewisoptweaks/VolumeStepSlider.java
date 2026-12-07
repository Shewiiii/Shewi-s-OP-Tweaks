package dev.shewisoptweaks;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.widget.SeekBar;

final class VolumeStepSlider extends SeekBar {
    private static final int TRACK_HEIGHT_DP = 18;
    private static final int THUMB_WIDTH_DP = 4;
    private static final int THUMB_HEIGHT_DP = 34;
    private static final int THUMB_GAP_DP = 4;
    private static final int HORIZONTAL_PADDING_DP = 8;

    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path trackOutline = new Path();
    private final float[] corners = new float[8];
    private final int activeColor;
    private final int inactiveColor;

    VolumeStepSlider(Context context, int activeColor, int inactiveColor) {
        super(context);
        this.activeColor = activeColor;
        this.inactiveColor = inactiveColor;

        setPadding(dp(HORIZONTAL_PADDING_DP), 0, dp(HORIZONTAL_PADDING_DP), 0);
        setBackground(null);
        setProgressDrawable(new ColorDrawable(Color.TRANSPARENT));
        setTickMark(null);

        var thumb = new GradientDrawable();
        thumb.setColor(activeColor);
        thumb.setCornerRadius(dp(THUMB_WIDTH_DP) / 2f);
        thumb.setSize(dp(THUMB_WIDTH_DP), dp(THUMB_HEIGHT_DP));
        setThumb(thumb);
        setThumbTintList(ColorStateList.valueOf(activeColor));
    }

    @Override
    protected synchronized void onDraw(Canvas canvas) {
        var thumb = getThumb().getBounds();
        float thumbX = getPaddingLeft() - getThumbOffset();
        float centerY = getPaddingTop() + thumb.exactCenterY();
        float start = getPaddingLeft();
        float end = getWidth() - getPaddingRight();
        float beforeThumb = Math.max(start, thumbX + thumb.left - dp(THUMB_GAP_DP));
        float afterThumb = Math.min(end, thumbX + thumb.right + dp(THUMB_GAP_DP));
        boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;

        drawTrack(canvas, start, beforeThumb, centerY, rtl ? inactiveColor : activeColor, true);
        drawTrack(canvas, afterThumb, end, centerY, rtl ? activeColor : inactiveColor, false);
        super.onDraw(canvas);
    }

    private void drawTrack(Canvas canvas, float left, float right, float centerY, int color, boolean roundLeft) {
        if (right <= left) {
            return;
        }

        float halfHeight = dp(TRACK_HEIGHT_DP) / 2f;
        float radius = Math.min(halfHeight, right - left);
        float leftRadius = roundLeft ? radius : 0f;
        float rightRadius = roundLeft ? 0f : radius;
        corners[0] = corners[1] = corners[6] = corners[7] = leftRadius;
        corners[2] = corners[3] = corners[4] = corners[5] = rightRadius;
        trackOutline.rewind();
        trackOutline.addRoundRect(left, centerY - halfHeight, right, centerY + halfHeight, corners,
                Path.Direction.CW);
        track.setColor(color);
        canvas.drawPath(trackOutline, track);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
