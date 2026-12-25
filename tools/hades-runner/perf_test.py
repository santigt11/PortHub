#!/usr/bin/env python3
"""Prueba automática de rendimiento de Hades (PortHub).

Cierra Hades, lo lanza desde cero, navega sola hasta una partida, mantiene una
secuencia fija de entradas y muestrea rendimiento durante N segundos. Al acabar
cierra Hades y guarda crudo + resumen + capturas en la carpeta de salida.

Uso:
  python3 perf_test.py --label radv_cold --duration 90
  python3 perf_test.py --label samsung_cold --duration 90 --expect system

No cambia el driver seleccionado en PortHub; lo detecta por logcat y lo indica.
"""
import argparse
import io
import os
import re
import statistics
import subprocess
import sys
import time
import datetime
from pathlib import Path

try:
    from PIL import Image
except Exception as e:
    sys.exit("Falta PIL en el host: %s" % e)

HADES_PKG = os.environ.get("HADES_PKG", "dev.porthub.hades")
if "HADES_ACTIVITY" in os.environ:
    HADES_ACTIVITY = os.environ["HADES_ACTIVITY"]
elif HADES_PKG == "dev.porthub.hadesprobe":
    HADES_ACTIVITY = "dev.porthub.hadesprobe/.GameActivity"
else:
    # El runner del juego no exporta GameActivity; entra por SetupActivity (LAUNCHER).
    HADES_ACTIVITY = "%s/dev.porthub.hadesprobe.SetupActivity" % HADES_PKG
REMOTE_DIR = "/data/local/tmp/hades_perf"
DRIVER_NAMES = {
    "fb3e499f9f15ace690423a983f07cb40d7288384895f64a286ba75aed141f216": "RADV 1fb017b",
    "204e0201bc70b0476fa134ab642071e79d1a943b07af0434478179406de28a8f": "RADV cc87fdf",
}

SAMPLE_SH = r'''#!/system/bin/sh
# Muestreador de rendimiento de Hades. Uso: sample.sh PID LAYER DURACION
PID=$1
LAYER=$2
DUR=$3
END=$(( $(date +%s) + DUR ))
snap_threads() {
  tag=$1
  echo "THS $tag $(date +%s%N)"
  for t in /proc/$PID/task/*/stat; do
    [ -r "$t" ] || continue
    read -r line < "$t" 2>/dev/null || continue
    echo "TH $tag $line"
  done
}
snap_threads 0
echo "THERM_START"
dumpsys thermalservice 2>/dev/null | grep -a -E 'Thermal Status|mName=(SKIN|AP)' | head -8
i=0
while [ "$(date +%s)" -lt "$END" ]; do
  if [ ! -r /proc/$PID/stat ]; then echo DEAD; break; fi
  echo "T $(date +%s%N)"
  echo "P $(cat /proc/$PID/stat 2>/dev/null)"
  echo "G $(cat /sys/kernel/gpu/gpu_busy 2>/dev/null) $(cat /sys/kernel/gpu/gpu_clock 2>/dev/null)"
  CUR=""; MAX=""
  for c in 0 1 2 3 4 5 6 7 8 9; do
    d=/sys/devices/system/cpu/cpu$c/cpufreq
    CUR="$CUR $(cat $d/scaling_cur_freq 2>/dev/null)"
    MAX="$MAX $(cat $d/scaling_max_freq 2>/dev/null)"
  done
  echo "F$CUR"
  echo "M$MAX"
  if [ $((i % 4)) -eq 0 ]; then
    echo "B $(dumpsys battery 2>/dev/null | grep temperature | head -1)"
  fi
  if [ $((i % 8)) -eq 0 ]; then
    echo "TOP $(dumpsys activity activities 2>/dev/null | grep -m1 topResumedActivity)"
  fi
  if [ $((i % 2)) -eq 0 ]; then
    echo "LAT_T $(date +%s%N)"
    echo "LAT"
    dumpsys SurfaceFlinger --latency "$LAYER" 2>/dev/null
  fi
  sleep 0.5
  i=$((i + 1))
done
snap_threads 1
echo "THERM_END"
dumpsys thermalservice 2>/dev/null | grep -a -E 'Thermal Status|mName=(SKIN|AP)' | head -8
echo DONE
'''

