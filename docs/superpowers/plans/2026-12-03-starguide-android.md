# Звёздный гид для Android — план реализации

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Нативное Android-приложение для астрофото: план и календарь ночей, атлас, AR-наведение, ручная съёмка серий, сложение, распознавание снимков, журнал.

**Architecture:** Gradle-проект из двух модулей: `:core` (чистый Kotlin/JVM — вся астрономия, оптика, планирование, наведение, распознавание, сложение, журнал; тестируется на JVM) и `:app` (Android, Jetpack Compose — экраны и платформенные источники данных: Camera2/CameraX, датчики, GPS, сеть, файлы). `app` зависит от `core`, обратной зависимости нет.

**Tech Stack:** Kotlin 2.4.x, AGP 9.5.x, Gradle 9.x, JDK 21, Compose BOM 2026.12.00 + Material 3, Navigation Compose, CameraX, Camera2, WorkManager, DataStore, kotlinx.serialization, kotlinx.coroutines, ExifInterface; JUnit 5 в `core`, JUnit 4 + Compose UI Test в `app`; Python 3 + Skyfield для эталонов.

**Spec:** `docs/superpowers/specs/2026-12-03-starguide-android-design.md` — читать вместе с планом.

## Global Constraints

- Сборка: `export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64` перед `./gradlew`. `ANDROID_HOME=$HOME/Android/sdk`.
- `compileSdk` = 37.2 (`compileSdk { version = release(37) { minorApiLevel = 2 } }` — этого требуют Compose BOM 2026.12 и lifecycle 2.11), `targetSdk = 36`, `minSdk = 29`; `applicationId = "io.github.alexmelanfromringo.starguide"`, `namespace = "starguide.app"`.
- Пакеты: `starguide.core.<area>` в `:core`, `starguide.app.<area>` в `:app`. Astronomy Engine — пакет `io.github.cosinekitty.astronomy`, файл не править.
- Время внутри — `java.time.Instant` (UTC). Отображение — в `ZoneId` места (из Open-Meteo `timezone`), иначе `ZoneId.systemDefault()`.
- Углы в градусах во всех публичных API, если имя не оканчивается на `Rad`. Мир — ENU: x = восток, y = север, z = вверх; азимут от севера к востоку = `atan2(x, y)`.
- Интерфейс многоязычный (решение владельца): английский (по умолчанию для любых других локалей), русский, украинский. Строки `app` — в `res/values/strings.xml` (en), `values-ru/`, `values-uk/`, числа — через `plurals`; язык можно выбрать в настройках (API 33+: `LocaleManager`, `res/xml/locales_config.xml`). Строки, которые формирует `core`, — через `starguide.core.i18n.tr(en, ru, uk)`; язык `core` (`L10n.lang`) приложение выставляет из текущей локали. Публичные поля `core` без суффикса `Ru` (`text`, `reason`, `title`…), данные каталога — `name`/`description`/`displayName` на текущем языке.
- Сеть: только `https://api.open-meteo.com/v1/forecast`, координаты в запросе округлены до 0,01°.
- Разрешения в манифесте — только: CAMERA, ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION, INTERNET, ACCESS_NETWORK_STATE, POST_NOTIFICATIONS, VIBRATE, FOREGROUND_SERVICE, FOREGROUND_SERVICE_DATA_SYNC, FOREGROUND_SERVICE_MEDIA_PROCESSING.
- Цвета (тема): фон `#05070d`, панель `#0d1220`, линия `#1c2438`, текст `#e9eef7`, приглушённый `#8b96ad`, акцент `#ffb547`, хорошо `#58d68d`, средне `#f4d03f`, плохо `#ec7063`; красный режим: текст `#ff4a3a`, приглушённый `#a8281e`, акцент `#ff2d1a`, фон `#000000`, панель `#120000`.
- Лицензии: Astronomy Engine — MIT (Don Cross); данные d3-celestial — BSD-3 (Olaf Frohn); погода — Open-Meteo CC BY 4.0. Все три указать в «О приложении» и README.
- Каждая задача: тесты зелёные (`./gradlew :core:test` и/или `:app:testDebugUnitTest`), коммит с сообщением на русском, без генерированных файлов сборки.

## Review Focus

1. Полярные широты и белые ночи (Мурманск 69° с.ш. в июне; Антарктида) — `Night.bounds` не падает и возвращает `NightKind.NO_ASTRO_DARKNESS`/`POLAR_DAY`; календарь показывает «нет астрономической темноты». Тест — в Task 5.
2. Южное полушарие и смена знака широты (Сидней −33,9°) — наведение и планирование дают верные стороны света; цели южного неба видны. Тесты — в Tasks 2, 5, 7.
3. Переход на летнее/зимнее время и «ночь через полночь» — ночь датируется вечером, часы не задваиваются/не пропадают. Тест — в Task 6 (зона `Europe/Kyiv`, 25–26 октября 2026 и 28–29 марта 2027).
4. Нет сети / нет GPS / нет магнитометра / отказ в разрешении камеры — экран не падает, показывает понятный текст и работает в урезанном режиме. Тесты — в Tasks 11, 12, 15.
5. Мусорный вход в решатель и сложение (чёрный кадр, засветка Луной, 1 звезда, кадры разного размера, повреждённый JSON журнала) — понятный отказ без исключения наружу и без зависания. Тесты — в Tasks 8, 9, 10.

---

## Файловая структура

```
settings.gradle.kts, build.gradle.kts, gradle.properties, gradle/libs.versions.toml, gradlew*
core/build.gradle.kts
core/src/main/kotlin/io/github/cosinekitty/astronomy/astronomy.kt        (вендор)
core/src/main/kotlin/starguide/core/math/{Vec3.kt, Mat3.kt, Angles.kt, Spherical.kt}
core/src/main/kotlin/starguide/core/sky/{GeoLocation.kt, Body.kt, SkyModel.kt, SkyFrame.kt}
core/src/main/kotlin/starguide/core/catalog/{Star.kt, Constellation.kt, DeepSkyObject.kt, Catalog.kt, CatalogSearch.kt}
core/src/main/resources/catalog/{stars.tsv, constellations.tsv, constellation_lines.tsv, dso.tsv}
core/src/main/kotlin/starguide/core/optics/{CameraLens.kt, ExposureAdvisor.kt}
core/src/main/kotlin/starguide/core/weather/{WeatherHour.kt, OpenMeteo.kt}
core/src/main/kotlin/starguide/core/plan/{Night.kt, Moon.kt, Scoring.kt, Target.kt, Visibility.kt, TargetRanker.kt, Events.kt, MeteorShowers.kt, ShootingCalendar.kt, Ics.kt}
core/src/main/kotlin/starguide/core/guide/{CameraAxes.kt, Orientation.kt, Projection.kt, Guide.kt, Calibration.kt, OrientationSmoother.kt}
core/src/main/kotlin/starguide/core/image/{FloatImage.kt, Tiff16.kt, Stretch.kt, Bayer.kt}
core/src/main/kotlin/starguide/core/solve/{StarDetector.kt, Wcs.kt, PlateSolver.kt, Annotator.kt}
core/src/main/kotlin/starguide/core/stack/{Transform2D.kt, FrameStore.kt, FrameAligner.kt, Stacker.kt}
core/src/main/kotlin/starguide/core/journal/{JournalEntry.kt, JournalCodec.kt, JournalStats.kt}
core/src/test/kotlin/starguide/core/... (по пакетам) + core/src/test/resources/fixtures/*.json
core/src/test/kotlin/starguide/core/testing/SyntheticSky.kt                (генератор кадров для 8/9)
tools/build_catalogs.py, tools/make_fixtures.py, tools/dso_extra.tsv, tools/messier_ru.tsv, tools/requirements.txt
app/build.gradle.kts, app/src/main/AndroidManifest.xml, app/src/main/res/...
app/src/main/kotlin/starguide/app/{StarGuideApp.kt, MainActivity.kt, AppContainer.kt}
app/src/main/kotlin/starguide/app/ui/theme/{Color.kt, Theme.kt, Type.kt}
app/src/main/kotlin/starguide/app/ui/{AppNav.kt, TopBar.kt, components/*.kt}
app/src/main/kotlin/starguide/app/data/{SettingsRepository.kt, LocationRepository.kt, WeatherRepository.kt, CameraInfoRepository.kt, OrientationSource.kt, JournalRepository.kt, Clock.kt}
app/src/main/kotlin/starguide/app/plan/{PlanScreen.kt, PlanViewModel.kt, NightCard.kt, CalendarExport.kt, ClearNightWorker.kt}
app/src/main/kotlin/starguide/app/atlas/{AtlasScreen.kt, AtlasViewModel.kt, ObjectScreen.kt, AltitudeChart.kt}
app/src/main/kotlin/starguide/app/sky/{SkyScreen.kt, SkyViewModel.kt, SkyOverlay.kt, CalibrationDialog.kt, VoiceGuide.kt}
app/src/main/kotlin/starguide/app/camera/{MyCameraScreen.kt, CaptureScreen.kt, CaptureViewModel.kt, ManualCamera.kt, FocusAssist.kt, MediaSaver.kt}
app/src/main/kotlin/starguide/app/process/{StackScreen.kt, StackWorker.kt, FrameDecoders.kt, SolveScreen.kt, SolveViewModel.kt, AnnotationRenderer.kt}
app/src/main/kotlin/starguide/app/journal/{JournalScreen.kt, JournalViewModel.kt, EntryScreen.kt, JournalTransfer.kt}
app/src/main/kotlin/starguide/app/settings/{SettingsScreen.kt, LocationDialog.kt, AboutScreen.kt}
app/src/test/... (ViewModel-тесты), app/src/androidTest/... (Compose UI-тесты, FakeAppContainer)
web/index.html (перенос), index.html (редирект), .github/workflows/ci.yml, README.md
```

