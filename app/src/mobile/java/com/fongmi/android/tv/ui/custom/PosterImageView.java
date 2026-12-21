package com.fongmi.android.tv.ui.custom;

import android.content.Context;
import android.util.AttributeSet;

import com.google.android.material.imageview.ShapeableImageView;

/** 固定 2:3 比例的封面图，宽度由布局决定，高度自动按比例计算。 */
public class PosterImageView extends ShapeableImageView {

    public PosterImageView(Context context) {
        super(context);
    }

    public PosterImageView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public PosterImageView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        int width = getMeasuredWidth();
        if (width <= 0) return;
        int height = Math.round(width * 1.5f);
        setMeasuredDimension(width, height);
    }
}