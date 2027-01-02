"""Reads the daily briefing aloud: takes "today" from picks.json and writes one sound file per story, plus voice.json with the time of each point.

python voice.py picks.json model.onnx voices.bin out [voice.json of the last run]

The voice is Kokoro (Apache 2.0, runs here, no account). The Feed app plays the files and falls back on the phone's own voice without them.
"""
import hashlib
import json
import re
import sys
from pathlib import Path

VOICE, LANG, AFTER_POINT, AFTER_STORY = "bm_george", "en-gb", 0.35, 0.9   # silences in seconds
UNITS = {"km": "kilometres", "km2": "square kilometres", "km²": "square kilometres", "m": "metres", "m²": "square metres", "cm": "centimetres", "mm": "millimetres", "kg": "kilograms", "ha": "hectares",
         "MW": "megawatts", "GW": "gigawatts", "TWh": "terawatt hours", "GWh": "gigawatt hours", "kWh": "kilowatt hours", "km/h": "kilometres an hour", "mph": "miles an hour", "°C": "degrees Celsius"}
MONEY = {"$": "dollars", "€": "euros", "£": "pounds", "¥": "yen"}
AMOUNTS = {"m": "million", "bn": "billion", "tn": "trillion", "k": "thousand"}
WORDS = set("NATO UNESCO UNICEF OPEC NASA NOAA ASEAN AUKUS BRICS MERCOSUR COVID SIM LIDAR LED".split())   # capitals that are read as a word, or that the voice spells well


def year(m):
    a, b = int(m[1]), int(m[2])
    tens = ["", "", "twenties", "thirties", "forties", "fifties", "sixties", "seventies", "eighties", "nineties"]
    if m[3]:
        return f"{a} {tens[b // 10]}" if b % 10 == 0 and b >= 20 else m[0]
    return m[0] if b < 10 else f"{a} {b}"


def say(text):
    """Writes out what the voice would stumble over."""
    text = re.sub(r"(?:US|A|C)?([$€£¥])\s?([\d.,]*\d)(?:\s?(million|billion|trillion|thousand)\b|(m|bn|tn|k)\b)?", lambda m: " ".join(x for x in (m[2], m[3] or AMOUNTS.get(m[4], ""), MONEY[m[1]]) if x), text)
    text = re.sub(r"(\b[Aa]n? [\d.,]+(?: \w+illion)? (?:dollar|euro|pound))s(?= [a-z])", r"\1", text)   # a 2 billion dollar bill
    text = re.sub(r"(?<=\d)\s?(" + "|".join(sorted(map(re.escape, UNITS), key=len, reverse=True)) + r")(?![\w²/])", lambda m: " " + UNITS[m[1]], text)
    text = re.sub(r"(?<=\d)\s?[–-]\s?(?=\d)", " to ", text)
    text = re.sub(r"(?<![\d.,])(1[5-9]|20)(\d\d)(s)?(?!\d|[.,]\d)(?! (?:dollars|euros|pounds|yen|million|billion|people|metres|kilometres|hectares|megawatts|kilograms)\b)", year, text)
    text = re.sub(r"\bCO2\b|\bCO₂", "C O 2", text)
    text = re.sub(r"\b[A-Z]{3,5}(?=s?\b)", lambda m: m[0] if m[0] in WORDS else " ".join(m[0]), text)
    text = re.sub(r"(\d)([A-Z]{2,})", r"\1 \2", text)
    return re.sub(r"\s+", " ", text).strip()


def main(picks, model, voices, out, last=None):
    picks = json.loads(Path(picks).read_text())
    last = json.loads(Path(last).read_text()) if last and Path(last).exists() else {"stories": []}
    out = Path(out)
    (out / "v").mkdir(parents=True, exist_ok=True)
    import numpy as np
    import soundfile as sf
    from kokoro_onnx import Kokoro
    kokoro, stories = None, []
    for x in picks.get("today", []):
        pieces = [x["title"]] + x["points"] + (["Watch: " + x["watch"]] if x.get("watch") else [])
        name = "v/" + hashlib.sha256(json.dumps([VOICE, AFTER_POINT, AFTER_STORY] + [say(p) for p in pieces]).encode()).hexdigest()[:16] + ".ogg"
        known = next((s for s in last["stories"] if s["file"] == name), None)
        if known and (out / name).exists():
            stories.append(known)
            continue
        kokoro = kokoro or Kokoro(model, voices)
        sound, starts, rate = [], [], 24000
        for n, text in enumerate(pieces):
            starts.append(round(sum(map(len, sound)) * 1000 / rate))
            text = say(text)
            audio, rate = kokoro.create(text if text[-1] in ".!?" else text + ".", voice=VOICE, speed=1.0, lang=LANG)
            sound += [audio, np.zeros(int(rate * (AFTER_STORY if n == len(pieces) - 1 else AFTER_POINT)), dtype=audio.dtype)]
        sound = np.concatenate(sound)
        sf.write(out / name, sound, rate, format="OGG", subtype="OPUS")
        stories.append({"title": x["title"], "file": name, "ms": round(len(sound) * 1000 / rate), "starts": starts})
        print(f"{stories[-1]['ms'] / 1000:6.1f} s", x["title"])
    keep = {s["file"] for s in stories} | {s["file"] for s in last["stories"]}   # the last list's too, for a phone that has not looked since
    for f in (out / "v").glob("*.ogg"):
        if f"v/{f.name}" not in keep:
            f.unlink()
    (out / "voice.json").write_text(json.dumps({"at": picks["at"], "voice": VOICE, "stories": stories}, ensure_ascii=False))


if __name__ == "__main__":
    main(*sys.argv[1:])
