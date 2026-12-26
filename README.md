# OpenListen

An open source Android player for ListenToChurch live audio that can also record.
Unofficial: not affiliated with ListenToChurch or Aleph-Com.

## Build

Open the folder in Android Studio and press Run, or run `./gradlew :app:assembleDebug`.

To publish a release, raise `versionCode` and `versionName` in `app/build.gradle.kts` and push
to `main`.

One stream plays at a time, and any number can record. Each recording has its own connection,
so it doesn't depend on what is playing. `LiveRecording` saves the MP3 stream's bytes as they
are. Listening to a stream while recording it downloads it twice.

A recording stops and saves itself when:

- the site has reported the stream offline for 140 seconds. This is checked every 30 seconds
  even while audio arrives, because the server can send silence for an offline stream.
- no audio has arrived for 30 minutes.
- free storage falls below about 500 MB, plus room to copy the largest recording.

## Captions

The CC button by the player shows English captions for whatever is playing. They are made on the
phone, only while the app is on screen. The first use downloads a 71 MB speech model, which can
be deleted again at the bottom of the Listen tab. Captions need a 64-bit ARM phone, and the
button is hidden on others.

- Recogniser: [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) (Apache-2.0), which includes
  ONNX Runtime (MIT). Gradle fetches it from its GitHub release.
- Speech model: [Kroko ASR](https://huggingface.co/Banafo/Kroko-ASR) English community model
  (CC BY-SA), in the version converted for sherpa-onnx.
