package com.taptrak;

import android.graphics.Bitmap;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.List;

/** Encodes a short run of frames as an H.264 MP4 file. */
final class ClipEncoder {

    private static final String MIME = MediaFormat.MIMETYPE_VIDEO_AVC;
    private static final int BIT_RATE = 1_500_000;
    private static final int FRAME_RATE = 15;
    private static final long TIMEOUT_US = 10_000;

    private ClipEncoder() {}

    /**
     * Writes {@code frames}, shown at {@code timesMs} (from the first frame), to {@code out}.
     * Every frame must have the same, even, size. Returns false if the device can't encode it.
     */
    static boolean encode(List<Bitmap> frames, long[] timesMs, File out) {
        if (frames.isEmpty()) return false;
        int w = frames.get(0).getWidth() & ~1, h = frames.get(0).getHeight() & ~1;
        MediaCodec codec = null;
        MediaMuxer muxer = null;
        boolean muxing = false;
        try {
            MediaFormat format = MediaFormat.createVideoFormat(MIME, w, h);
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
            format.setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE);
            format.setInteger(MediaFormat.KEY_FRAME_RATE, FRAME_RATE);
            format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
            codec = MediaCodec.createEncoderByType(MIME);
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            codec.start();
            muxer = new MediaMuxer(out.getPath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int track = -1;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            int[] argb = new int[w * h];
            int next = 0;
            boolean inputDone = false;
            long deadline = System.currentTimeMillis() + 20_000;
            while (System.currentTimeMillis() < deadline) {
                if (!inputDone) {
                    int in = codec.dequeueInputBuffer(TIMEOUT_US);
                    if (in >= 0) {
                        if (next < frames.size()) {
                            Image image = codec.getInputImage(in);
                            if (image == null) return false;
                            frames.get(next).getPixels(argb, 0, w, 0, 0, w, h);
                            writeYuv(argb, w, h, image);
                            codec.queueInputBuffer(in, 0, w * h * 3 / 2, timesMs[next] * 1000, 0);
                            next++;
                        } else {
                            long end = (timesMs[frames.size() - 1] + 1000 / FRAME_RATE) * 1000;
                            codec.queueInputBuffer(in, 0, 0, end, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        }
                    }
                }
                int outIndex = codec.dequeueOutputBuffer(info, TIMEOUT_US);
                if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = muxer.addTrack(codec.getOutputFormat());
                    muxer.start();
                    muxing = true;
                } else if (outIndex >= 0) {
                    ByteBuffer data = codec.getOutputBuffer(outIndex);
                    boolean config = (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
                    if (data != null && info.size > 0 && muxing && !config) {
                        data.position(info.offset);
                        data.limit(info.offset + info.size);
                        muxer.writeSampleData(track, data, info);
                    }
                    codec.releaseOutputBuffer(outIndex, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return muxing;
                }
            }
            return false;
        } catch (IOException | RuntimeException e) {
            return false;
        } finally {
            if (codec != null) {
                try { codec.stop(); } catch (RuntimeException ignored) { }
                codec.release();
            }
            if (muxer != null) {
                try { if (muxing) muxer.stop(); } catch (RuntimeException ignored) { }
                muxer.release();
            }
        }
    }

    /** ARGB pixels into the encoder's YUV 4:2:0 image, whatever its plane layout. */
    private static void writeYuv(int[] argb, int w, int h, Image image) {
        Image.Plane[] planes = image.getPlanes();
        ByteBuffer yBuf = planes[0].getBuffer(), uBuf = planes[1].getBuffer(), vBuf = planes[2].getBuffer();
        int yRow = planes[0].getRowStride(), yPix = planes[0].getPixelStride();
        int uRow = planes[1].getRowStride(), uPix = planes[1].getPixelStride();
        int vRow = planes[2].getRowStride(), vPix = planes[2].getPixelStride();
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int c = argb[y * w + x];
                int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
                yBuf.put(y * yRow + x * yPix, (byte) (((66 * r + 129 * g + 25 * b + 128) >> 8) + 16));
                if ((y & 1) == 0 && (x & 1) == 0) {
                    int u = ((-38 * r - 74 * g + 112 * b + 128) >> 8) + 128;
                    int v = ((112 * r - 94 * g - 18 * b + 128) >> 8) + 128;
                    uBuf.put((y / 2) * uRow + (x / 2) * uPix, (byte) u);
                    vBuf.put((y / 2) * vRow + (x / 2) * vPix, (byte) v);
                }
            }
        }
    }
}
