# OpenListen

An open source Android player for ListenToChurch live audio that can also record.
Unofficial: not affiliated with ListenToChurch or Aleph-Com.

## Build

Open the folder in Android Studio and press Run, or run `./gradlew :app:assembleDebug`.
Pushing to GitHub also runs the tests and builds a debug APK (Actions tab, latest run, Artifacts).

To publish a release, raise `versionCode` and `versionName` in `app/build.gradle.kts` and push
to `main`. The APK is attached to the new release. This needs a signing key: run
`scripts/setup-signing.sh` once, and back up the folder it creates.

One stream plays at a time, and any number can record. Each recording has its own connection,
so it doesn't depend on what is playing. `LiveRecording` saves the MP3 stream's bytes as they
are. Listening to a stream while recording it downloads it twice.

A recording stops and saves itself when:

- the site has reported the stream offline for 140 seconds. This is checked every 30 seconds
  even while audio arrives, because the server can send silence for an offline stream.
- no audio has arrived for 30 minutes.
- free storage falls below about 500 MB, plus room to copy the largest recording.





