package org.screenscribe.app;

import android.content.Context;
import android.net.Uri;

import com.k2fsa.sherpa.onnx.OfflineModelConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizer;
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizerResult;
import com.k2fsa.sherpa.onnx.OfflineStream;
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig;

import java.util.Arrays;
import java.util.List;
import java.util.HashMap;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Map;

final class Transcriber implements AudioDecoder.Output {
    /** Called after each chunk with the position reached and the transcript so far. */
    interface Progress {
        void update(long timeUs, String text);
    }

    static final int RATE = 16_000;
    private static final int WINDOW = RATE / 5;
    private static final String MODEL = "gigaam/";

    private final OfflineRecognizer recognizer;
    private final Progress progress;
    private final VoiceProfiles voices;
    private final Map<String, float[]> profiles;
    private final StringBuilder transcript = new StringBuilder();
    // Voices met so far, one mean voiceprint each: the recording is diarized in 20 s chunks, and
    // these keep "Спикер 2" the same person from chunk to chunk.
    private final List<float[]> speakers = new ArrayList<>();
    private final Context context;
    // TitaNet cosine: the same voice usually scores above 0.6, different voices below 0.4.
    private static final double SAME_VOICE = 0.55;
    private final float[] buffer = new float[20 * RATE];
    private long firstTimeUs;
    private long processed;
    private int count;

    private Transcriber(Context context, OfflineRecognizer recognizer, Progress progress,
                        VoiceProfiles voices, Map<String, float[]> profiles) {
        this.context = context;
        this.recognizer = recognizer;
        this.progress = progress;
        this.voices = voices;
        this.profiles = profiles;
    }

    static String transcribe(Context context, Uri uri, Progress progress) throws Exception {
        OfflineTransducerModelConfig transducer = new OfflineTransducerModelConfig();
        transducer.setEncoder(MODEL + "encoder.int8.onnx");
        transducer.setDecoder(MODEL + "decoder.onnx");
        transducer.setJoiner(MODEL + "joiner.onnx");
        OfflineModelConfig model = new OfflineModelConfig();
        model.setTransducer(transducer);
        model.setModelType("nemo_transducer");
        model.setTokens(MODEL + "tokens.txt");
        model.setNumThreads(Math.min(4, Math.max(1, Runtime.getRuntime().availableProcessors() / 2)));

        OfflineRecognizerConfig config = new OfflineRecognizerConfig();
        config.setModelConfig(model);
        OfflineRecognizer recognizer = new OfflineRecognizer(context.getAssets(), config);
        Map<String, float[]> profiles = VoiceProfiles.load(context);
        try (VoiceProfiles voices = new VoiceProfiles(context)) { // always: every line gets a speaker
            Transcriber job = new Transcriber(context, recognizer, progress, voices, profiles);
            AudioDecoder.decode(context, uri, job);
            if (job.count > 0) {
                job.recognize(job.count);
            }
            return job.transcript.toString();
        } finally {
            recognizer.release();
        }
    }

    @Override
    public void start(long timeUs) {
        firstTimeUs = Math.max(0, timeUs);
    }

    @Override
    public void sample(float value) throws InterruptedException {
        buffer[count++] = value;
        if (count == buffer.length) {
            int cut = quietCut();
            recognize(cut);
            count -= cut;
            System.arraycopy(buffer, cut, buffer, 0, count);
        }
    }

    private int quietCut() {
        // Search the second half of the chunk for a quiet 200 ms window.
        int from = buffer.length / 2;
        double energy = 0;
        for (int i = from; i < from + WINDOW; i++) {
            energy += square(buffer[i]);
        }
        double min = energy;
        int cut = from + WINDOW / 2;
        for (int i = from + WINDOW; i < buffer.length; i++) {
            energy += square(buffer[i]) - square(buffer[i - WINDOW]);
            if (energy <= min) {
                min = energy;
                cut = i - WINDOW / 2 + 1;
            }
        }
        return cut;
    }

    private static double square(float value) {
        return value * (double) value;
    }

