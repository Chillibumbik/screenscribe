# ScreenScribe for Android

Import a local audio or video file and get a Russian transcript with timestamps.
The APK includes the same GigaAM v3 speech model as the desktop app. It can
transcribe in airplane mode from the first launch. Local transcription works without an internet connection. Shared history
uses the network only when you connect, refresh, or save a transcript.

## Build

Install JDK 17 and Android SDK Platform 35 with Build Tools 35.0.0. Set
`ANDROID_HOME` to your SDK location or open this directory in Android Studio.
Run these commands from `android/` on Linux or macOS with Bash, curl, OpenSSL and tar:

```sh
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The first build downloads the sherpa-onnx library and GigaAM model from GitHub.
The APK supports Android 8.0 or later on arm64 phones and x86-64 emulators.

## Check on a device

1. Copy a short Russian audio recording and an MP4 with Russian speech to the device.
2. Turn on airplane mode and open ScreenScribe.
3. Choose each file. Check that the transcript appears and that the timestamps
   match the speech during playback.
4. Try a silent video with no audio track and confirm that the app reports it.
5. While transcribing a longer file, rotate the device, then try cancelling the job.

This version covers imported files and speech. Speaker labels, screen OCR, and
screen recording are later milestones. The transcript stays in the current app
session. Use **Copy transcript** to keep it.

## Shared history

Open **Shared history**, enter your server's HTTPS address and history
password, and tap **Connect / Refresh**. Tap a transcript to read it. To send
an Android transcript to the same history, use **Save to history** after the
transcription completes. Desktop entries have speaker labels when the desktop
recognizer produces them. Local Android transcription still works offline.

For a local debug test with ADB, start the desktop history service and run
`adb reverse tcp:8766 tcp:8766`. Enter `http://127.0.0.1:8766` in the debug
app. Use HTTPS for regular connections.

## Voice profiles

Record yourself speaking alone for 10–30 seconds with your phone's recorder.
In ScreenScribe, open **Voice profiles**, enter your name, and tap
**Choose my voice sample**. Once saved, that name can appear when you
transcribe another recording on this phone. Short, overlapping, or unclear
speech may stay unnamed. Removing a profile affects future transcriptions.

Enroll separately on each device. Voice profiles stay on the phone, and only
the transcript, including any names, is sent when you save it to shared history.
