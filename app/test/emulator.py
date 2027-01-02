"""Puts the widget on an emulator's Home screen, taps through it and says what failed. Screenshots go to the folder named first."""
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

OUT, APK, LAST, APP = Path(sys.argv[1]), sys.argv[2], sys.argv[3], "io.github.eyeofeska.feed"   # LAST: the version before, to update from
OUT.mkdir(parents=True, exist_ok=True)
failed, shots = [], 0


def adb(*args, raw=False, timeout=90):
    out = subprocess.run(["adb", *args], capture_output=True, timeout=timeout).stdout
    return out if raw else out.decode(errors="replace")


def shell(command):
    return adb("shell", command)


def shot(name):
    global shots
    shots += 1
    (OUT / f"{shots:02}-{name}.png").write_bytes(adb("exec-out", "screencap", "-p", raw=True))


def nodes():
    for _ in range(4):
        shell("rm -f /sdcard/w.xml; uiautomator dump /sdcard/w.xml")
        text = shell("cat /sdcard/w.xml")
        if text.startswith("<?xml"):
            return list(ET.fromstring(text).iter("node"))
        time.sleep(1)
    return []


def has(node, *, text=None, id=None, says=None):
    return ((text is None or re.search(text, node.get("text", ""), re.I)) and (id is None or re.search(f"id/{id}$", node.get("resource-id", "")))
            and (says is None or re.search(says, node.get("content-desc", ""), re.I)))


def find(wait=15, nth=0, **what):   # nth -1 is the last
    end = time.time() + wait
    while True:
        all = nodes()
        if any(has(n, text="isn't responding") for n in all):   # a slow emulator's own Home screen
            shell("input tap %d %d" % middle(next(n for n in all if has(n, text="^wait$"))))
            time.sleep(3)
            continue
        hits = [n for n in all if has(n, **what)]
        if len(hits) > max(nth, 0):
            return hits[nth]
        if time.time() > end:
            return None


def middle(node):
    a, b, c, d = map(int, re.findall(r"\d+", node.get("bounds")))
    return (a + c) // 2, (b + d) // 2


def tall(node):
    a, b, c, d = map(int, re.findall(r"\d+", node.get("bounds")))
    return d - b


def button(**what):
    """A button under a story, which long points can push below the widget's edge."""
    for _ in range(5):
        node = find(wait=3, **what)
        if node is not None and tall(node) > 60:
            return node
        box = next((n for n in nodes() if has(n, id="list_.*")), None)
        if box is None:
            return None
        x, y = middle(box)
        shell(f"input swipe {x} {y + 200} {x} {y - 200} 600")
        time.sleep(1)
    return None


def tap(pause=2, **what):
    node = button(**what) if what.get("id") in ("up", "down", "read", "save", "share", "(few|source)1") else find(**what)
    if node is None:
        failed.append(f"nothing to tap: {what}")
        shot("missing")
        return None
    shell("input tap %d %d" % middle(node))
    time.sleep(pause)
    return node


def swipe(list_id, by):
    """Moves a list: by is up for more than 0."""
    x, y = middle(find(id=list_id))
    shell(f"input swipe {x} {y + by} {x} {y - by} 400")
    time.sleep(1)


def time_shown():
    node = find(id="time", wait=5)
    return "" if node is None else node.get("text")


def check(name, good):
    print("ok  " if good else "FAIL", name, flush=True)
    if not good:
        failed.append(name)
        shot("FAIL")
        seen(name)


def front():
    return " ".join(re.findall(r"(?:topResumedActivity|mResumedActivity)[=:].*", shell("dumpsys activity activities")))


def home():
    shell("input keyevent HOME")
    time.sleep(2)


def seen(what):
    """What stands on the screen, for the log."""
    print(what, [(n.get("resource-id", "").split("/")[-1], n.get("text") or n.get("content-desc")) for n in nodes() if n.get("text") or n.get("content-desc")][:40], flush=True)


def names():
    return [n.get("text") for n in nodes() if has(n, id="name")]


adb("install", "-r", LAST)
shell(f"am start -W -n {APP}/.SettingsActivity")
time.sleep(3)
shot("settings-new")
for go in range(3):   # a launcher that has just started takes no widgets yet, or drops the first
    for _ in range(6):
        tap(id="add", pause=5)
        if any(n.get("resource-id") != f"{APP}:id/add" and has(n, text="add (automatically|to home screen)") for n in nodes()):
            break
    shot("pin")
    tap(text="add (automatically|to home screen)", pause=6, nth=-1)
    home()
    if find(id="tab_you", wait=20) is not None:
        break
    shot("no-widget")
    shell(f"am start -W -n {APP}/.SettingsActivity")
    time.sleep(3)
