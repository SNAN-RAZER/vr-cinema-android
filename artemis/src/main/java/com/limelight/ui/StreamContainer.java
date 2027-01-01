package com.limelight.ui;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.PixelFormat;
import android.opengl.GLSurfaceView;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.google.android.material.button.MaterialButton;
import com.limelight.Game;
import com.limelight.LimeLog;
import com.limelight.R;
import com.limelight.preferences.PreferenceConfiguration;
import com.limelight.utils.Stereo3DRenderer;
import com.limelight.utils.VrHeadsetRenderer;

/**
 * A container that manages different stream display modes and now correctly
 * handles all input callbacks, aspect ratio scaling, and a robust surface lifecycle.
 * It uses SurfaceView for 2D and GLSurfaceView for both 3D modes.
 */
public class StreamContainer extends FrameLayout implements SurfaceHolder.Callback, Stereo3DRenderer.OnSurfaceReadyListener {

    public interface InputCallbacks {
        boolean handleKeyUp(KeyEvent event);
        boolean handleKeyDown(KeyEvent event);
        boolean handleCommitText(CharSequence text);
        boolean handleDeleteSurroundingText(int beforeLength, int afterLength);
        boolean handleFocusChange(boolean hasWindowFocus);
    }

    public enum StreamMode {
        MODE_2D,
        MODE_AI_3D,
        MODE_AI_3D_MOVIE,
        MODE_VR_HEADSET
    }

    private Game game;
    private PreferenceConfiguration prefConfig;
    private Stereo3DRenderer mStereoRenderer;
    private VrHeadsetRenderer mVrRenderer;
    private GestureDetector mVrDoubleTapDetector;
    private View mVrSetupPanel;

    private SurfaceView mSurfaceView;
    private Surface mCurrentSurface;
    private Runnable onSurfaceAvailable;
    private StreamMode renderMode = null;
    private InputCallbacks mInputCallbacks;
    private boolean commitTextEnabled = false;

    private double desiredAspectRatio;
    private boolean fillDisplay = false;

    private boolean isSurfaceReady = false;

    public StreamContainer(Context context, AttributeSet attrs) {
        super(context, attrs);

        setFocusable(true);
        setFocusableInTouchMode(true);
    }

    public void init(Game game, PreferenceConfiguration prefConfig) {
        if (this.game != null) {
            return;
        }

        this.game = game;
        this.prefConfig = prefConfig;
        this.renderMode = mapIntToStreamMode(prefConfig.renderMode);

        Stereo3DRenderer.isMovieMode = renderMode == StreamMode.MODE_AI_3D_MOVIE;

        isSurfaceReady = false;
        mCurrentSurface = null;

        Context context = getContext();
        LayoutParams childParams = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT);

        // Always craete a surface view as a Workaround for the sizing issue of GLSurfaceView
        mSurfaceView = new SurfaceView(context);
        addView(mSurfaceView, childParams);

