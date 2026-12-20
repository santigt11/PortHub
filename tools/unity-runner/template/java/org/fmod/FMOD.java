package org.fmod;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.res.AssetManager;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.ParcelFileDescriptor;

/**
 * PortHub's own stand-in for the Java side FMOD's Android libraries call into (they look these classes and methods up
 * by name). This build ships no FMOD: the libraries are fetched on the device (see PortHubFmod), and these classes
 * answer their questions from Android's own APIs. Sound goes out through AAudio/OpenSL inside the libraries.
 */
public class FMOD {
    private static Context gContext;

    public static void init(Context context) {
        gContext = context.getApplicationContext() != null ? context.getApplicationContext() : context;
    }

    public static void close() {
        gContext = null;
    }

    public static boolean checkInit() {
        return gContext != null;
    }

    public static AssetManager getAssetManager() {
        return gContext != null ? gContext.getAssets() : null;
    }

    private static boolean hasFeature(String feature) {
        return gContext != null && gContext.getPackageManager().hasSystemFeature(feature);
    }

    public static boolean supportsLowLatency() {
        return hasFeature(PackageManager.FEATURE_AUDIO_LOW_LATENCY);
    }

    public static boolean lowLatencyFlag() {
        return hasFeature(PackageManager.FEATURE_AUDIO_LOW_LATENCY);
    }

    public static boolean proAudioFlag() {
        return hasFeature(PackageManager.FEATURE_AUDIO_PRO);
    }

    public static boolean supportsAAudio() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1;
    }

    private static int audioProperty(String name) {
        if (gContext == null) return 0;
        try {
            AudioManager am = (AudioManager) gContext.getSystemService(Context.AUDIO_SERVICE);
            String value = am != null ? am.getProperty(name) : null;
            return value != null ? Integer.parseInt(value) : 0;
        } catch (RuntimeException e) {
            return 0;
        }
    }

    public static int getOutputSampleRate() {
        return audioProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE);
    }

    public static int getOutputBlockSize() {
        return audioProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER);
    }

    @SuppressWarnings("deprecation")
    public static boolean isBluetoothOn() {
        if (gContext == null) return false;
        AudioManager am = (AudioManager) gContext.getSystemService(Context.AUDIO_SERVICE);
        return am != null && (am.isBluetoothA2dpOn() || am.isBluetoothScoOn());
    }

    private static BroadcastReceiver headsetReceiver;
    private static native void OutputAAudioHeadphonesChanged();

    /** FMOD 2.01 llama a estos métodos al iniciar/cerrar el sistema de audio (detección de auriculares). */
    public static void registerHeadsetDetection() {
        if (gContext == null || headsetReceiver != null) return;
        headsetReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                if (intent != null && Intent.ACTION_HEADSET_PLUG.equals(intent.getAction())) {
                    try { OutputAAudioHeadphonesChanged(); } catch (Throwable ignored) { }
                }
            }
        };
        try { gContext.registerReceiver(headsetReceiver, new IntentFilter(Intent.ACTION_HEADSET_PLUG)); }
        catch (RuntimeException e) { headsetReceiver = null; }
    }

    public static void deregisterHeadsetDetection() {
        if (gContext == null || headsetReceiver == null) return;
        try { gContext.unregisterReceiver(headsetReceiver); } catch (RuntimeException ignored) { }
        headsetReceiver = null;
    }

    public static int fileDescriptorFromUri(String uri) {
        if (gContext == null) return -1;
        try {
            ParcelFileDescriptor pfd = gContext.getContentResolver().openFileDescriptor(Uri.parse(uri), "r");
            return pfd != null ? pfd.detachFd() : -1;
        } catch (Exception e) {
            return -1;
        }
    }
}
