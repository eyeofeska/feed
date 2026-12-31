# feed

Collects headlines, blurbs and small pictures from a hand-picked list of publications, for the Feed Home screen widget.

`sources.json` → `build.py` (every 4 hours, on GitHub Actions) → the `data` branch → widget

- **`sources.json`** is the only file to edit. Add or remove a publication there, and the next run picks it up. `"blurb": "page"` takes the blurb from the article's page, for a feed whose own is no use. `"order": "page"` keeps the top stories of a front page, not its newest. `"only": "affairs"` keeps world affairs from a general news feed. `"only": "making"` keeps natural building, self-build, low cost and new ways to build from a general architecture feed, and `"only": "growing"` keeps food growing and land care. `"all": true` reads every feed of a source together, not just the first that works. `"visual": true` marks a source of infographics: it keeps its own places on the sheet and in the tab. `"place": true` does so for the newest item of a publication that writes rarely. `"daily": 1` keeps one item a day, `"full": true` also stores the whole picture of each article, only for a source whose licence allows copies, and `"skip"` drops items whose title or categories match.
- **The [`data` branch](../../tree/data)** is what the widget reads: `feed.json` (titles, links, dates, blurbs), `img/` (a small square of each lead picture), `full/` (whole infographics), `sheet/` (each topic's likeliest 24 pictures in one file) and `text/` (the opening of each article, at most 1,500 characters, from which the widget writes its summary). Each run replaces it. Pictures and texts go 3 days after their article has left the list.
- **`STATUS.md`** shows which publications answered on the last run.

The charts in `full/` are by [Our World in Data](https://ourworldindata.org), under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/), scaled down where they were larger. Each names its data source.

Votes and reading preferences are not stored here. They stay in the widget on the phone.