else:
    sys.exit("FAILED: no widget")
failed.clear()
check("the widget is on the Home screen", find(id="tab_you", wait=20) is not None)
for _ in range(20):
    if len(names()) > 1:
        break
    time.sleep(2)
tap(id="tab_land")
tap(id="head")
tap(id="up")
check("voted in the last version", find(says="voted up", wait=5) is not None)   # no Home key here: on a Home screen it leaves the widget's page
shell("svc wifi disable; cmd netpolicy set restrict-background true")
time.sleep(8)
tap(id="refresh", pause=12)
node = find(id="time", wait=5)
print("LAST VERSION with Data saver on mobile data:", node is not None and node.get("text"))
print(shell("logcat -d -s Feed:*")[-700:])
shell("cmd netpolicy set restrict-background false; svc wifi enable")
time.sleep(8)
print("update:", adb("install", "-r", APK))
check("after the update, the briefing opens by itself", find(id="summary", wait=60) is not None)
time.sleep(3)
shot("today")
check("the top says how long the briefing is", re.search(r"stories, \d+ min", time_shown()))
first = names()[0]
for _ in range(3):   # all stories are open: scrolling alone reads them
    swipe("list_today", 300)
shot("today-scrolled")
check("the next story is open without a tap", first not in names() and find(id="summary", wait=1) is not None)
for _ in range(4):
    swipe("list_today", -300)
check("back at the top", first in names())
tap(id="(few|source)1", pause=5)
check("a source opens", "launcher" not in front().lower() and APP not in front())
home()
tap(id="up")
check("voted up in the briefing", find(says="voted up", wait=5) is not None)
shot("today-voted")
tap(id="share", pause=4)
check("Share asks where to", re.search("chooser|resolver|intentresolver", front().lower()))
shot("share")
shell("input keyevent BACK")   # the Home key would leave the widget's page
time.sleep(2)
tap(id="down")
check("voted down in the briefing, with the question why", find(id="why_one", wait=5) is not None)
tap(id="why_topic")
shot("why")
tap(id="undo")
check("Undo brings it back", find(text=re.escape(first), wait=5) is not None)
shot("today-folded")
check("a folded story leaves the next one in sight", len(names()) > 1)
tap(text=re.escape(first))
check("a tap opens it again", len(names()) == 1 or find(text=re.escape(first), wait=1) is not None)
shot("today-opened")
tap(says="read the briefing aloud", pause=8)
shot("aloud")


def player():
    """Story, seconds read, and whether the button offers a pause."""
    all = nodes()
    say = lambda id: next((n.get("text") or n.get("content-desc") for n in all if has(n, id=id)), "")
    clock = re.match(r"(\d+):(\d\d) / ", say("clock"))
    return int((re.match(r"\d+", say("playing")) or [0])[0]), int(clock[1]) * 60 + int(clock[2]) if clock else -1, say("toggle") == "Pause"


def track():
    return " ".join(re.findall(r"state=PlaybackState.*", shell(f"dumpsys media_session | grep -A14 '{APP}/Feed'"))[:1])


print("aloud:", player(), shell("logcat -d -s Feed:*")[-300:], track())
check("it is the recording", "read by the recording" in shell("logcat -d -s Feed:*"))
if player()[2]:
    was = player()
    time.sleep(4)
    now = player()
    check(f"the track moves on by itself {was} {now}", now > was)
    tap(says="15 seconds ahead", pause=1)
    later = player()
    check(f"15 seconds ahead {later}", later[1] - now[1] >= 12)
    tap(id="toggle", pause=3)
    still = player()
    check(f"pause keeps the player and the place {still}", not still[2] and still[1] >= later[1] - 3)
    shot("aloud-paused")
    time.sleep(3)
    check("and stays paused", player() == still)
    tap(says="next story", pause=1)
    check(f"next story {player()}", player()[0] == still[0] + 1)
    tap(id="part4", pause=1)
    shot("aloud-part")
    check(f"a tap on the track goes there and plays {player()}", player()[0] == 4 and player()[2])
    tap(says="previous story", pause=1)
    check(f"previous story {player()}", player()[0] in (3, 4))
    shell("cmd media_session dispatch pause")
    time.sleep(2)
    check("the phone's own pause key works", not player()[2])
    shell("cmd media_session dispatch play")
    time.sleep(2)
    check("and its play key", player()[2])
    shell("cmd statusbar expand-notifications")
    time.sleep(3)
    shot("aloud-phone")
    print("phone's player:", track())
    bar = next((n for n in nodes() if "SeekBar" in n.get("class", "")), None)
    if True:   # the track of the phone's own player can be dragged
        wide, high = map(int, re.findall(r"(\d+)x(\d+)", shell("wm size"))[-1])
        a, b, c, d = map(int, re.findall(r"\d+", bar.get("bounds"))) if bar is not None else (int(wide * .19), int(high * .38), int(wide * .57), int(high * .38))   # Android 16 names no bar
        shell(f"input swipe {a + (c - a) // 2} {(b + d) // 2} {a + (c - a) * 4 // 5} {(b + d) // 2} 600")
        time.sleep(2)
        shot("aloud-dragged")
        print("dragged:", track())
    shell("cmd statusbar collapse")
    time.sleep(2)
    print("after the drag:", player())
    check("the phone's track can be dragged", player()[0] > 4)
    before = player()
    tap(says="close the player", pause=3)
    check("closing ends it", find(id="player", wait=1) is None and "Listen" not in shell(f"dumpsys activity services {APP}"))
    tap(says="read the briefing aloud", pause=5)
    check(f"it goes on where it was {before} {player()}", abs(player()[1] - before[1]) < 15)
    tap(says="close the player", pause=3)
