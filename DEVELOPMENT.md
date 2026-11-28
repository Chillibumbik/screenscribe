# ScreenScribe development

ScreenScribe transcribes Russian audio and video locally. The Python app can
record Linux desktop calls and combine speech with screen text. The Android app
imports recordings and runs speech recognition on the phone. Both clients can
read the same transcript history.

See the [user guide in Russian](README.ru.md) for day-to-day instructions and
[AGENTS.md](AGENTS.md) for project rules.

## Run the desktop app

The desktop app uses Python 3.11 or later and `uv`. From the repo root, run:

```bash
uv sync
uv run screenscribe serve
```

Open [the local recording page](http://127.0.0.1:8765) or run
`uv run screenscribe sample.wav --no-screen` to test a file from the terminal.
The first transcription downloads models to `~/.cache/screenscribe`.
Set `SCREENSCRIBE_CACHE` to use a different directory.

To test desktop call capture on Linux, install FFmpeg and `pactl`.
Run `uv run screenscribe record-call Telegram` and press Enter to stop.
The recorder needs a microphone source and a playback monitor. Run
`pactl list short sources` to find the names for `--mic` and `--playback`.

## Build Android

Use JDK 17, Android SDK Platform 35, and Build Tools 35.0.0. Set
`ANDROID_HOME` or open `android/` in Android Studio. The following commands
assume Bash, curl, OpenSSL and tar on Linux or macOS:

```bash
cd android
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The build script pins and checks the model and library downloads. The APK
bundles the models, so transcription and voice matching work offline.
The app supports Android 8.0 or later on ARM64 and x86-64.
Keep APKs and model downloads out of Git. [Android setup](android/README.md)

## Code map

| Area | Start here |
| --- | --- |
| Desktop commands and local web app | [cli.py](src/screenscribe/cli.py), [server.py](src/screenscribe/server.py), [index.html](src/screenscribe/index.html) |
| Linux call recording | [record.py](src/screenscribe/record.py) |
| Desktop processing | [pipeline.py](src/screenscribe/pipeline.py) calls media decoding, speech and speaker detection, optional OCR, then export |
| Local voice matching | [voice.py](src/screenscribe/voice.py) for desktop and [VoiceProfiles.java](android/app/src/main/java/org/screenscribe/app/VoiceProfiles.java) for Android |
| Desktop exports | [timeline.py](src/screenscribe/timeline.py) writes Markdown, HTML, and JSON. Keep the numeric `speaker` field compatible with old reports. A clear voice match adds `speaker_name`. |
| Android file import and speech | [MainActivity.java](android/app/src/main/java/org/screenscribe/app/MainActivity.java), [AudioDecoder.java](android/app/src/main/java/org/screenscribe/app/AudioDecoder.java), [Transcriber.java](android/app/src/main/java/org/screenscribe/app/Transcriber.java) |
| Shared history | [history.py](src/screenscribe/history.py) serves web and API requests. [HistoryClient.java](android/app/src/main/java/org/screenscribe/app/HistoryClient.java) calls the API. |

Both clients use GigaAM v3 through sherpa-onnx for Russian speech. Speaker
segmentation uses pyannote and voice profiles use TitaNet. Android processes
audio in short sections, so its speaker labels may differ from desktop labels.

## Test shared history locally

Run the following from the repo root in Bash:

```bash
read -rsp 'Test history password (at least 16 ASCII characters): ' SCREENSCRIBE_HISTORY_PASSWORD
printf '\n'
export SCREENSCRIBE_HISTORY_PASSWORD
uv run screenscribe history
```

Open [the local history page](http://127.0.0.1:8766) and sign in as
`screenscribe`. For a local Android test, run
`adb reverse tcp:8766 tcp:8766`. Open **Shared history** in the debug app
and connect to `http://127.0.0.1:8766` with the same password.

- `GET /api/history` lists entries. `GET /api/history/{id}` returns the title
  and transcript. Android uses `PUT /api/history/{uuid}` with a JSON body
  containing `title` and `transcript`. Retrying the same UUID updates that entry.
- Use the same data directory for `serve`, `record-call`, and `history`.
  The default is `~/screenscribe`. History reads completed desktop JSON
  reports and saves Android submissions in `.history.sqlite3`.
- Shared history contains transcript text, timestamps, and speaker labels.
  Recordings, screenshots, and voice profiles stay on the original device.
  Keep the recording service on loopback. For remote access, route only the
  history service through a private HTTPS endpoint.

## Run tests

From the repo root:

```bash
uv run pytest -q
uv run --script tests/make_sample.py sample/sample.webm
SCREENSCRIBE_SAMPLE=sample/sample.webm uv run pytest -q tests/test_end_to_end.py
```

Use the script invocation above for the synthetic call. It uses the TTS
dependency declared inside the script. The desktop suite covers transcript
formatting, voice matching, history API behavior, and the optional synthetic
call. The current [CI workflow](.github/workflows/ci.yml) runs desktop tests
on Linux, Windows, and macOS. Android verification is manual.

The Xiaomi 13T Pro on Android 16 was used to verify WAV and MP4 import,
two-way history sync over ADB reverse, and local voice profile enrollment
and recognition. The desktop recorder captured both virtual audio inputs.

## Work still open

1. Verify real desktop calls in Telegram, Yandex Telemost, Zoom, and Teams.
   Check that both sides are audible before checking speaker labels.
2. Test long recordings, reconnect and retry behavior, and voice matching
   when people overlap or use noisy microphones.
3. Test Android transcription in airplane mode and shared history over mobile
   data once the private HTTPS endpoint is configured.
4. Add Android screen OCR, a merged screen and speech timeline, and in-app
   screen recording as separate milestones.
