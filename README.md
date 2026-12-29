# OpenListen

An open source Android, Linux and Windows player for ListenToChurch live audio that can also record.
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

`./gradlew :desktop:deb` builds the Linux package into `desktop/build`. On Windows,
`gradlew :desktop:packageMsi` builds the installer into `desktop/build/compose/binaries/main/msi`.
It is for 64-bit Windows 10 or newer and needs no administrator. It isn't signed, so Windows warns
about an unknown publisher. The MP3 decoder is
[JLayer](http://www.javazoom.net/javalayer/javalayer.html) (LGPL).


## Tools

"Split singing and talking" finds the songs and the talking in a recording, or in any other audio
file, and saves the ones you pick as separate files in `Music/OpenListen`. It runs on the phone or
computer, after a one-time 6 MB download. The parts are copied, not converted, so they sound the
same as the original. Sections shorter than 10 seconds are left out.

- MP3 works everywhere. On Android, M4A (AAC) does too. On Linux and Windows, other formats need FFmpeg.
- On Android it needs a 64-bit ARM phone, like captions, and the app has to stay open.
- Model: [CED-tiny](https://huggingface.co/mispeech/ced-tiny) (Apache-2.0), in the version
  converted for sherpa-onnx.

## Captions

The CC button by the player shows English captions for whatever is playing. They are made on the
phone or computer. On a phone, that is only while the app is on screen. The first use downloads a
71 MB speech model, which can be deleted again in the settings. On Android they need a 64-bit ARM
phone, and the button is hidden on others.

- Recogniser: [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) (Apache-2.0), which includes
  ONNX Runtime (MIT). Gradle fetches it from its GitHub release.
- Speech model: [Kroko ASR](https://huggingface.co/Banafo/Kroko-ASR) English community model
  (CC BY-SA), in the version converted for sherpa-onnx.
