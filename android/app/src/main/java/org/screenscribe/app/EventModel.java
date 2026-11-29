package org.screenscribe.app;

import android.app.DownloadManager;
import android.content.Context;
import android.net.Uri;

import com.google.mediapipe.tasks.genai.llminference.LlmInference;
import com.google.mediapipe.tasks.genai.llminference.LlmInferenceSession;
import com.google.mediapipe.tasks.genai.llminference.PromptTemplates;

import java.io.File;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Qwen2.5 0.5B on the phone (MediaPipe LLM Inference): answers the closed question about one
 * meeting candidate. The model is downloaded once into the app's files, never bundled in the APK.
 */
final class EventModel implements AutoCloseable {
    static final String URL = "https://huggingface.co/litert-community/Qwen2.5-0.5B-Instruct/resolve/main/"
            + "Qwen2.5-0.5B-Instruct_multi-prefill-seq_q8_ekv1280.task";
    private static final String FILE = "qwen2.5-0.5b-instruct-q8.task";
    // shortcut: exact size of this model file marks a finished download; update it with the URL
    private static final long SIZE = 546_660_344L;
    private static final Pattern STATUS = Pattern.compile("\"status\"\\s*:\\s*\"(agreed|changed|cancelled|no)\"");
    private static final Pattern TITLE = Pattern.compile("\"title\"\\s*:\\s*\"([^\"]{1,80})\"");

    private static final PromptTemplates QWEN_CHAT = PromptTemplates.builder()
            .setUserPrefix("<|im_start|>user\n").setUserSuffix("<|im_end|>\n")
            .setModelPrefix("<|im_start|>assistant\n").setModelSuffix("<|im_end|>\n")
            .setSystemPrefix("<|im_start|>system\n").setSystemSuffix("<|im_end|>\n")
            .build();

    private final LlmInference llm;

    EventModel(Context context) {
        llm = LlmInference.createFromOptions(context, LlmInference.LlmInferenceOptions.builder()
                .setModelPath(file(context).getPath())
                .setMaxTokens(1280)
                .build());
    }

    static File file(Context context) {
        File folder = context.getExternalFilesDir(null);
        return new File(folder != null ? folder : context.getFilesDir(), FILE);
    }

    static boolean ready(Context context) {
        return file(context).length() == SIZE;
    }

    /** Starts the one-time download; the system shows its progress in a notification. */
    static void download(Context context) {
        File target = file(context);
        target.delete(); // a broken earlier attempt would make DownloadManager pick another name
        DownloadManager.Request request = new DownloadManager.Request(Uri.parse(URL))
                .setTitle("ScreenScribe")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationUri(Uri.fromFile(target));
        context.getSystemService(DownloadManager.class).enqueue(request);
    }

    /** {status, title} from the model's reply; null when the reply cannot be read. */
    String[] ask(String prompt) {
        LlmInferenceSession.LlmInferenceSessionOptions options = LlmInferenceSession.LlmInferenceSessionOptions
                .builder().setTopK(1).setTemperature(0f) // the same answer every time
                .setPromptTemplates(QWEN_CHAT) // this model file carries no chat template of its own
                .build();
        try (LlmInferenceSession session = LlmInferenceSession.createFromOptions(llm, options)) {
            session.addQueryChunk(Events.SYSTEM + "\n\n" + prompt);
            String reply = session.generateResponse();
            android.util.Log.d("ScreenScribe", "Event model reply: " + reply);
            Matcher status = STATUS.matcher(reply);
            if (!status.find()) {
                return null;
            }
            Matcher title = TITLE.matcher(reply);
            return new String[]{status.group(1), title.find() ? title.group(1) : ""};
        }
    }

    @Override
    public void close() {
        llm.close();
    }
}
