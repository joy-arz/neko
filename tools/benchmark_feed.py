"""Run on a dedicated device with the benchmark APK and a selected folder.

Start on the first of at least 201 indexed items. Use 1080p H.264 videos for
latency comparisons. The benchmark advances the saved feed position.
"""
import argparse
import csv
import statistics
import math
import os
import re
import shlex
import subprocess
import tempfile
import time

PACKAGE = "dev.localreels.app"
MARKER = re.compile(r"page=(\d+) video=(true|false) uptime=(\d+) touch=(\d+) processStart=(\d+) primed=(\d+)")


def report_stages(graphics):
    # Android retains only a recent ring buffer. Keep these timings separate
    # from the full-run jank counters, and ignore incomplete or flagged rows.
    rows = []
    for block in graphics.split("---PROFILEDATA---")[1::2]:
        for row in csv.DictReader(block.strip().splitlines()):
            if row.get("Flags") != "0":
                continue
            rows.append(row)
    for name, start, end in (
        ("Vsync delay", "IntendedVsync", "Vsync"),
        ("UI work", "HandleInputStart", "SyncQueued"),
        ("Render queue", "SyncQueued", "SyncStart"),
        ("Render and present", "SyncStart", "FrameCompleted"),
    ):
        times = []
        for row in rows:
            try:
                first, last = int(row[start]), int(row[end])
            except (KeyError, TypeError, ValueError):
                continue
            if 0 < first <= last < 2**63 - 1:
                times.append((last - first) / 1e6)
        if times:
            print(f"{name} median {statistics.median(times):.2f} ms ({len(times)} recent frames)")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("serial")
    parser.add_argument("--swipes", type=int, default=200)
    parser.add_argument("--library-control", action="store_true",
                        help="Run the gestures on the already open text-only Library list")
    parser.add_argument("--pause-ms", type=int, default=250,
                        help="Delay between gestures, excluding the 144 ms drag")
    args = parser.parse_args()
    if args.pause_ms < 0:
        parser.error("--pause-ms cannot be negative")
    if args.swipes < 1:
        parser.error("--swipes must be positive")

    def adb(*parts):
        return subprocess.check_output(["adb", "-s", args.serial, *parts], text=True).strip()

    def shell(*parts):
        return adb("shell", shlex.join(parts))

    def markers():
        pid = shell("pidof", PACKAGE)
        log = adb("logcat", "-d", "--pid", pid, "-s", "ReelsFrame:I", "*:S")
        return MARKER.findall(log)

    def memory():
        data = shell("dumpsys", "meminfo", PACKAGE)
        match = re.search(r"TOTAL(?: PSS:)?\s+(\d+)", data)
        if not match:
            raise RuntimeError(f"App memory unavailable. Check for a process exit. {data[:200]}")
        return int(match[1])

    if args.library_control:
        screen = adb("exec-out", "uiautomator", "dump", "/dev/tty")
        if f'package="{PACKAGE}"' not in screen or 'text="Open feed"' not in screen:
            raise SystemExit("Open the indexed Library list before running the control.")
    else:
        shell("am", "force-stop", PACKAGE)
        print(shell("am", "start", "-W", "-n", PACKAGE + "/.MainActivity", "--ez", "benchmarkStart", "true"), flush=True)
        for _ in range(40):
            records = markers()
            if records:
                break
            time.sleep(.25)
        else:
            raise SystemExit("No first-frame marker. Check the indexed folder and benchmark build.")
        page, video, now, _, start, _ = records[0]
        print(f"First page {page}, video={video}, process start to frame {int(now)-int(start)} ms")
        first_page = int(page)
        if video != "true":
            raise SystemExit("Start on a video to measure video startup.")
        timing = adb("logcat", "-d", "-s", "ActivityTaskManager:I", "*:S")
        launches = [line for line in timing.splitlines() if f"Fully drawn {PACKAGE}/" in line]
        if launches:
            print(launches[-1])
    width, height = map(int, re.findall(r"(\d+)x(\d+)", shell("wm", "size"))[-1])

    def swipe_batch(count):
        lines = ["type= raw events", f"count= {count * 18}", "speed= 1.0", "start data >>"]
        for _ in range(count):
            for step in range(9):
                action = 0 if step == 0 else 1 if step == 8 else 2
                y = round(height * (.84 - .73 * step / 8))
                lines.append(f"DispatchPointer(0,{step*18},{action},{width//2},{y},1,1,0,1,1,0,0)")
                lines.append("UserWait(18)" if step < 8 else f"UserWait({args.pause_ms})")
        with tempfile.NamedTemporaryFile(mode="w", suffix=".script") as script:
            script.write("\n".join(lines) + "\n")
            script.flush()
            remote = "/data/local/tmp/" + os.path.basename(script.name)
            adb("push", script.name, remote)
            try:
                result = shell("monkey", "-v", "-p", PACKAGE, "-f", remote, "1")
                if "Events injected:" not in result or "aborted" in result.lower():
                    raise RuntimeError(result)
            finally:
                shell("rm", "-f", remote)

    time.sleep(2)
    shell("dumpsys", "gfxinfo", PACKAGE, "reset")
    print(f"Initial PSS {memory()} KiB", flush=True)
    def run_batches():
        for offset in range(0, args.swipes, 50):
            count = min(50, args.swipes-offset)
            swipe_batch(count)
            print(f"After {offset+count} gestures PSS {memory()} KiB", flush=True)
        time.sleep(1)

    if args.library_control:
        run_batches()
    else:
        with tempfile.TemporaryFile(mode="w+") as output:
            recorder = subprocess.Popen(["adb", "-s", args.serial, "logcat", "--pid", shell("pidof", PACKAGE),
                                         "-s", "ReelsFrame:I", "*:S"], stdout=output)
            try:
                run_batches()
            finally:
                recorder.terminate()
                recorder.wait()
            output.seek(0)
            records = MARKER.findall(output.read())
        samples = {}
        last_page = first_page
        pages = set()
        primed = set()
        for page, video, now, touch, _, primed_at in records:
            if int(touch) and int(now) >= int(touch):
                last_page = int(page)
                if last_page <= first_page or last_page in pages:
                    continue
                pages.add(last_page)
                if video == "true":
                    if 0 < int(primed_at) < int(touch):
                        primed.add(last_page)
                    samples[last_page] = int(now) - int(touch)
        values = sorted(samples.values())
        print(f"Unique destination pages with ready media: {len(pages)} of {args.swipes}")
        print(f"Last ready page {last_page}, expected {first_page + args.swipes}")
        print(f"Video destinations with initial seek completed before touch-down: {len(primed)}")
        if values:
            print(f"Video observations {len(values)}, p50 {values[(len(values)-1)//2]} ms, "
                  f"p95 {values[math.ceil(.95*len(values))-1]} ms, max {max(values)} ms, "
                  f"under 400 ms {sum(v < 400 for v in values)}/{len(values)}")
    graphics = shell("dumpsys", "gfxinfo", PACKAGE, "framestats")
    report_stages(graphics)
    frames = re.search(r"Total frames rendered: (\d+)", graphics)
    janky = re.search(r"Janky frames: (\d+)", graphics)
    if frames and janky and int(frames[1]):
        print(f"On-time UI frames {100 * (1 - int(janky[1]) / int(frames[1])):.2f}%")
    summary = graphics.split("---PROFILEDATA---", 1)[0]
    print("\n".join(line for line in summary.splitlines() if any(
        word in line for word in ("Total frames rendered", "Janky frames:", "percentile:"))))


if __name__ == "__main__":
    main()
