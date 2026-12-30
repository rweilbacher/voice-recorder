# Recorder

Simple Android voice recorder (Kotlin, Jetpack Compose, Android 10 or newer).

- Build: `./gradlew :app:assembleRelease` with an Android SDK in `local.properties` (`sdk.dir=...`).
- Tests: `./gradlew :app:testDebugUnitTest`, and `./gradlew :app:connectedDebugAndroidTest` with a device.
- Releases are signed with `app/prototype.jks`, which is private and not in this repository. Without it, a build is signed with your own debug key and can't update an installed release.
- GitHub Actions tests and builds every push (`.github/workflows/build.yml`). The APK is at the bottom of the run's page.
- Every push to the default branch, such as a merged pull request, publishes a release. The first one after changing `appVersion` in `gradle.properties` gets that version, such as 0.8, and the next ones are 0.8.1, 0.8.2 and so on. Builds of other branches use the version of the latest release, so they install over it and the next release replaces them.
- Releases need the signing key in the repository secret `SIGNING_KEY_BASE64`, made with `base64 -w0 prototype.jks`.
- The app looks for a newer release every night and shows a notification if there is one (`update/`). "Update now", behind the arrow at the top of the list, downloads and installs the latest release. Only published releases with an APK count, not drafts or pre-releases.
- Recordings are saved to `Recordings/Recorder` (`Music/Recorder` on Android 10 and 11).
- Transcription runs on the phone, with a choice of two models: Cohere Transcribe 2 Nano (Apache 2.0) through transcribe.cpp (MIT), or NVIDIA Parakeet TDT 0.6B v3 (CC BY 4.0) through sherpa-onnx (Apache 2.0). The app downloads each on first use. To add another, extend `SpeechModel` and write a `SpeechEngine`.
- Each recording can be heard and shared in three versions, and the original file is never changed. "Quick" (`audio/Quick.kt`) lowers steady noise and evens out the volume while the recording plays. "Best" removes noise with DPDFNet 2 (48 kHz, Apache 2.0, by Ceva) through sherpa-onnx, evens out the volume and sets it to -16 LUFS. It is made once in the background and kept in the app's private storage.
- DPDFNet's model is in the app's assets, made from [the original](https://github.com/k2-fsa/sherpa-onnx/releases/tag/speech-enhancement-models) with `tools/halve_model.py`.
- Transcription uses the original sound, because noise removal made it less accurate.
- `native/` holds the bridge to transcribe.cpp. The built library is included in `app/src/main/jniLibs`, so an NDK is only needed to change it, with `native/build.sh`.
- `TranscriberTest` runs the real model on a computer. Its comment says which environment variables it needs. `EnhanceTest` does the same for improving the sound.
- `-Pabi=x86_64` builds for an emulator. The normal build only has the libraries for 64-bit phones.