else:
    check("no voice: said so", "voice:" in shell("logcat -d -s Feed:*"))
tap(id="tab_land")
check("the vote survived the update", find(says="voted up", wait=5) is not None or bool(tap(id="head") is not None and button(says="voted up") is not None))
shot("vote-kept")
tap(id="tab_you", pause=12)   # pictures
shot("for-you")
first = names()
check("stories show", len(first) > 1)

for tab in ("architecture", "land", "tech", "hopeful", "world"):
    tap(id="tab_" + tab)
    shot("tab-" + tab)
    check(f"tab {tab} has its own stories", names() and names() != first)
tap(id="tab_you")

tap(id="head", nth=1)
shot("unfolded")
check("a tap unfolds a summary", find(id="summary", wait=5) is not None)
about = [n.get("text") for n in nodes() if has(n, id="meta")]   # the line under the title, which stays in sight after scrolling
about = about[1] if len(about) > 1 else None
tap(id="up")
check("voted up", find(says="voted up", wait=5) is not None)
shot("voted-up")

tap(id="save")
check("the bookmark says saved", find(says="saved. tap", wait=5) is not None)
tap(id="saved")
check("Saved shows the story", len(names()) == 1)
tap(id="head")
shot("saved")
check("saved story has its text", find(id="summary", wait=5) is not None)
tap(id="save")
check("taking it off leaves an Undo", find(id="undo", wait=5) is not None)
shot("saved-removed")
tap(id="undo")
check("Undo puts it back", len(names()) == 1)
tap(id="saved")
check("a second tap on the bookmark leads back", len(names()) > 1)
x, y = middle(find(id="list_you"))
for _ in range(2):   # to its top, so that the same story is the 2nd
    shell(f"input swipe {x} {y - 250} {x} {y + 250} 300")
    time.sleep(1)
tap(id="head", nth=1)

tap(id="read", pause=1)
time.sleep(5)
where = front()
print("in front after Read:", where)
shot("read")
check("Read opens a page", "launcher" not in where.lower() and APP not in where)
print(shell("logcat -d -s Feed:*  ActivityTaskManager:W"))
home()
check("taps still go by the receiver", "by activity from now on" not in shell("logcat -d -s Feed:*"))

tap(id="down")
check("voted down, with an undo", find(id="undo", wait=5) is not None)
shot("hidden")
tap(id="undo")
check("undo brings it back", about is not None and any(has(n, id="meta") and n.get("text") == about for n in nodes()))

tap(id="tab_land")
for _ in range(14):
    if find(id="more", wait=0) is not None:
        break
    swipe("list_land", 300)
shot("more")
tap(id="more", pause=8)
check("10 more come", find(id="more", wait=0) is None and len(names()) > 2)
shot("more-came")
tap(id="tab_you")
left = names()
tap(id="tab_world")
for _ in range(14):   # down to an infographic of Our World in Data
    if any(has(n, id="meta", text="Our World in Data") for n in nodes()):
        break
    box = find(id="list_world")
    x, y = middle(box)
    shell(f"input swipe {x} {y + 250} {x} {y - 250} 500")
    time.sleep(1)
shot("scrolled")
tap(id="meta", text="Our World in Data", pause=6)
shot("chart")
box = find(id="list_world")
x, y = middle(box)
shell(f"input swipe {x} {y + 300} {x} {y - 300} 600")
time.sleep(1)
shot("chart-lower")
tap(says="infographic", pause=4)
check("the chart opens on the full screen", "ZoomActivity" in front())
shot("zoom")
whole = (OUT / f"{shots:02}-zoom.png").read_bytes()
def fingers(line):
    shell(f"printf 'type= raw events\\ncount= 1\\nspeed= 1.0\\nstart data >>\\n{line}\\n' > /sdcard/m.txt; monkey -f /sdcard/m.txt 1")
    time.sleep(1)


