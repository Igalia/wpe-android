"""What tools/pgo/train and tools/pgo/measure share: the device, the server of the pages, and how the app opens them.

The pages come from build/pgo/www (tools/pgo/fetch-benchmarks). They post their scores and events as JSON to /result
and /event. The server runs either on the host, reached from the device over `adb reverse`, or on the device itself
(device-httpd.sh under toybox nc) for hosts whose adb server cannot reach this script: adb reverse connects to the
adb server's host, which is another machine than a container that uses it.
"""

import hashlib
import io
import json
import os
import re
import shlex
import subprocess
import sys
import threading
import time
import xml.etree.ElementTree as ElementTree
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer

ROOT_DIR = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
WWW_DIR = os.path.join(ROOT_DIR, "build", "pgo", "www")
DEVICE_DIR = "/data/local/tmp/pgo"
HTTPD_SCRIPT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "device-httpd.sh")


def stop(message):
    sys.exit("%s: %s" % (os.path.basename(sys.argv[0]), message))


def log(message):
    print("%s %s" % (time.strftime("%H:%M:%S"), message), flush=True)


class Device:
    def __init__(self, serial, package):
        self.adb = ["adb"] + (["-s", serial] if serial else [])
        self.package = package

    def run(self, *args, check=True):
        result = subprocess.run(self.adb + list(args), stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        if check and result.returncode != 0:
            stop("adb %s failed: %s" % (" ".join(args), result.stdout.decode(errors="replace").strip()))
        return result.stdout.decode(errors="replace").strip()

    def shell(self, *args, check=True):
        # adb joins the arguments into one command line for the device's shell: quote them for it.
        return self.run("shell", " ".join(shlex.quote(a) for a in args), check=check)

    def run_as(self, *args, check=True):
        return self.shell("run-as", self.package, *args, check=check)

    def screen_size(self):
        match = re.search(r"(\d+)x(\d+)", self.shell("wm", "size").splitlines()[-1])
        return int(match.group(1)), int(match.group(2))

    def swipe(self, up):
        # A fling: a quick swipe over half the screen's height.
        width, height = self.screen_size()
        top, bottom = height * 3 // 10, height * 3 // 4
        start, end = (bottom, top) if up else (top, bottom)
        self.shell("input", "swipe", str(width // 2), str(start), str(width // 2), str(end), "120", check=False)

    def launch(self):
        component = self.shell("cmd", "package", "resolve-activity", "--brief", "-a", "android.intent.action.MAIN",
                               "-c", "android.intent.category.LAUNCHER", self.package).splitlines()[-1]
        if "/" not in component:
            stop("%s has no launcher activity" % self.package)
        output = self.shell("am", "start", "-W", "-a", "android.intent.action.MAIN", "-c",
                            "android.intent.category.LAUNCHER", "-n", component)
        match = re.search(r"TotalTime: (\d+)", output)
        return int(match.group(1)) if match else None

    def ui_nodes(self):
        dump = DEVICE_DIR + "/ui.xml"
        # uiautomator leaves the last dump in place when it fails: never read an old one.
        self.shell("rm", "-f", dump, check=False)
        self.shell("uiautomator", "dump", dump, check=False)
        xml = self.shell("cat", dump, check=False)
        if not xml.startswith("<?xml"):
            return []
        return ElementTree.fromstring(xml).iter("node")


# The sensors of Android's thermal service that say how hot the device runs (names as on Pixel phones; those that a
# device does not have are left out), and the battery's, which every device has.
THERMAL_SENSORS = {"BIG": "cpu_big", "MID": "cpu_mid", "LITTLE": "cpu_little", "G3D": "gpu", "VIRTUAL-SKIN": "skin",
                   "battery": "battery"}


def thermal(device):
    """The throttling status of the thermal service (0: none) and the temperatures of THERMAL_SENSORS, in °C."""
    state = {}
    section = False
    for line in device.shell("dumpsys", "thermalservice", check=False).splitlines():
        if line.startswith("Thermal Status:") and "status" not in state:
            state["status"] = int(line.split(":")[1])
        elif line.startswith("Current temperatures from HAL"):
            section = True
        elif section and not line.startswith(("\t", " ")):
            section = False
        elif section:
            match = re.search(r"mValue=([-\d.]+), mType=-?\d+, mName=([\w-]+)", line)
            if match and match.group(2) in THERMAL_SENSORS and THERMAL_SENSORS[match.group(2)] not in state:
                state[THERMAL_SENSORS[match.group(2)]] = round(float(match.group(1)), 1)
    return state


def center(bounds):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", bounds))
    return str((x1 + x2) // 2), str((y1 + y2) // 2)


class Opener:
    """Opens a page in the app: with a VIEW intent, or by typing its address in the app's address field, for apps
    that do not handle VIEW intents."""

    def __init__(self, device, mode):
        self.device = device
        self.mode = mode

    def open(self, url):
        device = self.device
        if self.mode == "intent":
            # The same application id each time, so that browsers like Chrome load the page in the tab they opened
            # for the last one instead of opening a tab for each.
            device.shell("am", "start", "-a", "android.intent.action.VIEW", "-d", url, "--es",
                         "com.android.browser.application_id", "org.wpewebkit.pgo", device.package)
            return
        field = None
        deadline = time.monotonic() + 30
        while not field and time.monotonic() < deadline:
            field = next((n for n in device.ui_nodes()
                          if n.get("class") == "android.widget.EditText" and n.get("package") == device.package),
                         None)
            if not field:
                time.sleep(1)
        if not field:
            stop("cannot find the address field of %s" % device.package)
        device.shell("input", "tap", *center(field.get("bounds")))
        time.sleep(0.5)
        device.shell("input", "keyevent", "KEYCODE_MOVE_END", *(["KEYCODE_DEL"] * 250))
        device.shell("input", "text", url)
        device.shell("input", "keyevent", "KEYCODE_ENTER")


class Results:
    """What the pages post: their scores by label, and their events."""

    def __init__(self):
        self.condition = threading.Condition()
        self.scores = {}
        self.events = []

    def add(self, path, payload):
        if path == "/result":
            log("%s: %s %s" % (payload.get("label"), payload.get("benchmark"), payload.get("score")))
            with self.condition:
                self.scores[payload.get("label")] = payload
                self.condition.notify_all()
        elif path == "/event":
            self.events.append(payload)
            log("%s: %s %s" % (payload.get("label"), payload.get("event"),
                               {k: v for k, v in payload.items() if k not in ("label", "event")}))

    def wait(self, label, timeout, tick=None, interval=3):
        """Waits for the score of label, calling tick() every interval seconds meanwhile."""
        deadline = time.monotonic() + timeout
        while True:
            self.poll()
            with self.condition:
                remaining = deadline - time.monotonic()
                if label in self.scores or remaining <= 0:
                    return self.scores.get(label)
                self.condition.wait(min(interval, remaining))
            if tick:
                tick()

    def poll(self):
        pass


class Handler(SimpleHTTPRequestHandler):
    def __init__(self, results, *args, **kwargs):
        self.results = results
        super().__init__(*args, directory=WWW_DIR, **kwargs)

    def log_message(self, format, *args):
        pass

    def end_headers(self):
        self.send_header("Accept-Ranges", "bytes")
        super().end_headers()

    def send_head(self):
        # Media players ask for ranges to seek, and for the end of a WebM file, where its index is. WebKit takes any
        # answer to a range but 206 as an error, and SimpleHTTPRequestHandler answers 200 with the whole file.
        match = re.fullmatch(r"bytes=(\d+)-(\d*)", self.headers.get("Range", "").strip())
        path = self.translate_path(self.path)
        if not match or not os.path.isfile(path):
            return super().send_head()
        size = os.path.getsize(path)
        first = int(match.group(1))
        last = min(int(match.group(2)), size - 1) if match.group(2) else size - 1
        if first > last:
            self.send_response(416)
            self.send_header("Content-Range", "bytes */%d" % size)
            self.send_header("Content-Length", "0")
            self.end_headers()
            return None
        with open(path, "rb") as f:
            f.seek(first)
            body = f.read(last - first + 1)
        self.send_response(206)
        self.send_header("Content-Type", self.guess_type(path))
        self.send_header("Content-Range", "bytes %d-%d/%d" % (first, last, size))
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        return io.BytesIO(body)

    def do_POST(self):
        length = int(self.headers.get("Content-Length", 0))
        try:
            payload = json.loads(self.rfile.read(length))
        except ValueError:
            self.send_error(400)
            return
        self.results.add(self.path, payload)
        self.send_response(204)
        self.end_headers()


class HostServer(Results):
    """Serves the pages from this script, to the device over adb reverse."""

    def __init__(self, device, port):
        super().__init__()
        self.device = device
        self.port = port
        self.server = ThreadingHTTPServer(("127.0.0.1", port), partial(Handler, self))
        self.started = False

    def start(self):
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.started = True
        self.device.run("reverse", "tcp:%d" % self.port, "tcp:%d" % self.port)

    def stop(self):
        self.device.run("reverse", "--remove", "tcp:%d" % self.port, check=False)
        # shutdown() waits for serve_forever() to end, so it would never return if the server did not start.
        if self.started:
            self.server.shutdown()


def www_stamp():
    digest = hashlib.sha256()
    for root, dirs, files in os.walk(WWW_DIR):
        dirs.sort()
        for f in sorted(files):
            path = os.path.join(root, f)
            digest.update(("%s %d\n" % (os.path.relpath(path, WWW_DIR), os.path.getsize(path))).encode())
    with open(HTTPD_SCRIPT, "rb") as f:
        digest.update(f.read())
    return digest.hexdigest()


class DeviceServer(Results):
    """Serves the pages from the device: build/pgo/www is copied there (again when it changes), and the scores and
    events the pages post come back through a file the script reads."""

    def __init__(self, device, port):
        super().__init__()
        self.device = device
        self.port = port
        self.process = None
        self.posts = DEVICE_DIR + "/posts.jsonl"
        self.lines_read = 0

    def start(self):
        device = self.device
        stamp = www_stamp()
        if device.shell("cat", DEVICE_DIR + "/www.stamp", check=False) != stamp:
            log("copying %s to the device" % WWW_DIR)
            device.shell("rm", "-rf", DEVICE_DIR + "/www")
            device.shell("mkdir", "-p", DEVICE_DIR)
            device.run("push", WWW_DIR, DEVICE_DIR + "/www")
            device.run("push", HTTPD_SCRIPT, DEVICE_DIR + "/httpd.sh")
            device.shell("sh", "-c", "echo %s > %s/www.stamp" % (stamp, DEVICE_DIR))
        device.shell("rm", "-f", self.posts)
        device.shell("touch", self.posts)
        # The server lives as long as this adb shell.
        command = "toybox nc -L -p %d sh %s/httpd.sh %s/www %s" % (self.port, DEVICE_DIR, DEVICE_DIR, self.posts)
        self.process = subprocess.Popen(self.device.adb + ["shell", command], stdout=subprocess.DEVNULL,
                                        stderr=subprocess.DEVNULL)
        for _ in range(20):
            time.sleep(0.5)
            answer = device.run("shell", "printf 'HEAD / HTTP/1.0\\r\\n\\r\\n' | toybox nc -w 2 127.0.0.1 %d | head -1"
                                % self.port, check=False)
            if answer.startswith("HTTP/1.0"):
                return
        stop("the server on the device does not answer on port %d" % self.port)

    def stop(self):
        if self.process:
            self.process.terminate()
            self.process.wait()
        self.device.shell("pkill", "-f", "nc -L -p %d " % self.port, check=False)

    def poll(self):
        lines = self.device.shell("cat", self.posts, check=False).splitlines()
        for line in lines[self.lines_read:]:
            self.lines_read += 1
            path, _, body = line.partition(" ")
            try:
                self.add(path, json.loads(body))
            except ValueError:
                continue


def make_server(device, port, on_device):
    return DeviceServer(device, port) if on_device else HostServer(device, port)
