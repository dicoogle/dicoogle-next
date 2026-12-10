# dicoogle-next-deid-ocr

Dicoogle plugin that removes text burned into image pixels (name, ID, dates, hospital…) using OCR
(Tesseract). The OCR runs in a small Python server that implements the
*Image deidentification server* 1.2.0 specification (`/deidentify`, `/overlay`, `/mask`, `/regions`);
the Java plugin starts that server as a child process, talks to it over HTTP and exposes endpoints in
Dicoogle.

```
Dicoogle (Java)                                     Python (own venv)
┌───────────────────────────────┐   HTTP 127.0.0.1  ┌──────────────────────────────┐
│ DeidOcrController  /api/deid/*│ ────────────────▶ │ deid_server.py  (spec 1.2.0) │
│ DeidOcrPlugin (ServicePlugin) │   PNG ⇄ PNG/JSON  │ deid_core.py    (OCR)        │
│ PythonServerProcess (starts,  │                   │ pngio.py        (PNG 8/16b)  │
│   monitors, restarts Python)  │                   └──────────────────────────────┘
│ DicomPixelDeidentifier        │                              │
│   (DICOM → PNG → regions →    │                         tesseract
│    fills the native pixels)   │
└───────────────────────────────┘
```

## Python environment setup

The server needs the `tesseract` executable and `numpy`, `pillow`, `pytesseract` (and, optionally,
`scipy`). From the `backend/` folder:

```bash
sudo apt install tesseract-ocr            # macOS: brew install tesseract
sh plugins/dicoogle-next-deid-ocr/src/main/python/setup_venv.sh
```

This creates `./data/deid-ocr/venv`, which the plugin uses automatically. To use an interpreter
elsewhere, set `app.deid.ocr.python`. On Windows:

```powershell
py -m venv data\deid-ocr\venv
data\deid-ocr\venv\Scripts\python -m pip install -r plugins\dicoogle-next-deid-ocr\src\main\python\requirements.txt
```

The backend Docker image already installs Python, Tesseract and the venv (`/opt/deid-ocr/venv`).

## Configuration (`app.deid.ocr.*`)

| Property | Default | Meaning |
|---|---|---|
| `enabled` | `false` (`true` in the `dev` profile) | enables the plugin |
| `mode` | `managed` | `managed`: Dicoogle starts the Python server; `external`: uses `url` |
| `url` | | external server (e.g. `http://org:3080`), `external` mode only |
| `python` | | interpreter; empty = `<work-dir>/venv/bin/python` if it exists, otherwise `python3` |
| `work-dir` | `./data/deid-ocr` | venv and scripts extracted from the jar |
| `script-dir` | | folder containing `deid_server.py` (useful during development); empty = scripts from the jar |
| `host` / `port` | `127.0.0.1` / `0` | where the managed server listens (`0` = free port) |
| `conf` / `phi-conf` | `50` / `20` | minimum OCR confidence; and for words resembling PHI terms |
| `sample-frames` / `per-frame` | `5` / `false` | multi-frame: OCR on 5 frames and apply the union to all, or OCR on every frame |
| `phi-from-header` | `true` | uses PatientName, PatientID, AccessionNumber, dates… from the header as `phi` terms |

If the Python server fails to start (Tesseract missing, venv missing…), Dicoogle still starts: the
error is shown in `GET /api/deid/status` and the endpoints answer `503`. If the process dies, it is
restarted on the next request.

## Dicoogle endpoints (authenticated)

| Request | Response |
|---|---|
| `GET /api/deid/status` | status of the plugin and the Python server |
| `POST /api/deid/deidentify` (PNG body, `?phi=`…) | PNG without the text, same resolution and bit depth; `204` if there is no text |
| `POST /api/deid/overlay` | PNG with alpha (L→LA, RGB→RGBA), opaque and black over the text; `204` |
| `POST /api/deid/mask` | 8-bit binary PNG (0 = hide, 255 = keep); `204` |
| `POST /api/deid/regions` | `[{"type":"rect","x":..,"y":..,"width":..,"height":..}]`; `[]` if none |
| `GET /api/deid/instance/regions?uid=<SOPInstanceUID>` | regions with text in a stored instance, per frame |
| `GET /api/deid/instance/clean?uid=<SOPInstanceUID>` | DICOM copy with cleaned pixels (`application/dicom`); `204` if none |

Options for `instance/*`: `provider`, `perFrame`, `phiFromHeader`, `phi` (repeatable).

```bash
TOKEN=...   # POST /api/login
curl -H "Authorization: Bearer $TOKEN" -X POST "http://localhost:8080/api/deid/deidentify?phi=Matthew" \
     --data-binary @image.png -o image_anonymized.png
curl -H "Authorization: Bearer $TOKEN" "http://localhost:8080/api/deid/instance/clean?uid=1.2.3..." -o clean.dcm
```

The Python server can also be used on its own, exactly as in the specification:

```bash
python src/main/python/deid_server.py --port 3080
curl -X POST "http://127.0.0.1:3080/deidentify?phi=Matthew&phi=Patrick" --data-binary @image.png -o image_anonymized.png
```

## How it works

1. The image is converted to 8-bit grayscale (maximum of the channels, normalized) and OCR runs on
   3 variants: binarized bright pixels, inverted grayscale and grayscale (upscaled 2×).
2. Words with confidence ≥ `conf` count on their own. Weak words (confidence between 25 and `conf`,
   or 1–2 characters below 85) only count if they are in the same text block as a confident word
   or if they resemble a `phi` term. This catches lines that Tesseract reads poorly (e.g.
   `DOE^JANE` with confidence 32) without turning anatomy noise into "text".
3. Each detection is grown to the connected bright letters (scipy), boxes too large to be text are
   discarded (likely anatomy), and each region gets a 4 px margin.
4. `/deidentify` fills each region with the median of the ring of surrounding pixels, per channel.
   For DICOM, the filling is done in Java directly on the native values (signed, 12/16 bits…), so
   the rest of the file stays the same. The copy gets new SOP Instance UID and Series Instance UID
   values and an entry in *De-identification Method* (0012,0063).

## Limitations

- **Only the pixels** are processed: DICOM metadata (name, ID, dates…) is left as is.
- OCR can miss text: always check visually before sharing.
- DICOM: native little-endian transfer syntaxes only (uncompressed); 1 or 3 samples; 8 or 16 bits.
  Anything else answers `415`.
- Multi-frame: by default text is assumed to be fixed (5 sampled frames); counters that change from
  frame to frame need `perFrame=true` (slower).
- Interlaced (Adam7) 16-bit PNG is not supported; palettes are converted to RGB.

## Tests

```bash
# Python (requires tesseract)
python -m unittest discover -s src/test/python -v
# Java
mvn -pl plugins/dicoogle-next-deid-ocr -am test
```
