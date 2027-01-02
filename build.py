"""Reads every publication in sources.json and writes data/ (what the widget reads) and STATUS.md (what worked).

data/feed.json    headlines, links, dates, blurbs
data/img/KEY.jpg  a small square of the article's lead picture
data/full/KEY.jpg the whole picture, only for a source with "full": true, whose licence allows copies
data/sheet/TOPIC-HASH.jpg  the pictures of a topic's likeliest articles in one file, so that the phone loads 1 and not 30
data/text/KEY.txt the opening of the article, from which the widget's summary is written
data/locked.json  articles behind a paywall, which stay off the list
data/lessons.json which hand-picked lessons had their day, and when ("lessons" in sources.json)
data/seen.json    when each article was last in the list, so that its files outlast the day

sources.json is the only file to edit. A source that fails keeps its last headlines.
data/ is also the cache: an article that is in it already is not fetched again.
"""
import calendar
import hashlib
import html
import io
import json
import re
import time
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from urllib.parse import urljoin, urlsplit
from urllib.robotparser import RobotFileParser

import feedparser
import requests
import trafilatura
from PIL import Image, ImageOps

ROOT = Path(__file__).parent
DATA = ROOT / "data"
AGENT = "eyeofeska-feed/1.0 (+https://github.com/eyeofeska/feed)"
PER_SOURCE = 10          # headlines kept from each publication
MAX_AGE_DAYS = 45        # older ones go, but a slow publication keeps its newest 2
MAX_TITLE = 160
SKIP = re.compile(r"\b(sponsored|giveaway|gift guide|newsletter|webinar)\b", re.I)
PICTURE = 216            # side of a thumbnail, in pixels
BLURB = 260              # characters
OPENING = 1500           # characters of an article kept for its summary
KEEP_DAYS = 3            # pictures and texts stay this long after an article leaves the list
RETRY_DAYS = 2           # an article with no picture or text is tried again for this long
BUDGET = 420             # seconds for all articles together. The rest wait for the next run
LESSONS = 1              # hand-picked lessons brought out each day per topic ("lessons" in sources.json)
LESSON_DAYS = 4          # days that one stays
EPISODE_DAYS = 4         # most days that a podcast episode stays ("episodes" in sources.json)
VERSION = 7              # raise it to have every article read anew
SHEET = (6, 4)           # columns and rows of a topic's sheet of pictures. feed.json tells the widget the rows; the columns stand in its code
CELL = 168               # side of a picture on it, in pixels
VISUALS = 5              # places on a sheet kept for infographics and rare publications ("visual" or "place": true in sources.json), which others would push out
FULL = (1350, 2700)      # most width and height of a whole infographic, in pixels: a phone shows it about 1000 wide, and larger when zoomed
SHEET_QUALITY = 55       # a phone loads 5 sheets at once, so each kilobyte counts
# Podcasts, roundups, events and calls for money: never a pick of the day. They still show under their topic.
FILLER_TITLE = re.compile(
    r"\b(podcast|episode \d+|year in (review|pictures|photos)|annual report|membership|open calls?|call for (papers|entries)|register now|book now|for free|calendar)\b"
    r"|^(event|webinar|watch|listen|live|video)\s*:|\b(top|our|the|best|biggest) \d+ .{0,60}\b(20\d\d|year)\b|\btop \d+\b"
    r"|\b(most[- ](read|popular|viewed)|(favou?rite|best|biggest|top)\b.{0,40}\b(stories|discoveries|reads|photos|projects|buildings|houses|books|of (the year|20\d\d)|in 20\d\d))"
    r"|\bstories of (the year|20\d\d)", re.I)
