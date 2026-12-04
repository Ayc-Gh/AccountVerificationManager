package cn.local.accountmanager;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;
import java.util.Objects;

/** Decorative visualization; each row also exposes the exact percentage and reset wait as text. */
final class DashboardUsageBar extends View {
    enum Band { UNKNOWN, LOW, MEDIUM, HIGH }

    private final AppPalette colors;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private Double remaining;

    public DashboardUsageBar(Context context) {
        this(context, AppPalette.from(context));
    }

    DashboardUsageBar(Context context, AppPalette colors) {
        super(context);
        this.colors = colors;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void setRemaining(Double value) {
        Double valid = value != null && Double.isFinite(value) && value >= 0 && value <= 100 ? value : null;
        if (Objects.equals(remaining, valid)) return;
        remaining = valid;
        invalidate();
    }

    Band band() {
        if (remaining == null) return Band.UNKNOWN;
        if (remaining >= 50) return Band.HIGH;
        return remaining >= 25 ? Band.MEDIUM : Band.LOW;
    }

    double fraction() { return remaining == null ? 0 : remaining / 100; }

    int labelColor() {
        return switch (band()) {
            case UNKNOWN -> colors.muted;
            case LOW -> colors.redText;
            case MEDIUM -> colors.yellowText;
            case HIGH -> colors.greenText;
        };
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float width = getWidth(), height = getHeight(), radius = height / 2;
        paint.setColor(colors.track);
        canvas.drawRoundRect(0, 0, width, height, radius, radius, paint);

        float fill = (float) (width * fraction());
        if (fill <= 0) return;
        paint.setColor(switch (band()) {
            case LOW -> colors.red;
            case MEDIUM -> colors.yellow;
            case HIGH -> colors.green;
            case UNKNOWN -> colors.track;
        });
        float left = getLayoutDirection() == LAYOUT_DIRECTION_RTL ? width - fill : 0;
        float fillRadius = Math.min(radius, fill / 2);
        canvas.drawRoundRect(left, 0, left + fill, height, fillRadius, fillRadius, paint);
    }
}