---

### Task 1: Каркас проекта, тулчейн, CI

**Files:**
- Move: `index.html` → `web/index.html`; Create: `index.html` (meta refresh на `web/`)
- Create: `settings.gradle.kts`, `build.gradle.kts`, `gradle.properties`, `gradle/libs.versions.toml`, wrapper, `.gitignore`, `core/build.gradle.kts`, `app/build.gradle.kts`, `app/src/main/AndroidManifest.xml` (с разрешениями из Global Constraints), минимальные `StarGuideApp`, `MainActivity` (Compose «Звёздный гид»), иконка-адаптив (вектор: звезда-прицел янтарная на тёмном)
- Create: `.github/workflows/ci.yml`, `tools/create_avd.sh`
- Test: `core/src/test/kotlin/starguide/core/SmokeTest.kt`

**Interfaces:** Produces: модули `:core` (kotlin-jvm, `jvmToolchain(21)`, JUnit 5, kotlinx-serialization) и `:app` (все зависимости из Tech Stack уже объявлены в `libs.versions.toml` и подключены — последующие задачи не правят build-файлы без нужды).

- [ ] Установить SDK: `sdkmanager "platforms;android-36" "build-tools;36.1.0"`.
- [ ] Подобрать совместимые версии (AGP 9.5.x ↔ Gradle 9.x ↔ Kotlin 2.4.x ↔ Compose BOM 2026.12.00); если AGP 9 со встроенным Kotlin — не подключать `kotlin-android`, но подключить `org.jetbrains.kotlin.plugin.compose` и `plugin.serialization`.
- [ ] `SmokeTest`: `assertEquals(4, 2 + 2)`; запуск `./gradlew :core:test :app:assembleDebug` → BUILD SUCCESSFUL, APK в `app/build/outputs/apk/debug/`.
- [ ] CI: ubuntu-latest, JDK 21 (temurin), `android-actions/setup-android`, `./gradlew :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`, артефакт APK. Отдельная задача `instrumented` с `reactivecircus/android-emulator-runner` (API 34, x86_64) → `:app:connectedDebugAndroidTest`.
- [ ] `tools/create_avd.sh`: создаёт AVD `starguide_api34` из `system-images;android-34;google_apis;x86_64`, не трогая чужие AVD.
- [ ] Коммит «Каркас Android-проекта: модули core и app, CI».

### Task 2: Математика, Astronomy Engine, модель неба + эталоны Skyfield

**Files:**
- Create: `core/.../astronomy.kt` (копия upstream `source/kotlin/.../astronomy.kt`, без правок), `core/.../math/*.kt`, `core/.../sky/*.kt`
- Create: `tools/make_fixtures.py`, `tools/requirements.txt` (`skyfield`), `core/src/test/resources/fixtures/sky_positions.json`, `twilight.json`, `moon_phases.json`
- Test: `core/src/test/kotlin/starguide/core/math/MathTest.kt`, `.../sky/SkyModelTest.kt`

**Interfaces — Produces:**
```kotlin
data class Vec3(val x: Double, val y: Double, val z: Double) { operator fun plus(o: Vec3): Vec3; operator fun minus(o: Vec3): Vec3; operator fun times(k: Double): Vec3; fun dot(o: Vec3): Double; fun cross(o: Vec3): Vec3; fun norm(): Double; fun normalized(): Vec3 }
class Mat3(val m: DoubleArray /* 9, row-major */) { operator fun times(v: Vec3): Vec3; operator fun times(o: Mat3): Mat3; fun transpose(): Mat3; companion object { val IDENTITY: Mat3; fun rotZ(deg: Double): Mat3; fun fromRows(r0: Vec3, r1: Vec3, r2: Vec3): Mat3; fun fromColumns(c0: Vec3, c1: Vec3, c2: Vec3): Mat3; fun fromFloatArray(a: FloatArray): Mat3 } }
object Angles { fun wrap360(deg: Double): Double; fun wrap180(deg: Double): Double; fun separationDeg(a: Vec3, b: Vec3): Double }
data class AltAz(val altDeg: Double, val azDeg: Double)
object Spherical { fun enu(altDeg: Double, azDeg: Double): Vec3; fun altAz(enu: Vec3): AltAz; fun eqj(raDeg: Double, decDeg: Double): Vec3; fun raDec(v: Vec3): Pair<Double, Double>; fun separationDeg(ra1: Double, dec1: Double, ra2: Double, dec2: Double): Double; fun compassRu(azDeg: Double): String /* "С","ССВ",…,"ССЗ" */ }
data class GeoLocation(val latDeg: Double, val lonDeg: Double, val heightM: Double = 0.0)
enum class Body(val nameRu: String) { SUN("Солнце"), MOON("Луна"), MERCURY("Меркурий"), VENUS("Венера"), MARS("Марс"), JUPITER("Юпитер"), SATURN("Сатурн"), URANUS("Уран"), NEPTUNE("Нептун") }
data class SkyPosition(val altDeg: Double, val azDeg: Double, val raDeg: Double, val decDeg: Double)
class SkyModel(val location: GeoLocation) {
  fun body(body: Body, t: Instant, refraction: Boolean = true): SkyPosition   // ra/dec — истинные на дату
  fun fixed(raJ2000: Double, decJ2000: Double, t: Instant, refraction: Boolean = true): SkyPosition
  fun frame(t: Instant): SkyFrame
  fun sunAltDeg(t: Instant): Double
  fun moonIllumination(t: Instant): Double      // 0..1
  fun moonPhaseDeg(t: Instant): Double          // 0 новолуние, 180 полнолуние
}
class SkyFrame(val instant: Instant /* … */) { fun altAz(raJ2000: Double, decJ2000: Double, refraction: Boolean = true): AltAz; fun enu(raJ2000: Double, decJ2000: Double, refraction: Boolean = true): Vec3 }
```
Рефракция: `Astronomy.refractionAngle(Refraction.Normal, alt)` при alt > −1°, иначе 0.

- [ ] `tools/make_fixtures.py` (Skyfield + de421): места — Киев (50.45, 30.52), Мурманск (68.97, 33.08), Сидней (−33.87, 151.21), Кито (−0.18, −78.47), Рейкьявик (64.15, −21.94), Лос-Анджелес (34.05, −118.24); моменты — 8 штук 2026–2027 (включая 2026-12-14T20:00Z, 2027-06-21T22:00Z). Для каждого: alt/az Солнца, Луны, 7 планет и 20 звёзд (Сириус, Вега, Полярная, Канопус, Ригель, Бетельгейзе, Альдебаран, Антарес, Спика, Арктур, Капелла, Процион, Альтаир, Денеб, Фомальгаут, Регул, α Cen, Ахернар, Акрукс, Шедар) с рефракцией (стандартная атмосфера 10 °C, 1010 гПа); моменты астрономических/навигационных сумерек и восхода/захода Солнца (`almanac`); фазы Луны декабрь 2026 — январь 2027.
- [ ] `MathTest`: `wrap180(190.0) == -170.0`; `Spherical.enu(0.0, 90.0) ≈ Vec3(1,0,0)`; `altAz(enu(37.0, 251.0))` возвращает (37, 251) ±1e-9; `compassRu(359.0) == "С"`, `compassRu(135.0) == "ЮВ"`; `Mat3.rotZ(90.0) * Vec3(1,0,0)` — по договорённости из Spherical: поворот азимута на +90° переводит восток в юг.
- [ ] `SkyModelTest`: по фикстуре — все тела и звёзды с alt > −5°: |Δalt| < 0.05°, |Δaz|·cos(alt) < 0.05°; `moonPhaseDeg` на моменты фаз из фикстуры: отклонение момента < 2 мин (через поиск); Полярная из Киева: высота ≈ широте ±1°.
- [ ] Реализация, прогон `./gradlew :core:test --tests 'starguide.core.math.*' --tests 'starguide.core.sky.*'` → PASS.
- [ ] Коммит.

### Task 3: Каталоги (звёзды, созвездия, Мессье, NGC) + загрузчик

**Files:**
- Create: `tools/build_catalogs.py` (вход — d3-celestial `data/`: `stars.6.json`, `starnames.json`, `constellations.json`, `constellations.lines.json`, `messier.json`, `dsos.bright.json`; качает их сам по URL `https://raw.githubusercontent.com/ofrohn/d3-celestial/master/data/<file>`), `tools/messier_ru.tsv` (110 строк: id, русское название (популярное, если есть, иначе тип), описание 1–2 предложения, сложность 1–3), `tools/dso_extra.tsv` (≥ 30 популярных целей для телефона вне Мессье: NGC 869/884 Двойное скопление, NGC 7000, IC 5070, NGC 2237 Розетка, NGC 1499 Калифорния, IC 1805 Сердце, IC 1848 Душа, NGC 6960/6992 Вуаль, IC 434 Конская Голова, Петля Барнарда, NGC 3372 Киль, NGC 5139 ω Cen, NGC 104 47 Tuc, БМО, ММО, NGC 253, NGC 4565, NGC 891, IC 1396, NGC 6888, Гиады (Mel 25), Коллиндер 399, NGC 457, NGC 7293, центр Галактики (id `GC`), Млечный Путь в Лебеде (`MWCYG`), в Щите (`MWSCT`), Ро Змееносца (`RHOOPH`), NGC 2244, NGC 6231)
- Create: `core/src/main/resources/catalog/*.tsv` (генерируются скриптом, коммитятся), `core/.../catalog/*.kt`
- Test: `core/src/test/kotlin/starguide/core/catalog/CatalogTest.kt`

