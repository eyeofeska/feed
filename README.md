# feed

Collects headlines and links from a hand-picked list of publications, for the Good Reads Home screen widget.

`sources.json` → `build.py` (every 4 hours, on GitHub Actions) → `feed.json` → widget

- **`sources.json`** is the only file to edit. Add or remove a publication there, and the next run picks it up.
- **`feed.json`** is what the widget reads: titles, links and dates only. No article text.
- **`STATUS.md`** shows which publications answered on the last run.

Votes and reading preferences are not stored here. They stay in the widget on the phone.