# Secuencia fija de juego: dash hacia arriba y luego hacia abajo, en bucle.
# Stick izquierdo del perfil estándar en pantalla 2340x1080: centro (632, 896), radio ~130 px.
# A = dash (botón inferior; KEYCODE_BUTTON_A / Enter). Mantener la dirección mientras se pulsa A.
INPUT_SH = r'''#!/system/bin/sh
# Entradas fijas de juego. Uso: input.sh DURACION
DUR=$1
END=$(( $(date +%s) + DUR ))
# Las coordenadas son las de la captura horizontal de este teléfono (2340x1080).
CX=632; CY=896; DY=85
while [ "$(date +%s)" -lt "$END" ]; do
  for sign in -1 1; do
    Y=$((CY + sign * DY))
    input motionevent DOWN "$CX" "$CY"
    input motionevent MOVE "$CX" "$Y"
    sleep 0.12
    input keyevent KEYCODE_BUTTON_A
    sleep 0.48
    input motionevent UP "$CX" "$Y"
    sleep 0.10
  done
done
'''

# Variante para la app de depuración sin overlay táctil: D-pad mantenido + botón A.
INPUT_KB_SH = r'''#!/system/bin/sh
# Entradas de mando para la app de depuración. Uso: input.sh DURACION
DUR=$1
END=$(( $(date +%s) + DUR ))
while [ "$(date +%s)" -lt "$END" ]; do
  for key in KEYCODE_DPAD_UP KEYCODE_DPAD_DOWN; do
    input keyevent --longpress "$key" &
    HOLD=$!
    sleep 0.15
    input keyevent KEYCODE_BUTTON_A
    wait "$HOLD"
    sleep 0.15
  done
done
'''

class Device:
    def __init__(self, serial):
        self.serial = serial

    def adb(self, *args, timeout=30, check=False):
        cmd = ["adb"]
        if self.serial:
            cmd += ["-s", self.serial]
        cmd += list(args)
        r = subprocess.run(cmd, capture_output=True, timeout=timeout)
        if check and r.returncode != 0:
            raise RuntimeError("adb %s: %s" % (" ".join(args), r.stderr.decode("utf-8", "replace").strip()))
        return r

    def sh(self, cmd, timeout=30):
        return self.adb("shell", cmd, timeout=timeout).stdout.decode("utf-8", "replace")

    def screencap(self):
        r = self.adb("exec-out", "screencap", "-p", timeout=20)
        if r.returncode != 0 or not r.stdout:
            return None
        return r.stdout

def detect_serial(arg):
    if arg:
        return arg
    out = subprocess.check_output(["adb", "devices"]).decode()
    for line in out.splitlines()[1:]:
        parts = line.split()
        if len(parts) >= 2 and parts[1] == "device":
            return parts[0]
    sys.exit("No hay dispositivo ADB conectado")

def unlock(dev):
    dev.sh("input keyevent KEYCODE_WAKEUP; sleep 0.5")
    lock = dev.sh("dumpsys window 2>/dev/null | grep -m1 mDreamingLockscreen")
    if "mDreamingLockscreen=true" in lock:
        dev.sh("input swipe 1170 2000 1170 500 150; sleep 1; cmd statusbar collapse 2>/dev/null; sleep 0.5")

def close_hades(dev, clean=True):
    if clean:
        # Home dispara onPause: el runner pide al hilo del motor guardar cachés.
        dev.sh("input keyevent KEYCODE_HOME; sleep 2")
        # Esperar a que Hades deje de ser la actividad en primer plano antes de parar el proceso;
        # un force-stop en primer plano deja el driver personalizado marcado como fallido.
        for _ in range(10):
            top = dev.sh("dumpsys activity activities 2>/dev/null | grep -m1 topResumedActivity")
            if HADES_PKG not in top:
                break
            time.sleep(1)
    dev.sh("am force-stop %s; sleep 1" % HADES_PKG)
    if HADES_PKG == "dev.porthub.hadesprobe":
        # El probe es debuggable: quitar el bloqueo del driver que deja un cierre no limpio.
        dev.sh('run-as %s rm -f files/porthub_driver_failed files/porthub_starting files/porthub_driver_status 2>/dev/null' % HADES_PKG)

