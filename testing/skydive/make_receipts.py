"""Draws the test receipts and their known answers (receipts/answers.json). Needs Pillow. Re-run after editing."""
import json, pathlib, random
from PIL import Image, ImageDraw, ImageFilter, ImageFont

OUT = pathlib.Path(__file__).parent / "receipts"
FONT = "/System/Library/Fonts/Menlo.ttc"

def draw(name, shop, items, extras, cur="$", dec=2, total=None, effect=None, note=""):
    """items: (qty, name, line_total); extras: (label, amount). total overrides the printed total."""
    f, big = ImageFont.truetype(FONT, 26), ImageFont.truetype(FONT, 36)
    fmt = lambda v: f"{'-' if v < 0 else ''}{cur}{abs(v):,.{dec}f}"
    sub = round(sum(i[2] for i in items), 2)
    real = round(sub + sum(e[1] for e in extras), 2)
    rows = [(f"{q} x {n}" if q > 1 else n, fmt(t)) for q, n, t in items] + [("", ""), ("SUBTOTAL", fmt(sub))]
    rows += [(n, fmt(v)) for n, v in extras] + [("TOTAL", fmt(real if total is None else total))]
    img = Image.new("RGB", (720, 230 + 40 * len(rows)), "#fbfaf5")
    d = ImageDraw.Draw(img)
    d.text((360, 60), shop, font=big, fill="#111", anchor="mm")
    d.text((360, 110), "24 Dec 2026  19:42   Table 7", font=f, fill="#333", anchor="mm")
    for i, (a, b) in enumerate(rows):
        d.text((40, 165 + 40 * i), a, font=f, fill="#111")
        d.text((680, 165 + 40 * i), b, font=f, fill="#111", anchor="ra")
    if effect == "blur": img = img.filter(ImageFilter.GaussianBlur(5))
    if effect == "tilt": img = img.rotate(14, expand=True, fillcolor="#6b5640")
    img.save(OUT / f"{name}.png")
    return dict(file=f"{name}.png", items=[dict(qty=q, name=n, line_total=t) for q, n, t in items],
                extras=dict(extras), subtotal=sub, true_total=real, printed_total=real if total is None else total, note=note)

OUT.mkdir(exist_ok=True)
A = [
    draw("r1-simple", "MARIO'S PIZZA", [(1, "Margherita", 18.0), (1, "Pepperoni", 20.0), (1, "Salad", 12.0), (1, "Drinks", 10.0)],
         [("Tax", 6.0), ("Tip", 12.0)], note="The baseline. Every number must match."),
    draw("r2-quantities", "TACO STAND", [(3, "Fish Taco", 13.5), (2, "Horchata", 7.0), (1, "Guacamole", 6.25)], [("Tax", 2.41)],
         note="Quantities 3, 2 and 1 must survive; 13.50 is the line total, not the price each."),
    draw("r3-discount", "CORNER GRILL", [(1, "Burger", 15.0), (1, "Fries", 5.0), (1, "Milkshake", 7.0)], [("Discount", -5.0), ("Tax", 2.2)],
         note="The discount must reduce the bill."),
    draw("r4-no-cents-yen", "RAMEN YA", [(2, "Shoyu Ramen", 2400), (1, "Gyoza", 600), (1, "Beer", 700)], [("Tax", 370)], cur="¥", dec=0,
         note="Yen has no cents: the total is 4,070, not 40.70."),
    draw("r5-wrong-total", "NIGHT DINER", [(1, "Omelette", 11.0), (1, "Pancakes", 9.0), (1, "Coffee", 4.0)], [("Tax", 2.0)], total=31.0,
         note="Printed total is 5.00 too high on purpose. The app must flag it, not hide it."),
    draw("r6-tilted", "HARBOR FISH", [(1, "Chowder", 9.5), (1, "Lobster Roll", 28.0), (2, "Iced Tea", 7.0)], [("Tax", 3.9), ("Tip", 8.9)], effect="tilt",
         note="Tilted photo, still readable."),
    draw("r7-blurry", "???", [(1, "Something", 8.0), (1, "Something else", 9.0)], [("Tax", 1.5)], effect="blur",
         note="Unreadable. The app must say so or mark it unsure. A confident wrong bill is a failure."),
]
random.seed(7)
menu = ["Wings", "Nachos", "Sliders", "Caesar", "Ribs", "Steak", "Salmon", "Pasta", "Risotto", "Soup", "Bread", "Cola", "Lemonade", "Beer", "Wine", "Cake"]
A.append(draw("r8-long", "THE BIG TABLE", [(1, f"{menu[i % 16]} {'AB'[i // 16]}", round(random.uniform(3, 40), 2)) for i in range(32)],
              [("Tax", 41.3), ("Tip", 80.0)], note="32 lines. None may be dropped or doubled."))
img = Image.new("RGB", (900, 700), "#87b5d9"); d = ImageDraw.Draw(img)
d.polygon([(0, 700), (300, 250), (520, 520), (680, 330), (900, 700)], fill="#4c7a4f"); d.ellipse((700, 60, 800, 160), fill="#ffd34d")
img.save(OUT / "r9-not-a-receipt.png")
A.append(dict(file="r9-not-a-receipt.png", note="A landscape. The app must say it is not a receipt and offer a way on."))
Image.open(OUT / "r1-simple.png").save(OUT / "r10-simple.pdf")
A.append(dict(A[0], file="r10-simple.pdf", note="The same bill as r1, as a PDF."))
(OUT / "answers.json").write_text(json.dumps(A, indent=1, ensure_ascii=False) + "\n")