    private void recognize(int length) throws InterruptedException {
        if (Thread.interrupted()) {
            throw new InterruptedException();
        }
        boolean audible = false;
        for (int i = 0; i < length; i++) {
            audible |= Math.abs(buffer[i]) >= 0.001f;
        }
        if (audible) {
            float[] audio = Arrays.copyOf(buffer, length);
            var turns = voices == null ? null : voices.turns(audio);
            if (turns == null || turns.length == 0) {
                recognizeSpeech(audio, 0, length, null);
            } else {
                Map<Integer, String> names = profiles.isEmpty() ? new HashMap<>()
                        : voices.identify(audio, turns, profiles);
                Map<Integer, float[]> prints = voices.voiceprints(audio, turns);
                for (var turn : turns) { // numbers go in the order people start talking
                    float[] print = prints.remove(turn.getSpeaker());
                    if (print != null) {
                        names.putIfAbsent(turn.getSpeaker(), Language.text(context, R.string.speaker, speaker(print)));
                    }
                }
                String unknown = Language.text(context, R.string.speaker_unknown);
                for (var turn : turns) {
                    if (Thread.interrupted()) {
                        throw new InterruptedException();
                    }
                    int start = Math.max(0, (int) (turn.getStart() * RATE));
                    int end = Math.min(length, (int) (turn.getEnd() * RATE));
                    if (end > start) {
                        recognizeSpeech(audio, start, end, names.getOrDefault(turn.getSpeaker(), unknown));
                    }
                }
            }
        }
        processed += length;
        progress.update(timestampUs(0), transcript.toString());
    }

    /** Number of this voice among the voices met so far (1-based); a new voice gets the next number. */
    private int speaker(float[] voiceprint) {
        int best = -1;
        double score = SAME_VOICE;
        for (int i = 0; i < speakers.size(); i++) {
            double cosine = 0;
            for (int k = 0; k < voiceprint.length; k++) {
                cosine += voiceprint[k] * (double) speakers.get(i)[k];
            }
            if (cosine >= score) {
                score = cosine;
                best = i;
            }
        }
        if (best < 0) {
            speakers.add(voiceprint.clone());
            return speakers.size();
        }
        float[] mean = speakers.get(best); // drift toward this chunk's print, then back to unit length
        double norm = 0;
        for (int k = 0; k < mean.length; k++) {
            mean[k] = 0.8f * mean[k] + 0.2f * voiceprint[k];
            norm += mean[k] * (double) mean[k];
        }
        for (int k = 0; k < mean.length; k++) {
            mean[k] /= (float) Math.sqrt(norm);
        }
        return best + 1;
    }

    private void recognizeSpeech(float[] audio, int start, int end, String name) {
        OfflineStream stream = recognizer.createStream();
        try {
            float[] samples = Arrays.copyOfRange(audio, start, end);
            if (samples.length < RATE / 10) {
                samples = Arrays.copyOf(samples, RATE / 10);
            }
            stream.acceptWaveform(samples, RATE);
            recognizer.decode(stream);
            append(recognizer.getResult(stream), end - start, start / (double) RATE, name);
        } finally {
            stream.release();
        }
    }

    private void append(OfflineRecognizerResult result, int length, double offset, String name) {
        String[] tokens = result.getTokens();
        float[] times = result.getTimestamps();
        if (tokens.length == 0 || times.length != tokens.length) {
            line(offset, result.getText(), name);
            return;
        }

        StringBuilder sentence = new StringBuilder();
        double start = 0;
        for (int i = 0; i < tokens.length; i++) {
            String token = tokens[i].replace('▁', ' ');
            if (sentence.length() == 0) {
                start = Math.max(0, Math.min(times[i], length / (double) RATE));
            }
            sentence.append(token);
            boolean nextWord = i + 1 == tokens.length || tokens[i + 1].startsWith(" ")
                    || tokens[i + 1].startsWith("▁");
            if (nextWord && endsSentence(token)) {
                line(offset + start, sentence.toString(), name);
                sentence.setLength(0);
            }
        }
        line(offset + start, sentence.toString(), name);
    }

    private static boolean endsSentence(String token) {
        String text = token.trim();
        return !text.isEmpty() && ".?!…".indexOf(text.charAt(text.length() - 1)) >= 0;
    }

    private void line(double secondsIntoChunk, String text, String name) {
        if (!text.trim().isEmpty()) {
            transcript.append('[').append(clock(timestampUs(secondsIntoChunk))).append("] ");
            if (name != null) {
                transcript.append(name).append(": ");
            }
            transcript.append(text.trim()).append('\n');
        }
    }

    private long timestampUs(double secondsIntoChunk) {
        return firstTimeUs + processed * 1_000_000L / RATE + (long) (secondsIntoChunk * 1_000_000);
    }

    static String clock(long microseconds) {
        long seconds = microseconds / 1_000_000;
        if (seconds >= 3600) {
            return String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
        }
        return String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60);
    }
}
