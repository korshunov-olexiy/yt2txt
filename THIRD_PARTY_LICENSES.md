# Third-Party Licenses & Attributions

This project bundles or depends on the following open-source software:

1. **TinyASR** (`dkaraush/tinyasr`, commit `c2e03f26442ab2e4b9e14c3919a85eede2f86d84`)
   - License: Apache-2.0 (see `native/tinyasr/LICENSE`)
   - Used for on-device speech recognition (`en-ru-uk.tzf`), language identification (`tinylid.bin`), and Silero VAD (`silero_vad.onnx`).

2. **youtubedl-android** (`io.github.junkfood02.youtubedl-android:library:0.18.1`) & **yt-dlp**
   - License: GPL-3.0 (`youtubedl-android`), The Unlicense (`yt-dlp`)
   - Used to embed and update `yt-dlp` for downloading single audio streams from permitted YouTube URLs.

3. **AndroidX / Jetpack Compose / Room / Media3 ExoPlayer**
   - License: Apache-2.0

4. **OkHttp** (`com.squareup.okhttp3`)
   - License: Apache-2.0

5. **Kotlin & Kotlinx Coroutines / Serialization**
   - License: Apache-2.0
