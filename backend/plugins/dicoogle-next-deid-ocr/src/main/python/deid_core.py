"""Detection and removal of text burned into pixels using OCR (Tesseract).

  1. converts the image to 8-bit grayscale (maximum of the color channels, normalized);
  2. runs OCR on 3 variants (bright pixels, inverted grayscale, grayscale) and merges the boxes;
  3. grows each detection to connected bright letters (when SciPy is available);
  4. discards boxes that are too large to be text (likely anatomy);
  5. returns rectangular regions (with padding) for filling, masking, or overlaying.

PHI terms supplied by the client (the `phi` parameter) lower the confidence threshold for words
that resemble those terms: a poorly readable word that matches the patient's name is also removed.
"""
from dataclasses import dataclass, field
from difflib import SequenceMatcher

import numpy as np

SCALE, PAD_PX = 2, 20


@dataclass
class Settings:
    conf_min: float = 50.0          # minimum OCR confidence (0 to 100)
    phi_conf_min: float = 20.0      # minimum confidence for words resembling a PHI term
    phi_similarity: float = 0.8     # minimum similarity (0 to 1) between a word and a PHI term
    context_conf_min: float = 25.0  # minimum confidence for words in the same block as a strong detection
    short_conf_min: float = 85.0    # words of 1 or 2 characters (noise is often read this way)
                                    # only count alone above this threshold; below, they require context
    pad: int = 4                    # margin, in pixels, around each region
    ring: int = 6                   # ring width used to calculate the fill value
    max_h: float = 0.15             # boxes taller than this fraction of the image are discarded
    max_w: float = 0.8              # boxes wider than this fraction of the image are discarded
    tesseract_config: str = "--psm 11"
    grow: bool = True               # grow boxes to connected bright letters


@dataclass
class Detection:
    regions: list                   # [(x, y, width, height)] already padded and clipped to the image
    words: list = field(default_factory=list)       # retained OCR detections
    dropped: list = field(default_factory=list)     # detections discarded by size


# ------------------------------------------------------------------ conversions
def color_channels(arr):
    """Separates color channels from alpha: (H, W) -> (H, W); LA -> L; RGBA -> RGB."""
    if arr.ndim == 3 and arr.shape[2] in (2, 4):
        return arr[..., :-1]
    return arr


def to_gray8(arr):
    """8-bit brightness: maximum of the color channels, normalized between minimum and maximum."""
    a = color_channels(arr).astype(np.float32)
    if a.ndim == 3:
        a = a.max(axis=2)
    lo, hi = float(a.min()), float(a.max())
    g = (a - lo) / (hi - lo) * 255.0 if hi > lo else np.zeros_like(a)
    return g.astype(np.uint8)


def ocr_variants(g):
    """8-bit images with dark text over a light background, ready for OCR."""
    out = []
    if g.max() >= 150:
        out.append(("bright", np.where(g >= max(0.85 * float(g.max()), 150.0), 0, 255).astype(np.uint8), 1))
    out.append(("inverted", 255 - g, 2))
    out.append(("grayscale", g, 2))
    return out


# ------------------------------------------------------------------------ OCR
def matches_phi(text, phi_terms, threshold):
    t = "".join(ch for ch in text.upper() if ch.isalnum())
    if not t:
        return False
    for term in phi_terms:
        for part in term.upper().replace("^", " ").split():
            p = "".join(ch for ch in part if ch.isalnum())
            if p and (p == t or (len(p) >= 3 and p in t) or SequenceMatcher(None, p, t).ratio() >= threshold):
                return True
    return False


