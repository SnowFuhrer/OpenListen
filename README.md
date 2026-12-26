# OpenListen

An open source Android and Linux player for ListenToChurch live audio that can also record.
Unofficial: not affiliated with ListenToChurch or Aleph-Com.

One stream plays at a time, and any number can record. Each recording has its own connection,
so it doesn't depend on what is playing. `LiveRecording` saves the MP3 stream's bytes as they
are. Listening to a stream while recording it downloads it twice.

A recording stops and saves itself when:

- the site has reported the stream offline for 140 seconds. This is checked every 30 seconds
  even while audio arrives, because the server can send silence for an offline stream.
- no audio has arrived for 30 minutes.
- free storage falls below about 500 MB, plus room to copy the largest recording.

## Linux

The `.deb` in each release is for 64-bit Intel and AMD computers with Linux Mint, Ubuntu or Debian.
It has the same features as the Android app. Recordings go to `OpenListen` in the music folder.
Closing the window stops them, so minimise it instead. The computer doesn't go to sleep by itself
while something plays or records.

`./gradlew :desktop:deb` builds it into `desktop/build`. The MP3 decoder is
[JLayer](http://www.javazoom.net/javalayer/javalayer.html) (LGPL).

## Updates

The app asks GitHub for the newest release each time it opens, which can be turned off in the
settings. If there is a newer one, it offers the download, and the browser fetches it.

## Captions

The CC button by the player shows English captions for whatever is playing. They are made on the
phone or computer. On a phone, that is only while the app is on screen. The first use downloads a
71 MB speech model, which can be deleted again in the settings. On Android they need a 64-bit ARM
phone, and the button is hidden on others.

- Recogniser: [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) (Apache-2.0), which includes
  ONNX Runtime (MIT). Gradle fetches it from its GitHub release.
- Speech model: [Kroko ASR](https://huggingface.co/Banafo/Kroko-ASR) English community model
  (CC BY-SA), in the version converted for sherpa-onnx.
