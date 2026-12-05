package io.opennoodoe.app;

import android.annotation.SuppressLint;
import android.content.Context;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Range;
import android.view.Surface;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** Back-camera video recorder of the test app (from the guided tests of November) (Camera2 + MediaRecorder, no audio) with an optional preview surface. */
final class VideoRecorder {
    interface Listener {
        void onMessage(String message);
    }

    private final Context context;
    private final Listener listener;
    private HandlerThread thread;
    private Handler handler;
    private CameraDevice camera;
    private CameraCaptureSession session;
    private MediaRecorder recorder;
    private File file;
    private volatile boolean recording;
    private volatile boolean starting;

    VideoRecorder(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    boolean isActive() {
        return recording || starting;
    }

    File file() {
        return file;
    }

    @SuppressLint("MissingPermission")
    synchronized void start(File output, Surface preview) {
        if (isActive()) return;
        starting = true;
        file = output;
        try {
            //noinspection ResultOfMethodCallIgnored
            output.getParentFile().mkdirs();
            thread = new HandlerThread("video-recorder");
            thread.start();
            handler = new Handler(thread.getLooper());
            CameraManager manager = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
            String cameraId = null;
            CameraCharacteristics characteristics = null;
            for (String id : manager.getCameraIdList()) {
                CameraCharacteristics c = manager.getCameraCharacteristics(id);
                Integer facing = c.get(CameraCharacteristics.LENS_FACING);
                if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) {
                    cameraId = id;
                    characteristics = c;
                    break;
                }
            }
            if (cameraId == null) throw new IllegalStateException("no hay cámara trasera");
            Integer sensor = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION);
            final Range<Integer> exposure = characteristics.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE);

            recorder = new MediaRecorder();
            recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            recorder.setOutputFile(output.getAbsolutePath());
            recorder.setVideoEncodingBitRate(1_500_000); // ~11 MB per minute
            recorder.setVideoFrameRate(30);
            recorder.setVideoSize(1280, 720);
            recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
            recorder.setOrientationHint(sensor == null ? 90 : sensor);
            recorder.prepare();

            manager.openCamera(cameraId, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice device) {
                    camera = device;
                    try {
                        List<Surface> surfaces = new ArrayList<>();
                        if (preview != null && preview.isValid()) surfaces.add(preview);
                        surfaces.add(recorder.getSurface());
                        device.createCaptureSession(surfaces, new CameraCaptureSession.StateCallback() {
                            @Override public void onConfigured(CameraCaptureSession configured) {
                                session = configured;
                                try {
                                    CaptureRequest.Builder builder = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD);
                                    for (Surface surface : surfaces) builder.addTarget(surface);
                                    builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO);
                                    // The display is much brighter than the surroundings: darken the exposure (half of the minimum) so it is not blown out.
                                    if (exposure != null) builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, exposure.getLower() / 2);
                                    configured.setRepeatingRequest(builder.build(), null, handler);
                                    recorder.start();
                                    recording = true;
                                    starting = false;
                                    listener.onMessage("VIDEO START " + output.getName());
                                } catch (CameraAccessException | RuntimeException error) {
                                    fail("no se pudo empezar a grabar: " + error);
                                }
                            }

                            @Override public void onConfigureFailed(CameraCaptureSession failed) {
                                fail("la cámara no pudo configurarse");
                            }
                        }, handler);
                    } catch (CameraAccessException | RuntimeException error) {
                        fail("error de cámara: " + error);
                    }
                }

                @Override public void onDisconnected(CameraDevice device) { fail("cámara desconectada"); }

                @Override public void onError(CameraDevice device, int error) { fail("error de cámara " + error); }
            }, handler);
        } catch (CameraAccessException | RuntimeException | java.io.IOException error) {
            fail("no se pudo abrir la cámara: " + error);
        }
    }

    private void fail(String message) {
        listener.onMessage("VIDEO ERROR " + message);
        cleanup();
    }

    synchronized void stop() {
        if (!isActive()) return;
        boolean wasRecording = recording;
        recording = false;
        starting = false;
        try {
            if (session != null) {
                session.stopRepeating();
                session.abortCaptures();
            }
        } catch (CameraAccessException | RuntimeException ignored) {
        }
        if (recorder != null && wasRecording) {
            try {
                recorder.stop();
            } catch (RuntimeException error) {
                listener.onMessage("VIDEO ERROR al parar: " + error);
            }
        }
        long bytes = file == null ? 0 : file.length();
        cleanup();
        listener.onMessage("VIDEO STOP " + (file == null ? "" : file.getName()) + " bytes=" + bytes);
    }

    private synchronized void cleanup() {
        recording = false;
        starting = false;
        try { if (session != null) session.close(); } catch (RuntimeException ignored) { }
        try { if (camera != null) camera.close(); } catch (RuntimeException ignored) { }
        try { if (recorder != null) recorder.release(); } catch (RuntimeException ignored) { }
        session = null;
        camera = null;
        recorder = null;
        if (thread != null) {
            thread.quitSafely();
            thread = null;
        }
    }
}