**Interfaces — Produces:**
```kotlin
data class Star(val hip: Int, val raDeg: Double, val decDeg: Double, val mag: Double, val bv: Double?, val con: String, val designation: String? /* "α Lyr" */, val nameLatin: String?, val nameRu: String?) { val displayNameRu: String /* nameRu ?: designation ?: "HIP n" */ }
data class Constellation(val abbr: String, val latin: String, val nameRu: String, val labelRaDeg: Double, val labelDecDeg: Double, val lines: List<IntArray> /* полилинии из HIP */)
enum class DsoType(val nameRu: String) { GALAXY("галактика"), GLOBULAR("шаровое скопление"), OPEN_CLUSTER("рассеянное скопление"), NEBULA("туманность"), PLANETARY("планетарная туманность"), SUPERNOVA_REMNANT("остаток сверхновой"), DOUBLE_STAR("двойная звезда"), ASTERISM("астеризм"), MILKY_WAY("Млечный Путь"), STAR_CLOUD("звёздное облако") }
data class DeepSkyObject(val id: String /* "M31", "NGC7000", "GC" */, val altIds: List<String> /* "NGC224" */, val nameRu: String, val type: DsoType, val raDeg: Double, val decDeg: Double, val mag: Double?, val sizeMajArcmin: Double?, val sizeMinArcmin: Double?, val con: String, val descriptionRu: String, val difficulty: Int /* 1 легко … 3 трудно */, val messier: Int?)
sealed interface CatalogHit { val id: String; val titleRu: String
  data class StarHit(val star: Star) : CatalogHit; data class DsoHit(val dso: DeepSkyObject) : CatalogHit
  data class ConstellationHit(val constellation: Constellation) : CatalogHit; data class BodyHit(val body: Body) : CatalogHit }
class Catalog(val stars: List<Star>, val constellations: List<Constellation>, val dsos: List<DeepSkyObject>) {
  fun star(hip: Int): Star?; fun dso(id: String): DeepSkyObject?; fun constellation(abbr: String): Constellation?
  fun starsBrighterThan(mag: Double): List<Star>
  fun search(query: String, limit: Int = 30): List<CatalogHit>   // рус/лат, обозначения "M 31"/"m31"/"NGC 7000", ё=е, регистр не важен, префикс и вхождение
  companion object { fun load(): Catalog /* из ресурсов /catalog, ленивый синглтон `Catalog.default` */ ; val default: Catalog }
}
```
Id созвездия в хитах/журнале: `"CON:Ori"`; планеты — `"BODY:MARS"`.

- [ ] `CatalogTest`: звёзд ≥ 5000 и все `mag <= 6.5`; `constellations.size == 88` (Serpens склеен из Ser1/Ser2); каждый HIP в линиях есть среди звёзд (`catalog.star(hip) != null`); у всех созвездий есть `nameRu`; `dsos.count { it.messier != null } == 110`; id уникальны; `dso("M31")!!.nameRu` содержит «Андромед»; `search("андромеды").first().id == "M31"`; `search("m 42").first().id == "M42"`; `search("Вега").first()` — звезда HIP 91262; `search("ориона")` содержит `CON:Ori` и `M42`; `dso("GC")` существует; загрузка < 500 мс.
- [ ] Генерация, загрузчик, прогон тестов → PASS. Коммит.

### Task 4: Оптика и выдержка

**Files:** Create `core/.../optics/CameraLens.kt`, `ExposureAdvisor.kt`; Test `core/src/test/kotlin/starguide/core/optics/OpticsTest.kt`

**Interfaces:** Consumes `DeepSkyObject` (Task 3). Produces:
```kotlin
data class CameraLens(val id: String, val label: String, val focalMm: Double, val aperture: Double, val sensorWidthMm: Double, val sensorHeightMm: Double, val pixelsW: Int, val pixelsH: Int, val isoMin: Int, val isoMax: Int, val exposureMinS: Double, val exposureMaxS: Double, val supportsRaw: Boolean, val supportsManual: Boolean, val zoomFactor: Double, val physicalId: String? = null) {
  val pixelPitchUm: Double; val hFovDeg: Double; val vFovDeg: Double; val diagFovDeg: Double; val equiv35mm: Double; val arcsecPerPixel: Double
  companion object { val FALLBACK: List<CameraLens> /* 4 объектива S26 Ultra из web/index.html: 1x f6.5 N1.4 p2.4; 0.6x f1.9 N1.9 p1.4; 3x f6.5 N2.4 p1.0; 5x f16.9 N2.9 p1.4 — размеры матрицы выводятся из ЭФР */ }
}
enum class SkyBrightness(val bortle: Int, val nameRu: String) { CITY(8, "город"), SUBURB(6, "пригород"), RURAL(4, "село"), DARK(2, "тёмное небо") }
data class ExposurePlan(val npfStrictS: Double, val npfRelaxedS: Double, val rule500S: Double, val recommendedS: Double, val limitedByCamera: Boolean, val iso: Int, val frames: Int, val totalS: Double, val tipsRu: List<String>)
data class Framing(val fractionOfShortSide: Double, val fits: Boolean, val verdictRu: String)
object ExposureAdvisor {
  fun npf(lens: CameraLens, decDeg: Double): Double     // (16.856·N + 0.0997·f + 13.713·p) / (f · cos δ), cos δ ≥ 0.05
  fun plan(lens: CameraLens, decDeg: Double, sky: SkyBrightness, totalMinutes: Double): ExposurePlan
  fun framing(lens: CameraLens, dso: DeepSkyObject): Framing
  fun bestLens(lenses: List<CameraLens>, dso: DeepSkyObject?): CameraLens   // Млечный Путь/крупные → самый широкий; мелкие яркие → самый длинный, где объект ≥ 10 % короткой стороны, но целиком влезает
}
```
Рекомендуемая выдержка — ближайшая стандартная ступень (30, 25, 20, 15, 13, 10, 8, 6, 5, 4, 3.2, 2.5, 2, 1.6, 1.3, 1, 0.8, 0.6, 0.5 с …) ≤ min(1.5·NPF, exposureMaxS). ISO: CITY 400, SUBURB 800, RURAL 1600, DARK 3200, × (N/1.8)², в пределах isoMin..isoMax, округлить до ступени 50·2^k.

- [ ] `OpticsTest`: линза f=6.5, N=1.4, p=2.4: `npf(δ=0) ≈ 5.73 ±0.05`; при δ=60° вдвое больше; `hFovDeg` для 36×24 мм, f=50 → 39.6 ±0.1; `equiv35mm` FALLBACK 1x ≈ 23 ±1; `plan(..., totalMinutes=10)`: `frames * recommendedS ≥ 600`; если `exposureMaxS = 0.5` → `limitedByCamera == true`, `recommendedS <= 0.5`; `framing(1x, M31)` fits, fraction > 0.03; `bestLens(FALLBACK, dso("GC"))` → id "0.6x"; `bestLens(FALLBACK, dso("M42"))` → "5x" или "3x".
- [ ] Реализация → PASS. Коммит.

### Task 5: Погода, ночь, Луна, оценка, видимость, ранжирование

**Files:** Create `core/.../weather/*.kt`, `core/.../plan/{Night.kt, Moon.kt, Scoring.kt, Target.kt, Visibility.kt, TargetRanker.kt}`; Test `.../weather/OpenMeteoTest.kt` (+ `fixtures/open_meteo_kyiv.json` — реальный ответ, скачать один раз), `.../plan/NightTest.kt`, `ScoringTest.kt`, `VisibilityTest.kt`

**Interfaces:** Consumes Tasks 2–4. Produces:
```kotlin
data class WeatherHour(val time: Instant, val cloudTotal: Int, val cloudLow: Int, val cloudMid: Int, val cloudHigh: Int, val humidity: Int?, val dewPointC: Double?, val temperatureC: Double?, val windKmh: Double?, val gustKmh: Double?, val visibilityM: Double?, val precipProb: Int?)
data class Forecast(val fetchedAt: Instant, val latDeg: Double, val lonDeg: Double, val timezone: String?, val hours: List<WeatherHour>) { fun at(t: Instant): WeatherHour? /* ближайший час ±40 мин */; val horizon: Instant }
object OpenMeteo { fun url(loc: GeoLocation): String /* hourly=…; forecast_days=16; timezone=auto; timeformat=unixtime; lat/lon с 2 знаками */; fun parse(json: String, fetchedAt: Instant): Forecast /* бросает WeatherFormatException */ }
enum class NightKind { NORMAL, NO_ASTRO_DARKNESS, NO_NAUTICAL_DARKNESS, POLAR_DAY, POLAR_NIGHT }
data class NightBounds(val eveningDate: LocalDate, val zone: ZoneId, val sunset: Instant?, val civilDusk: Instant?, val nauticalDusk: Instant?, val astroDusk: Instant?, val astroDawn: Instant?, val nauticalDawn: Instant?, val civilDawn: Instant?, val sunrise: Instant?, val kind: NightKind) {
  val darkStart: Instant?   // astroDusk ?: nauticalDusk ?: (POLAR_NIGHT → полдень+12ч окна)
  val darkEnd: Instant?
  val windowStart: Instant  // начало «ночи» для перебора: sunset ?: местный 18:00
  val windowEnd: Instant    // sunrise ?: местные 06:00 следующего дня
}
object Night { fun bounds(loc: GeoLocation, eveningDate: LocalDate, zone: ZoneId): NightBounds; fun eveningDateOf(now: Instant, zone: ZoneId): LocalDate /* до местного полудня — вчерашний вечер */ }
data class MoonInfo(val illumination: Double, val phaseDeg: Double, val phaseNameRu: String, val rise: Instant?, val set: Instant?)
object Moon { fun info(loc: GeoLocation, from: Instant): MoonInfo /* восход/заход в ближайшие 36 ч */ ; fun phaseNameRu(phaseDeg: Double): String }
data class HourScore(val time: Instant, val score: Int, val darkness: Double, val cloudFactor: Double?, val moonPenalty: Double, val weather: WeatherHour?, val dewRisk: Boolean, val notesRu: List<String>)
data class ScoreWindow(val start: Instant, val end: Instant, val maxScore: Int, val meanScore: Int, val meanCloud: Int?)
object Scoring {
  fun darkness(sunAltDeg: Double): Double; fun cloudFactor(w: WeatherHour): Double; fun moonPenalty(moonAltDeg: Double, illumination: Double): Double
  fun hour(sky: SkyModel, t: Instant, w: WeatherHour?): HourScore      // без погоды cloudFactor = null и оценка — только астрономия
  fun hourly(sky: SkyModel, from: Instant, to: Instant, forecast: Forecast?, stepMin: Long = 60): List<HourScore>
  fun windows(scores: List<HourScore>, threshold: Int = 45): List<ScoreWindow>
}
sealed interface Target { val id: String; val nameRu: String
  data class Dso(val dso: DeepSkyObject) : Target; data class Planet(val body: Body) : Target /* id "BODY:MARS" */ }
data class Visibility(val targetId: String, val windowStart: Instant?, val windowEnd: Instant?, val best: Instant?, val bestAltDeg: Double, val bestAzDeg: Double, val transit: Instant?, val rise: Instant?, val set: Instant?, val moonSeparationDeg: Double?, val curve: List<Pair<Instant, Double>>)
object VisibilityCalc { fun compute(sky: SkyModel, target: Target, night: NightBounds, minAltDeg: Double = 25.0, stepMin: Long = 10): Visibility }
data class RankedTarget(val target: Target, val visibility: Visibility, val score: Int, val reasonRu: String, val lens: CameraLens?, val exposure: ExposurePlan?)
object TargetRanker { fun rank(sky: SkyModel, night: NightBounds, targets: List<Target>, hourly: List<HourScore>, lenses: List<CameraLens>, sky2: SkyBrightness, shotIds: Set<String>, limit: Int = 10, stepMin: Long = 15): List<RankedTarget> }
```
Формулы оценки — дизайн 5.4 дословно. Ранжирование: для каждого шага окна видимости — оценка часа × фактор высоты (0 при < 20°, линейно до 1 при 40°) × (1 − 0.6·близость Луны, где близость = max(0, 1 − sep/60°)·освещённость); целям, которых нет в `shotIds`, ×1.15; трудным (difficulty 3) при Бортле ≥ 6 ×0.5.

