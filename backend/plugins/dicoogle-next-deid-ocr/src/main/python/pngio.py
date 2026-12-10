"""PNG reading and writing that preserves bit depth (8 or 16 bits per channel).

Pillow reads 8-bit PNG and 16-bit grayscale PNG well, but converts 16-bit RGB/RGBA
to 8 bits and cannot write 16-bit grayscale with alpha (LumaA16). Because the specification requires
that the response have the same resolution and bit depth as the request, this module:
  - reads 16-bit PNG with a custom decoder (without interlacing);
  - reads the rest with Pillow (palettes and 1/2/4-bit images are converted to 8 bits);
  - always writes with a custom encoder (color types 0, 2, 4, and 6 at 8 or 16 bits).

The returned arrays have shape (H, W) or (H, W, C), with dtype uint8 or uint16.
"""
import io
import struct
import zlib

import numpy as np

PNG_SIGNATURE = b"\x89PNG\r\n\x1a\n"
_CHANNELS = {0: 1, 2: 3, 4: 2, 6: 4}          # color type -> number of channels
_COLOR_TYPE = {1: 0, 3: 2, 2: 4, 4: 6}        # number of channels -> color type


class PngError(ValueError):
    pass


def _chunks(data):
    if not data.startswith(PNG_SIGNATURE):
        raise PngError("not a PNG")
    pos = len(PNG_SIGNATURE)
    while pos + 8 <= len(data):
        length, kind = struct.unpack(">I4s", data[pos:pos + 8])
        yield kind, data[pos + 8:pos + 8 + length]
        pos += 12 + length


def _header(data):
    for kind, body in _chunks(data):
        if kind == b"IHDR":
            w, h, depth, ctype, _comp, _filt, interlace = struct.unpack(">IIBBBBB", body)
            return w, h, depth, ctype, interlace
        break
    raise PngError("PNG without IHDR")


def _unfilter(raw, h, stride, bpp):
    """Undoes PNG filters row by row. Sub/Up with NumPy; Average/Paeth with pure Python."""
    out = bytearray(h * stride)
    prev = bytearray(stride)
    pos = 0
    for y in range(h):
        ftype = raw[pos]
        line = bytearray(raw[pos + 1:pos + 1 + stride])
        pos += 1 + stride
        if ftype == 1:      # Sub: cumulative sum per channel, modulo 256
            a = np.frombuffer(bytes(line), np.uint8).reshape(-1, bpp).astype(np.uint64)
            line = bytearray((np.cumsum(a, axis=0) & 0xFF).astype(np.uint8).tobytes())
        elif ftype == 2:    # Up
            line = bytearray(((np.frombuffer(bytes(line), np.uint8).astype(np.uint16)
                               + np.frombuffer(bytes(prev), np.uint8)) & 0xFF).astype(np.uint8).tobytes())
        elif ftype == 3:    # Average
            for i in range(stride):
                left = line[i - bpp] if i >= bpp else 0
                line[i] = (line[i] + ((left + prev[i]) >> 1)) & 0xFF
        elif ftype == 4:    # Paeth
            for i in range(stride):
                a = line[i - bpp] if i >= bpp else 0
                b = prev[i]
                c = prev[i - bpp] if i >= bpp else 0
                p = a + b - c
                pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
                pred = a if (pa <= pb and pa <= pc) else (b if pb <= pc else c)
                line[i] = (line[i] + pred) & 0xFF
        elif ftype != 0:
            raise PngError(f"unknown PNG filter: {ftype}")
        out[y * stride:(y + 1) * stride] = line
        prev = line
    return bytes(out)


def _decode_16bit(data, w, h, ctype, interlace):
    if interlace:
        raise PngError("interlaced 16-bit PNG (Adam7) is not supported")
    if ctype not in _CHANNELS:
        raise PngError(f"color type {ctype} is not supported at 16 bits")
    ch = _CHANNELS[ctype]
    idat = b"".join(body for kind, body in _chunks(data) if kind == b"IDAT")
    raw = zlib.decompress(idat)
    bpp = 2 * ch
    stride = w * bpp
    if len(raw) < h * (stride + 1):
        raise PngError("truncated IDAT data")
    pix = np.frombuffer(_unfilter(raw, h, stride, bpp), dtype=">u2").astype(np.uint16)
    return pix.reshape(h, w, ch) if ch > 1 else pix.reshape(h, w)


def read_png(data):
    """Image bytes -> NumPy array (H, W) or (H, W, C), uint8 or uint16."""
    if data.startswith(PNG_SIGNATURE):
        w, h, depth, ctype, interlace = _header(data)
        if depth == 16:
            return _decode_16bit(data, w, h, ctype, interlace)
    from PIL import Image

    try:
        img = Image.open(io.BytesIO(data))
        img.load()
    except Exception as e:  # noqa: BLE001 - any decoding failure is an invalid request
        raise PngError(f"invalid image: {e}") from e
    if img.mode in ("I;16", "I;16B", "I;16L"):
        return np.asarray(img, dtype=np.uint16)
    if img.mode == "I":
        return np.clip(np.asarray(img), 0, 65535).astype(np.uint16)
    if img.mode == "P":
        img = img.convert("RGBA" if "transparency" in img.info else "RGB")
    elif img.mode in ("1", "CMYK", "YCbCr", "LAB", "HSV", "F"):
        img = img.convert("L" if img.mode in ("1", "F") else "RGB")
    return np.asarray(img).copy()


def write_png(arr, level=6):
    """uint8/uint16 (H, W) or (H, W, C) array -> PNG bytes with the same bit depth."""
    arr = np.asarray(arr)
    if arr.dtype not in (np.uint8, np.uint16):
        raise PngError(f"unsupported dtype: {arr.dtype}")
    if arr.ndim == 2:
        arr = arr[..., None]
    h, w, ch = arr.shape
    if ch not in _COLOR_TYPE:
        raise PngError(f"unsupported number of channels: {ch}")
    depth = 16 if arr.dtype == np.uint16 else 8
    rows = np.ascontiguousarray(arr.astype(">u2") if depth == 16 else arr).reshape(h, -1)
    raw = np.hstack([np.zeros((h, 1), np.uint8), rows.view(np.uint8).reshape(h, -1)]).tobytes()

    def chunk(kind, body):
        return struct.pack(">I", len(body)) + kind + body + struct.pack(">I", zlib.crc32(kind + body) & 0xFFFFFFFF)

    ihdr = struct.pack(">IIBBBBB", w, h, depth, _COLOR_TYPE[ch], 0, 0, 0)
    return PNG_SIGNATURE + chunk(b"IHDR", ihdr) + chunk(b"IDAT", zlib.compress(raw, level)) + chunk(b"IEND", b"")