fingers("Tap(500,1100,30)\\nUserWait(60)\\nTap(500,1100,30)")
shot("zoomed")
check("a double tap zooms", (OUT / f"{shots:02}-zoomed.png").read_bytes() != whole)   # ZoomTest pinches
home()

tap(id="tab_you")
check("For you is where it was left", bool(set(left) & set(names())))   # Android 14 goes back to the top of the list
tap(id="refresh", pause=0)
shot("refreshing")
time.sleep(6)
check("refresh ends", find(id="refresh", wait=20) is not None)

shell(f"am start -W -n {APP}/.SettingsActivity")
time.sleep(2)
shot("settings")
bar = find(id="ground")
a, b, c, d = map(int, re.findall(r"\d+", bar.get("bounds")))
shell(f"input swipe {(a + c) // 2} {(b + d) // 2} {a + 5} {(b + d) // 2} 500")
time.sleep(1)
print([n.get("text") for n in nodes() if has(n, id="percent") or has(n, id="status")])
tap(text="back up votes", pause=4)
check("the backup asks where to", "documentsui" in front().lower())
shot("backup")
home()
shot("transparent")

# Mobile data with Data saver on, as Android treats a widget that nobody has opened in a while
def saver(on):
    shell(f"cmd netpolicy set restrict-background {str(on).lower()}")
    time.sleep(2)


TIME = r"^(Claude's list|Checked).*\d:\d\d"
shell("svc wifi disable")
time.sleep(8)
print("network:", re.findall(r"Active default network: .*", shell("dumpsys connectivity")), "metered", shell("dumpsys netpolicy | grep -i -m3 'metered ifaces'"))
tap(id="refresh", pause=15)
check("refresh works on mobile data", re.match(TIME, time_shown()))
saver(True)
tap(id="refresh", pause=12)
shot("data-saver")
print("with Data saver:", time_shown())
check("Data saver: refreshed, or said so", re.match(TIME + "|^Data saver", time_shown()))
if "Data saver" in time_shown():
    tap(id="time", pause=5)
    print("in front:", front())
    shot("allow")
    check("a tap leads to the phone's own switch", "settings" in front().lower())
    shell(f"cmd netpolicy add restrict-background-whitelist $(pm list packages -U {APP} | sed 's/.*uid://')")
    home()
    tap(id="refresh", pause=15)
    check("once allowed, refresh works with Data saver on", re.match(TIME, time_shown()))
saver(False)
shell("svc data disable")
time.sleep(5)
tap(id="refresh", pause=12)
shot("no-network")
check("no network: said so", time_shown() == "No connection")
tap(id="saved")
check("the saved story is there without a network", len(names()) == 1)
shot("saved-offline")
tap(id="tab_you")
shell("svc data enable; svc wifi enable")
time.sleep(25)
check("back on its own once there is a network", re.match(TIME, time_shown()))

# The other way for taps, for a phone that lets no receiver open pages
adb("root")
time.sleep(4)
state = f"/data/data/{APP}/files/state.json"
shell(f"sed -i 's/\"viaActivity\":false/\"viaActivity\":true/; s/\"past\":\\[\\]/\"past\":[\"x\"]/' {state}; kill $(pidof {APP})")
time.sleep(2)
print("by activity:", "viaActivity\":true" in shell(f"cat {state}"))
shell(f"rm /data/data/{APP}/files/voice.json*; logcat -c")
tap(id="tab_today")
tap(says="read the briefing aloud", pause=8)
check("without a recording, the phone's voice reads", "read by the phone" in shell("logcat -d -s Feed:*") and player()[2])
tap(says="close the player")
tap(id="tab_you")
check("new stories say so", find(id="meta", text="^New", wait=5) is not None)
shot("new")
tap(id="tab_land")
tap(id="head", pause=3)
check("by activity, a tap unfolds", button(id="read") is not None)
shot("by-activity")
tap(id="read", pause=5)
check("by activity, Read opens a page", "launcher" not in front().lower() and APP not in front())
home()

log = adb("logcat", "-d")
(OUT / "log.txt").write_text(log)
check("no crash", "FATAL EXCEPTION" not in log or APP not in log[log.find("FATAL EXCEPTION"):][:600])
check("the Home screen accepts the widget", not re.search(r"Error inflating AppWidget|RemoteViews for widget update exceeds|Binary XML.*feed", log))
print("\n".join(re.findall(r".*(?:AppWidgetHostView|RemoteViews|Feed  ).*", log)[-20:]))
if failed:
    sys.exit("FAILED: " + "; ".join(failed))