- [ ] `OpenMeteoTest`: url содержит `latitude=50.45&longitude=30.52`, `forecast_days=16`, `timeformat=unixtime`; парсинг фикстуры: ≥ 300 часов, `timezone == "Europe/Kyiv"`; повреждённый JSON → `WeatherFormatException`.
- [ ] `NightTest`: Киев 2026-12-14 — kind NORMAL, `astroDusk` совпадает с фикстурой Skyfield ±2 мин; Мурманск 2027-06-21 → `POLAR_DAY`; Мурманск 2026-12-21 → `POLAR_NIGHT` (darkStart/darkEnd не null); Рейкьявик 2027-06-01 → `NO_NAUTICAL_DARKNESS` или `NO_ASTRO_DARKNESS`, без исключений; `eveningDateOf(2026-12-15T02:00 Kyiv) == 2026-12-14`.
- [ ] `ScoringTest`: `darkness(-20.0) == 1.0`, `darkness(-3.0) == 0.0`; ясный час в 23:00 Киев 2026-12-09 (Луна под горизонтом, проверить) с cloud 0 → score ≥ 90; тот же час с low=100 → score ≤ 5; монотонность по облачности (0,20,…,100 → невозрастающая); `windows` склеивает подряд идущие ≥ 45 часы и разрывает на < 45.
- [ ] `VisibilityTest`: M31 из Киева 2026-12-14: окно не null, best между 18:00 и 21:00 местного, bestAlt > 70°; M8 из Киева в декабре → окно null; Сидней, 47 Tuc (NGC104) в декабре → окно есть; планета `BODY:JUPITER` — curve не пустая. `TargetRanker.rank(...)` при ясной ночи возвращает не пустой список, без дубликатов, `score` по убыванию.
- [ ] Реализация → PASS. Коммит.

### Task 6: События, календарь съёмки, экспорт .ics

**Files:** Create `core/.../plan/{Events.kt, MeteorShowers.kt, ShootingCalendar.kt, Ics.kt}`; Test `EventsTest.kt`, `CalendarTest.kt`, `IcsTest.kt`

**Interfaces:** Consumes Task 5. Produces:
```kotlin
enum class EventKind { NEW_MOON, FIRST_QUARTER, FULL_MOON, LAST_QUARTER, METEOR_SHOWER, OPPOSITION, ELONGATION, LUNAR_ECLIPSE, SOLAR_ECLIPSE, CONJUNCTION, MILKY_WAY_SEASON, SEASON }
data class SkyEvent(val kind: EventKind, val time: Instant, val titleRu: String, val detailRu: String, val importance: Int /* 1..3 */)
data class MeteorShower(val id: String, val nameRu: String, val peakSolarLonDeg: Double, val zhr: Int, val radiantRaDeg: Double, val radiantDecDeg: Double, val activeFromSolarLon: Double, val activeToSolarLon: Double)
object MeteorShowers { val ALL: List<MeteorShower> /* 10 потоков, долготы из дизайна 5.5 */ ; fun peakTime(s: MeteorShower, year: Int): Instant }
object EventFinder { fun find(loc: GeoLocation, from: Instant, to: Instant): List<SkyEvent> /* по времени */ }
data class CalendarNight(val night: NightBounds, val moon: MoonInfo, val moonlessDarkHours: Double, val hourly: List<HourScore>, val bestWindow: ScoreWindow?, val score: Int, val hasForecast: Boolean, val topTargets: List<RankedTarget>, val events: List<SkyEvent>)
object ShootingCalendar { fun build(loc: GeoLocation, zone: ZoneId, start: LocalDate, days: Int, forecast: Forecast?, targets: List<Target>, lenses: List<CameraLens>, sky: SkyBrightness, shotIds: Set<String>, topN: Int = 3): List<CalendarNight> }
object Ics { fun export(nights: List<CalendarNight>, zone: ZoneId, minScore: Int = 60, now: Instant): String }
```
Оценка ночи без прогноза = 100 × min(1, тёмные безлунные часы / 6); с прогнозом — maxScore лучшего окна × min(1, длительность окна / 3 ч)^0.5. `Ics`: VCALENDAR/VEVENT, `UID` = `<дата>@starguide`, `DTSTART`/`DTEND` в UTC (`…Z`), экранирование `\,` `\;` `\n`, строки ≤ 75 октетов со сгибом, CRLF.

- [ ] `EventsTest`: между 2026-12-01 и 2027-01-31 — есть NEW_MOON 2026-12-09 (±1 сут. от фикстуры), FULL_MOON 2026-12-24 (±1 сут.); `peakTime(Geminids, 2026)` = 14 дек 2026 ±1 сут.; `peakTime(Perseids, 2027)` = 12–13 авг 2027; противостояние Юпитера найдено в 2027 (дата ±2 сут. от Astronomy Engine `searchRelativeLongitude`); события отсортированы.
- [ ] `CalendarTest`: Киев, 42 ночи с 2026-12-03 без прогноза — 42 элемента, даты подряд; ночи около новолуния имеют `moonlessDarkHours` больше, чем около полнолуния; переход на летнее время: зона Europe/Kyiv, ночи 2027-03-27…2027-03-29 — у каждой `hourly` без повторяющихся `time`; с фикстурой прогноза `hasForecast` true только в пределах горизонта; производительность: 42 ночи, 160 целей < 4 с на JVM.
- [ ] `IcsTest`: начинается `BEGIN:VCALENDAR\r\n`, число `BEGIN:VEVENT` = числу ночей с score ≥ minScore; текст с запятой экранирован; ни одна строка не длиннее 75 октетов.
- [ ] Реализация → PASS. Коммит.

### Task 7: Наведение (AR-математика)

**Files:** Create `core/.../guide/*.kt`; Test `core/src/test/kotlin/starguide/core/guide/GuideTest.kt`, `ProjectionTest.kt`, `CalibrationTest.kt`

**Interfaces:** Consumes Task 2 (`Vec3`, `Mat3`, `Spherical`), Task 4 (`CameraLens`). Produces:
```kotlin
data class CameraAxes(val forward: Vec3, val up: Vec3, val right: Vec3) { val altAz: AltAz; val rollDeg: Double /* asin(right.z) */ }
object Orientation {
  // r — матрица Android getRotationMatrixFromVector (device→мир магнитный ENU), row-major 9; displayRotationDeg ∈ {0,90,180,270}
  fun axes(r: FloatArray, displayRotationDeg: Int, declinationDeg: Double, correction: Mat3 = Mat3.IDENTITY): CameraAxes
  fun rotationLookingAt(altDeg: Double, azDeg: Double, rollDeg: Double = 0.0): FloatArray  // обратная задача, для тестов и режима «Карта»
}
data class ScreenCamera(val widthPx: Float, val heightPx: Float, val focalPx: Float)
data class ScreenPoint(val x: Float, val y: Float)
object Projection {
  fun project(axes: CameraAxes, cam: ScreenCamera, dir: Vec3): ScreenPoint?        // null если за камерой (z < 0.05)
  fun unproject(axes: CameraAxes, cam: ScreenCamera, p: ScreenPoint): Vec3
  fun focalPxForView(lens: CameraLens, viewW: Float, viewH: Float, zoom: Double = 1.0, fovScale: Double = 1.0): Float // портрет: длинная сторона матрицы — вертикаль экрана; FILL_CENTER
}
enum class GuidanceState { ON_TARGET, IN_VIEW, OFF_VIEW, BEHIND, BELOW_HORIZON }
data class Guidance(val state: GuidanceState, val separationDeg: Double, val deltaAzDeg: Double, val deltaAltDeg: Double, val rollDeg: Double, val arrowAngleRad: Double, val textRu: String, val levelRu: String?)
object Guide { fun compute(axes: CameraAxes, target: Vec3, cam: ScreenCamera, onTargetDeg: Double): Guidance }
object Calibration {
  fun yawOnly(observed: Vec3, predicted: Vec3): Mat3            // поворот вокруг вертикали
  fun triad(obs1: Vec3, pred1: Vec3, obs2: Vec3, pred2: Vec3): Mat3   // поворот, переводящий predicted → observed
}
class OrientationSmoother(private val alpha: Double = 0.2) { fun update(r: FloatArray): FloatArray; fun reset() }
```
Текст: «Поверните вправо на 19°, поднимите на 12°», «Опустите на 7°», «В цели — зафиксируйте штатив», «Цель за спиной — развернитесь», «Цель под горизонтом», при |высота камеры| > 80° — «Ведите по стрелке, ещё 14°». Уровень: при |крен| > 1.5° и |высота| < 75° — «Выровняйте: поверните по часовой на 4°».