def scene_stats(png_bytes):
    """Métricas de pantalla: barra roja, logo blanco del título y brillo central."""
    if not png_bytes:
        return 0.0, 0.0, 0.0
    try:
        im = Image.open(io.BytesIO(png_bytes)).convert("RGB")
    except Exception:
        return 0.0, 0.0, 0.0
    w, h = im.size
    px = im.load()
    red = n = white = wn = 0
    for y in range(int(h * 0.88), int(h * 0.98), 2):
        for x in range(int(w * 0.03), int(w * 0.25), 2):
            r, g, b = px[x, y]
            n += 1
            if r > 100 and r > g * 1.8 and r > b * 1.8:
                red += 1
    for y in range(int(h * 0.15), int(h * 0.40), 3):
        for x in range(int(w * 0.10), int(w * 0.45), 3):
            r, g, b = px[x, y]
            wn += 1
            if r > 200 and g > 200 and b > 200:
                white += 1
    total = cnt = 0
    for y in range(int(h * 0.2), int(h * 0.8), 4):
        for x in range(int(w * 0.2), int(w * 0.8), 4):
            r, g, b = px[x, y]
            total += (r + g + b) / 3
            cnt += 1
    return (red / n if n else 0.0), (white / wn if wn else 0.0), (total / cnt if cnt else 0.0)

def red_fraction(png_bytes):
    red, _, _ = scene_stats(png_bytes)
    return red, (2340, 1080)

def parse_pid_stat(text):
    m = re.search(r'\)\s+(.*)$', text)
    if not m:
        return None
    toks = m.group(1).split()
    if len(toks) < 13:
        return None
    try:
        return int(toks[11]) + int(toks[12])
    except Exception:
        return None

def parse_thread_stat(text):
    """Devuelve (tid, comm, ticks) de una línea de /proc/<pid>/task/<tid>/stat."""
    m = re.match(r'^(\d+) \((.*)\) (.*)$', text.strip())
    if not m:
        return None
    toks = m.group(3).split()
    if len(toks) < 13:
        return None
    try:
        return int(m.group(1)), m.group(2), int(toks[11]) + int(toks[12])
    except Exception:
        return None

def parse_samples(path):
    lines = Path(path).read_text(errors="replace").splitlines()
    T = []
    P = []
    G = []
    F = []
    M = []
    B = []
    LAT = []
    TH0 = {}
    TH1 = {}
    TH0_T = None
    TH1_T = None
    therm_start = []
    therm_end = []
    top_lines = []
    dead = False
    therm_mode = None
    i = 0
    def is_thermal(l):
        s = l.lstrip()
        return s.startswith("Thermal Status") or s.startswith("Temperature")
    while i < len(lines):
        l = lines[i]
        if l == "THERM_START":
            therm_mode = "start"; i += 1; continue
        if l == "THERM_END":
            therm_mode = "end"; i += 1; continue
        if l == "DONE":
            break
        if l == "DEAD":
            dead = True; i += 1; continue
        if therm_mode is not None:
            if is_thermal(l):
                (therm_start if therm_mode == "start" else therm_end).append(l.strip())
                i += 1
                continue
            therm_mode = None
        if l.startswith("T "):
            try: T.append(int(l.split()[1]) / 1e9)
            except Exception: pass
        elif l.startswith("P "):
            v = parse_pid_stat(l[2:])
            if v is not None and T: P.append((T[-1], v))
        elif l.startswith("G "):
            parts = l.split()
            if T:
                b = int(parts[1]) if len(parts) > 1 and parts[1].isdigit() else None
                c = int(parts[2]) if len(parts) > 2 and parts[2].isdigit() else None
                G.append((T[-1], b, c))
        elif l.startswith("F "):
            if T:
                F.append((T[-1], [int(x) for x in l.split()[1:] if x.isdigit()]))
        elif l.startswith("M "):
            if T:
                M.append((T[-1], [int(x) for x in l.split()[1:] if x.isdigit()]))
        elif l.startswith("B "):
            m = re.search(r'temperature:\s*(\d+)', l)
            if m and T: B.append((T[-1], int(m.group(1)) / 10.0))
        elif l.startswith("TOP "):
            top_lines.append(l[4:].strip())
        elif l.startswith("LAT_T "):
            pass
        elif l == "LAT":
            rows = []
            j = i + 1
            while j < len(lines) and not lines[j].startswith(("T ", "TH ", "G ", "F ", "M ", "B ", "LAT", "TOP ", "THERM", "DONE")):
                parts = lines[j].split()
                if len(parts) == 3 and all(x.isdigit() for x in parts):
                    rows.append(tuple(int(x) for x in parts))
                j += 1
            if T:
                LAT.append((T[-1], rows))
            i = j - 1
        elif l.startswith("THS "):
            parts = l.split()
            if len(parts) >= 3 and parts[2].isdigit():
                ts = int(parts[2]) / 1e9
                if parts[1] == "0": TH0_T = ts
                else: TH1_T = ts
        elif l.startswith("TH "):
            rest = l[3:]
            tag, sep, stat = rest.partition(" ")
            if sep:
                parsed = parse_thread_stat(stat)
                if parsed:
                    tid, comm, val = parsed
                    (TH0 if tag == "0" else TH1)[tid] = (comm, val)
        i += 1
    return dict(T=T, P=P, G=G, F=F, M=M, B=B, LAT=LAT, TH0=TH0, TH1=TH1,
                TH0_T=TH0_T, TH1_T=TH1_T, therm_start=therm_start, therm_end=therm_end,
                top_lines=top_lines, dead=dead)

