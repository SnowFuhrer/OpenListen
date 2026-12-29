# OpenListen

An open source Android and Linux player for ListenToChurch live audio that can also record.
Unofficial: not affiliated with ListenToChurch or Aleph-Com.

One stream plays at a time, and any number can record. Each recording has its own connection,
so it doesn't depend on what is playing. `LiveRecording` saves the MP3 stream's bytes as they
are. Listening to a stream while recording it downloads it twice.

Recording a stream that is offline waits for it to start. The site is asked every 30 seconds, for
up to 24 hours. The phone needs to stay on, or the computer awake with the app open.

Some churches go live before Sunday school and turn it off until the service. So whenever a stream
ends, that section is saved as its own file, and the recording waits up to 2 hours for another one.

A section ends when:

- the site has reported the stream offline for 140 seconds. This is checked every 30 seconds
  even while audio arrives, because the server can send silence for an offline stream.
- no audio has arrived for 30 minutes.

The whole recording stops early if free storage falls below about 500 MB, plus room to
copy the largest recording.

`./gradlew :desktop:deb` builds it into `desktop/build`. The MP3 decoder is
[JLayer](http://www.javazoom.net/javalayer/javalayer.html) (LGPL).


## Captions

The CC button by the player shows English captions for whatever is playing. They are made on the
phone or computer. On a phone, that is only while the app is on screen. The first use downloads a
71 MB speech model, which can be deleted again in the settings. On Android they need a 64-bit ARM
phone, and the button is hidden on others.

- Recogniser: [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) (Apache-2.0), which includes
  ONNX Runtime (MIT). Gradle fetches it from its GitHub release.
- Speech model: [Kroko ASR](https://huggingface.co/Banafo/Kroko-ASR) English community model
  (CC BY-SA), in the version converted for sherpa-onnx.