- [ ] `GuideTest`: для az ∈ {0, 90, 180, 270, 333}, alt ∈ {10, 45}: `Orientation.axes(rotationLookingAt(alt, az), 0, 0.0)` → `altAz` ≈ (alt, az) ±0.01°, крен ≈ 0; `Guide.compute` с целью в том же направлении → `ON_TARGET`; цель на +20° по азимуту → `deltaAzDeg ≈ 20`, текст начинается «Поверните вправо на 20°»; цель на −15° по высоте → «Опустите на 15°»; цель на 180° сзади → `BEHIND`; цель с alt −5 → `BELOW_HORIZON`; крен 10° → `levelRu` не null; склонение +7° сдвигает истинный азимут камеры на +7°; `displayRotationDeg = 90` меняет местами up/right корректно (стрелка к цели справа по экрану указывает вправо: `cos(arrowAngleRad) > 0.9`).
- [ ] `ProjectionTest`: `unproject(project(v))` ≈ v; точка в центре экрана ↔ `forward`; объект на краю поля `hFov/2` проецируется на край экрана ±2 пикс. для FILL_CENTER при соотношениях вида 9:20 и 4:3.
- [ ] `CalibrationTest`: истинный поворот 7° вокруг вертикали + 2° по высоте: `triad` восстанавливает его (ошибка < 0.05°); `yawOnly` убирает 7° по азимуту.
- [ ] Реализация → PASS. Коммит.

### Task 8: Изображения, детектор звёзд, решатель, аннотация

**Files:** Create `core/.../image/*.kt`, `core/.../solve/*.kt`, `core/src/test/kotlin/starguide/core/testing/SyntheticSky.kt`; Test `.../image/ImageTest.kt`, `.../solve/StarDetectorTest.kt`, `PlateSolverTest.kt`, `AnnotatorTest.kt`

**Interfaces:** Consumes Task 2, 3. Produces:
```kotlin
class FloatImage(val width: Int, val height: Int, val channels: Int, val data: FloatArray /* планарно: c·w·h + y·w + x */) {
  operator fun get(x: Int, y: Int, c: Int = 0): Float; operator fun set(x: Int, y: Int, c: Int, v: Float)
  fun luminance(): FloatImage; fun downscaled(maxSide: Int): Pair<FloatImage, Double /* множитель */>; fun crop(x0: Int, y0: Int, w: Int, h: Int): FloatImage
  companion object { fun fromArgb(pixels: IntArray, w: Int, h: Int): FloatImage; }
  fun toArgb(): IntArray /* 0..1 → 8 бит */ }
object Tiff16 { fun write(img: FloatImage, out: OutputStream); fun read(input: InputStream): FloatImage }
object Stretch { fun auto(img: FloatImage, targetBackground: Double = 0.2): FloatImage /* по каналам: медиана/MAD, MTF, связанное RGB */ }
enum class CfaPattern { RGGB, GRBG, GBRG, BGGR }
object Bayer { fun superpixel(raw: ShortArray, w: Int, h: Int, rowStride: Int, cfa: CfaPattern, blackLevel: FloatArray, whiteLevel: Float, wbGains: FloatArray): FloatImage }
data class DetectedStar(val x: Double, val y: Double, val flux: Double, val peak: Double, val fwhm: Double, val area: Int)
object StarDetector { fun detect(lum: FloatImage, maxStars: Int = 60, sigma: Double = 5.0): List<DetectedStar> /* по убыванию потока */ ; fun hfr(lum: FloatImage, s: DetectedStar, radius: Int = 12): Double }
data class SolveHints(val fovLongSideDeg: Double?, val fovTolerance: Double = 0.2, val centerRaDeg: Double? = null, val centerDecDeg: Double? = null, val centerRadiusDeg: Double? = null, val candidateFovsDeg: List<Double> = emptyList(), val timeoutMs: Long = 10_000)
class Wcs(val width: Int, val height: Int, val crpixX: Double, val crpixY: Double, val crvalRaDeg: Double, val crvalDecDeg: Double, val cd: DoubleArray /* 4: град/пикс */, val distA: DoubleArray /* коэф. полинома, может быть пуст */, val distB: DoubleArray) {
  fun pixelToSky(x: Double, y: Double): Pair<Double, Double>; fun skyToPixel(raDeg: Double, decDeg: Double): Pair<Double, Double>? /* null — за полусферой */
  val centerRaDeg: Double; val centerDecDeg: Double; val fovLongDeg: Double; val scaleArcsecPerPx: Double; val rotationDeg: Double; val mirrored: Boolean }
data class StarMatch(val detected: DetectedStar, val star: Star, val residualPx: Double)
data class SolveResult(val wcs: Wcs, val matches: List<StarMatch>, val rmsPx: Double, val elapsedMs: Long)
sealed interface SolveOutcome { data class Solved(val result: SolveResult) : SolveOutcome; data class Failed(val reasonRu: String, val detectedStars: Int) : SolveOutcome }
class PlateSolver(private val catalog: Catalog) { fun solve(lum: FloatImage, hints: SolveHints, cancel: () -> Boolean = { false }): SolveOutcome }
data class AnnoLine(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val kind: Kind) { enum class Kind { CONSTELLATION, GRID } }
data class AnnoLabel(val x: Float, val y: Float, val text: String, val kind: Kind) { enum class Kind { STAR, DSO, CONSTELLATION, PLANET } }
data class AnnoEllipse(val x: Float, val y: Float, val rx: Float, val ry: Float, val angleDeg: Float, val label: String)
data class Annotation(val lines: List<AnnoLine>, val labels: List<AnnoLabel>, val ellipses: List<AnnoEllipse>, val objectIds: List<String> /* DSO id, "CON:xxx", "BODY:xxx" */)
object Annotator { fun annotate(wcs: Wcs, catalog: Catalog, planets: Map<Body, Pair<Double, Double>> = emptyMap(), starLabelMag: Double = 2.5): Annotation }
```
Алгоритм решателя — дизайн 5.1. `SyntheticSky.render(catalog, centerRa, centerDec, rotationDeg, fovLongDeg, w, h, distortionK1, noise, gradient, hotPixels, falseStars, dropFraction, trail, seed): Pair<FloatImage, Wcs>` (звёзды как гауссианы σ = 1.2 пикс., яркость ∝ 10^(−0.4·mag), до 6m).

- [ ] `ImageTest`: TIFF туда-обратно (ошибка ≤ 1/65535); `Stretch.auto` даёт медиану фона 0.2 ±0.05; `Bayer.superpixel` на 4×4 RGGB с известными значениями даёт 2×2 RGB с учётом чёрного уровня и WB.
- [ ] `StarDetectorTest`: синтетика 1200×900 с 40 звёздами → найдено ≥ 36, ошибка центроида < 0.3 пикс.; 50 горячих одиночных пикселей не попадают в список; след спутника не даёт > 2 «звёзд»; чёрный кадр → пустой список; кадр, заполненный 1.0 (засветка) → пустой список, без исключений.
- [ ] `PlateSolverTest`: (а) центр (83.8, −5.4) Орион, поле 70°, поворот 23°, k1 = −0.03, шум, градиент, 30 % ложных/пропущенных, горячие пиксели, след → `Solved`, ошибка центра < 0.1°, масштаба < 1 %, `rmsPx < 1.5`; (б) то же с подсказкой `fovLongSideDeg = null` и `candidateFovsDeg = [120, 70, 25, 14]` → `Solved`; (в) поле 14° (5x) у Плеяд → `Solved`; (г) зеркальный кадр → `Solved` и `mirrored == true`; (д) шум без звёзд → `Failed` за < 3 с; (е) 10 случайных направлений по небу (seed фиксирован) → ≥ 9 решены; время каждого < 3 с.
- [ ] `AnnotatorTest`: для решённого кадра Ориона `objectIds` содержит `CON:Ori` и `M42`; линии созвездий имеют концы внутри кадра или обрезаны по границе; подпись «Бетельгейзе» близко (< 3 пикс.) к проекции звезды.
- [ ] Реализация → PASS. Коммит.

### Task 9: Совмещение и сложение кадров

**Files:** Create `core/.../stack/*.kt`; Test `.../stack/AlignerTest.kt`, `StackerTest.kt`