def ocr_boxes(img8, settings, min_len, phi_terms=()):
    """Detected words: list of dictionaries with text, confidence, box (x0, y0, x1, y1), and PHI status."""
    import pytesseract
    from PIL import Image, ImageOps

    h, w = img8.shape
    img = Image.fromarray(img8).resize((w * SCALE, h * SCALE), Image.BICUBIC)
    img = ImageOps.expand(img, border=PAD_PX, fill=255 if img8.mean() > 127 else 0)
    data = pytesseract.image_to_data(img, config=settings.tesseract_config, output_type=pytesseract.Output.DICT)
    floor = min(settings.conf_min, settings.context_conf_min, settings.phi_conf_min if phi_terms else 100.0)
    words = []
    for t, c, x, y, bw, bh in zip(data["text"], data["conf"], data["left"], data["top"], data["width"], data["height"]):
        t = t.strip()
        try:
            c = float(c)
        except ValueError:
            continue
        if len(t) < min_len or not any(ch.isalnum() for ch in t) or c < floor:
            continue
        is_phi = bool(phi_terms) and matches_phi(t, phi_terms, settings.phi_similarity)
        if c < settings.conf_min and not is_phi and c < settings.context_conf_min:
            continue
        x0, y0 = max(int((x - PAD_PX) / SCALE), 0), max(int((y - PAD_PX) / SCALE), 0)
        x1, y1 = min(int((x + bw - PAD_PX) / SCALE) + 1, w), min(int((y + bh - PAD_PX) / SCALE) + 1, h)
        if x1 > x0 and y1 > y0:
            short = sum(ch.isalnum() for ch in t) <= 2
            weak = not is_phi and (c < settings.conf_min or (short and c < settings.short_conf_min))
            words.append({"text": t, "conf": c, "box": [x0, y0, x1, y1], "phi": is_phi, "weak": weak})
    return words


def accept_by_context(words):
    """Weak words (low confidence) are kept only if they belong to the text block of a strong word:
    immediately above/below or beside it, with a similar height. Burned-in text often appears in
    blocks of several lines (name, ID, date), and Tesseract reads some of them incorrectly."""
    strong = [w for w in words if not w.get("weak")]
    weak = [w for w in words if w.get("weak")]
    changed = True
    while changed and weak:
        changed = False
        for w in list(weak):
            x0, y0, x1, y1 = w["box"]
            h = y1 - y0
            for s in strong:
                sx0, sy0, sx1, sy1 = s["box"]
                sh = sy1 - sy0
                if not (0.5 * sh <= h <= 2.0 * sh):
                    continue
                vgap = max(sy0 - y1, y0 - sy1, 0)
                hgap = max(sx0 - x1, x0 - sx1, 0)
                same_line = vgap == 0 and hgap <= 3 * sh
                next_line = vgap <= 1.5 * sh and (hgap == 0 or abs(x0 - sx0) <= 2 * sh)
                if same_line or next_line:
                    strong.append(dict(w, context=True))
                    weak.remove(w)
                    changed = True
                    break
    return strong


def iou(a, b):
    ix = max(0, min(a[2], b[2]) - max(a[0], b[0]))
    iy = max(0, min(a[3], b[3]) - max(a[1], b[1]))
    inter = ix * iy
    union = (a[2] - a[0]) * (a[3] - a[1]) + (b[2] - b[0]) * (b[3] - b[1]) - inter
    return inter / union if union else 0.0


def merge_boxes(words, thr=0.3):
    """Merges repeated detections across variants, keeping the one with the highest confidence."""
    kept = []
    for w in sorted(words, key=lambda d: -d["conf"]):
        if all(iou(w["box"], k["box"]) < thr for k in kept):
            kept.append(w)
    return kept


def drop_oversized(words, shape, max_h, max_w):
    h, w = shape[:2]
    keep, drop = [], []
    for d in words:
        x0, y0, x1, y1 = d["box"]
        (drop if (y1 - y0) > max_h * h or (x1 - x0) > max_w * w else keep).append(d)
    return keep, drop


def grow_boxes(g, words, rel=0.85, dilate=(3, 9)):
    """Grows each detection to the connected set of bright pixels (letters the OCR did not read)."""
    if not words or g.max() < 150:
        return []
    try:
        from scipy import ndimage as ndi
    except ImportError:
        return []
    bright = g >= max(rel * float(g.max()), 150.0)
    labels, _ = ndi.label(ndi.binary_dilation(bright, structure=np.ones(dilate, bool)))
    slices = ndi.find_objects(labels)
    ids = {}
    for d in words:
        x0, y0, x1, y1 = d["box"]
        for lab in set(np.unique(labels[y0:y1, x0:x1])) - {0}:
            ids[int(lab)] = max(ids.get(int(lab), 0.0), d["conf"])
    grown = []
    for lab, conf in ids.items():
        sy, sx = slices[lab - 1]
        grown.append({"text": "(letras ligadas)", "conf": conf, "phi": False,
                      "box": [int(sx.start), int(sy.start), int(sx.stop), int(sy.stop)], "variante": "componente"})
    return grown


