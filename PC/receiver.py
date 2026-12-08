"""
Recebe o stream MJPEG do app do celular e o expõe como webcam virtual no Windows.

Uso:
    python receiver.py 192.168.0.15
    python receiver.py 127.0.0.1            (com cabo USB: adb forward tcp:8080 tcp:8080)
    python receiver.py 192.168.0.15 --flip  (espelhar)
"""
import argparse
import time

import cv2
import numpy as np
import pyvirtualcam
from pyvirtualcam import PixelFormat


def letterbox(frame, width, height):
    """Redimensiona mantendo a proporção e preenche o resto com preto."""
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


def main():
    p = argparse.ArgumentParser()
    p.add_argument("ip", help="IP do celular (ou 127.0.0.1 se usar adb forward)")
    p.add_argument("--port", type=int, default=8080)
    p.add_argument("--width", type=int, default=1280)
    p.add_argument("--height", type=int, default=720)
    p.add_argument("--fps", type=int, default=30)
    p.add_argument("--flip", action="store_true", help="espelha a imagem horizontalmente")
    args = p.parse_args()

    url = f"http://{args.ip}:{args.port}/"
    print(f"Conectando em {url} (Ctrl+C para sair)")

    try:
        with pyvirtualcam.Camera(
            width=args.width, height=args.height, fps=args.fps, fmt=PixelFormat.BGR
        ) as cam:
            print(f"Webcam virtual ativa: {cam.device}")
            while True:
                cap = cv2.VideoCapture(url)
                if not cap.isOpened():
                    print("Sem conexão com o celular, tentando de novo...")
                    time.sleep(2)
                    continue
                print("Conectado.")
                while True:
                    ok, frame = cap.read()
                    if not ok:
                        break
                    if args.flip:
                        frame = cv2.flip(frame, 1)
                    cam.send(letterbox(frame, args.width, args.height))
                cap.release()
                print("Conexão perdida, reconectando...")
                time.sleep(1)
    except KeyboardInterrupt:
        print("\nEncerrado.")


if __name__ == "__main__":
    main()
