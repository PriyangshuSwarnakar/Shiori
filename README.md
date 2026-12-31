# Shiori

A personal anime catalogue for Android, with a local library and watch progress.
It syncs both ways with AniList and MyAnimeList, suggests titles from the library and finds them by description with an optional AI: one that runs on the phone, or your own through an API key. Kotlin, Compose Multiplatform, Material 3, frosted glass.

## Status

- [x] **1. Catalogue:** home, genres and tags, search in any language, details with trailers, stacked series,
  watch orders, settings
- [x] **2. Tracker:** library, episode progress, scores, custom lists, local profile with export and import
- [x] **3. AI, optional:** search by description, recommendations with reasons. Three packs for the phone, or an API key
- [x] **4. Sync:** AniList and MyAnimeList, both ways, with custom lists
- [x] **5. Extras:** airing calendar with notifications, stats
- [ ] **Later:** Kitsu, Simkl

## Commands

| | |
|---|---|
| Phone app | `./gradlew :androidApp:assembleRelease`, output in `androidApp/build/outputs/apk/release` |
| Desktop preview | `./gradlew :shared:run` |
| Tests | `./gradlew :shared:jvmTest`, which also saves screenshots to `shared/build/screens` |

Needs JDK 21 and Android SDK platform 37.1. Releases are signed with `androidApp/sideload.keystore`, which is not in the repository. Without it a build is
signed with your own debug key and cannot update an app that was signed with the other. The tests of the AI need the packs in `packs/`.

## Layout

- `shared/src/commonMain`: all screens (`ui`) and data access (`data`)
- `shared/src/jvmShared`: code used by both Android and desktop
- `androidApp`: the Android wrapper
- `tools/build_catalogue.py`: turns an [anime-offline-database](https://github.com/manami-project/anime-offline-database)
  release into `catalogue.bin`; `franchises.py` decides which entries form one series. After replacing that file, raise `CATALOGUE_VERSION` in `AppData.kt`
  and run `build_ai.py` again, because its files name titles by their row.
- `tools/build_ai.py`: makes the AI packs (`light`, `standard`, `strong`, each a language model and what every title is about). Put them in `packs/`, where the tests look for them. `AiPacks.kt` holds their sizes and fingerprints

## Data

Titles, tags and scores: anime-offline-database, ODbL 1.0. Synopses: fetched from Kitsu when a title is
opened, then cached on the device. To build the AI packs they were read once for the whole catalogue, one request a second; the app
holds only numbers worked out from them, not the texts. Relations, trailers and English titles: fetched from AniList for the
opened series only, never in bulk. The airing schedule comes from AniList as well. Fonts: Poppins, Cabin (in place of Gill Sans) and Rokkitt (in place of
Rockwell), SIL Open Font License. Built-in profile pictures: Microsoft Fluent Emoji, MIT. Own font files can be chosen in the settings.

Language models: all-MiniLM-L6-v2 by sentence-transformers, Apache 2.0 (Standard), and bge-small-en-v1.5 by BAAI, MIT (Strong).

## AI

Nothing comes with the app. `AiPacks` downloads a pack from `AI_SOURCE` or takes it from a file, and checks its fingerprint. **To publish:** put the three
`.shiori-ai` files in a GitHub release and set `AI_SOURCE` to its download address. While that is empty, the app offers only "Add from a file".
`OwnAiApi` speaks to Claude, OpenAI, Gemini, OpenRouter and anything that works like OpenAI. `Ranking` picks the model by the names each service
gives its models. The key is in `own-ai.json`, in the folder that is neither backed up nor exported. `Ai.kt` ties both together; `AiTest` runs against `FakeAi`.

`Reader.kt` runs the model in plain Kotlin, with one byte a weight. `Meaning.kt` holds three things for each title: the meaning of its
description, its feel by genres and tags, and which words describe it. `Advisor.kt` puts them together. A description is first
split by `Wish` into plain conditions ("90s", "film", "without romance", "like Death Note") and the rest. With a pack, nothing leaves the phone.
`Reader`, `Meaning` and `build_ai.py` have to match; `AdvisorTest` checks the model against its published values and 50 descriptions
against the titles they are about.

## Profile

`ProfileStore` keeps the library in `profile.json`, `SettingsStore` the settings in `settings.json`. `ProfileFile` puts both,
and chosen fonts, into one file for another device. Raise its `VERSION` only for changes that older apps would misread.

## Sync

`Merge.kt` holds the rules: it compares this phone, the service, and what both last agreed on (the base), and only that
decides whether a missing title was removed or never there. `Services.kt` speaks to the two services, `Syncer.kt` does the
signing in and the rounds. Sign-ins and bases are in `accounts.json` in the folder that is neither backed up nor exported.
MyAnimeList has no custom lists, so there they are tags; other tags are left alone unless the user wants them all. Each person uses a client ID of their own, entered in the app; no secret is needed or stored. `SyncTest` runs everything
against `FakeServices`.

## Calendar and stats

`Schedule.kt` keeps `schedule.json`: coming episodes of what is being watched or planned, how many episodes those titles really have, and the coming
week for everybody. It asks again after three hours. The catalogue often lists unfinished shows with one episode, so `Catalogue.plausible` drops such
counts and `Catalogue.learn` puts in what AniList says. Use `Catalogue.current` before an episode count decides anything.

## Keeping the catalogue current

`Updates.kt` adds what is newer than `catalogue.bin` to the copy on the phone, once a day while the app is open: AniList's newest entries down to
the last one known, then the seasons from the last check to half a year ahead, each at most every three days. Added titles get ids after all bundled
ones, so the AI packs keep fitting (they know nothing about added titles until they are rebuilt). Finished titles are left alone. A new
`CATALOGUE_VERSION` starts from the new file, and the phone adds the rest again. `SHIORI_LIVE=<file> ./gradlew :shared:jvmTest --tests '*UpdatesTest'`
also runs it against the real AniList and leaves the result in that file.
`Reminders.kt` (Android) sets one alarm for the next episode and lets the phone run a job every eight hours to look for changes. It reads the same files as the app.
`Stats.kt` does all the counting. Years go by `Tracked.finished`, a day that is set on completing, comes along from the services and is never sent to them.

## Motion

`ui/Fluid.kt` holds every spring. Use `fluidClick` instead of `clickable`, and `LocalSettings.current.motion.spring()`
instead of a fixed duration, so that the Calm and Off settings apply. Keep live blur (`glass`) to the few floating bars;
over the blurred details backdrop use `stillGlass`.
`Pages.kt` is the navigation. The page below stays alive, a new page is laid out before it moves, and movement happens in
`graphicsLayer` only. A details page grows out of the tapped poster (`travels`) at one scale for both directions, and takes
the same way back. Content that arrives late or lies below the fold waits for `LocalPage.current.settled`.
The last stretch of closing shows the card itself (`Takeoffs.picture`), so that nothing changes when it lands.
Panels are windows of their own: use `Sheet` and call `FullRefreshRate` in dialogs, or the phone may slow the screen down for them.
Card colours come from the artwork (`Tones.kt`).
