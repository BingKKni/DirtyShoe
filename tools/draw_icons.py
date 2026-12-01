from pathlib import Path
from PIL import Image, ImageDraw
import random

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / 'src/main/resources/assets/dirtyshoe'
skin = Image.open(ROOT / '布丁皮肤白袜_1.0.png').convert('RGBA')

def leg_face(leg, side):
    base_u, base_v = ((0, 16) if leg == 0 else (16, 48))
    outer_u, outer_v = ((0, 32) if leg == 0 else (0, 48))
    u = 4 if side == 'front' else 8
    a = skin.crop((base_u+u, base_v+6, base_u+u+4, base_v+16))
    b = skin.crop((outer_u+u, outer_v+6, outer_u+u+4, outer_v+16))
    a.alpha_composite(b)
    rng = random.Random(51 + leg * 3 + (side == 'side'))
    for y in range(5, 10):
        for x in range(4):
            if rng.random() < .12 + (y - 5) * .12:
                tint = (23, 24, 26) if rng.random() < .7 else (44, 63, 39)
                opacity = rng.uniform(.24, .58)
                old = a.getpixel((x, y))
                a.putpixel((x, y), tuple(round(old[c] * (1-opacity) + tint[c] * opacity) for c in range(3)) + (old[3],))
    if side == 'side':
        for y in range(a.height):
            for x in range(a.width):
                c = a.getpixel((x,y)); a.putpixel((x,y), tuple(round(v*.78) for v in c[:3])+(c[3],))
    return a

def project(canvas, texture, p0, p1, p3):
    w,h = texture.size
    ax=(p1[0]-p0[0])/w; ay=(p1[1]-p0[1])/w
    bx=(p3[0]-p0[0])/h; by=(p3[1]-p0[1])/h
    det=ax*by-ay*bx
    coeff=(by/det,-bx/det,(-p0[0]*by+p0[1]*bx)/det,-ay/det,ax/det,(p0[0]*ay-p0[1]*ax)/det)
    projected=texture.transform(canvas.size,Image.Transform.AFFINE,coeff,Image.Resampling.NEAREST)
    canvas.alpha_composite(projected)

icon=Image.new('RGBA',(256,256))
d=ImageDraw.Draw(icon)
d.rounded_rectangle((0,0,255,255),radius=42,fill=(25,34,39,255),outline=(68,87,88,255),width=3)
d.ellipse((35,198,224,244),fill=(12,20,22,255))
d.polygon([(29,185),(207,168),(233,210),(63,238)],fill=(41,49,47,255))
project(icon,leg_face(1,'front'),(137,43),(185,55),(137,183))
project(icon,leg_face(1,'side'),(185,55),(208,41),(185,195))
project(icon,leg_face(0,'front'),(56,65),(115,79),(56,211))
project(icon,leg_face(0,'side'),(115,79),(145,61),(115,225))
d=ImageDraw.Draw(icon)
for rect,color in [((39,204,44,209),(108,111,94)),((155,225,161,230),(90,105,74)),((178,213,182,217),(117,119,102)),((48,228,51,231),(67,78,62))]:
    d.rectangle(rect,fill=color)
OUT.mkdir(parents=True,exist_ok=True)
icon.save(OUT/'icon.png')

for kind in ['wet','dry']:
    image=Image.new('RGBA',(18,18)); d=ImageDraw.Draw(image)
    if kind=='wet':
        d.polygon([(9,1),(15,9),(15,13),(12,16),(6,16),(3,13),(3,9)],fill='#183c4a')
        d.polygon([(9,3),(13,9),(13,13),(11,14),(7,14),(5,12),(5,9)],fill='#68c0cf')
        d.rectangle((6,9,7,12),fill='#c2f3ee'); d.rectangle((8,13,11,14),fill='#3697af')
        d.rectangle((14,2,15,4),fill='#75c5cf')
    else:
        d.ellipse((5,5,12,12),fill='#e7b960',outline='#644421',width=1)
        for box in [(8,1,9,3),(8,14,9,16),(1,8,3,9),(14,8,16,9),(3,3,4,4),(13,3,14,4),(3,13,4,14),(13,13,14,14)]:
            d.rectangle(box,fill='#d2a05a')
        d.line([(6,13),(8,11),(7,9),(10,7),(10,5)],fill='#75502d',width=1)
    folder=OUT/'textures/gui/sprites/mob_effect'; folder.mkdir(parents=True,exist_ok=True)
    image.save(folder/f'{kind}.png')
print('Generated skin-based 256px mod icon and two 18px effect sprites.')