def detect_driver(dev, pid):
    pid_i = int(pid)
    driver = "system"
    detail = "sin hook_impl (driver de Android)"
    out = ""
    # El hook_impl registra el driver elegido al crear la instancia Vulkan, algo después
    # de que GameActivity pase a primer plano; esperar un poco antes de dar por sistema.
    deadline = time.time() + 8
    while True:
        out = dev.sh("timeout 6 logcat -d -v brief -s hook_impl:V MESA:V 2>/dev/null | tail -80", timeout=10)
        for line in out.splitlines():
            if re.search(r'\(\s*%d\)' % pid_i, line) and "loading custom driver" in line:
                m = re.search(r'porthub_drivers/([0-9a-f]{64})/vulkan\.radeon\.so', line)
                if m:
                    h = m.group(1)
                    name = DRIVER_NAMES.get(h, "RADV " + h[:12])
                    driver = "radv"
                    detail = "%s (%s)" % (name, h[:12])
                    break
        if driver == "radv" or time.time() >= deadline:
            break
        time.sleep(0.4)
    return driver, detail, out

def banner(msg, log):
    line = "[%s] %s" % (datetime.datetime.now().strftime("%H:%M:%S"), msg)
    print(line, flush=True)
    log.write(line + "\n"); log.flush()

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--serial")
    ap.add_argument("--label", required=True)
    ap.add_argument("--duration", type=int, default=90)
    ap.add_argument("--outdir", default="/home/santiago/.cache/porthub-perf-runs")
    ap.add_argument("--expect", choices=["any", "radv", "system"], default="any")
    ap.add_argument("--no-input", action="store_true", help="No enviar entradas de juego durante la muestra")
    ap.add_argument("--kb-input", action="store_true", help="Usar D-pad + A en vez del joystick táctil")
    args = ap.parse_args()

    serial = detect_serial(args.serial)
    dev = Device(serial)
    stamp = datetime.datetime.now().strftime("%Y%m%d-%H%M%S")
    outdir = Path(args.outdir) / ("%s_%s" % (args.label, stamp))
    outdir.mkdir(parents=True, exist_ok=True)
    log_path = outdir / "events.log"
    log = log_path.open("w")

    banner("dispositivo %s; salida %s" % (serial, outdir), log)
    unlock(dev)
    banner("cerrando Hades antes de la prueba", log)
    close_hades(dev, clean=True)
    pid = dev.sh("pidof %s" % HADES_PKG).strip()
    if pid:
        banner("AVISO: Hades sigue vivo (%s)" % pid, log)

    # Preparar scripts en el dispositivo.
    local_dir = outdir / "tools"
    local_dir.mkdir(exist_ok=True)
    (local_dir / "sample.sh").write_text(SAMPLE_SH)
    (local_dir / "input.sh").write_text(INPUT_KB_SH if args.kb_input else INPUT_SH)
    dev.sh("mkdir -p %s" % REMOTE_DIR)
    dev.adb("push", str(local_dir / "sample.sh"), REMOTE_DIR + "/sample.sh", timeout=20)
    dev.adb("push", str(local_dir / "input.sh"), REMOTE_DIR + "/input.sh", timeout=20)
    dev.sh("chmod 755 %s/sample.sh %s/input.sh" % (REMOTE_DIR, REMOTE_DIR))

    dev.adb("logcat", "-c", timeout=20)
    t_launch = time.monotonic()
    dev.sh("am start -n %s >/dev/null 2>&1" % HADES_ACTIVITY, timeout=20)
    banner("Hades lanzado", log)

    # Esperar a que GameActivity esté en primer plano.
    pid = None
    t_gameact = None
    deadline = time.monotonic() + 40
    while time.monotonic() < deadline:
        top = dev.sh("dumpsys activity activities 2>/dev/null | grep -m1 topResumedActivity")
        pid = dev.sh("pidof %s" % HADES_PKG).strip().split()
        pid = pid[0] if pid else None
        if pid and "dev.porthub.hades" in top and "GameActivity" in top:
            t_gameact = time.monotonic()
            break
        time.sleep(0.5)
    if not pid or not t_gameact:
        banner("ERROR: Hades GameActivity no llegó a primer plano", log)
        dev.adb("exec-out", "screencap", "-p").stdout and (outdir / "fail.png").write_bytes(dev.adb("exec-out", "screencap", "-p").stdout)
        log.close(); sys.exit(2)
    banner("GameActivity en primer plano, pid=%s" % pid, log)

    driver, driver_detail, hook_raw = detect_driver(dev, pid)
    (outdir / "hook_impl.log").write_text(hook_raw)
    banner("driver detectado: %s" % driver_detail, log)
    if args.expect != "any" and driver != args.expect:
        banner("ERROR: se esperaba driver=%s y está %s" % (args.expect, driver), log)
        close_hades(dev, clean=True)
        log.close(); sys.exit(3)

    # Navegar hasta una partida. Se pulsa A (Enter) para pasar el título; se
    # considera cargada la escena cuando desaparece el logo del título y hay
    # escena visible (o aparece la barra roja de vida), sin depender solo del HUD.
    t_gameplay = None
    enter_every = 1.5
    last_enter = -99.0
    shot_start = None
    scene_hits = 0
    while time.monotonic() < t_launch + 110:
        png = dev.screencap()
        red, white, bright = scene_stats(png)
        if red >= 0.025 or (white < 0.03 and bright > 25):
            scene_hits += 1
        else:
            scene_hits = 0
        if scene_hits >= 2:
            t_gameplay = time.monotonic()
            shot_start = png
            break
        if scene_hits == 0 and time.monotonic() - last_enter >= enter_every:
            dev.sh("input keyevent KEYCODE_ENTER", timeout=5)
            last_enter = time.monotonic()
        time.sleep(0.2)
    if not t_gameplay:
        (outdir / "no_gameplay.png").write_bytes(dev.screencap() or b"")
        banner("ERROR: no se detectó la partida (escena) tras 110 s", log)
        close_hades(dev, clean=True)
        log.close(); sys.exit(4)
    (outdir / "gameplay_start.png").write_bytes(shot_start)
    banner("partida detectada; lanzamiento→GameActivity %.1fs, →partida %.1fs" % (t_gameact - t_launch, t_gameplay - t_launch), log)

    # Determinar capa de SurfaceFlinger para latencias.
    layer = dev.sh("dumpsys SurfaceFlinger --list 2>/dev/null | grep -o '\\[BBQ\\] Hades Vulkan#[0-9]*#[0-9]*' | head -1").strip()
    banner("capa Hades: %s" % (layer or "(no encontrada)"), log)

    t_sample0 = time.monotonic()
    sample_file = outdir / "samples.txt"
    input_file = outdir / "input.log"
    sample_f = sample_file.open("wb")
    sample_proc = subprocess.Popen(
        ["adb"] + (["-s", serial] if serial else []) + ["shell", "sh %s/sample.sh %s '%s' %d" % (REMOTE_DIR, pid, layer, args.duration)],
        stdout=sample_f, stderr=subprocess.STDOUT)
    input_proc = None
    if not args.no_input:
        input_f = input_file.open("wb")
        input_proc = subprocess.Popen(
            ["adb"] + (["-s", serial] if serial else []) + ["shell", "sh %s/input.sh %d" % (REMOTE_DIR, args.duration)],
            stdout=input_f, stderr=subprocess.STDOUT)
    # Capturas intermedias y comprobación de foco.
    mid_at = args.duration / 2.0
    captured_mid = False
    while True:
        elapsed = time.monotonic() - t_sample0
        if not captured_mid and elapsed >= mid_at:
            png = dev.screencap()
            if png: (outdir / "gameplay_mid.png").write_bytes(png)
            captured_mid = True
        if sample_proc.poll() is not None:
            break
        if elapsed > args.duration + 90:
            sample_proc.kill()
            break
        time.sleep(0.5)
    if input_proc:
        try: input_proc.wait(timeout=max(5, args.duration + 10))
        except Exception: input_proc.kill()
    sample_f.close()
    t_sample_end = time.monotonic()
    png = dev.screencap()
    if png: (outdir / "gameplay_end.png").write_bytes(png)
    top_end = dev.sh("dumpsys activity activities 2>/dev/null | grep -m1 topResumedActivity").strip()
    banner("muestreo terminado (%.1fs reales); foco final: %s" % (t_sample_end - t_sample0, top_end), log)

    # Cerrar Hades.
    close_hades(dev, clean=True)
    banner("Hades cerrado", log)
    logcat_full = dev.sh("timeout 12 logcat -d -v time -s hades_cache:V hades_frame:V hades_diag:V hades_api:V hook_impl:V MESA:V RADV_ARM:V RADV_BUILD:V RADV_EXT:V 2>/dev/null | tail -4000", timeout=15)
    (outdir / "logcat.txt").write_text(logcat_full)

    # Analizar.
    data = parse_samples(sample_file)
    T = data["T"]
    report = []
    def add(s=""):
        report.append(s)
    add("ETIQUETA: %s" % args.label)
    add("FECHA: %s" % stamp)
    add("DRIVER: %s" % driver_detail)
    for line in logcat_full.splitlines():
        if "hades_cache" in line:
            add("CACHE: " + line.strip())
        elif "diskcache dir" in line:
            add("SHADER_CACHE: " + line.strip())
        elif "hades_diag" in line:
            add("DIAG: " + line.strip())
        elif "hades_api" in line:
            add("API: " + line.strip())
        elif "SLOW f=" in line or "SUMMARY f=" in line or "hades_frame" in line and ("START " in line or "swapchain " in line):
            add("FRAME: " + line.strip())
    add("DURACION_PEDIDA_S: %d" % args.duration)
    add("LANZAMIENTO_A_GAMEACTIVITY_S: %.2f" % (t_gameact - t_launch))
    add("LANZAMIENTO_A_PARTIDA_S: %.2f" % (t_gameplay - t_launch))
    add("MUESTREO_REAL_S: %.2f" % ((T[-1] - T[0]) if len(T) > 1 else 0.0))
    add("PROCESO_MUERTO_DURANTE_MUESTREO: %s" % data["dead"])
    if data["P"]:
        P = data["P"]
        dt = P[-1][0] - P[0][0]
        total = P[-1][1] - P[0][1]
        win = []
        for k in range(1, len(P)):
            d = P[k][0] - P[k - 1][0]
            if d > 0:
                win.append(((P[k][1] - P[k - 1][1]) / d, P[k][0] - T[0]))
        add("CPU_PROC_MEDIA_PCT: %.1f" % (total / dt if dt else 0.0))
        if win:
            add("CPU_PROC_VENTANA_MIN_MED_MAX: %.1f / %.1f / %.1f" % (
                min(w[0] for w in win), statistics.median(w[0] for w in win), max(w[0] for w in win)))
        # binned CPU cada 10s
        for b0 in range(0, int(dt) + 1, 10):
            vals = [w[0] for w in win if b0 <= w[1] < b0 + 10]
            if vals:
                add("CPU_BIN_%02d_%02d_S_MEDIA: %.1f (min %.1f max %.1f)" % (b0, b0 + 10, statistics.mean(vals), min(vals), max(vals)))
    dt = (T[-1] - T[0]) if len(T) > 1 else 1.0
    dt_threads = (data["TH1_T"] - data["TH0_T"]) if data["TH0_T"] and data["TH1_T"] and data["TH1_T"] > data["TH0_T"] else dt
    deltas = []
    # utime/stime están en jiffies (USER_HZ=100): % = delta_ticks / segundos.
    for tid, (comm, v0) in data["TH0"].items():
        if tid in data["TH1"] and data["TH1"][tid][1] >= v0:
            dv = data["TH1"][tid][1] - v0
            if dv > 0:
                deltas.append((dv, comm, tid))
    deltas.sort(reverse=True)
    add("TOP_HILOS: " + "; ".join("%s(tid %s)=%.1f%%" % (comm, tid, dv / dt_threads) for dv, comm, tid in deltas[:8]))
    if data["G"]:
        busy = [g[1] for g in data["G"] if g[1] is not None]
        clk = [g[2] for g in data["G"] if g[2] is not None]
        if busy:
            add("GPU_BUSY_MIN_MED_MAX: %s / %s / %s" % (min(busy), statistics.median(busy), max(busy)))
        if clk:
            add("GPU_CLOCK_MIN_MED_MAX_KHZ: %s / %s / %s" % (min(clk), statistics.median(clk), max(clk)))
    if data["F"] and data["M"]:
        n = len(data["F"][0][1])
        parts = []
        for c in range(n):
            cur = [f[1][c] / 1000 for f in data["F"] if len(f[1]) > c]
            mx = [m[1][c] / 1000 for m in data["M"] if len(m[1]) > c]
            if cur:
                parts.append("cpu%d cur %.0f/%.0f max %.0f" % (c, statistics.median(cur), max(cur), statistics.median(mx) if mx else 0))
        add("CPU_FREQ_MHZ: " + "; ".join(parts))
    if data["B"]:
        add("BATERIA_TEMP_INICIO_FIN_C: %s -> %s" % (data["B"][0][1], data["B"][-1][1]))
    add("THERM_START: " + " | ".join(data["therm_start"]))
    add("THERM_END: " + " | ".join(data["therm_end"]))
    # Latencia / FPS por bloques de 10 s (columna 1 = present real)
    blocks = []
    for ts, rows in data["LAT"]:
        if len(rows) < 5:
            continue
        vals = [r[1] for r in rows if r[1] > 0]
        if len(vals) < 5:
            continue
        d = [(vals[k + 1] - vals[k]) / 1e6 for k in range(len(vals) - 1) if vals[k + 1] >= vals[k]]
        if len(d) < 2:
            continue
        fps = (len(vals) - 1) / ((vals[-1] - vals[0]) / 1e9)
        t_rel = ts - T[0]
        blocks.append((t_rel, fps, len(d), sum(1 for x in d if x > 20), sum(1 for x in d if x > 25),
                       sum(1 for x in d if x > 33), statistics.mean(d), sorted(d)[int(len(d) * 0.95)], max(d)))
    if blocks:
        add("FPS_BLOQUES (rel_s fps mean_ms p95_ms max_ms >20 >25 >33):")
        for b in blocks:
            add("  t=%5.1fs fps=%.2f mean=%.2f p95=%.2f max=%.2f >20=%d >25=%d >33=%d" % (
                b[0], b[1], b[6], b[7], b[8], b[3], b[4], b[5]))
        add("FPS_GLOBAL_MEDIA: %.2f min %.2f max %.2f" % (
            statistics.mean(b[1] for b in blocks), min(b[1] for b in blocks), max(b[1] for b in blocks)))
        # resumen primeros 30 s vs resto
        early = [b for b in blocks if b[0] < 30]
        late = [b for b in blocks if b[0] >= 30]
        for name, grp in [("0-30s", early), ("30s+", late)]:
            if grp:
                add("FPS_%s: fps_medio=%.2f mean_ms=%.2f p95_medio=%.2f jank>25=%d max_ms=%.1f" % (
                    name, statistics.mean(b[1] for b in grp), statistics.mean(b[6] for b in grp),
                    statistics.mean(b[7] for b in grp), sum(b[4] for b in grp), max(b[8] for b in grp)))
        add("FPS_BINS_10S (inicio_s fps_medio mean_ms p95_ms max_ms jank>25):")
        for b0 in range(0, int((blocks[-1][0] if blocks else 0)) + 1, 10):
            grp = [b for b in blocks if b0 <= b[0] < b0 + 10]
            if grp:
                add("  %02d-%02d: fps=%.2f mean=%.2f p95=%.2f max=%.1f jank>25=%d" % (
                    b0, b0 + 10, statistics.mean(b[1] for b in grp),
                    statistics.mean(b[6] for b in grp), statistics.mean(b[7] for b in grp),
                    max(b[8] for b in grp), sum(b[4] for b in grp)))
    else:
        add("FPS: sin bloques de latencia válidos")
    (outdir / "summary.txt").write_text("\n".join(report) + "\n")
    log.write("\n".join(report) + "\n")
    log.close()
    print("\n".join(report[:40]))
    print("Resumen: %s" % (outdir / "summary.txt"))

if __name__ == "__main__":
    try:
        main()
    except SystemExit:
        raise
    except Exception:
        import traceback
        traceback.print_exc()
        try:
            serial = detect_serial(None)
            close_hades(Device(serial), clean=True)
        except Exception:
            pass
        raise