**Interfaces:** Consumes Task 8 (`FloatImage`, `DetectedStar`, `StarDetector`). Produces:
```kotlin
data class Transform2D(val a: Double, val b: Double, val c: Double, val d: Double, val tx: Double, val ty: Double) { fun apply(x: Double, y: Double): Pair<Double, Double>; fun inverse(): Transform2D; companion object { val IDENTITY: Transform2D; fun similarity(scale: Double, angleDeg: Double, tx: Double, ty: Double): Transform2D } }
data class AlignResult(val transform: Transform2D /* кадр → опорный */, val matches: Int, val rmsPx: Double)
object FrameAligner { fun align(ref: List<DetectedStar>, frame: List<DetectedStar>, allowAffine: Boolean = false): AlignResult? }
interface FrameStore { val count: Int; val width: Int; val height: Int; val channels: Int; fun readRegion(index: Int, x0: Int, y0: Int, w: Int, h: Int): FloatImage; fun luminancePreview(index: Int, maxSide: Int): Pair<FloatImage, Double> }
class FileFrameStore(dir: File) : FrameStore { fun add(img: FloatImage); fun clear() }   // 16-бит планарные файлы + заголовок; readRegion читает только нужные строки (RandomAccessFile)
class MemoryFrameStore(frames: List<FloatImage>) : FrameStore
enum class StackMethod { AUTO, MEAN, KAPPA_SIGMA, MEDIAN }
data class StackOptions(val method: StackMethod = StackMethod.AUTO, val kappa: Double = 2.5, val iterations: Int = 2, val tileRows: Int = 256, val maxRmsPx: Double = 2.0, val minMatches: Int = 6)
data class StackReport(val image: FloatImage, val used: List<Int>, val rejected: List<Pair<Int, String>>, val transforms: Map<Int, Transform2D>, val referenceIndex: Int)
class Stacker { fun stack(frames: FrameStore, darks: FrameStore? = null, options: StackOptions = StackOptions(), progress: (Float) -> Unit = {}, cancel: () -> Boolean = { false }): StackReport }
```
AUTO: ≤ 5 кадров — MEDIAN, иначе KAPPA_SIGMA. Опорный кадр — с наибольшим числом звёзд.

- [ ] `AlignerTest`: звёзды кадра = опорные, повёрнутые на 0.8° вокруг (400, 300) и сдвинутые на (12.3, −7.9) пикс., 20 % ложных → восстановленное преобразование: остаток < 0.05 пикс.; кадр без общих звёзд → null.
- [ ] `StackerTest`: 12 синтетических кадров 800×600 (одно поле, сдвиги ≤ 15 пикс., поворот ≤ 0.5°, гауссов шум σ = 0.05, в кадре 3 — след спутника, кадр 7 — пустой/чёрный) → кадр 7 в `rejected`, `used.size == 11`, шум фона результата ≤ 0.05/√11 × 1.3, след отсутствует в результате (макс. по линии следа < фон + 5σ); тёмный кадр со «стабильными горячими пикселями» вычитается (горячие пиксели исчезают); память: `FileFrameStore` с 30 кадрами 2000×1500×3 и `-Xmx` теста 512 МБ не падает (`OutOfMemoryError` не возникает); `cancel = { true }` прерывает быстро и бросает `CancellationException`; кадры разного размера → понятная ошибка `IllegalArgumentException("кадры разного размера")`.
- [ ] Реализация → PASS. Коммит.

### Task 10: Журнал (модель, JSON, статистика)

**Files:** Create `core/.../journal/*.kt`; Test `.../journal/JournalTest.kt`

**Interfaces:** Produces:
```kotlin
@Serializable data class JournalEntry(val id: String, val createdAt: Long /* epoch ms */, val observedAt: Long, val title: String, val targetIds: List<String>, val lensLabel: String? = null, val focalMm: Double? = null, val exposureS: Double? = null, val iso: Int? = null, val frames: Int? = null, val totalIntegrationS: Double? = null, val latRounded: Double? = null, val lonRounded: Double? = null, val bortle: Int? = null, val photoUris: List<String> = emptyList(), val annotatedUri: String? = null, val solvedRaDeg: Double? = null, val solvedDecDeg: Double? = null, val solvedFovDeg: Double? = null, val notes: String = "", val rating: Int = 0, val weatherNote: String? = null, val source: String = "manual" /* manual|capture|stack|solve */)
@Serializable data class JournalFile(val version: Int = 1, val entries: List<JournalEntry> = emptyList())
class JournalFormatException(message: String) : Exception(message)
object JournalCodec { fun encode(f: JournalFile): String; fun decode(json: String): JournalFile /* > 20 МБ, неизвестная версия, битый JSON → JournalFormatException; неизвестные поля игнорируются */ ; fun merge(base: JournalFile, incoming: JournalFile): JournalFile /* по id, побеждает больший createdAt; порядок — по observedAt убыв. */ }
object JournalStats { fun shotIds(entries: List<JournalEntry>): Set<String>; fun messierDone(entries: List<JournalEntry>, catalog: Catalog): Int; fun constellationsDone(entries: List<JournalEntry>): Int }
```
- [ ] `JournalTest`: encode→decode идентичен; `decode("{")` → `JournalFormatException`; `decode` с `"version": 99` → исключение; лишнее поле игнорируется; merge двух файлов с пересечением по id — без дублей; `messierDone` при targetIds ["M31","M31","M42","NGC7000"] = 2; `constellationsDone` при ["CON:Ori","CON:Cyg","CON:Ori"] = 2.
- [ ] Реализация → PASS. Коммит.

### Task 11: Оболочка приложения: тема, навигация, контейнер, настройки, место

**Files:** Create `app/.../{StarGuideApp.kt, MainActivity.kt, AppContainer.kt}`, `ui/theme/*`, `ui/AppNav.kt`, `ui/TopBar.kt`, `ui/components/{Cards.kt, ScoreColors.kt, Permission.kt, Empty.kt}`, `data/{SettingsRepository.kt, LocationRepository.kt, Clock.kt}`, `settings/{SettingsScreen.kt, LocationDialog.kt, AboutScreen.kt}`, `res/values/strings.xml`; Test `app/src/test/.../SettingsRepositoryTest.kt`, `app/src/androidTest/.../{FakeAppContainer.kt, NavigationTest.kt}`

**Interfaces:** Produces:
```kotlin
interface Clock { fun now(): Instant }
data class Place(val location: GeoLocation, val name: String, val source: PlaceSource, val zoneId: String?)
enum class PlaceSource { GPS, MANUAL, DEFAULT }
data class Settings(val place: Place?, val redMode: Boolean, val sky: SkyBrightness, val notifyEnabled: Boolean, val notifyMinScore: Int, val voiceGuide: Boolean, val haptics: Boolean, val compassCorrection: List<Double> /* 9 эл. Mat3 */, val fovScale: Double, val captureLensId: String?)
interface SettingsRepository { val settings: StateFlow<Settings>; suspend fun update(transform: (Settings) -> Settings) }
interface LocationRepository { suspend fun locate(timeoutMs: Long = 15_000): Result<Place> /* без разрешения → Result.failure(SecurityException) */ }
interface AppContainer { val clock: Clock; val settings: SettingsRepository; val location: LocationRepository; val weather: WeatherRepository; val cameraInfo: CameraInfoRepository; val orientation: OrientationSource; val journal: JournalRepository; val catalog: Catalog }
// маршруты (kotlinx.serialization): Plan, NightDetail(date: String), Atlas, ObjectDetail(id: String), Sky(targetId: String?), Capture(targetId: String?), Stack(sessionDir: String?), Solve(uri: String?), Journal, Entry(id: String), Settings, MyCamera, About
```
`WeatherRepository`, `CameraInfoRepository`, `OrientationSource`, `JournalRepository` в этой задаче — интерфейсы (сигнатуры — в Tasks 12, 14, 15, 19) с заглушками-реализациями, чтобы приложение собиралось.

- [ ] Тема: `StarGuideTheme(red: Boolean)` — `darkColorScheme` из Global Constraints; красный режим перекрашивает всё; `LocalNightColors` (good/mid/bad/accent).
- [ ] Нижняя панель 5 вкладок: План, Атлас, Небо, Съёмка, Журнал; верхняя: место (нажатие → `LocationDialog`: «Определить по GPS», ввод широты/долготы с валидацией −90..90/−180..180, запятая как разделитель допустима), кнопка красного режима, настройки.
- [ ] `SettingsRepositoryTest` (DataStore в temp-файле): значения по умолчанию (`sky = SUBURB`, `notifyMinScore = 60`, `haptics = true`, `fovScale = 1.0`), обновление сохраняется после пересоздания.
- [ ] `NavigationTest` (эмулятор, `FakeAppContainer`): все 5 вкладок открываются, заголовки видны; переключение красного режима меняет цвет текста заголовка; ввод «91» в широту показывает ошибку и не сохраняет.
- [ ] Прогон `./gradlew :app:testDebugUnitTest :app:connectedDebugAndroidTest` → PASS. Коммит.

### Task 12: Погода, экран «План», карточка ночи, календарь, уведомления

**Files:** Create `app/.../data/WeatherRepository.kt` (реализация), `plan/*`; Test `app/src/test/.../PlanViewModelTest.kt`, `app/src/androidTest/.../PlanScreenTest.kt`

