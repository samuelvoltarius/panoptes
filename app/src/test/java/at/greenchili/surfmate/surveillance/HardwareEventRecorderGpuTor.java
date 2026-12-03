package at.greenchili.surfmate.surveillance;

/** Testzugang zur paketinternen Auto-Upload-Regel von {@link HardwareEventRecorderGpu.VideoUploadPolicy}. */
public final class HardwareEventRecorderGpuTor {
    private HardwareEventRecorderGpuTor() {}

    public static boolean autoUpload(String datei) {
        return HardwareEventRecorderGpu.VideoUploadPolicy.AUTOMATIC.shouldAutoUpload(datei);
    }
}
