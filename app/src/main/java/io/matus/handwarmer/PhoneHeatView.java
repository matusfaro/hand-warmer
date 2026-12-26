package io.matus.handwarmer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.view.View;

final class PhoneHeatView extends View {
    private static final int COOL = 0xff92c4dd;
    private static final int WARM = 0xffffb271;
    private static final int HOT = 0xffff6555;
    private static final int UNKNOWN = 0xffa59086;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float cpu = Float.NaN;
    private float skin = Float.NaN;
    private RadialGradient cpuGlow = glow(UNKNOWN);

    PhoneHeatView(Context context) {
        super(context);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void setTemperatures(float cpu, float skin) {
        if (Float.compare(this.cpu, cpu) == 0 && Float.compare(this.skin, skin) == 0) {
            return;
        }
        this.cpu = cpu;
        this.skin = skin;
        cpuGlow = glow(cpuColor(cpu));
        invalidate();
    }

    static int cpuColor(float celsius) {
        return temperatureColor(celsius, 32, 90);
    }

    static int skinColor(float celsius) {
        return temperatureColor(celsius, 24, 45);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float scale = Math.min(getWidth() / 76f, getHeight() / 108f);
        canvas.save();
        canvas.translate((getWidth() - 76 * scale) / 2, (getHeight() - 108 * scale) / 2);
        canvas.scale(scale, scale);

        int exterior = skinColor(skin);
        paint.setColor(withAlpha(exterior, 47));
        canvas.drawRoundRect(7, 1, 69, 107, 16, 16, paint);
        paint.setColor(exterior);
        canvas.drawRoundRect(11, 4, 65, 104, 13, 13, paint);
        paint.setColor(0xff16191e);
        canvas.drawRoundRect(15, 8, 61, 100, 10, 10, paint);
        paint.setColor(0xff242a33);
        canvas.drawRoundRect(21, 22, 55, 91, 5, 5, paint);

        paint.setShader(cpuGlow);
        canvas.drawRect(16, 25, 60, 69, paint);
        paint.setShader(null);

        int processor = cpuColor(cpu);
        paint.setColor(withAlpha(processor, 125));
        paint.setStrokeWidth(1.2f);
        for (int pin = 0; pin < 4; pin++) {
            float pos = 30 + pin * 5;
            canvas.drawLine(pos, 32, pos, 59, paint);
            canvas.drawLine(24, pos + 8, 52, pos + 8, paint);
        }
        paint.setColor(processor);
        canvas.drawRoundRect(27, 35, 49, 57, 4, 4, paint);
        paint.setColor(0xff30201e);
        canvas.drawRoundRect(32, 40, 44, 52, 2, 2, paint);

        paint.setColor(withAlpha(exterior, 156));
        canvas.drawRoundRect(32, 13, 44, 16, 2, 2, paint);
        canvas.drawRoundRect(30, 94, 46, 96, 1, 1, paint);

        canvas.restore();
    }

    private static RadialGradient glow(int color) {
        return new RadialGradient(38, 46, 22, withAlpha(color, 175),
                withAlpha(color, 0), Shader.TileMode.CLAMP);
    }

    private static int temperatureColor(float value, float min, float max) {
        if (!Float.isFinite(value)) {
            return UNKNOWN;
        }
        float position = Math.max(0, Math.min(1, (value - min) / (max - min))) * 2;
        return position <= 1 ? blend(COOL, WARM, position) : blend(WARM, HOT, position - 1);
    }

    private static int blend(int from, int to, float amount) {
        return Color.rgb(
                Math.round(Color.red(from) + (Color.red(to) - Color.red(from)) * amount),
                Math.round(Color.green(from) + (Color.green(to) - Color.green(from)) * amount),
                Math.round(Color.blue(from) + (Color.blue(to) - Color.blue(from)) * amount));
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00ffffff) | (alpha << 24);
    }
}
