# AGENTS.md

## Current goal

Share transcript history and speaker labels between the web and Android apps
using a server the user controls. Support access away from home through HTTPS.
Keep recordings, screenshots, and voice profiles on the original device. The first call
recording workflow runs on the desktop with Telegram, Telemost, Zoom, and Teams
as test targets. Transcribe after recording stops.

## Android

Build an Android app that processes Russian recordings on the device. Keep
transcription available offline after the models are installed.

- First milestone: pick an audio or video file using the Android file picker,
  transcribe its audio on-device, and show Russian text with timestamps.
  Verify this on an Android device in airplane mode after model setup.
- Next, add speaker labels, then screen OCR and the merged timeline. Add
  in-app screen recording after imported files work end to end. Voice profiles
  identify enrolled voices locally and leave uncertain matches unnamed.
- Keep Android code in `android/`. Use the desktop implementation as the
  reference for timestamp handling and Markdown, HTML, and JSON output.
  Keep the desktop CLI and web workflow working.

## Desktop reference

- `src/screenscribe/pipeline.py` is the shared entry point for the CLI and
  local web server. `media.py` decodes recordings, `speech.py` handles speakers
  and speech, `screen.py` handles OCR, and `timeline.py` merges and exports events.
- Start with the current Russian GigaAM model when checking Android runtime
  compatibility. Compare accuracy and speed on the same sample before changing
  the model.
- Use synthetic recordings in tests and public examples. Keep real webinar
  recordings and outputs out of Git.

## Verification

- For desktop changes, run `uv sync` and `uv run pytest -q` from the repo root.
  Model and media changes also need the synthetic-call end-to-end test in
  `README.md`.
- For Android imports, test an audio file and a video file, and check that the
  timestamps match playback. Record the device or emulator used for verification.
