# feed

Collects headlines, blurbs and small pictures from a hand-picked list of publications, for the Feed Home screen widget.

`sources.json` → `build.py` (every 4 hours, on GitHub Actions) → the `data` branch → widget

- **`sources.json`** is the only file to edit. Add or remove a publication there, and the next run picks it up. `"blurb": "page"` takes the blurb from the article's page, for a feed whose own is no use. `"order": "page"` keeps the top stories of a front page, not its newest. `"only": "affairs"` keeps world affairs from a general news feed. `"only": "making"` keeps natural building, self-build, low cost and new ways to build from a general architecture feed, and `"only": "growing"` keeps food growing and land care. `"all": true` reads every feed of a source together, not just the first that works. `"visual": true` marks a source of infographics: it keeps its own places in the tab. `"place": true` does so for the newest item of a publication that writes rarely. `"daily": 1` keeps one item a day, `"full": true` also stores the whole picture of each article, only for a source whose licence allows copies, `"skip"` drops items whose title or categories match, and `"keep"` keeps only those that do. `"lessons"` lists hand-picked older articles worth reading whatever their age: one a day per topic comes out, dated that day and marked with its year, and none comes twice. A publication can have lessons and no feed. `"episodes"` lists podcast episodes to listen to, one at a time: each comes out at 18:00 in Japan on the evening before its day (`"on"`), stays until the next one starts (4 days at most), and brings its own teaser, points and line to watch.
- **The [`data` branch](../../tree/data)** is what the app and the daily list read: `feed.json` (titles, links, dates, blurbs), `img/` (a small square of each lead picture), `full/` (whole infographics) and `text/` (the opening of each article, at most 1,500 characters, from which the daily list is written). Each run replaces it. Pictures and texts go 3 days after their article has left the list.
- **Warning:** every collection checks the age of `picks.json` on the `picks` branch. At 30 hours it opens an issue for the owner, and it closes the issue when a new list arrives.
- **`STATUS.md`** shows which publications answered on the last run. Its last column counts articles left out because their page says that only subscribers can read them (`isAccessibleForFree` in schema.org's terms). `"metered": true` keeps them, for a publication with some free articles a month. A publication that locks nearly everything does not belong in `sources.json`.

The charts in `full/` are by [Our World in Data](https://ourworldindata.org), under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/), scaled down where they were larger. Each names its data source.

Votes and reading preferences are not stored here. They stay in the widget on the phone.

## The app

`app/` is the Feed Android app: a Home screen widget over the wallpaper, with no account, no key and nothing sent from the phone. It reads `feed.json`, pictures and charts from the `data` branch, and the daily list of about 40 stories from `picks.json` on the `picks` branch. The phone chooses 12 of them by the votes on it. If the list is missing or older than 36 hours, votes and dates decide. The Today tab is the briefing in `today` of the same file, which `voice.py` reads aloud each morning (Kokoro, a free voice that runs on GitHub) into the `voice` branch; without a recording the phone's own voice reads.

- **`Logic.kt`** holds how stories are read, ranked and chosen. `Render.kt` draws the widget, `Taps.kt` handles taps, `RefreshJob.kt` fetches every hour.
- **Tests** run on GitHub for each change to `app/`, on Android 14 and 16 emulators. Screenshots are in each run's artifacts.
- **Versions** are signed with a key that is not in this repository: `FEED_KEYS=<its folder> gradle assembleRelease` in `app/`, after raising `versionCode`. Every version needs the same key, or it will not install over the last one.
