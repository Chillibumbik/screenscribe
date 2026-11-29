package org.screenscribe.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import com.k2fsa.sherpa.onnx.FastClusteringConfig;
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarization;
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarizationConfig;
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarizationSegment;
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationModelConfig;
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationPyannoteModelConfig;
import com.k2fsa.sherpa.onnx.OnlineStream;
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor;
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig;

import org.json.JSONArray;
import org.json.JSONException;

import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;

final class VoiceProfiles implements AutoCloseable {
    private static final int RATE = Transcriber.RATE;
    private static final int MAX_SPEECH = 20 * RATE;
    private final OfflineSpeakerDiarization diarizer;
    private final SpeakerEmbeddingExtractor extractor;

    VoiceProfiles(Context context) {
        SpeakerEmbeddingExtractorConfig embedding = new SpeakerEmbeddingExtractorConfig(
                "voice/nemo_en_titanet_small.onnx", 2, false, "cpu");
        OfflineSpeakerSegmentationPyannoteModelConfig pyannote =
                new OfflineSpeakerSegmentationPyannoteModelConfig();
        pyannote.setModel("voice/segmentation.onnx");
        OfflineSpeakerSegmentationModelConfig segmentation = new OfflineSpeakerSegmentationModelConfig();
        segmentation.setPyannote(pyannote);
        segmentation.setNumThreads(2);
        FastClusteringConfig clustering = new FastClusteringConfig();
        clustering.setNumClusters(-1);
        clustering.setThreshold(0.8f);
        OfflineSpeakerDiarizationConfig config = new OfflineSpeakerDiarizationConfig();
        config.setEmbedding(embedding);
        config.setSegmentation(segmentation);
        config.setClustering(clustering);
        config.setMinDurationOn(0.3f);
        config.setMinDurationOff(0.5f);
        extractor = new SpeakerEmbeddingExtractor(context.getAssets(), embedding);
        try {
            diarizer = new OfflineSpeakerDiarization(context.getAssets(), config);
        } catch (RuntimeException | LinkageError error) {
            extractor.release();
            throw error;
        }
    }

    @Override
    public void close() {
        diarizer.release();
        extractor.release();
    }

    private static SharedPreferences storage(Context context) {
        return context.getSharedPreferences("voice_profiles_titanet_small", Context.MODE_PRIVATE);
    }

    static String validName(Context context, String name) {
        String trimmed = name.trim();
        if (trimmed.isEmpty() || trimmed.codePointCount(0, trimmed.length()) > 64
                || trimmed.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException(Language.text(context, R.string.error_name));
        }
        return trimmed;
    }

    static Map<String, float[]> load(Context context) {
        Map<String, float[]> profiles = new HashMap<>();
        for (var entry : storage(context).getAll().entrySet()) {
            try {
                JSONArray json = new JSONArray((String) entry.getValue());
                float[] vector = new float[json.length()];
                for (int i = 0; i < vector.length; i++) {
                    vector[i] = (float) json.getDouble(i);
                }
                if (normalize(vector)) {
                    profiles.put(entry.getKey(), vector);
                }
            } catch (JSONException | ClassCastException ignored) {
                // Ignore a corrupt profile and keep the others usable.
            }
        }
        return profiles;
    }

    static void remove(Context context, String name) {
        storage(context).edit().remove(name).apply();
    }

    static void enroll(Context context, Uri uri, String name) throws Exception {
        String label = validName(context, name);
        float[] audio = new float[45 * RATE];
        int[] length = {0};
        AudioDecoder.decode(context, uri, new AudioDecoder.Output() {
            @Override
            public void start(long timeUs) {}

            @Override
            public void sample(float value) {
                if (length[0] == audio.length) {
                    throw new IllegalArgumentException(Language.text(context, R.string.error_sample_long));
                }
                audio[length[0]++] = value;
            }
        });
        if (length[0] < 8 * RATE) {
            throw new IllegalArgumentException(Language.text(context, R.string.error_sample_short));
        }
        float[] recording = Arrays.copyOf(audio, length[0]);
        try (VoiceProfiles engine = new VoiceProfiles(context)) {
            var turns = engine.turns(recording);
            Map<Integer, Float> talk = new HashMap<>();
            for (var turn : turns) {
                talk.merge(turn.getSpeaker(), turn.getEnd() - turn.getStart(), Float::sum);
            }
            if (talk.values().stream().filter(seconds -> seconds >= 2).count() > 1) {
                throw new IllegalArgumentException(Language.text(context, R.string.error_many_voices));
            }
            for (float[] clip : samples(recording, turns).values()) {
                if (clip.length >= 8 * RATE) {
                    float[] vector = engine.embed(clip);
                    if (vector != null) {
                        JSONArray data = new JSONArray();
                        for (float value : vector) {
                            data.put((double) value);
                        }
                        if (!storage(context).edit().putString(label, data.toString()).commit()) {
                            throw new java.io.IOException(Language.text(context, R.string.error_voice_save));
                        }
                        return;
                    }
                }
            }
        }
        throw new IllegalArgumentException(Language.text(context, R.string.error_voice_unclear));
    }