# ------------------------------------------------------------------- detection
def detect(arr, settings=None, phi_terms=(), ocr=ocr_boxes):
    """Regions containing text in an (H, W) or (H, W, C) image of any bit depth."""
    settings = settings or Settings()
    g = to_gray8(arr)
    found = []
    for name, img8, min_len in ocr_variants(g):
        for d in ocr(img8, settings, min_len, phi_terms):
            found.append(dict(d, variante=name))
    merged = accept_by_context(merge_boxes(found))
    extra = grow_boxes(g, merged) if settings.grow else []
    keep, drop = drop_oversized(merged + extra, arr.shape, settings.max_h, settings.max_w)
    h, w = arr.shape[:2]
    regions = []
    for d in keep:
        x0, y0, x1, y1 = d["box"]
        x0, y0 = max(x0 - settings.pad, 0), max(y0 - settings.pad, 0)
        x1, y1 = min(x1 + settings.pad, w), min(y1 + settings.pad, h)
        if x1 > x0 and y1 > y0:
            regions.append((x0, y0, x1 - x0, y1 - y0))
    return Detection(regions=dedupe(regions), words=keep, dropped=drop)


def dedupe(regions):
    """Removes regions contained within others (grown boxes often contain OCR boxes)."""
    out = []
    for r in sorted(set(regions), key=lambda r: -(r[2] * r[3])):
        x, y, w, h = r
        if not any(x >= ox and y >= oy and x + w <= ox + ow and y + h <= oy + oh for ox, oy, ow, oh in out):
            out.append(r)
    return sorted(out, key=lambda r: (r[1], r[0]))


# -------------------------------------------------------------- representations
def fill_regions(arr, regions, ring=6):
    """Fills each region with the median of the surrounding ring (per channel). Same shape and dtype."""
    out = arr.copy()
    h, w = arr.shape[:2]
    for x, y, rw, rh in regions:
        x0, y0, x1, y1 = x, y, x + rw, y + rh
        rx0, ry0, rx1, ry1 = max(x0 - ring, 0), max(y0 - ring, 0), min(x1 + ring, w), min(y1 + ring, h)
        region = out[ry0:ry1, rx0:rx1]
        mask = np.ones(region.shape[:2], bool)
        mask[y0 - ry0:y1 - ry0, x0 - rx0:x1 - rx0] = False
        value = np.median(region[mask], axis=0) if mask.any() else np.zeros(out.shape[2:] or (), out.dtype)
        out[y0:y1, x0:x1] = np.asarray(value).astype(out.dtype)
    return out


def overlay(arr, regions):
    """Transparent alpha mask: opaque and black in regions, transparent elsewhere.
    Preserves bit depth per channel and adds alpha (L -> LA, RGB -> RGBA)."""
    color = color_channels(arr)
    ch = 1 if color.ndim == 2 else color.shape[2]
    out = np.zeros(arr.shape[:2] + (ch + 1,), arr.dtype)
    opaque = np.iinfo(arr.dtype).max
    for x, y, rw, rh in regions:
        out[y:y + rh, x:x + rw, -1] = opaque
    return out


def binary_mask(shape, regions):
    """8-bit binary mask: 0 (black) in regions to hide, 255 (white) everywhere else."""
    out = np.full(shape[:2], 255, np.uint8)
    for x, y, rw, rh in regions:
        out[y:y + rh, x:x + rw] = 0
    return out


def regions_json(regions):
    return [{"type": "rect", "x": int(x), "y": int(y), "width": int(w), "height": int(h)} for x, y, w, h in regions]