# What makes a story of a general news feed world affairs ("only": "affairs" in sources.json)
AFFAIRS = re.compile(
    r"\b(wars?|cease-?fires?|truces?|peace|air ?strikes?|drone (strike|attack|war)\w*|missiles?|nuclear|troops|army|military|militar\w+|militias?|rebels?|insurgen\w+|junta|coups?|occup(ied|ation)|invasion|annex\w*|frontline"
    r"|sanctions?|tariffs?|embargo\w*|treat(y|ies)|summits?|talks|diploma\w+|embass\w+|ambassadors?|foreign (minister|ministry|policy|affairs)|geopolitic\w*|sovereign\w*|alliances?|allies|borders?|territor\w+"
    r"|elections?|referendum|parliament|opposition|prime minister|president\w*|regime|dictator\w*|autocra\w+|democra\w+|protests?|uprising|crackdown|human rights|refugees?|asylum|migrants?|displaced|deport\w*|expulsion|genocide|ethnic|famine|aid"
    r"|nato|united nations|u\.?n\.? (security|general|human|refugee|agency|envoy|chief)|european union|brussels|kremlin|white house|pentagon|brics|asean|african union|opec|cop3\d|climate (deal|talks|summit)|supreme leader|hezbollah|hamas|taliban|houthis?"
    r"|strikes on|(?<!cyber-)(?<!cyber )attack(s|ed|ing)? (on|in|against|by|cuba|iran|ukraine)|attacking|drones|jihad\w*|islamist\w*|extremis\w+|beheaded|massacre\w*|peacekeep\w*|guterres|secretary-general"
    r"|trump|putin|xi jinping|beijing|moscow|tehran|iran\w*|russia\w*|ukrain\w*|gaza|israel\w*|palestin\w*|taiwan\w*)\b", re.I)
# What makes a building story one of natural materials, self-build, low cost, solarpunk or new ways to build ("only": "making")
MAKING = re.compile(
    r"\b(natural (building|materials?|plasters?|fib(re|er)s?)|earth(en|bags?|ships?)|earth[- ](sheltered|construction|blocks?|walls?|bricks?|building|craft)|(rammed|compressed|printed|raw)[- ]earth|adobe|cob|cobbauge|mud(bricks?)?|clay (plaster|walls?|houses?|blocks?)"
    r"|bamboo|straw(bales?)?|thatch\w*|hemp\w*|mycelium|seaweed|limecrete|lime (plaster|render|mortar)|to lime|dry[- ]stone|bio-?(based|materials?|design|regional|climatic|plastics?)|biogenic|local materials?|traditional (materials|building|techniques)|vernacular|indigenous"
    r"|self[- ]?(build\w*|built|sufficien\w*)|owner[- ]built|hand[- ]?built|low[- ](cost|tech|carbon|impact|budget)|affordable (hous\w+|homes?)|off[- ]?grid|community[- ](built|led|build\w*)|co-?housing|eco-?villages?|salvaged?|reclaimed|upcycl\w*|circular (economy|construction|design|architecture|building)|built from waste"
    r"|passive cooling|zero[- ]carbon|carbon[- ]negative|regenerative|solarpunk|permaculture|food forests?|3d[- ]print\w*|flood[- ]resilient|climate[- ](responsive|resilient)|lamps?|lanterns?|lampshades?|pendant lights?|washi|veneers?|steam[- ]bent|biomorphic|organic (forms?|shapes?)|woven|weav(es?|ing|er)|basketry|hand[- ]?(carved|made|crafted)|joinery|nature[- ]inspired|floating (schools?|homes?|houses?|neighbourhoods?|futures?))\b", re.I)
# What makes a story one of growing food and tending land ("only": "growing")
GROWING = re.compile(
    r"\b(agro-?forest\w*|agro-?ecolog\w*|agrivoltaics?|permaculture|syntropic|silvopastur\w*|alley cropping|(food|edible) forests?|forest (gardens?|gardening|farm\w*)|tree crops?|regenerative|soils?|compost\w*|mulch\w*|no[- ]dig|cover crops?|orchards?|(fruit|nut) trees?"
    r"|perennials?|hedgerows?|pollinators?|rain ?gardens?|water harvesting|rewet\w*|grow(ing|ers?)? (food|your|guide|fruit|vegetables?|crops?|trees?|mushrooms?|\w+: a guide)|how to grow|gardens?|gardening|gardeners?|seeds?|farm(s|ers?|ing|land)?|smallholders?|organic (method|farm\w*|grow\w*)|crops?|mushrooms?)\b", re.I)
