package com.iunx.mobile;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/** A computer's thumbnail until the user picks a photo: soft colours derived from its address, so each one looks different. */
final class Cover extends Drawable {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Drawable glyph;
    private final float hue;
    private int width, height;
    private Shader base, light, shade;

    Cover(Drawable glyph, String key) {
        this.glyph = glyph;
        this.glyph.setTint(Color.WHITE);
        this.glyph.setAlpha(215);
        this.hue = (key.hashCode() % 360 + 360) % 360;
    }

    @Override
    public void draw(Canvas canvas) {
        Rect bounds = getBounds();
        if (base == null || bounds.width() != width || bounds.height() != height) {
            width = bounds.width();
            height = bounds.height();
            float w = width, h = height;
            // A diagonal base with one highlight and one shadow, like light falling across the thumbnail.
            base = new LinearGradient(0, 0, w, h, hsl(hue, .52f, .66f), hsl(hue + 34, .62f, .50f), Shader.TileMode.CLAMP);
            light = new RadialGradient(w * .12f, h * .08f, w * .95f, hsl(hue - 28, .75f, .86f), hsl(hue - 28, .75f, .86f, 0), Shader.TileMode.CLAMP);
            shade = new RadialGradient(w * .9f, h, w * .85f, hsl(hue + 58, .70f, .38f, 170), hsl(hue + 58, .70f, .38f, 0), Shader.TileMode.CLAMP);
        }
        // Three plain passes, not a ComposeShader: the canvas blends them the same way and every GPU handles it.
        for (Shader layer : new Shader[]{base, light, shade}) {
            paint.setShader(layer);
            canvas.drawRect(bounds, paint);
        }
        paint.setShader(null);
        int size = Math.min(width, height) * 44 / 100;
        glyph.setBounds(bounds.centerX() - size / 2, bounds.centerY() - size / 2, bounds.centerX() + size / 2, bounds.centerY() + size / 2);
        glyph.draw(canvas);
    }

    private static int hsl(float h, float s, float l) {
        return hsl(h, s, l, 255);
    }

    /** Hue in degrees, saturation and lightness in 0..1. Done by hand: Color.HSVToColor ignores the hue on some ROMs. */
    private static int hsl(float h, float s, float l, int alpha) {
        float chroma = (1 - Math.abs(2 * l - 1)) * s, second = chroma * (1 - Math.abs((h / 60) % 2 - 1)), m = l - chroma / 2;
        float r = 0, g = 0, b = 0;
        switch (((int) (h % 360 + 360) % 360) / 60) {
            case 0: r = chroma; g = second; break;
            case 1: r = second; g = chroma; break;
            case 2: g = chroma; b = second; break;
            case 3: g = second; b = chroma; break;
            case 4: r = second; b = chroma; break;
            default: r = chroma; b = second; break;
        }
        return Color.argb(alpha, channel(r + m), channel(g + m), channel(b + m));
    }

    private static int channel(float value) {
        return Math.max(0, Math.min(255, Math.round(value * 255)));
    }

    @Override
    public void setAlpha(int alpha) {
        paint.setAlpha(alpha);
    }

    @Override
    public void setColorFilter(ColorFilter filter) {
        paint.setColorFilter(filter);
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
