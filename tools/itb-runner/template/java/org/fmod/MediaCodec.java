package org.fmod;

/**
 * Stand-in for FMOD's Java media decoder (see {@link FMOD}), used only for AAC/MP4 audio. It reports every stream as
 * unsupported; games' own banks (Vorbis, FADPCM, PCM) decode inside the FMOD libraries.
 */
public class MediaCodec {
    private static native int fmodReadAt(long handle, long position, byte[] buffer, int offset, int length);

    private static native long fmodGetSize(long handle);

    public boolean init(long handle) {
        return false;
    }

    public long getLength() {
        return 0;
    }

    public int getSampleRate() {
        return 0;
    }

    public int getChannelCount() {
        return 0;
    }

    public int read(byte[] buffer, int length) {
        return -1;
    }

    public void seek(int position) {
    }

    public void release() {
    }
}