ONLY = {"affairs": AFFAIRS, "making": MAKING, "growing": GROWING}
NOW = int(time.time())
TODAY = (NOW + 9 * 3600) // 86400  # the day in Japan, where the daily picks are made at 3:12
START = time.monotonic()
FILLER = re.compile(r"\s*(The (?:post|article) .{0,200}? (appeared first|first appeared) on .*|Continue reading.*|Read more\b.*|\[(…|\.\.\.|&hellip;)\].*)$", re.I | re.S)


def clean(text):
    return re.sub(r"\s+", " ", html.unescape(re.sub(r"<[^>]*>", "", text or ""))).strip()


def prose(markup):
    """Text of a piece of HTML, with a space where a tag was a break."""
    markup = re.sub(r"(?is)<(script|style|figure|figcaption)\b.*?</\1>", " ", markup or "")
    return FILLER.sub("", clean(re.sub(r"(?i)<(/?p|br|/?div|/?h\d|/?li)\b[^>]*>", " ", markup))).strip()


def shorten(text, limit):
    """Cuts at the end of a sentence, else at a word."""
    if len(text) <= limit and not text.endswith(("…", "...")):
        return text
    part = text[:limit]
    ends = [m.end() for m in re.finditer(r"[.!?][\"'”’)]?(?=\s)", part)]
    if ends and ends[-1] >= min(60, limit * 0.45):
        return part[:ends[-1]]
    if len(text) <= limit:
        return text
    return part[:limit - 1].rsplit(" ", 1)[0].rstrip(" ,;:-–.…") + "…"


def sentences(text):
    return re.split(r"(?<=[.!?…])\s+", text)


def without(text, stock):
    """Leaves out the sentences that a publication puts into every article."""
    return " ".join(part for part in sentences(text) if part not in stock)


def body_of(text, title):
    """What follows the title, if the text repeats it at its start."""
    at = text.find(title, 0, len(title) + 60)
    if at < 0:
        return text
    rest = text[at + len(title):].lstrip(" -–:.|")
    if re.search(r"\d{1,2}/\d{1,2}/\d{4} - \d{1,2}:\d\d", rest[:120]):  # a whole page with its menu: the body follows the next title
        rest = rest.partition(title)[2]
        lead, _, tail = rest.partition(" Share BlueSky")
        rest = f"{lead} {tail.partition('Related Tags')[2]}"
    return rest.strip()


def pictures(entry, content):
    """Addresses of an entry's pictures in the feed, the likeliest first."""
    found = [(m.get("url"), int(re.sub(r"\D", "", str(m.get("width") or "")) or 0)) for m in entry.get("media_content", [])
             if (m.get("medium") or m.get("type") or "image").startswith("image")]
    found.sort(key=lambda pair: -pair[1])
    out = [url for url, _ in found]
    out += [e.get("href") for e in entry.get("enclosures", []) if (e.get("type") or "").startswith("image")]
    out += re.findall(r"""(?i)<img\b[^>]*?\bsrc=["']([^"']+)""", content)[:2]
    out += [m.get("url") for m in entry.get("media_thumbnail", [])]
    return [html.unescape(url) for url in out if url]


def parse(body, source):
    items = []
    for entry in feedparser.parse(body).entries:
        when = entry.get("published_parsed") or entry.get("updated_parsed")
        title, url = clean(entry.get("title")), (entry.get("link") or "").strip()
        if not when or not title or len(title) > MAX_TITLE or SKIP.search(title):
            continue
        if not url.startswith("https://") or len(url) > 380:
            continue
        words = " | ".join([title] + [tag.get("term") or "" for tag in entry.get("tags", [])])
        if source.get("keep") and not re.search(source["keep"], words, re.I):
            continue
        if source.get("skip") and re.search(source["skip"], words, re.I):
            continue
        summary = entry.get("summary") or ""
        content = max([c.get("value") or "" for c in entry.get("content", [])] + [summary], key=len)
        items.append({"title": title, "url": url, "at": min(calendar.timegm(when), NOW),
                      "_blurb": "" if source.get("blurb") == "page" else body_of(prose(summary), title), "_text": body_of(prose(content), title), "_pictures": pictures(entry, content + summary)})
    counts = Counter(part for item in items for part in set(sentences(item["_blurb"]) + sentences(item["_text"])))
    stock = {part for part, count in counts.items() if count >= 3 and part}
    for item in items:
        item.update(_blurb=without(item["_blurb"], stock), _text=without(item["_text"], stock), _stock=stock)
    if source.get("only"):
        items = [item for item in items if ONLY[source["only"]].search(item["title"] + ". " + item["_blurb"])]
    if source.get("order") == "page":  # the feed of a front page: its own order says what matters
        items = [item for item in items if item["at"] > NOW - 2 * 86400][:PER_SOURCE]
    items.sort(key=lambda item: -item["at"])
    if source.get("daily"):  # so many a day at most, for a publication that would swamp the rest
        days, kept = Counter(), []
        for item in items:
            day = item["at"] // 86400
            days[day] += 1
            if days[day] <= source["daily"]:
                kept.append(item)
        items = kept
    return newest(items, source.get("lessons"))


