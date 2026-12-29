# BoltPod

BoltPod is a podcast player for Android with a built-in language filter. After an episode is downloaded,
BoltPod transcribes it on the device and silences curse words during playback. Nothing is uploaded.

BoltPod is a fork of [AntennaPod](https://github.com/AntennaPod/AntennaPod), the open-source podcast manager
for Android. All credit for the podcast player itself goes to the AntennaPod contributors.
BoltPod is not affiliated with or endorsed by the AntennaPod project. Please do not report BoltPod problems to AntennaPod.

## What is different from AntennaPod

- Downloaded episodes are transcribed in the background using [Vosk](https://alphacephei.com/vosk/) (the speech model
  is downloaded on first use).
- Words on an editable list are muted during playback (Settings » Playback » Language filter).
- Episodes that have been processed show a shield icon in episode lists.
- The filter only applies to downloaded episodes, not to streaming, and speech recognition does not catch every word.

The filter lives in the `profanity` module and in `ProfanityMuteProcessor` in the playback service.

## Building

Requires JDK 21 and the Android SDK.

    ./gradlew :app:assemblePlayDebug

## License

BoltPod is licensed under the GNU General Public License (GPL-3.0), like AntennaPod. See [LICENSE](LICENSE).
