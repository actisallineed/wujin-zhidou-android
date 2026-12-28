package io.github.wujinzhidou;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.media.Image;
import android.media.ImageReader;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Size;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.NotFoundException;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.PlanarYUVLuminanceSource;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

public final class QrScannerActivity extends Activity {
    public static final String EXTRA_TEXT = "qr_text";
    private TextureView preview;
    private HandlerThread cameraThread;
    private Handler cameraHandler;
    private CameraDevice camera;
    private CameraCaptureSession session;
    private ImageReader imageReader;
    private Surface previewSurface;
    private Size previewSize = new Size(1280, 720);
    private final Semaphore cameraLock = new Semaphore(1);
    private volatile boolean delivered;
    private volatile long lastDecodeAt;
    private int sensorOrientation = 90;
    private final MultiFormatReader reader = new MultiFormatReader();

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);
        reader.setHints(Collections.singletonMap(DecodeHintType.POSSIBLE_FORMATS, Arrays.asList(BarcodeFormat.QR_CODE)));

        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(Color.BLACK);
        preview = new TextureView(this);
        frame.addView(preview, new FrameLayout.LayoutParams(-1, -1));
        TextView instructions = new TextView(this);
        instructions.setText("对准房主屏幕上的房间二维码");
        instructions.setTextColor(Color.WHITE);
        instructions.setTextSize(17);
        instructions.setGravity(Gravity.CENTER);
        instructions.setBackgroundColor(0x99000000);
        FrameLayout.LayoutParams instructionParams = new FrameLayout.LayoutParams(-1, dp(54), Gravity.TOP);
        frame.addView(instructions, instructionParams);

        ScanGuide guide = new ScanGuide(this);
        frame.addView(guide, new FrameLayout.LayoutParams(-1, -1));
        TextView cancel = new TextView(this);
        cancel.setText("取消");
        cancel.setTextColor(Color.WHITE);
        cancel.setTextSize(16);
        cancel.setGravity(Gravity.CENTER);
        cancel.setBackgroundColor(0x99000000);
        FrameLayout.LayoutParams cancelParams = new FrameLayout.LayoutParams(dp(84), dp(48), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        cancelParams.bottomMargin = dp(30);
        frame.addView(cancel, cancelParams);
        cancel.setOnClickListener(v -> finish());
        setContentView(frame);
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "需要相机权限才能扫码", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        preview.setSurfaceTextureListener(surfaceListener);
    }

    private final TextureView.SurfaceTextureListener surfaceListener = new TextureView.SurfaceTextureListener() {
        @Override public void onSurfaceTextureAvailable(SurfaceTexture texture, int width, int height) { openCamera(); }
        @Override public void onSurfaceTextureSizeChanged(SurfaceTexture texture, int width, int height) { configureTransform(width, height); }
        @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture texture) { return true; }
        @Override public void onSurfaceTextureUpdated(SurfaceTexture texture) { }
    };

    @Override protected void onResume() {
        super.onResume();
        cameraThread = new HandlerThread("wujin-qr-camera");
        cameraThread.start();
        cameraHandler = new Handler(cameraThread.getLooper());
        if (preview != null && preview.isAvailable() && camera == null) openCamera();
    }

    @Override protected void onPause() {
        closeCamera();
        if (cameraThread != null) {
            cameraThread.quitSafely();
            try { cameraThread.join(1000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            cameraThread = null;
            cameraHandler = null;
        }
        super.onPause();
    }

    private void openCamera() {
        if (cameraHandler == null || delivered) return;
        CameraManager manager = (CameraManager) getSystemService(Context.CAMERA_SERVICE);
        try {
            String selected = null;
            int sensorOrientation = 90;
            for (String id : manager.getCameraIdList()) {
                CameraCharacteristics characteristics = manager.getCameraCharacteristics(id);
                Integer facing = characteristics.get(CameraCharacteristics.LENS_FACING);
                if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) {
                    selected = id;
                    Integer orientation = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION);
                    if (orientation != null) sensorOrientation = orientation;
                    android.hardware.camera2.params.StreamConfigurationMap map =
                            characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
                    if (map != null) {
                        Size[] sizes = map.getOutputSizes(android.graphics.ImageFormat.YUV_420_888);
                        if (sizes != null && sizes.length > 0) {
                            Size suitable = null;
                            for (Size size : sizes) {
                                if (size.getWidth() <= 1280 && size.getHeight() <= 720
                                        && (suitable == null || (long) size.getWidth() * size.getHeight()
                                        > (long) suitable.getWidth() * suitable.getHeight())) suitable = size;
                            }
                            previewSize = suitable == null ? sizes[0] : suitable;
                        }
                    }
                    break;
                }
            }
            if (selected == null) throw new IllegalStateException("没有可用的后置相机");
            cameraLock.acquire();
            manager.openCamera(selected, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice opened) {
                    cameraLock.release();
                    camera = opened;
                    createPreview();
                }
                @Override public void onDisconnected(CameraDevice opened) {
                    cameraLock.release();
                    opened.close();
                    camera = null;
                }
                @Override public void onError(CameraDevice opened, int error) {
                    cameraLock.release();
                    opened.close();
                    camera = null;
                    runOnUiThread(() -> Toast.makeText(QrScannerActivity.this, "相机启动失败", Toast.LENGTH_LONG).show());
                    finish();
                }
            }, cameraHandler);
        } catch (Exception e) {
            if (cameraLock.availablePermits() == 0) cameraLock.release();
            Toast.makeText(this, "相机启动失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
            finish();
        }
    }

    private void createPreview() {
        if (camera == null || preview.getSurfaceTexture() == null) return;
        try {
            imageReader = ImageReader.newInstance(previewSize.getWidth(), previewSize.getHeight(), android.graphics.ImageFormat.YUV_420_888, 2);
            imageReader.setOnImageAvailableListener(this::decodeLatest, cameraHandler);
            SurfaceTexture texture = preview.getSurfaceTexture();
            texture.setDefaultBufferSize(previewSize.getWidth(), previewSize.getHeight());
            Surface display = new Surface(texture);
            previewSurface = display;
            Surface analysis = imageReader.getSurface();
            CaptureRequest.Builder request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            request.addTarget(display);
            request.addTarget(analysis);
            request.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO);
            request.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
            camera.createCaptureSession(Arrays.asList(display, analysis), new CameraCaptureSession.StateCallback() {
                @Override public void onConfigured(CameraCaptureSession configured) {
                    if (camera == null) { configured.close(); return; }
                    session = configured;
                    try { session.setRepeatingRequest(request.build(), null, cameraHandler); }
                    catch (CameraAccessException e) { failCamera(e); }
                    configureTransform(preview.getWidth(), preview.getHeight());
                }
                @Override public void onConfigureFailed(CameraCaptureSession failed) { failCamera(new Exception("无法启动扫码预览")); }
            }, cameraHandler);
        } catch (Exception e) {
            failCamera(e);
        }
    }

    private void decodeLatest(ImageReader source) {
        Image image = source.acquireLatestImage();
        if (image == null) return;
        try {
            long now = android.os.SystemClock.uptimeMillis();
            if (now - lastDecodeAt < 220) return;
            lastDecodeAt = now;
            Image.Plane plane = image.getPlanes()[0];
            ByteBuffer buffer = plane.getBuffer().duplicate();
            int width = image.getWidth();
            int height = image.getHeight();
            byte[] luminance = new byte[width * height];
            int base = buffer.position();
            int rowStride = plane.getRowStride();
            int pixelStride = plane.getPixelStride();
            for (int y = 0; y < height; y++) {
                int row = base + y * rowStride;
                for (int x = 0; x < width; x++) luminance[y * width + x] = buffer.get(row + x * pixelStride);
            }
            int cropSize = Math.min(width, height);
            int cropLeft = (width - cropSize) / 2;
            int cropTop = (height - cropSize) / 2;
            PlanarYUVLuminanceSource sourceImage = new PlanarYUVLuminanceSource(
                    luminance, width, height, cropLeft, cropTop, cropSize, cropSize, false);
            Result result = reader.decodeWithState(new BinaryBitmap(new HybridBinarizer(sourceImage)));
            if (result != null && !delivered) {
                delivered = true;
                runOnUiThread(() -> {
                    setResult(RESULT_OK, new Intent().putExtra(EXTRA_TEXT, result.getText()));
                    finish();
                });
            }
        } catch (NotFoundException ignored) {
        } catch (Exception e) {
            reader.reset();
        } finally {
            image.close();
        }
    }

    private void configureTransform(int viewWidth, int viewHeight) {
        if (viewWidth == 0 || viewHeight == 0 || preview == null) return;
        int rotation = getWindowManager().getDefaultDisplay().getRotation();
        boolean rotate = rotation == Surface.ROTATION_0 || rotation == Surface.ROTATION_180;
        RectF view = new RectF(0, 0, viewWidth, viewHeight);
        RectF buffer = rotate
                ? new RectF(0, 0, previewSize.getHeight(), previewSize.getWidth())
                : new RectF(0, 0, previewSize.getWidth(), previewSize.getHeight());
        Matrix matrix = new Matrix();
        float centerX = view.centerX();
        float centerY = view.centerY();
        buffer.offset(centerX - buffer.centerX(), centerY - buffer.centerY());
        matrix.setRectToRect(view, buffer, Matrix.ScaleToFit.FILL);
        float scale = Math.max((float) viewHeight / previewSize.getHeight(), (float) viewWidth / previewSize.getWidth());
        matrix.postScale(scale, scale, centerX, centerY);
            if (rotate) matrix.postRotate(sensorOrientation, centerX, centerY);
        preview.setTransform(matrix);
    }

    private void failCamera(Exception e) {
        runOnUiThread(() -> {
            Toast.makeText(this, "扫码相机不可用：" + e.getMessage(), Toast.LENGTH_LONG).show();
            finish();
        });
    }

    private void closeCamera() {
        boolean acquired = false;
        try { acquired = cameraLock.tryAcquire(1500, TimeUnit.MILLISECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        if (!acquired) return;
        try {
            if (session != null) { session.close(); session = null; }
            if (camera != null) { camera.close(); camera = null; }
            if (imageReader != null) { imageReader.close(); imageReader = null; }
            if (previewSurface != null) { previewSurface.release(); previewSurface = null; }
        } finally {
            cameraLock.release();
        }
    }

    private int dp(int value) { return (int) (value * getResources().getDisplayMetrics().density + .5f); }

    private static final class ScanGuide extends View {
        private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        ScanGuide(Context context) { super(context); setLayerType(View.LAYER_TYPE_SOFTWARE, null); }
        @Override protected void onDraw(android.graphics.Canvas canvas) {
            super.onDraw(canvas);
            float side = Math.min(getWidth(), getHeight()) * .68f;
            float left = (getWidth() - side) / 2f;
            float top = (getHeight() - side) / 2f;
            paint.setStyle(android.graphics.Paint.Style.STROKE);
            paint.setStrokeWidth(5f);
            paint.setColor(0xffd4b779);
            canvas.drawRoundRect(left, top, left + side, top + side, 18f, 18f, paint);
        }
    }
}