def newest(items, lessons=None):
    """The newest articles, each once. A publication with lessons shows its old ones from there alone."""
    items = sorted({item["url"]: item for item in items}.values(), key=lambda item: -item["at"])
    fresh = NOW - MAX_AGE_DAYS * 86400
    return [item for n, item in enumerate(items) if (n < 2 and not lessons) or item["at"] > fresh][:PER_SOURCE]


def read(source):
    """Returns (items, feed that worked, problems). With "all": true every feed counts, else the first that works."""
    problems, found, worked = [], [], []
    for feed in source["feeds"]:
        try:
            reply = requests.get(feed, headers={"User-Agent": AGENT}, timeout=30)
            if reply.status_code != 200:
                problems.append(f"{feed} answered {reply.status_code}")
                continue
            items = parse(reply.content, source)
            if items and not source.get("all"):
                return items, feed, problems
            if items:
                found += items
                worked.append(feed)
                continue
            problems.append(f"{feed} has no usable items")
        except requests.RequestException as error:
            problems.append(f"{feed}: {type(error).__name__}")
    return newest(found, source.get("lessons")), " ".join(worked) or None, problems


def lessons(sources):
    """Brings out a hand-picked article a day per topic, from each publication in turn. None comes twice."""
    path = DATA / "lessons.json"
    had = json.loads(path.read_text()) if path.exists() else {}  # {address: [publication, day]}
    picked = {lesson["url"]: (source, lesson) for source in sources for lesson in source.get("lessons", [])}
    for topic in sorted({source["topic"] for source, _ in picked.values()}):
        day = {url: had[url][1] for url, (source, _) in picked.items() if source["topic"] == topic and url in had}
        last = Counter()
        for url in day:
            last[picked[url][0]["id"]] = max(last[picked[url][0]["id"]], day[url])
        waiting = sorted((last[source["id"]], hashlib.sha1(url.encode()).hexdigest(), url) for url, (source, _) in picked.items() if source["topic"] == topic and url not in had)
        for _, _, url in waiting[:max(0, LESSONS - sum(when == TODAY for when in day.values()))]:
            had[url] = [picked[url][0]["id"], TODAY, NOW]
        print("lessons", topic, "left", len(waiting))
    path.write_text(json.dumps(had, separators=(",", ":")))
    return [{"source": source["id"], "title": lesson["title"], "url": url, "at": had[url][2], **({"from": lesson["from"]} if "from" in lesson else {}),
             "_blurb": lesson.get("blurb", ""), "_text": "", "_pictures": [], "_stock": set(), "_lesson": 1}
            for url, (source, lesson) in picked.items() if url in had and had[url][1] > TODAY - LESSON_DAYS]