    OfflineSpeakerDiarizationSegment[] turns(float[] audio) {
        var segments = diarizer.process(audio);
        Arrays.sort(segments, Comparator.comparingDouble(OfflineSpeakerDiarizationSegment::getStart));
        return segments;
    }

    Map<Integer, String> identify(float[] audio, OfflineSpeakerDiarizationSegment[] turns,
                                  Map<String, float[]> profiles) {
        Map<Integer, String> names = new HashMap<>();
        for (var entry : samples(audio, turns).entrySet()) {
            if (entry.getValue().length >= 3 * RATE) {
                float[] vector = embed(entry.getValue());
                if (vector != null) {
                    String match = pick(vector, profiles);
                    if (match != null) {
                        names.put(entry.getKey(), match);
                    }
                }
            }
        }
        return names;
    }

    /** One voiceprint per speaker of this chunk that has at least 1.5 s of clean speech. */
    Map<Integer, float[]> voiceprints(float[] audio, OfflineSpeakerDiarizationSegment[] turns) {
        Map<Integer, float[]> prints = new HashMap<>();
        for (var entry : samples(audio, turns).entrySet()) {
            if (entry.getValue().length >= RATE * 3 / 2) {
                float[] vector = embed(entry.getValue());
                if (vector != null) {
                    prints.put(entry.getKey(), vector);
                }
            }
        }
        return prints;
    }

    private static Map<Integer, float[]> samples(float[] audio, OfflineSpeakerDiarizationSegment[] turns) {
        Map<Integer, float[]> clips = new HashMap<>();
        Map<Integer, Integer> lengths = new HashMap<>();
        for (var turn : turns) {
            int speaker = turn.getSpeaker();
            int start = Math.max(0, (int) (turn.getStart() * RATE));
            int end = Math.min(audio.length, (int) (turn.getEnd() * RATE));
            int used = lengths.getOrDefault(speaker, 0);
            if (end - start < RATE || MAX_SPEECH - used < RATE) {
                continue;
            }
            boolean overlaps = false;
            for (var other : turns) {
                if (other.getStart() >= turn.getEnd()) {
                    break;
                }
                if (other.getSpeaker() != speaker && other.getEnd() > turn.getStart()) {
                    overlaps = true;
                    break;
                }
            }
            if (!overlaps) {
                int length = Math.min(end - start, MAX_SPEECH - used);
                float[] clip = clips.computeIfAbsent(speaker, ignored -> new float[MAX_SPEECH]);
                System.arraycopy(audio, start, clip, used, length);
                lengths.put(speaker, used + length);
            }
        }
        clips.replaceAll((speaker, clip) -> Arrays.copyOf(clip, lengths.get(speaker)));
        return clips;
    }

    private float[] embed(float[] samples) {
        OnlineStream stream = extractor.createStream();
        try {
            stream.acceptWaveform(samples, RATE);
            stream.inputFinished();
            if (extractor.isReady(stream)) {
                float[] vector = extractor.compute(stream);
                if (normalize(vector)) {
                    return vector;
                }
            }
            return null;
        } finally {
            stream.release();
        }
    }

    private static boolean normalize(float[] vector) {
        double energy = 0;
        for (float value : vector) {
            energy += value * (double) value;
        }
        if (!Double.isFinite(energy) || energy <= 0) {
            return false;
        }
        double scale = Math.sqrt(energy);
        for (int i = 0; i < vector.length; i++) {
            vector[i] /= scale;
        }
        return true;
    }

    static String pick(float[] embedding, Map<String, float[]> profiles) {
        double best = -1;
        double second = -1;
        String name = null;
        for (var entry : profiles.entrySet()) {
            float[] reference = entry.getValue();
            if (reference.length != embedding.length) {
                continue;
            }
            double score = 0;
            for (int i = 0; i < embedding.length; i++) {
                score += embedding[i] * (double) reference[i];
            }
            if (score > best) {
                second = best;
                best = score;
                name = entry.getKey();
            } else {
                second = Math.max(second, score);
            }
        }
        return best >= 0.75 && best - second >= 0.10 ? name : null;
    }
}