        if (renderMode == StreamMode.MODE_VR_HEADSET) {
            mVrDoubleTapDetector = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
                @Override
                public boolean onDoubleTap(MotionEvent e) {
                    if (mVrRenderer != null) {
                        mVrRenderer.recenter();
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                        Toast.makeText(getContext(), "VR screen recentered", Toast.LENGTH_SHORT).show();
                    }
                    return true;
                }
            });
            GLSurfaceView glSurfaceView = new GLSurfaceView(context);
            glSurfaceView.setEGLContextClientVersion(2);
            glSurfaceView.setPreserveEGLContextOnPause(true);
            mVrRenderer = new VrHeadsetRenderer(context, this);
            mVrRenderer.setVideoSize(prefConfig.width, prefConfig.height);
            glSurfaceView.setRenderer(mVrRenderer);
            glSurfaceView.setRenderMode(GLSurfaceView.RENDERMODE_CONTINUOUSLY);
            mSurfaceView = glSurfaceView;
            addView(mSurfaceView, childParams);
            attachVrSetupOverlay(context, childParams);
        } else if (renderMode != StreamMode.MODE_2D) {
            GLSurfaceView glSurfaceView = new GLSurfaceView(context);
            glSurfaceView.setEGLContextClientVersion(3);
            mStereoRenderer = new Stereo3DRenderer(glSurfaceView, this, context, prefConfig);
            glSurfaceView.setRenderer(mStereoRenderer);
            glSurfaceView.setRenderMode(GLSurfaceView.RENDERMODE_WHEN_DIRTY);
            mSurfaceView = glSurfaceView;
            addView(mSurfaceView, childParams);
        }

        mSurfaceView.getHolder().addCallback(this);
        if (mSurfaceView.getHolder().getSurface() != null && mSurfaceView.getHolder().getSurface().isValid()) {
            surfaceChanged(mSurfaceView.getHolder(), PixelFormat.RGBA_8888, mSurfaceView.getWidth(), mSurfaceView.getHeight());
        }
    }

    // --- Aspect Ratio and Scaling Logic ---
    public void setDesiredAspectRatio(double aspectRatio) {
        this.desiredAspectRatio = aspectRatio;
        if (mVrRenderer != null && aspectRatio > 0.3) {
            mVrRenderer.setVideoAspect((float) aspectRatio);
        }
        requestLayout();
    }

    public void setFillDisplay(boolean fillDisplay) {
        this.fillDisplay = fillDisplay;
        requestLayout();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        if (renderMode != StreamMode.MODE_2D) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
            return;
        }
        if (desiredAspectRatio == 0) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
            return;
        }

        int widthSize = MeasureSpec.getSize(widthMeasureSpec);
        int heightSize = MeasureSpec.getSize(heightMeasureSpec);
        int measuredHeight, measuredWidth;

        if (fillDisplay) {
            if (widthSize < heightSize * desiredAspectRatio) {
                measuredHeight = heightSize;
                measuredWidth = (int)(heightSize * desiredAspectRatio);
            } else {
                measuredWidth = widthSize;
                measuredHeight = (int)(widthSize / desiredAspectRatio);
            }
        } else {
            if (widthSize > heightSize * desiredAspectRatio) {
                measuredHeight = heightSize;
                measuredWidth = (int)(measuredHeight * desiredAspectRatio);
            } else {
                measuredWidth = widthSize;
                measuredHeight = (int)(measuredWidth / desiredAspectRatio);
            }
        }

        setMeasuredDimension(measuredWidth, measuredHeight);
        int childWidthMeasureSpec = MeasureSpec.makeMeasureSpec(measuredWidth, MeasureSpec.EXACTLY);
        int childHeightMeasureSpec = MeasureSpec.makeMeasureSpec(measuredHeight, MeasureSpec.EXACTLY);
        measureChildren(childWidthMeasureSpec, childHeightMeasureSpec);
    }

    private void attachVrSetupOverlay(Context context, LayoutParams params) {
        final SharedPreferences vrPrefs = context.getSharedPreferences("vr_cinema_prefs", Context.MODE_PRIVATE);
        View overlay = LayoutInflater.from(context).inflate(R.layout.vr_stream_setup_overlay, this, false);
        addView(overlay, params);

        final Button btnOpen = overlay.findViewById(R.id.btnVrQuickSetup);
        final View panel = overlay.findViewById(R.id.vrQuickPanel);
        mVrSetupPanel = panel;

        final TextView txtZoom = overlay.findViewById(R.id.txtVrZoomLabel);
        final SeekBar seekZoom = overlay.findViewById(R.id.seekVrZoom);
        final Button btnZoomOut = overlay.findViewById(R.id.btnVrZoomOut);
        final Button btnZoomIn = overlay.findViewById(R.id.btnVrZoomIn);

        final TextView txtSize = overlay.findViewById(R.id.txtVrSizeLabel);
        final SeekBar seekSize = overlay.findViewById(R.id.seekVrSize);
        final Button btnSizeDown = overlay.findViewById(R.id.btnVrSizeDown);
        final Button btnSizeUp = overlay.findViewById(R.id.btnVrSizeUp);

        final TextView txtIpd = overlay.findViewById(R.id.txtVrIpdLabel);
        final SeekBar seekIpd = overlay.findViewById(R.id.seekVrIpd);

        final TextView txtDist = overlay.findViewById(R.id.txtVrDistLabel);
        final SeekBar seekDist = overlay.findViewById(R.id.seekVrDist);

        final TextView txtBtnSize = overlay.findViewById(R.id.txtVrBtnSizeLabel);
        final SeekBar seekBtnSize = overlay.findViewById(R.id.seekVrBtnSize);

        final TextView txtQuality = overlay.findViewById(R.id.txtVrQualityLabel);
        final Button btnQualStd = overlay.findViewById(R.id.btnVrQualStd);
        final Button btnQualHigh = overlay.findViewById(R.id.btnVrQualHigh);
        final Button btnQualStream = overlay.findViewById(R.id.btnVrQualStream);

        final Switch swTrack = overlay.findViewById(R.id.switchVrHeadTrack);
        final Switch swCurved = overlay.findViewById(R.id.switchVrCurved);
        final Switch swDivider = overlay.findViewById(R.id.switchVrDivider);

        final Button btnRecenter = overlay.findViewById(R.id.btnVrRecenter);
        final Button btnReset = overlay.findViewById(R.id.btnVrReset);
        final Button btnClose = overlay.findViewById(R.id.btnVrClose);

        final Runnable applyBtnScale = () -> {
            float scale = Math.max(0.50f, Math.min(1.50f, vrPrefs.getFloat("vr_setup_btn_scale", 0.75f)));
            float density = context.getResources().getDisplayMetrics().density;
            int padH = Math.max(4, Math.round(12f * scale * density));
            int padV = Math.max(2, Math.round(6f * scale * density));
            int minH = Math.max(18, Math.round(34f * scale * density));
            btnOpen.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f * scale);
            btnOpen.setPadding(padH, padV, padH, padV);
            btnOpen.setMinimumHeight(minH);
            btnOpen.setMinHeight(minH);
            if (btnOpen instanceof MaterialButton) {
                ((MaterialButton) btnOpen).setCornerRadius(minH / 2);
            }
            if (txtBtnSize != null) {
                txtBtnSize.setText("VR Button Size: " + Math.round(scale * 100f) + "%");
            }
            if (seekBtnSize != null) {
                seekBtnSize.setProgress(Math.max(0, Math.min(100, Math.round((scale - 0.50f) * 100f))));
            }
        };

        final Runnable applyQualityUi = () -> {
            int q = Math.max(0, Math.min(2, vrPrefs.getInt("vr_render_quality", 1)));
            if (txtQuality != null) {
                txtQuality.setText(q == 0 ? "Render Quality: 1.0× (Light)"
                        : q == 2 ? "Render Quality: Match Stream (Max 1440p)"
                        : "Render Quality: 1.25× (High)");
            }
            int activeBg = 0xFF0EA5E9;
            int idleBg = 0xFF1E293B;
            if (btnQualStd != null) btnQualStd.setBackgroundColor(q == 0 ? activeBg : idleBg);
            if (btnQualHigh != null) btnQualHigh.setBackgroundColor(q == 1 ? activeBg : idleBg);
            if (btnQualStream != null) btnQualStream.setBackgroundColor(q == 2 ? activeBg : idleBg);
            if (mVrRenderer != null) mVrRenderer.reloadSettings();
        };

        final Runnable refreshUi = () -> {
            float zoom = vrPrefs.getFloat("screen_zoom", 1.00f);
            float size = vrPrefs.getFloat("screen_size", 1.00f);
            float ipd = vrPrefs.getFloat("ipd_offset", 0.00f);
            float dist = vrPrefs.getFloat("distortion", 0.15f);
            boolean track = vrPrefs.getBoolean("head_tracking", true);
            boolean curved = vrPrefs.getBoolean("curved_screen", true);
            boolean div = vrPrefs.getBoolean("show_divider", true);

            txtZoom.setText("Zoom: " + Math.round(zoom * 100f) + "%");
            seekZoom.setProgress(Math.max(0, Math.min(150, Math.round((zoom - 0.50f) * 100f))));
            txtSize.setText("Screen Size: " + Math.round(size * 100f) + "%");
            seekSize.setProgress(Math.max(0, Math.min(150, Math.round((size - 0.50f) * 100f))));
            txtIpd.setText("Eye Separation (IPD): " + Math.round(ipd * 400f) + "%");
            seekIpd.setProgress(Math.max(0, Math.min(100, Math.round(ipd * 200f + 50f))));
            txtDist.setText("Lens Distortion: " + Math.round(dist * 100f) + "%");
            seekDist.setProgress(Math.max(0, Math.min(60, Math.round(dist * 100f))));
            applyBtnScale.run();
            applyQualityUi.run();

            if (swTrack.isChecked() != track) swTrack.setChecked(track);
            if (swCurved.isChecked() != curved) swCurved.setChecked(curved);
            if (swDivider.isChecked() != div) swDivider.setChecked(div);
            if (mVrRenderer != null) mVrRenderer.reloadSettings();
        };
        refreshUi.run();

        btnOpen.setOnClickListener(v -> {
            refreshUi.run();
            panel.setVisibility(panel.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
        });
        btnClose.setOnClickListener(v -> panel.setVisibility(View.GONE));
        btnRecenter.setOnClickListener(v -> {
            if (mVrRenderer != null) mVrRenderer.recenter();
            Toast.makeText(getContext(), "VR screen recentered", Toast.LENGTH_SHORT).show();
        });
        btnReset.setOnClickListener(v -> {
            vrPrefs.edit()
                    .putFloat("screen_zoom", 1.00f)
                    .putFloat("screen_size", 1.00f)
                    .putFloat("ipd_offset", 0.00f)
                    .putFloat("distortion", 0.15f)
                    .putFloat("vr_setup_btn_scale", 0.75f)
                    .putInt("vr_render_quality", 1)
                    .putBoolean("head_tracking", true)
                    .putBoolean("curved_screen", true)
                    .putBoolean("show_divider", true)
                    .apply();
            refreshUi.run();
            if (mVrRenderer != null) mVrRenderer.recenter();
        });

        btnZoomOut.setOnClickListener(v -> {
            float z = Math.max(0.50f, vrPrefs.getFloat("screen_zoom", 1.00f) - 0.10f);
            vrPrefs.edit().putFloat("screen_zoom", z).apply();
            refreshUi.run();
        });
        btnZoomIn.setOnClickListener(v -> {
            float z = Math.min(2.00f, vrPrefs.getFloat("screen_zoom", 1.00f) + 0.10f);
            vrPrefs.edit().putFloat("screen_zoom", z).apply();
            refreshUi.run();
        });
        btnSizeDown.setOnClickListener(v -> {
            float s = Math.max(0.50f, vrPrefs.getFloat("screen_size", 1.00f) - 0.10f);
            vrPrefs.edit().putFloat("screen_size", s).apply();
            refreshUi.run();
        });
        btnSizeUp.setOnClickListener(v -> {
            float s = Math.min(2.00f, vrPrefs.getFloat("screen_size", 1.00f) + 0.10f);
            vrPrefs.edit().putFloat("screen_size", s).apply();
            refreshUi.run();
        });

        seekZoom.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                if (!fromUser) return;
                float z = 0.50f + p / 100f;
                vrPrefs.edit().putFloat("screen_zoom", z).apply();
                txtZoom.setText("Zoom: " + Math.round(z * 100f) + "%");
                if (mVrRenderer != null) mVrRenderer.reloadSettings();
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) {}
        });
        seekSize.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                if (!fromUser) return;
                float s = 0.50f + p / 100f;
                vrPrefs.edit().putFloat("screen_size", s).apply();
                txtSize.setText("Screen Size: " + Math.round(s * 100f) + "%");
                if (mVrRenderer != null) mVrRenderer.reloadSettings();
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) {}
        });
        seekIpd.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                if (!fromUser) return;
                float ipd = (p - 50) / 200f;
                vrPrefs.edit().putFloat("ipd_offset", ipd).apply();
                txtIpd.setText("Eye Separation (IPD): " + Math.round(ipd * 400f) + "%");
                if (mVrRenderer != null) mVrRenderer.reloadSettings();
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) {}
        });
        seekDist.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                if (!fromUser) return;
                float d = p / 100f;
                vrPrefs.edit().putFloat("distortion", d).apply();
                txtDist.setText("Lens Distortion: " + Math.round(d * 100f) + "%");
                if (mVrRenderer != null) mVrRenderer.reloadSettings();
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) {}
        });
        if (seekBtnSize != null) {
            seekBtnSize.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                    if (!fromUser) return;
                    float scale = 0.50f + p / 100f;
                    vrPrefs.edit().putFloat("vr_setup_btn_scale", scale).apply();
                    applyBtnScale.run();
                }
                @Override public void onStartTrackingTouch(SeekBar sb) {}
                @Override public void onStopTrackingTouch(SeekBar sb) {}
            });
        }
        if (btnQualStd != null) {
            btnQualStd.setOnClickListener(v -> {
                vrPrefs.edit().putInt("vr_render_quality", 0).apply();
                applyQualityUi.run();
            });
        }
        if (btnQualHigh != null) {
            btnQualHigh.setOnClickListener(v -> {
                vrPrefs.edit().putInt("vr_render_quality", 1).apply();
                applyQualityUi.run();
            });
        }
        if (btnQualStream != null) {
            btnQualStream.setOnClickListener(v -> {
                vrPrefs.edit().putInt("vr_render_quality", 2).apply();
                applyQualityUi.run();
            });
        }
        swTrack.setOnCheckedChangeListener((bw, checked) -> {
            vrPrefs.edit().putBoolean("head_tracking", checked).apply();
            if (mVrRenderer != null) {
                mVrRenderer.reloadSettings();
                if (checked) mVrRenderer.recenter();
            }
        });
        swCurved.setOnCheckedChangeListener((bw, checked) -> {
            vrPrefs.edit().putBoolean("curved_screen", checked).apply();
            if (mVrRenderer != null) mVrRenderer.reloadSettings();
        });
        swDivider.setOnCheckedChangeListener((bw, checked) -> {
            vrPrefs.edit().putBoolean("show_divider", checked).apply();
            if (mVrRenderer != null) mVrRenderer.reloadSettings();
        });
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (mVrDoubleTapDetector != null && (mVrSetupPanel == null || mVrSetupPanel.getVisibility() != View.VISIBLE)) {
            mVrDoubleTapDetector.onTouchEvent(ev);
        }
        return super.dispatchTouchEvent(ev);
    }

    public void setInputCallbacks(InputCallbacks callbacks) {
        this.mInputCallbacks = callbacks;
    }

    public void setCommitTextEnabled(boolean enabled) {
        this.commitTextEnabled = enabled;
    }

    @Override
    public boolean onKeyPreIme(int keyCode, KeyEvent event) {
        if (mInputCallbacks != null) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (mInputCallbacks.handleKeyDown(event)) return true;
            } else if (event.getAction() == KeyEvent.ACTION_UP) {
                if (mInputCallbacks.handleKeyUp(event)) return true;
            }
        }
        return super.onKeyPreIme(keyCode, event);
    }

    @Override
    public void onWindowFocusChanged(boolean hasWindowFocus) {
        super.onWindowFocusChanged(hasWindowFocus);
        if (mInputCallbacks != null) {
            mInputCallbacks.handleFocusChange(hasWindowFocus);
        }
    }

    @Override
    public boolean onCheckIsTextEditor() {
        return commitTextEnabled || super.onCheckIsTextEditor();
    }

    @Override
    public InputConnection onCreateInputConnection(EditorInfo outAttrs) {
        if (!commitTextEnabled) {
            return super.onCreateInputConnection(outAttrs);
        }
        outAttrs.inputType = android.text.InputType.TYPE_CLASS_TEXT;
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI;
        return new BaseInputConnection(this, false) {
            @Override
            public boolean commitText(CharSequence text, int newCursorPosition) {
                return mInputCallbacks != null && mInputCallbacks.handleCommitText(text) || super.commitText(text, newCursorPosition);
            }
            @Override
            public boolean deleteSurroundingText(int beforeLength, int afterLength) {
                return mInputCallbacks != null && mInputCallbacks.handleDeleteSurroundingText(beforeLength, afterLength) || super.deleteSurroundingText(beforeLength, afterLength);
            }
        };
    }

    public void setOnSurfaceAvailable(Runnable callback) {
        this.onSurfaceAvailable = callback;
        if (isSurfaceReady && onSurfaceAvailable != null) {
            onSurfaceAvailable.run();
        }
    }

    public Surface getSurface() {
        return mCurrentSurface;
    }

    public SurfaceView getSurfaceView() {
        return mSurfaceView;
    }

    public StreamMode mapIntToStreamMode(int modeIndex) {
        StreamContainer.StreamMode[] modes = StreamContainer.StreamMode.values();
        if (modeIndex >= 0 && modeIndex < modes.length) {
            return modes[modeIndex];
        } else {
            return StreamContainer.StreamMode.MODE_2D;
        }
    }

    private void notifySurfaceReady() {
        isSurfaceReady = true;
        if (onSurfaceAvailable != null) {
            onSurfaceAvailable.run();
        }
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        game.surfaceCreated(holder);
    }
    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        if (renderMode == StreamMode.MODE_2D && width > 0 && height > 0) {
            mCurrentSurface = holder.getSurface();
            notifySurfaceReady();
        }

        game.surfaceChanged(holder, format, width, height);
    }
    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        if (renderMode == StreamMode.MODE_2D) {
            isSurfaceReady = false;
            mCurrentSurface = null;
        } else if (mVrRenderer != null) {
            final VrHeadsetRenderer r = mVrRenderer;
            if (mSurfaceView instanceof GLSurfaceView) {
                ((GLSurfaceView) mSurfaceView).queueEvent(r::onSurfaceDestroyed);
            } else {
                r.onSurfaceDestroyed();
            }
        } else if (mStereoRenderer != null) {
            mStereoRenderer.onSurfaceDestroyed();
        }

        game.surfaceDestroyed(holder);
    }

    @Override
    public void onStereo3DSurfaceReady(Surface surface) {
        if (renderMode != StreamMode.MODE_2D) {
            mCurrentSurface = surface;
            notifySurfaceReady();
        }
    }

    public void recenterVr() {
        if (mVrRenderer != null) {
            mVrRenderer.recenter();
        }
    }

    public void onDestroy() {
        if (mVrRenderer != null) {
            mVrRenderer.stopSensor();
            final VrHeadsetRenderer r = mVrRenderer;
            mVrRenderer = null;
            if (mSurfaceView instanceof GLSurfaceView) {
                ((GLSurfaceView) mSurfaceView).queueEvent(r::onSurfaceDestroyed);
            }
        }
        if (mStereoRenderer != null) {
            mStereoRenderer.onSurfaceDestroyed();
        }
    }
}
