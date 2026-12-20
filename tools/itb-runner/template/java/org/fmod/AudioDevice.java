package org.fmod;

/**
 * Stand-in for FMOD's Java AudioTrack output (see {@link FMOD}). It reports itself unavailable, so the FMOD
 * libraries use their native AAudio/OpenSL output instead.
 */
public class AudioDevice {
    public boolean init(int a, int b, int c, int d) {
        return false;
    }

    public void close() {
    }

    public void write(short[] data, int length) {
    }

    public void write(byte[] data, int length) {
    }
}
