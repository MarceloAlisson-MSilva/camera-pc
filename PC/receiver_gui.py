"""
CameraPC - receptor com janela (sem precisar de terminal).
Digite o IP mostrado no app do celular, clique em Iniciar e escolha
"OBS Virtual Camera" no Zoom, Meet, Discord etc.
"""
import json
import os
import queue
import threading
import tkinter as tk
from tkinter import ttk

# timeout de rede para o OpenCV não ficar travado se o celular sumir
os.environ.setdefault("OPENCV_FFMPEG_CAPTURE_OPTIONS", "rw_timeout;5000000")

import cv2
import numpy as np
import pyvirtualcam
from pyvirtualcam import PixelFormat

CONFIG_DIR = os.path.join(os.environ.get("APPDATA", os.path.expanduser("~")), "CameraPC")
CONFIG_FILE = os.path.join(CONFIG_DIR, "config.json")
RESOLUTIONS = {
    "Automático (segue a orientação)": None,
    "1280x720 (horizontal)": (1280, 720),
    "720x1280 (vertical)": (720, 1280),
    "1920x1080 (horizontal)": (1920, 1080),
    "1080x1920 (vertical)": (1080, 1920),
}
DEFAULT_RES = "Automático (segue a orientação)"


def letterbox(frame, width, height):
    h, w = frame.shape[:2]
    if (w, h) == (width, height):
        return frame
    scale = min(width / w, height / h)
    nw, nh = int(w * scale), int(h * scale)
    resized = cv2.resize(frame, (nw, nh), interpolation=cv2.INTER_AREA)
    canvas = np.zeros((height, width, 3), dtype=np.uint8)
    x, y = (width - nw) // 2, (height - nh) // 2
    canvas[y:y + nh, x:x + nw] = resized
    return canvas


def auto_size(frame):
    h, w = frame.shape[:2]
    return (720, 1280) if h > w else (1280, 720)


def run_stream(ip, port, size, fps, flip, stop_event, say):
    url = f"http://{ip}:{port}/"
    cam = None
    try:
        while not stop_event.is_set():
            say(f"Conectando a {ip}...")
            cap = cv2.VideoCapture(url)
            if not cap.isOpened():
                say("Sem conexão com o celular. Tentando de novo...")
                stop_event.wait(2)
                continue
            say("Transmitindo! Escolha 'OBS Virtual Camera' no seu programa.")
            while not stop_event.is_set():
                ok, frame = cap.read()
                if not ok:
                    break
                if cam is None:
                    width, height = size or auto_size(frame)
                    cam = pyvirtualcam.Camera(width=width, height=height, fps=fps, fmt=PixelFormat.BGR)
                if flip:
                    frame = cv2.flip(frame, 1)
                cam.send(letterbox(frame, cam.width, cam.height))
            cap.release()
            if not stop_event.is_set():
                say("Conexão perdida. Reconectando...")
                stop_event.wait(1)
    except Exception as e:
        say(f"Erro: {e}\nConfira se o OBS Studio está instalado.")
    finally:
        if cam is not None:
            cam.close()
        say("Parado.", finished=True)


class App(tk.Tk):
    def __init__(self):
        super().__init__()
        self.title("CameraPC")
        self.resizable(False, False)
        self.msgs = queue.Queue()
        self.stop_event = threading.Event()
        self.worker = None

        cfg = self.load_config()
        self.ip = tk.StringVar(value=cfg.get("ip", ""))
        res = cfg.get("res")
        self.res = tk.StringVar(value=res if res in RESOLUTIONS else DEFAULT_RES)
        self.flip = tk.BooleanVar(value=cfg.get("flip", False))

        pad = {"padx": 12, "pady": 6}
        frm = ttk.Frame(self)
        frm.grid(row=0, column=0, **pad)

        ttk.Label(frm, text="IP do celular (mostrado no app):").grid(row=0, column=0, sticky="w")
        ttk.Entry(frm, textvariable=self.ip, width=24).grid(row=1, column=0, sticky="we", pady=(2, 8))

        ttk.Label(frm, text="Resolução:").grid(row=2, column=0, sticky="w")
        ttk.Combobox(frm, textvariable=self.res, values=list(RESOLUTIONS), state="readonly",
                     width=30).grid(row=3, column=0, sticky="we", pady=(2, 8))

        ttk.Checkbutton(frm, text="Espelhar imagem", variable=self.flip).grid(row=4, column=0, sticky="w")

        self.btn = ttk.Button(frm, text="Iniciar", command=self.toggle)
        self.btn.grid(row=5, column=0, sticky="we", pady=(10, 6))

        self.status = tk.StringVar(value="Parado.")
        ttk.Label(frm, textvariable=self.status, wraplength=260, justify="left").grid(row=6, column=0, sticky="w")

        self.protocol("WM_DELETE_WINDOW", self.on_close)
        self.after(200, self.poll)

    def load_config(self):
        try:
            with open(CONFIG_FILE, encoding="utf-8") as f:
                return json.load(f)
        except Exception:
            return {}

    def save_config(self):
        try:
            os.makedirs(CONFIG_DIR, exist_ok=True)
            with open(CONFIG_FILE, "w", encoding="utf-8") as f:
                json.dump({"ip": self.ip.get().strip(), "res": self.res.get(), "flip": self.flip.get()}, f)
        except Exception:
            pass

    def say(self, text, finished=False):
        self.msgs.put((text, finished))

    def poll(self):
        try:
            while True:
                text, finished = self.msgs.get_nowait()
                self.status.set(text)
                if finished:
                    self.btn.config(text="Iniciar", state="normal")
        except queue.Empty:
            pass
        self.after(200, self.poll)

    def toggle(self):
        if self.worker and self.worker.is_alive():
            self.stop_event.set()
            self.btn.config(state="disabled")
            self.status.set("Parando...")
            return
        ip = self.ip.get().strip()
        if not ip:
            self.status.set("Digite o IP que aparece no app do celular.")
            return
        self.save_config()
        size = RESOLUTIONS[self.res.get()]
        self.stop_event = threading.Event()
        self.worker = threading.Thread(
            target=run_stream,
            args=(ip, 8080, size, 30, self.flip.get(), self.stop_event, self.say),
            daemon=True,
        )
        self.worker.start()
        self.btn.config(text="Parar")

    def on_close(self):
        self.stop_event.set()
        self.save_config()
        self.destroy()


if __name__ == "__main__":
    App().mainloop()
