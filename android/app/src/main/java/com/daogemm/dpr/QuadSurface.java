package com.daogemm.dpr;

import android.content.Context;
import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;

import quad_native.QuadNative;

/**
 * 承载引擎画面的 SurfaceView。
 *
 * 触摸/按键的转换逻辑与 miniquad 官方模板一致：引擎侧只有
 * `surfaceOnTouch(id, phase, x, y)` 一个入口，phase 约定
 * 0=move、1=up、2=down、3=cancel，多指时用 pointerId 区分。
 */
public final class QuadSurface extends SurfaceView implements View.OnTouchListener, View.OnKeyListener, SurfaceHolder.Callback {

    private static final String TAG = "DPRecorder";

    public QuadSurface(Context context) {
        super(context);
        getHolder().addCallback(this);
        setFocusable(true);
        setFocusableInTouchMode(true);
        requestFocus();
        setOnTouchListener(this);
        setOnKeyListener(this);
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        Log.i(TAG, "surfaceCreated");
        QuadNative.surfaceOnSurfaceCreated(holder.getSurface());
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        Log.i(TAG, "surfaceDestroyed");
        QuadNative.surfaceOnSurfaceDestroyed(holder.getSurface());
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        Log.i(TAG, "surfaceChanged " + width + "x" + height);
        QuadNative.surfaceOnSurfaceChanged(holder.getSurface(), width, height);
    }

    /**
     * 毫秒时间戳，与引擎的 `CLOCK_MONOTONIC` 同源。
     *
     * 引擎用它算「按下发生在谱面第几秒」，用错基准（比如 `uptimeMillis`、`currentTimeMillis`）
     * 会让每根手指的判定时刻错到天上去 —— 表现就是所有按键都点不中。
     */
    private static long touchTime() {
        return System.nanoTime() / 1_000_000L;
    }

    @Override
    public boolean onTouch(View v, MotionEvent event) {
        final int pointerCount = event.getPointerCount();
        final long time = touchTime();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_MOVE:
                for (int i = 0; i < pointerCount; i++) {
                    QuadNative.surfaceOnTouch(event.getPointerId(i), 0, event.getX(i), event.getY(i), time);
                }
                break;
            case MotionEvent.ACTION_UP:
                QuadNative.surfaceOnTouch(event.getPointerId(0), 1, event.getX(0), event.getY(0), time);
                break;
            case MotionEvent.ACTION_DOWN:
                QuadNative.surfaceOnTouch(event.getPointerId(0), 2, event.getX(0), event.getY(0), time);
                break;
            case MotionEvent.ACTION_POINTER_UP: {
                final int idx = event.getActionIndex();
                QuadNative.surfaceOnTouch(event.getPointerId(idx), 1, event.getX(idx), event.getY(idx), time);
                break;
            }
            case MotionEvent.ACTION_POINTER_DOWN: {
                final int idx = event.getActionIndex();
                QuadNative.surfaceOnTouch(event.getPointerId(idx), 2, event.getX(idx), event.getY(idx), time);
                break;
            }
            case MotionEvent.ACTION_CANCEL:
                for (int i = 0; i < pointerCount; i++) {
                    QuadNative.surfaceOnTouch(event.getPointerId(i), 3, event.getX(i), event.getY(i), time);
                }
                break;
            default:
                break;
        }
        return true;
    }

    @SuppressWarnings("deprecation")
    @Override
    public boolean onKey(View v, int keyCode, KeyEvent event) {
        // 返回键必须放走：这个监听器对其它键一律 `return true`，如果它拿着焦点，
        // KEYCODE_BACK 会被吞在这里，Activity 的 OnBackPressedDispatcher（Compose 的
        // BackHandler）就永远收不到 —— 表现是「返回键/手势没反应」或走系统默认退出。
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            return false;
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode != 0) {
            QuadNative.surfaceOnKeyDown(keyCode);
        }
        if (event.getAction() == KeyEvent.ACTION_UP && keyCode != 0) {
            QuadNative.surfaceOnKeyUp(keyCode);
        }
        if (event.getAction() == KeyEvent.ACTION_UP || event.getAction() == KeyEvent.ACTION_MULTIPLE) {
            int character = event.getUnicodeChar();
            if (character == 0) {
                String characters = event.getCharacters();
                if (characters != null && characters.length() > 0) {
                    character = characters.charAt(0);
                }
            }
            if (character != 0) {
                QuadNative.surfaceOnCharacter(character);
            }
        }
        return true;
    }
}
