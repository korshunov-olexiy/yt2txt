# YT2TXT — Android-застосунок для офлайн-розпізнавання аудіо в текст

YT2TXT розпізнає голос із мікрофона та локальні аудіо- й відеофайли (WAV, MP3, M4A/AAC, MP4, WebM/Opus) на самому пристрої. Для цього не потрібні інтернет, обліковий запис і ключ API. Інтернет потрібен для завантаження медіа, оновлення yt-dlp і запитів Gemini.

## Відеодемонстрація

[![YT2TXT на Android — від двох посилань YouTube до тексту, конспекту й перекладу в Gemini](docs/yt2txt.gif)](docs/yt2txt.mp4)

[Переглянути відео у форматі MP4](docs/yt2txt.mp4) · 51 с · без звуку · YT2TXT 1.0.25

Застосунок по черзі розпізнає два відео з YouTube. Натискання фрази запускає аудіо з відповідної секунди. З 00:25 показано, як створити конспект і переклад українською в Gemini та вибрати формат експорту. TinyASR працює на телефоні. Gemini отримує текст через інтернет лише за вашим запитом.

<details>
<summary>Відео з демонстрації та відкриті приклади для перевірки</summary>

У демонстрації використано [Voice Recognition](https://youtu.be/7RHG_XiQ0ck) і [Video Captions](https://youtu.be/iWO5N3n1DXU) із серії [Web Accessibility Perspectives](https://www.w3.org/WAI/perspective-videos/) від W3C WAI.

Для власного тесту скопіюйте обидві адреси в поле «Вставити посилання», залишивши кожну на окремому рядку. Це два англомовні відео із серії *A Wiki Minute* від Wikimedia Foundation за ліцензією [CC BY-SA 3.0](https://creativecommons.org/licenses/by-sa/3.0/).

```text
https://upload.wikimedia.org/wikipedia/commons/a/a5/How_can_you_join_the_Wikimedia_free_knowledge_movement_%E2%80%93_A_WIKI_MINUTE_16-9.webm
https://upload.wikimedia.org/wikipedia/commons/e/e4/Does_the_content_on_Wikipedia_reflect_the_world%E2%80%99s_diversity_%E2%80%93_A_WIKI_MINUTE_16-9.webm
```

</details>

## Основні можливості

- **Вбудований TinyASR (`c2e03f26442ab2e4b9e14c3919a85eede2f86d84`)** — єдиний рушій розпізнавання (українська `uk`, англійська `en`, російська `ru`, одна мова на запис), скомпільований із Rust `c-api` у нативну JNI-бібліотеку `arm64-v8a` із 16 КБ вирівнюванням сторінок.
- **Автовизначення мови (TinyLID + Silero VAD)** — сканує послідовні вікна до 60 с для виявлення мовлення (зокрема після тривалої початкової тиші), розпізнає непідтримувані мови та дозволяє обрати `uk`/`en`/`ru` без повторного завантаження.
- **Інтерфейс для Pixel Fold 2023** автоматично обирає одну або дві панелі за доступною шириною, положенням згину й масштабом шрифту.
- **Запис із мікрофона** зберігається в історії до початку розпізнавання. Якщо обробка зайнята, відкрийте збережений запис і натисніть «Розпізнати». До активного запису можна повернутися зі списку або зі сповіщення.
- **Пакет посилань** приймає HTTPS-адреси по одній на рядок і прибирає повтори. Застосунок обробляє їх по черзі. Помилка однієї адреси не зупиняє решту. Скасування зупиняє активне й наступні завдання, завершені розшифровки залишаються доступними. Видалена з черги адреса пропускається.
- **Джерела в інтернеті** охоплюють прямі посилання на медіа та відкриті сторінки, які підтримує вбудований yt-dlp, зокрема YouTube, Vimeo, TikTok, Instagram, Facebook і SoundCloud. Доступність залежить від конкретного сайту та версії адаптера.
- **Синхронізований плеєр (Media3 ExoPlayer)** — натискання фрази переходить до точного часу у записі, підсвічування активної фрази, призупинення автопрокручування під час ручного гортання.
- **Експорт через Storage Access Framework (`ACTION_CREATE_DOCUMENT`)** — UTF-8 `.txt`, `.srt`, `.json` (сумісний із `yt2txt`), переклад (.uk.txt, .uk.srt), виправлений текст (.proofread.txt, .proofread.srt) і конспект (.summary.txt). Часові мітки субтитрів зберігаються. Перед виведенням неповного результату застосунок повідомляє кількість готових фраз і запитує згоду на підстановку оригіналу.
- **Опційний Gemini Free Tier (BYOK)** — працює лише за окремою дією користувача після введення власного API-ключа (зберігається в Android Keystore AES-256-GCM). Отримує реальний каталог `/v1beta/models` із пагінацією та перетинає його з перевіреними безкоштовними текстовими моделями (`app/src/main/assets/gemini_free_tier_catalog.json`). Надійний переклад блоками з валідацією ID, поділом навпіл при збої та атомарним відновленням прогресу.

## Зафіксовані версії збірки

- `minSdk = 26`, `compileSdk = 35`, `targetSdk = 35`, ABI: `arm64-v8a`
- Gradle Wrapper `8.11.1`, AGP `8.7.3`, Kotlin `2.1.0`, KSP `2.1.0-1.0.29`
- JDK `21`, Android NDK `27.2.12479018`, CMake `3.22.1`, Rust `stable` (`aarch64-linux-android`)
- YouTube-адаптер: вбудований **`yt-dlp`** через `io.github.junkfood02.youtubedl-android:library:0.18.1` (без Termux і без зайвого FFmpeg; підтримка оновлення `yt-dlp` у Налаштуваннях з каналів `Stable` / `Nightly`, лише відкриті аудіодоріжки, без плейлистів і без обходу DRM/авторизації)

## Повторна збірка

### Через GitHub Actions (автоматично)
Кожен push у гілку `main` або тег `v*` запускає workflow `.github/workflows/android-ci-release.yml`, який:
1. Завантажує та перевіряє SHA-256 трьох моделей TinyASR (`en-ru-uk.tzf`, `silero_vad.onnx`, `tinylid.bin`).
2. Компілює `libtinyasr.a` для `aarch64-linux-android` і зв’язує JNI-бібліотеку `libyt2txt_tinyasr.so` із 16 КБ вирівнюванням.
3. Виконує `./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleRelease` із підписом через GitHub Secrets (`RELEASE_KEYSTORE_BASE64`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD`).
4. Верифікує APK через `apksigner verify --verbose`, перевіряє відсутність `debuggable`, ELF/16KB та хеші моделей усередині APK і публікує `yt2txt-arm64-v8a-release.apk` у **GitHub Releases**. Для запуску з гілки версія має вигляд 1.0.N, де N — номер запуску GitHub Actions. Для тегу vX.Y.Z використовується задана версія X.Y.Z. Запити на злиття в main запускають перевірку без публікації релізу.

### Локально на стандартному ПК (Linux / macOS з Android SDK/NDK 27 та Rust)
```bash
export ANDROID_SDK_ROOT=/path/to/android-sdk
export ANDROID_NDK_HOME="$ANDROID_SDK_ROOT/ndk/27.2.12479018"
export RELEASE_KEYSTORE_FILE=/path/to/yt2txt-release.p12
export RELEASE_STORE_PASSWORD=...
export RELEASE_KEY_ALIAS=yt2txt
export RELEASE_KEY_PASSWORD=...

./scripts/fetch-models.sh
./scripts/build-native.sh
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleRelease
```
Готовий release APK: `app/build/outputs/apk/release/app-release.apk`.

## Налаштування Gemini та перевірка Free Tier

1. Відкрийте **Налаштування → Gemini** у застосунку.
2. Вставте свій API-ключ із [Google AI Studio](https://aistudio.google.com/apikey) та натисніть **«Перевірити ключ та оновити моделі»**.
3. Перевірте тариф свого ключа у [Google AI Studio → Projects](https://aistudio.google.com/projects): у стовпці **Billing Tier** саме проєкту цього ключа має бути **Free**.
4. Оберіть модель зі списку (показується лише перетин живого списку `/v1beta/models` з офіційно безкоштовними текстовими моделями).
5. Перед першим запуском перекладу/виправлення/конспекту підтвердіть Free Tier і згоду на передачу тексту до Google.

### Оновлення метаданих тарифів Free Tier
Файл [`app/src/main/assets/gemini_free_tier_catalog.json`](app/src/main/assets/gemini_free_tier_catalog.json) містить дату перевірки (`verifiedAt`), термін актуальності (`validUntil`, 90 днів) і список підтверджених моделей за [офіційною сторінкою тарифів Gemini API](https://ai.google.dev/gemini-api/docs/pricing). Після завершення `validUntil` застосунок автоматично блокує генерацію до оновлення метаданих.

## Відомі обмеження

- Вбудована модель TinyASR `en-ru-uk.tzf` підтримує лише українську, англійську та російську мови (одна мова на запис).
- Адаптер YouTube (`yt-dlp` / `youtubedl-android 0.18.1`) працює лише з відкритим дозволеним контентом; відео з DRM, авторизацією, віковими/регіональними обмеженнями можуть бути недоступні — у разі змін API YouTube оновіть `yt-dlp` у Налаштуваннях або відкрийте локальний файл.
- У безкоштовному режимі Gemini API дані, надіслані до Google, можуть використовуватися для покращення продуктів і переглядатися людьми — не надсилайте конфіденційні записи.
- APK у Releases є **release-збіркою** (non-debuggable), підписаною особистим release-ключем (при першому переході з попередньої debug-збірки Android попросить спочатку видалити debug-версію через інший підпис; усі подальші release-оновлення встановлюватимуться поверх за умови використання того самого ключа).

## Ліцензії

- Власний код YT2TXT: див. `THIRD_PARTY_LICENSES.md` та ліцензії залежностей (зокрема TinyASR — Apache-2.0 у `native/tinyasr/LICENSE`, `youtubedl-android` — GPL-3.0, `yt-dlp` — Unlicense, Media3/AndroidX — Apache-2.0, OkHttp — Apache-2.0).
