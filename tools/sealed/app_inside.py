"""Runs inside the seal for `sealed.py app`: starts a virtual screen, has feature_test.py drive
InvMgr through its features, then starts InvMgr again with Voice Command on and a recording in
place of the microphone, presses the microphone button and lets it listen.

    app_inside.py <results folder> <recording.wav> <command that starts InvMgr...>

SEALED_VMTEST names the folder holding feature_test.py and drive_x.py, which need python-xlib on
PYTHONPATH. Exits 0 when the feature test passed and Voice Command's speech model was loaded, and 3
otherwise: a run in which the app did not get that far proves less about what it would send.
"""
import os
import subprocess
import sys
import time

OUT, RECORDING, LAUNCH = sys.argv[1], sys.argv[2], sys.argv[3:]
VMTEST = os.environ["SEALED_VMTEST"]
DISPLAY = ":99"
LISTEN_SECONDS = 45
# The microphone button's border, the last button on the top bar, as Drive.java finds it.
BUTTON_BORDER = (0x55, 0x55, 0x55)
TOP_BAR_ROW = 20

os.makedirs(OUT, exist_ok=True)
screen = subprocess.Popen(["Xvfb", DISPLAY, "-screen", "0", "2560x1440x24", "-nolisten", "tcp"],
                          stdout=open(os.path.join(OUT, "xvfb.log"), "w"), stderr=subprocess.STDOUT)
for _ in range(150):
    if os.path.exists("/tmp/.X11-unix/X99"):
        break
    time.sleep(0.1)
os.environ.update(DISPLAY=DISPLAY, XDRIVE_DISPLAY=DISPLAY)

features = subprocess.run([sys.executable, os.path.join(VMTEST, "feature_test.py"), "x",
                           os.path.join(OUT, "features")] + LAUNCH).returncode
print(f"sealed: the feature test ended with {features}", flush=True)

sys.path.insert(0, VMTEST)
import drive_x as drv  # noqa: E402  (connects to the screen as it loads)

settings = os.path.join(drv.DATA, "settings.txt")
kept = []
if os.path.exists(settings):
    kept = [l for l in open(settings).read().splitlines() if not l.startswith("voiceCommand=")]
with open(settings, "w") as f:
    f.write("\n".join(kept + ["voiceCommand=true"]) + "\n")

# The same property netwatch-app/run-app.sh gives the jar, set this way so it reaches any launcher.
os.environ["JAVA_TOOL_OPTIONS"] = "-Dinvmgr.voiceFeed=" + RECORDING
app = drv.start(LAUNCH, os.path.join(OUT, "voice-app.log"))
deadline = time.time() + 90
while time.time() < deadline and not ("android false" in drv.log_text(app) and drv.app_titles()):
    time.sleep(0.5)
time.sleep(1.5)
drv.fill_screen()
time.sleep(3)
shot = drv.shot()
right = max((x for x in range(shot.width) if shot.getpixel((x, TOP_BAR_ROW)) == BUTTON_BORDER), default=-1)
if right >= 0:
    drv.click(right - 13, TOP_BAR_ROW)
    print(f"sealed: pressed the microphone button at ({right - 13}, {TOP_BAR_ROW})", flush=True)
    time.sleep(LISTEN_SECONDS)
drv.shot().save(os.path.join(OUT, "voice-listening.png"))
listened = "InvMgr: Voice Command recording" in drv.log_text(app)
print("sealed: Voice Command " + ("loaded its speech model and listened" if listened
                                  else "never loaded its speech model"), flush=True)
drv.stop(app)
screen.terminate()
screen.wait()
sys.exit(0 if features == 0 and listened else 3)
