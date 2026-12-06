package com.gathin.tvhome;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ComposeShader;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.util.AttributeSet;
import android.view.View;

/** Draws the shelf masks as one small texture, independent of screen resolution. */
public final class FeaturedScrimView extends View {
    private static final int MASK_WIDTH = 256;
    private static final int MASK_HEIGHT = 128;
    private static Bitmap mask;
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Rect bounds = new Rect();
    private final Drawable vertical;
    private final Drawable horizontal;

    public FeaturedScrimView(Context context, AttributeSet attrs) {
        super(context, attrs);
        boolean legacy = Build.VERSION.SDK_INT < Build.VERSION_CODES.P;
        vertical = legacy ? context.getDrawable(R.drawable.featured_scrim) : null;
        horizontal = legacy ? context.getDrawable(R.drawable.featured_text_scrim) : null;
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        if (width <= 0 || height <= 0) return;
        bounds.set(0, 0, width, height);
        if (vertical != null) {
            vertical.setBounds(0, 0, width, height);
            horizontal.setBounds(0, 0, width, height);
            return;
        }
        if (mask == null) mask = makeMask();
    }

    private static Bitmap makeMask() {
        Bitmap bitmap = Bitmap.createBitmap(MASK_WIDTH, MASK_HEIGHT, Bitmap.Config.ARGB_8888);
        Shader darkenBottom = new LinearGradient(0, 0, 0, MASK_HEIGHT,
                new int[]{0x49121826, 0x00121826, 0xFF111827}, null, Shader.TileMode.CLAMP);
        Shader darkenLeft = new LinearGradient(0, 0, MASK_WIDTH, 0,
                new int[]{0xDF101520, 0x3B101520, 0x00101520}, null, Shader.TileMode.CLAMP);
        Paint compose = new Paint();
        compose.setShader(new ComposeShader(darkenBottom, darkenLeft, PorterDuff.Mode.SRC_OVER));
        new Canvas(bitmap).drawRect(0, 0, MASK_WIDTH, MASK_HEIGHT, compose);
        return bitmap;
    }

    @Override protected void onDraw(Canvas canvas) {
        if (vertical != null) {
            vertical.draw(canvas);
            horizontal.draw(canvas);
        } else if (mask != null) {
            canvas.drawBitmap(mask, null, bounds, paint);
        }
    }
}
