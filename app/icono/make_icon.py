import sys, os
from PIL import Image, ImageDraw, ImageFont
LOGO = Image.open(sys.argv[1]).convert('RGBA')
RES = sys.argv[2]
FONT = '/usr/share/fonts/truetype/noto/NotoSansDisplay-SemiCondensedExtraBold.ttf'
NIGHT = (11, 18, 32, 255); CYAN = (0, 169, 255, 255); MAGENTA = (255, 4, 225, 255)

def emblem(size, ring_d, with_bg):
    """Round emblem of diameter ring_d (outer edge of the ring) centred in a size x size canvas, drawn at 4x and reduced."""
    S = 4; W = size * S; D = ring_d * S
    im = Image.new('RGBA', (W, W), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    c = W / 2; r = D / 2
    ring = D * 6 / 168
    if with_bg: d.ellipse([c - r, c - r, c + r, c + r], fill=NIGHT)
    d.ellipse([c - r, c - r, c + r, c + r], outline=CYAN, width=round(ring))
    # logo: content box (crop transparent margins) scaled to 0.56 of the diameter
    box = LOGO.getbbox(); lg = LOGO.crop(box)
    lw = D * 0.56; lh = lw * lg.height / lg.width
    lg = lg.resize((round(lw), round(lh)), Image.LANCZOS)
    # plate under the logo
    fs = D * 0.15
    font = ImageFont.truetype(FONT, round(fs))
    tb = d.textbbox((0, 0), 'AK', font=font)
    tw, th = tb[2] - tb[0], tb[3] - tb[1]
    pw, ph = tw + D * 0.09, th + D * 0.06
    gap = D * 0.035
    total = lh + gap + ph
    top = c - total / 2
    im.alpha_composite(lg, (round(c - lw / 2), round(top)))
    py = top + lh + gap
    d.rounded_rectangle([c - pw / 2, py, c + pw / 2, py + ph], radius=D * 0.05, fill=MAGENTA)
    d.text((c - tw / 2 - tb[0], py + (ph - th) / 2 - tb[1]), 'AK', font=font, fill=(255, 255, 255, 255))
    return im.resize((size, size), Image.LANCZOS)

dens = {'mdpi': 1, 'hdpi': 1.5, 'xhdpi': 2, 'xxhdpi': 3, 'xxxhdpi': 4}
for name, k in dens.items():
    out = os.path.join(RES, 'mipmap-' + name); os.makedirs(out, exist_ok=True)
    s = round(48 * k)
    full = emblem(s, s * 0.96, True)
    full.save(os.path.join(out, 'ic_launcher.png')); full.save(os.path.join(out, 'ic_launcher_round.png'))
    f = round(108 * k)
    emblem(f, 68 * k, False).save(os.path.join(out, 'ic_launcher_foreground.png'))
emblem(512, 500, True).save('preview-512.png')
# the logo + plate for the header of the app (no ring, no background)
emblem(512, 500, True).resize((192, 192), Image.LANCZOS).save(os.path.join(RES, 'drawable-nodpi', 'ibdoe_emblem.png') if os.path.isdir(os.path.join(RES, 'drawable-nodpi')) else 'emblem.png')
