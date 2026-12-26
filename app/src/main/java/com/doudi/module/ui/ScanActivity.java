package com.doudi.module.ui;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.hardware.Camera;
import android.os.Bundle;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.common.HybridBinarizer;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 扫码页：实时相机预览 + ZXing 解码二维码，扫到后把文本通过 RESULT_OK 返回。
 * 用于「添加节点 → 二维码」导入订阅 / 节点链接。
 */
public final class ScanActivity extends Activity implements SurfaceHolder.Callback, Camera.PreviewCallback {

    public static final String EXTRA_TEXT = "text";
    private static final int REQ_CAMERA = 3001;

    private SurfaceView surfaceView;
    private Camera camera;
    private boolean previewing;
    private boolean decoding;
    private boolean finished;
    private final ExecutorService decoder = Executors.newSingleThreadExecutor();
    private final MultiFormatReader reader = new MultiFormatReader();
    private TextView tip;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(0xFF0B0E12);
        getWindow().setNavigationBarColor(0xFF0B0E12);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);

        surfaceView = new SurfaceView(this);
        root.addView(surfaceView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        surfaceView.getHolder().addCallback(this);

        tip = new TextView(this);
        tip.setText("将二维码放入取景框内\n扫描订阅链接或节点链接");
        tip.setTextSize(15f);
        tip.setTextColor(0xFFFFFFFF);
        tip.setGravity(Gravity.CENTER);
        tip.setPadding(24, 24, 24, 24);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        tlp.bottomMargin = 120;
        root.addView(tip, tlp);

        TextView cancel = new TextView(this);
        cancel.setText("取消");
        cancel.setTextSize(15f);
        cancel.setTextColor(0xFFF3F6FA);
        cancel.setGravity(Gravity.CENTER);
        cancel.setPadding(48, 24, 48, 24);
        cancel.setBackgroundColor(0x88222A33);
        cancel.setOnClickListener(v -> finish());
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        clp.bottomMargin = 36;
        root.addView(cancel, clp);

        setContentView(root);

        Map<DecodeHintType, Object> hints = new EnumMap<>(DecodeHintType.class);
        List<BarcodeFormat> formats = new ArrayList<>();
        formats.add(BarcodeFormat.QR_CODE);
        hints.put(DecodeHintType.POSSIBLE_FORMATS, formats);
        hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
        hints.put(DecodeHintType.CHARACTER_SET, "UTF-8");
        reader.setHints(hints);

        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_CAMERA) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                openCamera();
            } else {
                Toast.makeText(this, "没有相机权限，无法扫码", Toast.LENGTH_SHORT).show();
                finish();
            }
        }
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        openCamera();
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        releaseCamera();
    }

    private void openCamera() {
        if (camera != null || surfaceView == null || surfaceView.getHolder().getSurface() == null) {
            return;
        }
        try {
            camera = Camera.open();
            Camera.Parameters p = camera.getParameters();
            Camera.Size best = null;
            for (Camera.Size s : p.getSupportedPreviewSizes()) {
                if (best == null || Math.abs(s.width * s.height - 1280 * 720) < Math.abs(best.width * best.height - 1280 * 720)) {
                    best = s;
                }
            }
            if (best != null) {
                p.setPreviewSize(best.width, best.height);
            }
            try {
                p.setPreviewFormat(android.graphics.ImageFormat.NV21);
            } catch (Throwable ignored) {
            }
            List<String> focusModes = p.getSupportedFocusModes();
            if (focusModes != null && focusModes.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
                p.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            }
            camera.setParameters(p);
            camera.setDisplayOrientation(90);
            camera.setPreviewDisplay(surfaceView.getHolder());
            camera.setPreviewCallback(this);
            camera.startPreview();
            previewing = true;
        } catch (Throwable t) {
            Toast.makeText(this, "打开相机失败：" + t.getClass().getSimpleName(), Toast.LENGTH_SHORT).show();
            releaseCamera();
            finish();
        }
    }

    private void releaseCamera() {
        previewing = false;
        if (camera != null) {
            try {
                camera.setPreviewCallback(null);
                camera.stopPreview();
                camera.release();
            } catch (Throwable ignored) {
            }
            camera = null;
        }
    }

    @Override
    public void onPreviewFrame(byte[] data, Camera cam) {
        if (data == null || decoding || finished) {
            return;
        }
        Camera.Size size;
        try {
            size = cam.getParameters().getPreviewSize();
        } catch (Throwable t) {
            return;
        }
        final int w = size.width;
        final int h = size.height;
        if (data.length < w * h) {
            return;
        }
        decoding = true;
        decoder.execute(() -> {
            String text = null;
            try {
                PlanarYUVLuminanceSource source = new PlanarYUVLuminanceSource(data, w, h, 0, 0, w, h, false);
                BinaryBitmap bitmap = new BinaryBitmap(new HybridBinarizer(source));
                text = reader.decodeWithState(bitmap).getText();
            } catch (Throwable ignored) {
            } finally {
                reader.reset();
                decoding = false;
            }
            if (text != null && !text.trim().isEmpty()) {
                final String out = text.trim();
                runOnUiThread(() -> onScanned(out));
            }
        });
    }

    private void onScanned(String text) {
        if (finished) {
            return;
        }
        finished = true;
        releaseCamera();
        Intent data = new Intent();
        data.putExtra(EXTRA_TEXT, text);
        setResult(RESULT_OK, data);
        finish();
    }

    @Override
    protected void onPause() {
        super.onPause();
        releaseCamera();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        releaseCamera();
        decoder.shutdownNow();
    }
}