**Interfaces:** Consumes Tasks 5, 6, 11. Produces:
```kotlin
sealed interface WeatherState { data object Idle : WeatherState; data object Loading : WeatherState; data class Ready(val forecast: Forecast, val stale: Boolean) : WeatherState; data class Error(val messageRu: String, val cached: Forecast?) : WeatherState }
interface WeatherRepository { val state: StateFlow<WeatherState>; suspend fun refresh(loc: GeoLocation, force: Boolean = false) }  // кэш-файл forecast.json; > 3 ч или другое место → запрос; таймауты 10 с
class PlanViewModel(container: AppContainer) : ViewModel() { val ui: StateFlow<PlanUi> }
data class PlanUi(val tonight: CalendarNight?, val windows: List<ScoreWindow>, val calendar: List<CalendarNight>, val weather: WeatherState, val needPlace: Boolean, val zone: ZoneId)
```
- [ ] Экран: заголовок «Ночь на 14 декабря», темнота с–по крупно, Луна, полоса часов (цвет по оценке, облака %, роса), «Лучшие окна», «Цели этой ночи» (5, с временем и кнопками «Навести»/«Снять»), календарь 6 недель (сетка Пн–Вс, цвет оценки, точки событий, «без прогноза» штриховкой), список событий месяца. `NightCard`: часы, Луна, погода, цели, события, «В календарь» (`Intent.ACTION_INSERT` `CalendarContract.Events.CONTENT_URI` с `beginTime`/`endTime`/`title`/`description`), «Поделиться .ics» (FileProvider, `text/calendar`).
- [ ] `ClearNightWorker` (периодический 6 ч, ограничение: сеть): загрузить прогноз; если в ближайшие 30 ч окно со `score ≥ notifyMinScore` и длиной ≥ 1.5 ч и о нём ещё не уведомляли — уведомление «Ясно и темно 22:10–03:40 · облака 5 % · снимайте M31, Плеяды». Канал «Ясные ночи». Без разрешения на уведомления — ничего не делать.
- [ ] `PlanViewModelTest` (фейки): без места → `needPlace = true`; с местом и ошибкой сети → `calendar` всё равно 42 ночи, `weather is Error`; с прогнозом → `tonight.hasForecast`.
- [ ] `PlanScreenTest`: видны «Темно», «Луна», календарь из 42 клеток; нажатие на клетку открывает карточку ночи; при Error виден текст «Прогноз недоступен».
- [ ] PASS. Коммит.

### Task 13: Атлас и карточка объекта

**Files:** Create `app/.../atlas/*`; Test `app/src/test/.../AtlasViewModelTest.kt`, `app/src/androidTest/.../AtlasScreenTest.kt`

**Interfaces:** Consumes Tasks 3–6, 10, 11. Produces `AtlasViewModel`, `ObjectScreen(id: String)`; `AltitudeChart(curve: List<Pair<Instant, Double>>, night: NightBounds, moonCurve: List<Pair<Instant, Double>>, zone: ZoneId)` (Canvas: тёмные часы фоном, линия высоты цели, пунктир Луны, отметка «сейчас» и «лучшее»).
- [ ] Список: вкладки-чипы Мессье / NGC и др. / Созвездия / Планеты / Звёзды; поиск (Catalog.search); фильтры «видно сегодня», «не снято», «влезает в кадр» (выбранный объектив); строка: название, тип, звёздная величина, высота сейчас, лучшее время, отметка «снято».
- [ ] Карточка: описание, созвездие, размер, видимость (восход/кульминация/заход), график высоты, расстояние до Луны, рекомендуемый объектив и настройки (`ExposureAdvisor.plan`), «Лучшие ночи в ближайшие 30 дней» (из календаря — ночи, где цель в топе или высота ≥ 40° в безлунной тьме), записи журнала, кнопки «Навести», «Снять», «Отметить снятым».
- [ ] `AtlasViewModelTest`: запрос «андромед» → первый M31; фильтр «не снято» исключает id из журнала.
- [ ] `AtlasScreenTest`: поиск «M42» → открыть карточку → виден «Туманность Ориона» и график.
- [ ] PASS. Коммит.

### Task 14: Характеристики камер (Camera2) и экран «Моя камера»

**Files:** Create `app/.../data/CameraInfoRepository.kt` (реализация), `camera/MyCameraScreen.kt`; Test `app/src/test/.../LensMappingTest.kt`, `app/src/androidTest/.../MyCameraScreenTest.kt`

**Interfaces:** Produces:
```kotlin
interface CameraInfoRepository { suspend fun lenses(): List<CameraLens> /* задние камеры; при ошибке/пусто → CameraLens.FALLBACK */ ; val source: StateFlow<String> /* "Camera2" | "пресеты" */ }
internal fun lensFromCharacteristics(id: String, physicalId: String?, focalMm: Float, aperture: Float, sensorW: Float, sensorH: Float, outW: Int, outH: Int, iso: IntRange?, expNs: LongRange?, caps: IntArray, mainFocalEquiv: Double): CameraLens  // чистая функция для теста
```
Перебор: `cameraIdList` + `physicalCameraIds` у LOGICAL_MULTI_CAMERA; только `LENS_FACING_BACK`; несколько фокусных у одной камеры → отдельные `CameraLens`; эффективное разрешение — наибольший JPEG `StreamConfigurationMap` (а не `PIXEL_ARRAY_SIZE` у бин-сенсоров); дубли по (фокус, матрица) схлопнуть; `zoomFactor` = ЭФР / ЭФР основной (основная — с ЭФР, ближайшим к 24 мм); подпись «1x · 23 мм f/1.4».
- [ ] `LensMappingTest`: матрица 9.8×7.4 мм, f 6.3, выход 4000×3000, N 1.7 → `pixelPitchUm ≈ 2.45`, `equiv35mm ≈ 22.3`; caps с RAW → `supportsRaw`.
- [ ] Экран: таблица всех объективов (фокус, ЭФР, f/, матрица, пиксель, поля зрения, ISO, выдержки, RAW/ручной), источник данных; калькулятор: объектив, склонение (или цель из атласа), засветка, накопление → `ExposurePlan` крупно.
- [ ] `MyCameraScreenTest` (фейковый репозиторий с 2 объективами) — оба видны, смена склонения меняет «NPF».
- [ ] PASS. Коммит.

### Task 15: Ориентация и экран «Небо» (AR)

**Files:** Create `app/.../data/OrientationSource.kt` (реализация), `sky/*`; Test `app/src/test/.../SkyViewModelTest.kt`, `app/src/androidTest/.../SkyScreenTest.kt`

**Interfaces:** Consumes Tasks 2, 3, 7, 11, 14. Produces:
```kotlin
data class OrientationSample(val rotation: FloatArray /* device→магн. ENU */, val accuracy: Int /* SensorManager.SENSOR_STATUS_* */, val timestampNs: Long)
interface OrientationSource { val available: Boolean; val hasCompass: Boolean; fun samples(): Flow<OrientationSample> /* холодный; подписка регистрирует датчик, отписка — снимает */ }
class SkyViewModel(container: AppContainer, targetId: String?) : ViewModel() { val ui: StateFlow<SkyUi>; fun setTimeOffsetMinutes(m: Int); fun jumpToBestTime(); fun calibrateWith(objectId: String); fun resetCalibration(); fun setMode(mode: SkyMode); fun drag(dxPx: Float, dyPx: Float) }
enum class SkyMode { CAMERA, MAP }
data class SkyUi(val axes: CameraAxes?, val guidance: Guidance?, val time: Instant, val isLive: Boolean, val mode: SkyMode, val compassWarning: Boolean, val target: Target?, val captureFrameFovDeg: Pair<Double, Double>?, val declinationDeg: Double)
```
Датчик: `TYPE_ROTATION_VECTOR` (`SENSOR_DELAY_GAME`), запасной `TYPE_GAME_ROTATION_VECTOR` (тогда `hasCompass=false` и обязательна калибровка), склонение — `GeomagneticField(lat, lon, alt, now).declination`. Превью — CameraX `PreviewView` (FILL_CENTER) в `AndroidView`, основной объектив; наложение — `Canvas`; отрисовка на кадр: ≤ 16 мс (звёзды до 5m, проекция кэшированных ENU, пересчёт ENU раз в 2 с или при смене времени).
- [ ] Наложение: горизонт (зелёный), круги 30°/60°, стороны света, звёзды (радиус по блеску, цвет по B−V, подписи ярче 2.5m), линии и названия созвездий, планеты и Луна, DSO-эллипсы по размеру, рамка кадра объектива съёмки вокруг прицела, прицел, стрелка, текст подсказки, уровень. Красный режим: тонирование превью (`ColorFilter` красный) и всего наложения.
- [ ] Управление: выбор цели (из атласа), ползунок времени −2…+12 ч с подписью «Положение на 23:40» и кнопкой «Сейчас»/«Лучшее время», «Калибровать» (список ярких объектов над горизонтом; 1-я звезда — азимут, 2-я — полная коррекция), «Поле» (fovScale 0.8–1.25), режим «Карта» (без камеры; перетаскивание меняет направление, если нет датчика), вибрация при входе в ON_TARGET (гистерезис 0.5°), голос (`TextToSpeech`, ru-RU, не чаще раза в 3 с, по желанию).
- [ ] Без разрешения камеры — режим «Карта» с объяснением и кнопкой «Разрешить»; без датчиков — «Карта» с перетаскиванием и надписью «Датчик ориентации не найден»; низкая точность магнитометра — подсказка «Откалибруйте компас: восьмёрка».
- [ ] `SkyViewModelTest`: фейковый источник с матрицей `rotationLookingAt` на M42 в момент, когда M42 высоко → `guidance.state == ON_TARGET`; сдвиг на 20° → текст «вправо на 20°»; `setTimeOffsetMinutes(120)` → `isLive == false`; калибровка по Сириусу при искусственном сдвиге 9° снимает ошибку (< 0.5°).
- [ ] `SkyScreenTest`: с фейковой ориентацией и без камеры (MAP) — виден текст «В цели»; без датчика — «Датчик ориентации не найден».
- [ ] PASS. Коммит.

### Task 16: Ручная съёмка (Camera2): серия, RAW/JPEG, фокус, тёмные кадры

**Files:** Create `app/.../camera/{CaptureScreen.kt, CaptureViewModel.kt, ManualCamera.kt, FocusAssist.kt, MediaSaver.kt}`; Test `app/src/test/.../CaptureViewModelTest.kt`, `app/src/androidTest/.../CaptureScreenTest.kt`

