package org.screenscribe.app;

import android.content.Context;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

final class AudioDecoder {
    interface Output {
        void start(long timeUs);
        void sample(float value) throws InterruptedException;
    }

    static void decode(Context context, Uri uri, Output output) throws Exception {
        MediaExtractor extractor = new MediaExtractor();
        try {
            extractor.setDataSource(context, uri, null);
            for (int track = 0; track < extractor.getTrackCount(); track++) {
                MediaFormat format = extractor.getTrackFormat(track);
                String mime = format.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    extractor.selectTrack(track);
                    decodeTrack(context, extractor, mime, format, output);
                    return;
                }
            }
            throw new IOException(Language.text(context, R.string.error_no_audio));
        } finally {
            extractor.release();
        }
    }

    private static void decodeTrack(Context context, MediaExtractor extractor, String mime, MediaFormat format,
                                    Output output) throws Exception {
        MediaCodec codec = MediaCodec.createDecoderByType(mime);
        try {
            codec.configure(format, null, null, 0);
            codec.start();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            Pcm16k pcm = null;
            boolean inputDone = false;
            boolean outputDone = false;
            boolean began = false;
            long lastProgress = android.os.SystemClock.elapsedRealtime();
            while (!outputDone) {
                if (Thread.interrupted()) {
                    throw new InterruptedException();
                }
                if (!inputDone) {
                    int slot = codec.dequeueInputBuffer(0);
                    if (slot >= 0) {
                        ByteBuffer input = codec.getInputBuffer(slot);
                        int size = extractor.readSampleData(input, 0);
                        if (size < 0) {
                            codec.queueInputBuffer(slot, 0, 0, 0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            codec.queueInputBuffer(slot, 0, size, extractor.getSampleTime(), 0);
                            extractor.advance();
                        }
                        lastProgress = android.os.SystemClock.elapsedRealtime();
                    }
                }
                int slot = codec.dequeueOutputBuffer(info, 10_000);
                if (slot == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    pcm = new Pcm16k(context, codec.getOutputFormat(), output);
                    lastProgress = android.os.SystemClock.elapsedRealtime();
                } else if (slot >= 0) {
                    try {
                        if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            if (!began) {
                                output.start(info.presentationTimeUs);
                                began = true;
                            }
                            if (pcm == null) {
                                pcm = new Pcm16k(context, codec.getOutputFormat(slot), output);
                            }
                            ByteBuffer bytes = codec.getOutputBuffer(slot).order(ByteOrder.nativeOrder());
                            bytes.limit(info.offset + info.size).position(info.offset);
                            pcm.read(bytes);
                        }
                        outputDone = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    } finally {
                        codec.releaseOutputBuffer(slot, false);
                    }
                    lastProgress = android.os.SystemClock.elapsedRealtime();
                } else if (android.os.SystemClock.elapsedRealtime() - lastProgress > 15_000) {
                    throw new IOException(Language.text(context, R.string.error_decoder_stuck));
                }
            }
            if (!began) {
                throw new IOException(Language.text(context, R.string.error_empty_audio));
            }
        } finally {
            codec.release();
        }
    }

    private static final class Pcm16k {
        private final int inputRate;
        private final int channels;
        private final int bytesPerSample;
        private final int encoding;
        private final Output output;
        private long frame;
        private long next;
        private float previous;

        Pcm16k(Context context, MediaFormat format, Output output) throws IOException {
            this.output = output;
            inputRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            encoding = format.containsKey(MediaFormat.KEY_PCM_ENCODING)
                    ? format.getInteger(MediaFormat.KEY_PCM_ENCODING) : AudioFormat.ENCODING_PCM_16BIT;
            if (inputRate <= 0 || channels <= 0) {
                throw new IOException(Language.text(context, R.string.error_bad_format));
            }
            switch (encoding) {
                case AudioFormat.ENCODING_PCM_8BIT: bytesPerSample = 1; break;
                case AudioFormat.ENCODING_PCM_16BIT: bytesPerSample = 2; break;
                case AudioFormat.ENCODING_PCM_24BIT_PACKED: bytesPerSample = 3; break;
                case AudioFormat.ENCODING_PCM_FLOAT:
                case AudioFormat.ENCODING_PCM_32BIT: bytesPerSample = 4; break;
                default: throw new IOException(Language.text(context, R.string.error_unsupported_format));
            }
        }

        void read(ByteBuffer bytes) throws InterruptedException {
            while (bytes.remaining() >= channels * bytesPerSample) {
                float mono = 0;
                for (int channel = 0; channel < channels; channel++) {
                    mono += readSample(bytes);
                }
                mono /= channels;
                // Interpolation phase carries across decoder buffers.
                long position = frame * Transcriber.RATE;
                while (next <= position) {
                    float fraction = (position - next) / (float) Transcriber.RATE;
                    output.sample(mono + (previous - mono) * fraction);
                    next += inputRate;
                }
                previous = mono;
                frame++;
            }
        }

        private float readSample(ByteBuffer bytes) {
            switch (encoding) {
                case AudioFormat.ENCODING_PCM_8BIT: return ((bytes.get() & 255) - 128) / 128f;
                case AudioFormat.ENCODING_PCM_16BIT: return bytes.getShort() / 32768f;
                case AudioFormat.ENCODING_PCM_24BIT_PACKED:
                    int packed = (bytes.get() & 255) | (bytes.get() & 255) << 8 | bytes.get() << 16;
                    return packed / 8388608f;
                case AudioFormat.ENCODING_PCM_32BIT: return bytes.getInt() / 2147483648f;
                default:
                    float value = bytes.getFloat();
                    return Float.isFinite(value) ? Math.max(-1f, Math.min(1f, value)) : 0f;
            }
        }
    }
}