def episodes(sources):
    """The podcast episode of the day, with its notes. It stays until the next one starts.

    It comes out at 18:00 in Japan on the evening before its day ("on" in sources.json), so that the daily picks of 3:12 have it even if the run at night is late."""
    today = (NOW + 15 * 3600) // 86400
    planned = sorted((calendar.timegm(time.strptime(one["on"], "%Y-%m-%d")) // 86400, source["id"], one) for source in sources for one in source.get("episodes", []))
    started = [entry for entry in planned if entry[0] <= today]
    if not started or started[-1][0] <= today - EPISODE_DAYS:
        return []
    day, source, one = started[-1]
    return [{"source": source, "title": one["title"], "url": one["url"], "at": min(NOW, day * 86400 - 9 * 3600), "teaser": one["teaser"], "points": one["points"], "watch": one["watch"],
             "listen": 1, "_blurb": " ".join([one["teaser"] + ".", *one["points"]]), "_text": "", "_pictures": [], "_stock": set()}]


robots, session = {}, requests.Session()
session.headers["User-Agent"] = AGENT


def allowed(url):
    host = urlsplit(url).netloc
    if host not in robots:
        rules = RobotFileParser()
        try:
            reply = session.get(f"https://{host}/robots.txt", timeout=10)
            rules.parse(reply.text.splitlines() if reply.ok else [])
        except requests.RequestException:
            rules.parse([])
        robots[host] = rules
    return robots[host].can_fetch(AGENT, url)


def load(url, limit):
    with session.get(url, timeout=15, stream=True) as reply:
        reply.raise_for_status()
        body = b""
        for chunk in reply.iter_content(65536):
            body += chunk
            if len(body) > limit:
                raise ValueError("too large")
        return body


def thumbnail(url, path):
    """Saves a square of the picture. False if it is none, or too small to be one."""
    try:
        picture = Image.open(io.BytesIO(load(url, 15_000_000)))
        if min(picture.size) < 150 or max(picture.size) > 3.2 * min(picture.size):
            return False
        picture.draft("RGB", (PICTURE * 2, PICTURE * 2))
        picture = ImageOps.exif_transpose(picture).convert("RGBA")
        ground = Image.new("RGBA", picture.size, "white")
        ground.alpha_composite(picture)
        ImageOps.fit(ground.convert("RGB"), (PICTURE, PICTURE), Image.LANCZOS, centering=(0.5, 0.4)).save(path, "JPEG", quality=70, optimize=True)
        return True
    except Exception:  # any picture that cannot be read is no picture
        return False


def whole_picture(url, path):
    """Saves the whole picture. Returns its [width, height], or 0 if it is none, or too small to be worth it."""
    try:
        picture = Image.open(io.BytesIO(load(url, 15_000_000)))
        if picture.width < 600 or picture.height < 300:
            return 0
        picture = ImageOps.exif_transpose(picture).convert("RGBA")
        ground = Image.new("RGBA", picture.size, "white")
        ground.alpha_composite(picture)
        picture = ground.convert("RGB")
        picture.thumbnail(FULL, Image.LANCZOS)
        picture.save(path, "JPEG", quality=82, optimize=True, progressive=True)
        return list(picture.size)
    except Exception:  # any picture that cannot be read is no picture
        return 0


def is_locked(page):
    """Whether the page says that only subscribers can read it. Publications say so in the page for search engines, under schema.org's name."""
    said = [value.lower() for value in re.findall(rb'isAccessibleForFree"?\s*:\s*"?(?:https?://schema.org/)?(true|false)', page, re.I)]
    return bool(said) and b"true" not in said


def enrich(item, full, metered):
    """Adds blurb, pic and text to a new article. The page is opened for what the feed lacks, and to see whether it is locked."""
    key, address, page = item["key"], item["url"], b""
    try:
        if allowed(address):
            page = load(address, 5_000_000)
            if not metered and is_locked(page):
                item["locked"] = 1
                return
    except Exception as error:  # blocked, gone or odd: the feed's own words stay
        print("page", type(error).__name__, address)
    blurb, text, found = item["_blurb"], item["_text"], item["_pictures"]
    path = DATA / "img" / f"{key}.jpg"
    pic = any(thumbnail(urljoin(address, url), path) for url in found[:3])
    if full:  # the feed's own pictures only: the page's lead picture can be a cut of the chart
        item["full"] = next((size for url in found[:3] if (size := whole_picture(urljoin(address, url), DATA / "full" / f"{key}.jpg"))), 0)
    if page and (not pic or len(text) < 700 or len(blurb) < 40):
        try:
            about = trafilatura.extract_metadata(page)
            body = clean(trafilatura.extract(page, include_comments=False, include_tables=False) or "")
            body = without(body_of(body, item["title"]), item["_stock"])
            if len(body) > len(text):
                text = body
            if about and len(blurb) < 40:
                blurb = clean(about.description) or blurb
            if about and about.image and not pic:
                pic = thumbnail(urljoin(address, about.image), path)
        except Exception as error:  # a page that cannot be read: the feed's own words stay
            print("read", type(error).__name__, address)
    blurb = re.sub(r"\s*\bTags: .*$", "", blurb)
    if len(blurb) < 40 or (blurb.endswith(("…", "...")) and text[:30] == blurb[:30]):  # an excerpt that breaks off is finished from the article
        blurb = text or blurb
    if len(text) >= 200:
        (DATA / "text" / f"{key}.txt").write_text(shorten(text, OPENING))
    if item.get("from"):  # says how old it is, for its date is the day it came back
        blurb = f"From {item['from']}. {blurb}"
    item.update(blurb=shorten(blurb, BLURB), pic=int(pic), text=int(len(text) >= 200))


def enrich_source(items, known, full, metered):
    """One article after the other, so that no site gets many requests at once."""
    names = ("blurb", "pic", "text", "full")
    for item in items:
        old = known.get(item["key"])
        whole = old and ((old["pic"] and old["text"] and (old.get("full") or not full)) or item["at"] < NOW - RETRY_DAYS * 86400)
        if full and old and "full" not in old:  # its source has only now got "full"
            whole = False
        if whole or (time.monotonic() - START > BUDGET):
            item.update({name: old[name] for name in names if name in old} if old else {"blurb": shorten(item.get("_blurb", ""), BLURB), "pic": 0, "text": 0})
        elif "_text" in item:
            enrich(item, full, metered)
        elif old:
            item.update({name: old[name] for name in names if name in old})


def draw_sheets(items, topic_of, visual):
    """One sheet for each topic. Gives its articles "cell", and returns {topic: file name}."""
    sheets, columns = {}, SHEET[0]
    for topic in sorted(set(topic_of.values())):
        place, ranked = Counter(), []
        for item in items:  # newest first. Each further article of one publication stands lower
            if topic_of[item["source"]] == topic and item["pic"]:
                place[item["source"]] += 1
                days = (NOW - item["at"]) / 86400
                ranked.append((min(4, days * (0.8 if topic == "world" and item["source"] not in visual else 0.15)) + place[item["source"]] * 0.9 + (5 if item["filler"] else 0), item["key"], item))
        ranked = [item for _, _, item in sorted(ranked, key=lambda row: row[:2])]
        turn, waiting = Counter(), []
        for item in ranked:  # each source's best comes before any source's second
            if item["source"] in visual:
                waiting.append((turn[item["source"]], item))
                turn[item["source"]] += 1
        first = [item for _, item in sorted(waiting, key=lambda pair: pair[0])[:VISUALS]]
        chosen = sorted((first + [item for item in ranked if item not in first])[:SHEET[0] * SHEET[1]], key=lambda item: item["key"])
        if not chosen:
            continue
        sheet = Image.new("RGB", (columns * CELL, SHEET[1] * CELL), "#33475A")
        for n, item in enumerate(chosen):
            with Image.open(DATA / "img" / f"{item['key']}.jpg") as picture:
                sheet.paste(picture.convert("RGB").resize((CELL, CELL), Image.LANCZOS), (n % columns * CELL, n // columns * CELL))
            item["cell"] = n
        name = f"{topic}-{hashlib.sha1(' '.join([f'{SHEET}{CELL}{SHEET_QUALITY}'] + [item['key'] for item in chosen]).encode()).hexdigest()[:8]}"
        sheet.save(DATA / "sheet" / f"{name}.jpg", "JPEG", quality=SHEET_QUALITY, optimize=True, progressive=True)
        sheets[topic] = name
    return sheets


def main():
    config = json.loads((ROOT / "sources.json").read_text())
    sources = config["sources"]
    for name in ("img", "text", "sheet", "full"):
        (DATA / name).mkdir(parents=True, exist_ok=True)
    path = DATA / "feed.json"
    last = json.loads(path.read_text()) if path.exists() else {"items": []}
    old = last["items"]
    with ThreadPoolExecutor(8) as pool:
        results = list(pool.map(read, sources))

    out, rows = [], []
    for source, (items, feed, problems) in zip(sources, results):
        kept = [{"source": source["id"], **item} for item in items] or [item for item in old if item["source"] == source["id"] and item["url"] not in {lesson["url"] for lesson in source.get("lessons", []) + source.get("episodes", [])}]
        out += kept
        newest = time.strftime("%Y-%m-%d", time.gmtime(kept[0]["at"])) if kept else ""
        rests = (source.get("lessons") or source.get("episodes")) and all(problem.endswith("no usable items") for problem in problems)  # nothing new, which is fine for a publication with lessons
        state = "ok" if feed else "picked by hand" if rests else ("old headlines" if kept else "FAILED")
        rows.append(f"| {source['name']} | {source['topic']} | {state} | {len(kept)} | {newest} | {feed or ''} | {'; '.join(problems)} |")
        print(state, source["name"], len(kept), newest, feed or "", problems)

    out = lessons(sources) + episodes(sources) + out
    seen, unique = set(), []
    for item in sorted(out, key=lambda item: -item["at"]):
        if item["url"] not in seen:
            seen.add(item["url"])
            unique.append(item)
    if not unique:
        raise SystemExit("No source answered, so nothing was written")

    known = {item["key"]: item for item in old if last.get("version") == VERSION}
    groups = {}
    for item in unique:
        item["key"] = hashlib.sha1(item["url"].encode()).hexdigest()[:12]
    shut = DATA / "locked.json"
    was_locked = set(json.loads(shut.read_text())) if shut.exists() else set()
    for item in unique:
        if item["key"] in was_locked:  # not opened again
            item["locked"] = 1
            continue
        groups.setdefault(item["source"], []).append(item)
    full = {source["id"] for source in sources if source.get("full")}
    metered = {source["id"] for source in sources if source.get("metered")}  # some free articles a month: kept, though its pages say locked
    with ThreadPoolExecutor(10) as pool:
        list(pool.map(lambda pair: enrich_source(pair[1], known, pair[0] in full, pair[0] in metered), groups.items()))
    locked = Counter(item["source"] for item in unique if item.get("locked"))
    shut.write_text(json.dumps(sorted(item["key"] for item in unique if item.get("locked"))))
    unique = [item for item in unique if not item.get("locked") and (item["text"] or not item.get("_lesson"))]  # a lesson whose page did not answer waits for the next run
    unique = [{name: value for name, value in item.items() if not name.startswith("_")} for item in unique]
    for item in unique:
        item["filler"] = int(bool(FILLER_TITLE.search(item["title"])) and "listen" not in item)
    sheets = draw_sheets(unique, {source["id"]: source["topic"] for source in sources}, {source["id"] for source in sources if source.get("visual") or source.get("place")})
    log = DATA / "seen.json"
    seen_at = json.loads(log.read_text()) if log.exists() else {}
    seen_at.update({name: NOW for name in [item["key"] for item in unique] + list(sheets.values())})
    seen_at = {key: at for key, at in seen_at.items() if at > NOW - KEEP_DAYS * 86400}
    log.write_text(json.dumps(seen_at, separators=(",", ":")))
    for folder in ("img", "text", "sheet", "full"):
        for file in (DATA / folder).iterdir():
            if file.stem not in seen_at:
                file.unlink()

    lookup = {source["id"]: {"name": source["name"], "topic": source["topic"], **{flag: 1 for flag in ("visual", "place") if source.get(flag)}} for source in sources}
    path.write_text(json.dumps({"version": VERSION, "at": NOW, "topics": config["topics"], "sources": lookup, "sheets": sheets, "rows": SHEET[1], "items": unique}, ensure_ascii=False, separators=(",", ":")))
    for n, source in enumerate(sources):
        mine = [item for item in unique if item["source"] == source["id"]]
        rows[n] += f" {sum(item['pic'] for item in mine)} | {sum(item['text'] for item in mine)} | {locked[source['id']] or ''} |"
    (ROOT / "STATUS.md").write_text(
        f"# Status\n\nLast run: {time.strftime('%Y-%m-%d %H:%M', time.gmtime(NOW))} UTC, {len(unique)} headlines.\n\n"
        "| Publication | Topic | State | Headlines | Newest | Feed | Problems | Pictures | Texts | Locked |\n|---|---|---|---|---|---|---|---|---|---|\n" + "\n".join(rows) + "\n")


if __name__ == "__main__":
    main()
