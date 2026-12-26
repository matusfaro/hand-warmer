package io.matus.handwarmer;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;

final class Fireplace {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    void draw(Canvas canvas, ThermalSensors.Reading reading, boolean lit,
              boolean igniter, long elapsedMs) {
        paint.setColor(0xff8c5038);
        canvas.drawRoundRect(31, 7, 141, 105, 28, 28, paint);
        paint.setColor(0xff221513);
        canvas.drawRoundRect(40, 17, 132, 106, 20, 20, paint);
        paint.setColor(0xffb47553);
        canvas.drawRoundRect(24, 101, 148, 110, 4, 4, paint);
        paint.setColor(0xff533024);
        canvas.drawRoundRect(52, 89, 116, 101, 6, 6, paint);
        paint.setColor(0xff915936);
        canvas.drawRoundRect(64, 84, 123, 94, 5, 5, paint);

        if (lit) {
            float celsius = reading == null ? Float.NaN : reading.celsius();
            float baseline = reading != null && reading.type() == 0 ? 34 : 20;
            float span = reading != null && reading.type() == 0 ? 44 : 28;
            float heat = Float.isFinite(celsius)
                    ? Math.max(0, Math.min(1, (celsius - baseline) / span)) : 0.25f;
            float ignition = Math.min(1, elapsedMs / 450f);
            float phase = elapsedMs / 105f;
            float height = (28 + 46 * heat) * (0.36f + 0.64f * ignition);
            flame(canvas, 86, 93, 27, height, phase, 0xfff06730);
            flame(canvas, 85, 93, 16, height * 0.72f, phase + 1, 0xffffae55);
            flame(canvas, 85, 93, 8, height * 0.42f, phase + 2, 0xffffe2a1);
        }

        if (igniter) {
            float x = 146 - 28 * Math.min(1, elapsedMs / 220f);
            paint.setColor(0xffd39767);
            paint.setStrokeWidth(4);
            paint.setStrokeCap(Paint.Cap.ROUND);
            canvas.drawLine(x, 81, x + 44, 70, paint);
            paint.setColor(0xffffd48c);
            canvas.drawCircle(x, 81, 4, paint);
            paint.setColor(0xffffae55);
            float flicker = 2 + (float) Math.sin(elapsedMs / 65f);
            canvas.drawCircle(x - 4, 73 - flicker, 1.8f, paint);
            canvas.drawCircle(x + 3, 68 + flicker, 1.5f, paint);
        }
    }

    private void flame(Canvas canvas, float x, float y, float width, float height,
                       float phase, int color) {
        float sway = (float) Math.sin(phase) * 4;
        path.reset();
        path.moveTo(x - width, y - 2);
        path.cubicTo(x - width * 1.18f, y - height * 0.35f,
                x - width * 0.23f + sway, y - height * 0.52f, x - width * 0.2f, y - height);
        path.cubicTo(x + width * 0.56f + sway, y - height * 0.72f,
                x + width * 0.37f, y - height * 0.41f, x + width * 0.46f, y - height * 0.4f);
        path.cubicTo(x + width * 0.65f, y - height * 0.44f,
                x + width * 0.97f, y - height * 0.3f, x + width, y - 2);
        path.quadTo(x, y + 6, x - width, y - 2);
        path.close();
        paint.setColor(color);
        canvas.drawPath(path, paint);
    }
}
