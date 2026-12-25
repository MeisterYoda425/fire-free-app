package de.firefree.player;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Spectrum of the running song without Android's Visualizer (that one needs the microphone permission): reads the song a second
 * time, decodes it up to 3 s ahead of the player and keeps the band levels of every 33 ms. Runs only while the visualizer shows.
 */
final class VizSpec {
    static final int BANDS = 48;
    private static final int STEP = 33, RING = 160, AHEAD = 3000; // ms per frame, frames kept (5.3 s)
    private final AudioPlayer ap;
    private final float[][] level = new float[RING][BANDS];
    private final long[] slot = new long[RING];
    private volatile Object run;  // the thread's token; another object = that thread ends
    private volatile long pos;
    private String id = "";

    VizSpec(AudioPlayer ap) { this.ap = ap; }

    /** Fills `out` for the player's position; false = nothing known (yet), the caller animates on its own. */
    boolean bands(float[] out, long posMs) {
        AudioPlayer.Track t = ap.current();
        if (t == null) return false;
        pos = posMs;
        if (run == null || !t.id().equals(id)) start(t);
        long i = posMs / STEP;
        synchronized (slot) {
            int k = (int) (i % RING);
            if (slot[k] != i) return false;
            System.arraycopy(level[k], 0, out, 0, BANDS);
        }
        return true;
    }

    void stop() { run = null; }

    private void start(AudioPlayer.Track t) {
        id = t.id();
        synchronized (slot) { java.util.Arrays.fill(slot, -1); }
        final Object me = run = new Object();
        Thread th = new Thread(() -> { try { decode(t, me); } catch (Throwable e) { android.util.Log.i("ffviz", "no spectrum: " + e); } }, "ff-viz");
        th.setDaemon(true);
        th.setPriority(Thread.MIN_PRIORITY);
        th.start();
    }

    private void decode(AudioPlayer.Track t, Object me) throws Exception {
        Thread.sleep(250); // the focus may only be passing over the tab: no decoder and no second download for that
        if (run != me) return;
        MediaExtractor ex = new MediaExtractor();
        MediaCodec dec = null;
        try {
            if (!ap.open(t, ex)) return;
            MediaFormat f = null;
            for (int i = 0; i < ex.getTrackCount() && f == null; i++) {
                MediaFormat x = ex.getTrackFormat(i);
                if (x.getString(MediaFormat.KEY_MIME).startsWith("audio/")) { ex.selectTrack(i); f = x; }
            }
            if (f == null) return;
            dec = MediaCodec.createDecoderByType(f.getString(MediaFormat.KEY_MIME));
            dec.configure(f, null, null, 0);
            dec.start();
            int rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE), ch = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT), enc = 2;
            AudioLogic.Spectrum sp = null;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            float[] frame = new float[BANDS];
            long end = Long.MIN_VALUE, next = 0; // end = analysed up to (ms); next = next frame number
            boolean inDone = false, fresh = true;
            double at = 0; // ms of the next sample
            while (run == me) {
                long p = pos;
                if (end == Long.MIN_VALUE || p < end - (RING - 5) * STEP || (p > end + 1500 && !(inDone && fresh))) {
                    ex.seekTo(Math.max(0, p - 100) * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                    dec.flush();
                    if (sp != null) sp.clear();
                    inDone = false;
                    fresh = true;
                    end = p;
                }
                if (end - p > AHEAD) { Thread.sleep(40); continue; }
                if (!inDone) {
                    int i = dec.dequeueInputBuffer(5000);
                    if (i >= 0) {
                        int n = ex.readSampleData(dec.getInputBuffer(i), 0);
                        inDone = n < 0;
                        dec.queueInputBuffer(i, 0, Math.max(0, n), Math.max(0, ex.getSampleTime()), inDone ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
                        if (!inDone) ex.advance();
                    }
                }
                int o = dec.dequeueOutputBuffer(info, 5000);
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat g = dec.getOutputFormat();
                    rate = g.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    ch = g.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    enc = g.containsKey("pcm-encoding") ? g.getInteger("pcm-encoding") : 2;
                    sp = null;
                }
                if (o < 0) { if (inDone) Thread.sleep(20); continue; }
                if (sp == null) sp = new AudioLogic.Spectrum(rate > 50_000 ? 4096 : 2048, rate);
                int size = enc == 4 || enc == 22 ? 4 : enc == 21 ? 3 : 2; // float / 32 bit, packed 24 bit, 16 bit
                ByteBuffer b = dec.getOutputBuffer(o).order(ByteOrder.nativeOrder());
                double half = sp.size() * 500.0 / rate; // a window belongs to the time of its middle
                if (fresh && info.size > 0) { fresh = false; at = info.presentationTimeUs / 1000.0; next = (long) (at / STEP) + 1; }
                for (int k = info.offset; k + size * ch <= info.offset + info.size; k += size * ch) {
                    float s = 0;
                    for (int c = 0; c < ch; c++) {
                        int q = k + c * size;
                        s += enc == 4 ? b.getFloat(q) : enc == 22 ? b.getInt(q) / 2147483648f
                                : enc == 21 ? ((b.get(q + 2) << 16) | ((b.get(q + 1) & 255) << 8) | (b.get(q) & 255)) / 8388608f : b.getShort(q) / 32768f;
                    }
                    sp.add(s / ch);
                    at += 1000.0 / rate;
                    if (at - half >= next * STEP) {
                        sp.bands(frame);
                        synchronized (slot) { int r = (int) (next % RING); System.arraycopy(frame, 0, level[r], 0, BANDS); slot[r] = next; }
                        end = Math.max(end, next * STEP);
                        next++;
                    }
                }
                boolean last = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                dec.releaseOutputBuffer(o, false);
                if (last) fresh = true; // the song is read to its end: only a jump back starts again
            }
        } finally {
            if (dec != null) try { dec.release(); } catch (Exception ignored) {}
            ex.release();
        }
    }
}