**Interfaces:** Consumes Tasks 4, 8, 9, 10, 14. Produces:
```kotlin
data class CaptureSettings(val lensId: String, val exposureS: Double, val iso: Int, val frames: Int, val intervalS: Double = 0.0, val delayS: Int = 3, val raw: Boolean, val jpeg: Boolean, val darkFrames: Int = 0, val focusInfinity: Boolean = true, val focusDistanceDiopters: Float? = null)
data class CaptureSession(val id: String, val dir: File /* кэш: frames/, darks/ — подготовленные FloatImage в FileFrameStore */, val savedUris: List<String>, val settings: CaptureSettings, val startedAt: Instant, val orientation: FloatArray?, val targetId: String?)
interface ManualCamera { val state: StateFlow<CamState>; suspend fun open(lens: CameraLens, preview: Surface?); suspend fun captureSeries(s: CaptureSettings, onFrame: (Int) -> Unit, cancel: () -> Boolean): CaptureSession; fun close() }
object MediaSaver { fun saveDng(...): Uri; fun saveJpeg(...): Uri; fun saveTiff(...): Uri /* MediaStore Pictures/StarGuide/<сессия>/ */ }
```
Реализация Camera2: AE/AF/AWB off (`CONTROL_MODE_OFF`), `SENSOR_EXPOSURE_TIME`, `SENSOR_SENSITIVITY` в пределах диапазонов, `LENS_FOCUS_DISTANCE = 0` (бесконечность) или выбранное значение, `NOISE_REDUCTION_MODE_OFF` если доступен, `HOT_PIXEL_MODE_FAST`, баланс белого — фиксированный (дневной: `COLOR_CORRECTION_MODE_TRANSFORM_MATRIX` из характеристик, либо AWB lock после первого кадра); физическая камера через `OutputConfiguration.setPhysicalCameraId`, при отказе — логическая с `CONTROL_ZOOM_RATIO`. RAW: `ImageReader RAW_SENSOR` → `DngCreator` (сохранить) + `Bayer.superpixel` (кадр для сложения). JPEG: сохранить + декодировать в `FloatImage` (уменьшить до ≤ 24 Мп). Экран во время серии: `FLAG_KEEP_SCREEN_ON`, яркость окна 0.05, только счётчик и таймер.
- [ ] Помощник фокуса: CameraX/Camera2 превью-кадры YUV → `StarDetector.hfr` ярчайшей звезды в центральном фрагменте, график HFR, увеличенный фрагмент 4×; ползунок фокусного расстояния (диоптрии) с меткой «∞».
- [ ] Предупреждения: максимальная выдержка камеры меньше NPF → «Камера ограничивает выдержку N с — снимем больше кадров»; мало места (< 2 ГБ) → предупреждение; нет MANUAL_SENSOR → «Ручной режим недоступен: используйте штатное приложение (Pro/Expert RAW) и затем “Сложить из галереи”».
- [ ] `CaptureViewModelTest` (фейковая `ManualCamera`): старт серии 5 кадров → прогресс 1..5, по окончании создаётся запись журнала `source = "capture"`; отмена → сессия помечена «прервана», без записи.
- [ ] `CaptureScreenTest` (фейк): элементы управления выдержкой/ISO/кадрами видны, «Старт» запускает счётчик.
- [ ] PASS. Коммит.

### Task 17: Сложение (экран, фоновая работа, кадры из галереи)

**Files:** Create `app/.../process/{StackScreen.kt, StackWorker.kt, FrameDecoders.kt}`; Test `app/src/test/.../FrameDecodersTest.kt`, `app/src/androidTest/.../StackFlowTest.kt`

**Interfaces:** Consumes Tasks 8, 9, 10, 16. Produces `StackWorker` (входные данные: `sessionDir` или список `content://` URI; выход: URI JPEG и TIFF, id записи журнала), `FrameDecoders.decode(context, uri, maxPixels = 24_000_000): FloatImage` (ImageDecoder; DNG если устройство умеет, иначе понятная ошибка).
- [ ] Экран: выбор источника (сессия съёмки / Photo Picker, мультивыбор 2–200 снимков), опционально тёмные кадры, метод (Авто/Каппа-сигма/Медиана), «Сложить» → прогресс из WorkManager (`setProgress`), отмена; результат: превью (авто-растяжение), отчёт «использовано 58 из 60, отброшены: №7 — нет звёзд», кнопки «Распознать», «Открыть в галерее», «В журнал».
- [ ] Worker: foreground (`FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING` на API 35+, иначе `DATA_SYNC`), уведомление с прогрессом; промежуточные кадры — `FileFrameStore` в `cacheDir/stack/<id>`, удаляется после успеха.
- [ ] `FrameDecodersTest` (Robolectric не нужен: тест чистой функции масштабирования `targetSize(w, h, maxPixels)`); `StackFlowTest` на эмуляторе: 6 синтетических PNG в MediaStore → сложение → файл результата существует, отчёт показан.
- [ ] PASS. Коммит.

### Task 18: Распознавание снимка

**Files:** Create `app/.../process/{SolveScreen.kt, SolveViewModel.kt, AnnotationRenderer.kt}`; Test `app/src/test/.../SolveViewModelTest.kt`, `app/src/androidTest/.../SolveFlowTest.kt`

**Interfaces:** Consumes Tasks 8, 10, 14. Produces `SolveViewModel` (вход: URI; подсказки из EXIF `FocalLengthIn35mmFilm` → поле `2·atan(36/(2·f35))` по длинной стороне; иначе `candidateFovsDeg` из объективов телефона; время/место из EXIF для планет), `AnnotationRenderer.render(bitmap, annotation, red: Boolean): Bitmap`.
- [ ] Экран: выбрать фото (Photo Picker) → «Ищу звёзды… / Сопоставляю с атласом…» (отмена) → снимок с наложением (переключатели: созвездия, звёзды, объекты, сетка), сводка «Центр: Орион, поле 68°×51°, опознано 34 звезды», список найденных объектов (нажатие → карточка атласа), «Сохранить подписанный снимок», «Добавить в журнал» (targetIds = найденные объекты). Отказ → «Не удалось распознать: <причина>» и советы (снимок с ≥ 10 звёздами, без сильной засветки).
- [ ] `SolveViewModelTest`: синтетический снимок Ориона (через `SyntheticSky` из тестов core — вынести генератор в `core/src/testFixtures` или скопировать в app/src/test) → состояние `Solved`, объекты содержат `M42`.
- [ ] `SolveFlowTest` (эмулятор): синтетический PNG в MediaStore → распознан, виден текст «Орион».
- [ ] PASS. Коммит.

### Task 19: Журнал (репозиторий, экраны, экспорт/импорт)

**Files:** Create `app/.../data/JournalRepository.kt` (реализация), `journal/*`; Test `app/src/test/.../JournalRepositoryTest.kt`, `app/src/androidTest/.../JournalScreenTest.kt`

**Interfaces:** Consumes Task 10. Produces:
```kotlin
interface JournalRepository { val entries: StateFlow<List<JournalEntry>>; suspend fun add(e: JournalEntry); suspend fun update(e: JournalEntry); suspend fun delete(id: String); suspend fun exportTo(out: OutputStream); suspend fun importFrom(input: InputStream): Result<Int /* добавлено */> }
```
Файл `filesDir/journal.json`, запись через `AtomicFile`, повреждённый файл → переименовать в `journal.broken-<время>.json`, начать пустой, показать предупреждение.
- [ ] Экран: прогресс (Мессье N/110, созвездия N/88, всего часов накопления), список (миниатюра через `ImageDecoder`/`loadThumbnail`, название, дата, камера, выдержка×кадры, оценка звёздами), фильтр по объекту, «+» — ручная запись (объект из атласа, дата, настройки, заметки, фото из Photo Picker с `takePersistableUriPermission`), карточка записи (фото, подписанное фото, данные, редактирование, удаление с подтверждением), меню «Экспорт» (SAF `CreateDocument("application/json")`) / «Импорт» (`OpenDocument`).
- [ ] `JournalRepositoryTest`: add/update/delete сохраняются после пересоздания; повреждённый файл → пустой журнал + файл `journal.broken-*`; импорт мусора → `Result.failure`.
- [ ] `JournalScreenTest`: добавить ручную запись M31 → видна в списке, прогресс «1/110».
- [ ] PASS. Коммит.

### Task 20: Связка, скриншоты, документация, релизная сборка

**Files:** Modify все экраны по итогам ручного прогона; Create `docs/screens/*.png`, обновить `README.md`, `app/build.gradle.kts` (release: minify + shrinkResources, подпись из `keystore.properties` вне git, если есть)
- [ ] Ручной прогон на эмуляторе по сценарию «План → цель → Небо → Съёмка (эмулятор) → Сложить из галереи → Распознать → Журнал»; найденные дефекты — исправить с тестом.
- [ ] Скриншоты всех экранов (обычный и красный режим) через `adb exec-out screencap`.
- [ ] README: что умеет, установка APK, разрешения и зачем, как работает наведение/распознавание/сложение (схемы mermaid), точность и проверка, приватность, лицензии данных, сборка из исходников, дорожная карта (что дальше).
- [ ] `./gradlew :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleRelease` → PASS; R8 не ломает kotlinx.serialization (правила keep) — проверить запуском release-APK на эмуляторе.
- [ ] Коммит.

### Task 21: Red team и исправления

- [ ] Параллельно 5 независимых проверяющих (без знания моих выводов), каждому — код и дизайн: (1) астрономия и математика наведения/решателя; (2) платформа Android: разрешения, жизненный цикл камеры/датчиков, утечки, падения, экспортируемые компоненты, интенты, файлы, сеть, приватность; (3) крайние случаи: полярные широты, южное полушарие, часовые пояса/DST, офлайн, нет датчиков/камеры, повреждённые данные; (4) решатель и сложение: устойчивость, память, производительность, отмена; (5) ночной UX и доступность.
- [ ] Каждую находку — проверить воспроизведением; подтверждённые — исправить с регрессионным тестом; повторный прогон всех тестов.
- [ ] Коммит «Исправления по red team».
