package com.example.neuttsdemo;

import android.content.Context;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewGroup;

/**
 * A row of chips that wraps onto the next line instead of scrolling off screen.
 * Children keep their margins; nothing is ever cut off at the right edge.
 */
public class FlowLayout extends ViewGroup {

    public FlowLayout(Context c) {
        super(c);
    }

    public FlowLayout(Context c, AttributeSet attrs) {
        super(c, attrs);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int widthMode = MeasureSpec.getMode(widthMeasureSpec);
        int widthSize = MeasureSpec.getSize(widthMeasureSpec);
        int limit = widthMode == MeasureSpec.UNSPECIFIED ? Integer.MAX_VALUE : widthSize;
        int x = 0, y = 0, rowH = 0, maxW = 0;
        int count = getChildCount();
        for (int i = 0; i < count; i++) {
            View c = getChildAt(i);
            if (c.getVisibility() == GONE) continue;
            measureChildWithMargins(c, widthMeasureSpec, 0, heightMeasureSpec, 0);
            MarginLayoutParams lp = (MarginLayoutParams) c.getLayoutParams();
            int cw = c.getMeasuredWidth() + lp.leftMargin + lp.rightMargin;
            int ch = c.getMeasuredHeight() + lp.topMargin + lp.bottomMargin;
            if (x > 0 && x + cw > limit) {
                x = 0;
                y += rowH;
                rowH = 0;
            }
            x += cw;
            if (ch > rowH) rowH = ch;
            if (x > maxW) maxW = x;
        }
        int h = y + rowH + getPaddingTop() + getPaddingBottom();
        int w = widthMode == MeasureSpec.EXACTLY ? widthSize
                : maxW + getPaddingLeft() + getPaddingRight();
        setMeasuredDimension(w, resolveSize(h, heightMeasureSpec));
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int left = getPaddingLeft();
        int limit = getWidth() - getPaddingRight();
        int x = left, y = getPaddingTop(), rowH = 0;
        int count = getChildCount();
        for (int i = 0; i < count; i++) {
            View c = getChildAt(i);
            if (c.getVisibility() == GONE) continue;
            MarginLayoutParams lp = (MarginLayoutParams) c.getLayoutParams();
            int cw = c.getMeasuredWidth() + lp.leftMargin + lp.rightMargin;
            int ch = c.getMeasuredHeight() + lp.topMargin + lp.bottomMargin;
            if (x > left && x + cw > limit) {
                x = left;
                y += rowH;
                rowH = 0;
            }
            c.layout(x + lp.leftMargin, y + lp.topMargin,
                    x + lp.leftMargin + c.getMeasuredWidth(),
                    y + lp.topMargin + c.getMeasuredHeight());
            x += cw;
            if (ch > rowH) rowH = ch;
        }
    }

    @Override
    public LayoutParams generateLayoutParams(AttributeSet attrs) {
        return new MarginLayoutParams(getContext(), attrs);
    }

    @Override
    protected LayoutParams generateDefaultLayoutParams() {
        return new MarginLayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
    }

    @Override
    protected LayoutParams generateLayoutParams(LayoutParams p) {
        return new MarginLayoutParams(p);
    }

    @Override
    protected boolean checkLayoutParams(LayoutParams p) {
        return p instanceof MarginLayoutParams;
    }
}
