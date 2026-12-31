"""Draws the test faces. Needs Pillow and DejaVu Sans Mono: make_faces.py <font dir>."""
import os
import sys

from PIL import Image, ImageDraw, ImageFont

FACES = {"awake": ("(◕‿‿◕)", "Hi, I'm testgotchi."), "happy": ("(•‿‿•)", "Good day."),
         "excited": ("(ᵔ◡◡ᵔ)", "Got a new\nhandshake."), "bored": ("(-__-)", "Nothing here."),
         "sleep": ("(⇀‿‿↼)", "Napping for 30s."), "sad": ("(╥☁╥ )", "Lonely out here.")}

here = os.path.dirname(os.path.abspath(__file__))
bold = os.path.join(sys.argv[1], "DejaVuSansMono-Bold.ttf")
small, big = ImageFont.truetype(bold, 10), ImageFont.truetype(os.path.join(sys.argv[1], "DejaVuSansMono.ttf"), 35)
for name, (face, text) in FACES.items():
    img = Image.new("1", (250, 122), 1)
    d = ImageDraw.Draw(img)
    d.fontmode = "1"
    d.text((0, 0), "CH 6", font=small, fill=0)
    d.text((28, 0), "APS 12 (40)", font=small, fill=0)
    d.text((185, 0), "UP 00:12:30", font=small, fill=0)
    d.line((0, 14, 250, 14), fill=0)
    d.text((5, 20), "testgotchi>", font=small, fill=0)
    d.text((0, 38), face, font=big, fill=0)
    d.text((128, 22), text, font=small, fill=0)
    d.line((0, 108, 250, 108), fill=0)
    d.text((0, 109), "PWND 3 (27)", font=small, fill=0)
    d.text((222, 109), "AUTO", font=small, fill=0)
    img.save(os.path.join(here, "faces", name + ".png"), optimize=True)
