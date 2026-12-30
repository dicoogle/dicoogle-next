# Backend Quick Start

The backend now starts without an external database dependency.

## Build & Run

```bash
mvn install
java -jar dicoogle-next/target/dicoogle-next-*-exec.jar
```

Default profile is `dev`, which enables:

- DIMSE C-STORE on port `6666`
- DIMSE C-FIND/C-MOVE (Query-Retrieve) on port `1045`
- DIMSE C-ECHO verification available on both ports (Verification SOP class is always registered)
- Writable filesystem storage plugin (`file-rw`)
- Read-only filesystem fallback (`file-ro`)
- Startup validation requiring writable `file` scheme

DIMSE status (current):

- Implemented: C-ECHO, C-STORE, C-FIND (Study Root)
- Implemented: C-MOVE (Study Root)

DIMSE C-STORE currently uses a strict curated list of accepted transfer capabilities (SOP class +
transfer syntax combinations) under `app.dimse.cstore.accepted-transfer-capabilities`.
Incoming C-STORE payloads are normalized and persisted as PS3.10 DICOM files (with preamble and
file meta information).

You can change transfer capabilities at runtime via API:

- `GET /api/system/config/dimse/transfer-capabilities`
- `PUT /api/system/config/dimse/transfer-capabilities/{SOPClassUID}`
- `DELETE /api/system/config/dimse/transfer-capabilities/{SOPClassUID}`
- `POST /api/system/config/dimse/transfer-capabilities/replace`

C-FIND (Study Root) is always enabled when DIMSE server is enabled (`app.dimse.cstore.enabled=true`).
Supported query levels are `STUDY`, `SERIES`, and `IMAGE`.

C-MOVE (Study Root) uses destination AE aliases from
`app.dimse.cmove.destinations`.

Example destination config:

```yaml
app:
  dimse:
    cmove:
      destinations:
        DEST_AE:
          host: 127.0.0.1
          port: 11113
          ae-title: DEST_AE
```

Query behavior:

- Standard C-FIND keys are matched (`StudyInstanceUID`, `SeriesInstanceUID`, `SOPInstanceUID`,
  `PatientID`, `PatientName`, `Modality`, `StudyDescription`, `SeriesDescription`).
- Old Dicoogle-like free-text and `keyword:value` filters are accepted on the same endpoint.
- Mixed queries are supported (for example: free text + strict DICOM keys together).
- Broad queries without UIDs are supported by scanning indexed instances and filtering in-memory.
- Response size is capped by `app.dimse.cfind.max-results` (default `1000`).
- Optional query negotiation supported: `FUZZY` (PN fuzzy matching) and `DATETIME`
  (DT matching/ranges).
- Sequence/nested matching keys are supported for sequence items in the query dataset.
- C-CANCEL stops response emission and now also short-circuits plugin scanning.
- Invalid C-FIND identifiers (missing/unsupported level, invalid range syntax, DT ranges without
  DATETIME negotiation) are rejected with `IdentifierDoesNotMatchSOPClass`.

`keyword:value` filters:

- Any DICOM keyword present in the object can be used (case-insensitive), for example
  `StudyDate`, `AccessionNumber`, `PatientID`, `Modality`, `StudyDescription`.

Config source options:

- `app.dimse.cstore.config.source=yaml` (single-node runtime updates)
- `app.dimse.cstore.config.source=jdbc` (shared multi-node config via DB-backed versioned store)

For JDBC mode, configure:

- `app.dimse.cstore.config.jdbc.url`
- `app.dimse.cstore.config.jdbc.username`
- `app.dimse.cstore.config.jdbc.password`

## Maven Artifacts (GitHub Packages)

`org.dicoogle:dicoogle-next` (plain jar, plus the runnable `exec` classifier) and
`org.dicoogle:dicoogle-next-sdk` are published to GitHub Packages by the
**Publish Maven artifacts** workflow (on `v*` tags, manually, or from **Bump version**).

GitHub Packages requires authentication even for reads. Add a token with `read:packages`
to `~/.m2/settings.xml`:

```xml
<settings>
  <servers>
    <server>
      <id>github</id>
      <username>YOUR_GITHUB_USER</username>
      <password>YOUR_TOKEN</password>
    </server>
  </servers>
</settings>
```

Then reference the repository and dependency in your project:

```xml
<repositories>
  <repository>
    <id>github</id>
    <url>https://maven.pkg.github.com/dicoogle/dicoogle-next</url>
  </repository>
</repositories>

<dependency>
  <groupId>org.dicoogle</groupId>
  <artifactId>dicoogle-next-sdk</artifactId>
  <version>0.0.1</version>
</dependency>
```

To deploy from a machine (with a token that has `write:packages` in the `github` server entry):
`./mvnw -DskipTests -pl dicoogle-next,dicoogle-next-sdk -am deploy`.

## DICOM TLS

DICOM TLS is supported for storage.
Configure DICOM TLS in DIMSE services with the properties in `app.dimse.tls`

```yaml
app:
  dimse:
    tls:
      protocols:
        - TLSv1.2
        - TLSv1.3
      keystore-type: pkcs12
      keystore: "keystore.p12"
      keystore-password: "password"
      truststore-type: pkcs12
      truststore: "truststore.p12"
      truststore-password: "password"
      peer-certificate-required: true
```

A Java keystore should be prepared with
the intended private key and certificate for the TLS servers.
A truststore can be specified to support client authentication,
in which case it is important to set `peer-certificate-required`.
TLS protocols and cipher suites can also be configured
via `app.dimse.tls.protocols` and `app.dimse.tls.cipher-suites`.

Then a separate TLS server running in another port
can be enabled for storage.
If not specified, AE title and bind address are assumed to be
the same as the non-TLS counterpart.

```yaml
app:
  dimse:
    # ...
    cstore:
      # C-STORE SCP without TLS: DICOOGLE-STORE@127.0.0.1:6666
      enabled: true
      ae-title: DICOOGLE-STORE
      bind-address: 127.0.0.1
      port: 6666
      # C-STORE SCP with TLS: DICOOGLE-TLS@127.0.0.1:46666
      tls:
        enabled: true
        ae-title: DICOOGLE-TLS
        port: 46666
```

## Legacy Proxy

dicoogle-next can proxy operations to a legacy Dicoogle v3 instance, enabling incremental migration. When enabled, unmatched HTTP routes and selected operations (search, store, index) are forwarded to the legacy server automatically.

See [docs/legacy-proxy.md](docs/legacy-proxy.md) for full documentation.

## Settings Loading Behavior

Runtime settings follow a **static-first** model:

1. On startup, all settings are built from Spring config properties (`application.yml` / `application-dev.yml`). The static YAML always wins on fresh starts.
2. Persisted `runtime-settings.yml` is only read to restore `moveDestinations` — these are runtime-only values added via the API and cannot be expressed in static YAML.
3. After any API call that changes settings (C-STORE, Query-Retrieve, move destinations), the updated values are saved to `runtime-settings.yml`.
4. On next startup, the static config is loaded first, then `moveDestinations` are overlaid from the persisted file.

Default storage root:

- `./data/storage`

Default API auth credentials:

- username: `dicoogle`
- password: `dicoogle`

## HTTP Endpoints

- `GET /api/system/ping` - Public ping endpoint.
- `GET /api/system/status` - Protected runtime status endpoint.
- `GET /api/system/plugins` - Protected list of loaded plugins.
- `GET /api/actuator/health` - Public health endpoint.
- `GET /api/dicom-web/studies/{StudyUID}/series/{SeriesUID}/instances/{SOPUID}` - Retrieve DICOM instance (`application/dicom`).
- `GET /api/dicom-web/studies` - QIDO-RS study search (`application/dicom+json`).
- `GET /api/dicom-web/studies/{StudyUID}/series` - QIDO-RS series search (`application/dicom+json`).
- `GET /api/dicom-web/studies/{StudyUID}/series/{SeriesUID}/instances` - QIDO-RS instance search (`application/dicom+json`).
- `GET /api/dicom-web/studies/{StudyUID}/metadata` - Study metadata in DICOM JSON (`application/dicom+json`).
- `GET /api/dicom-web/studies/{StudyUID}/series/{SeriesUID}/metadata` - Series metadata in DICOM JSON (`application/dicom+json`).
- `GET /api/dicom-web/studies/{StudyUID}/series/{SeriesUID}/instances/{SOPUID}/metadata` - Instance metadata in DICOM JSON (`application/dicom+json`).

## Manual Testing

### 1) Verify runtime

```bash
curl -u dicoogle:dicoogle http://localhost:8080/api/system/plugins
curl -u dicoogle:dicoogle http://localhost:8080/api/system/status
curl http://localhost:8080/api/actuator/health
```

### 2) DICOM tools used

```
dcmtk
```

### 3) Send one DICOM with C-STORE

```bash
storescu -aet TESTSCU -aec DICOOGLE localhost 6666 /path/to/sample.dcm
```

### 4) Extract UIDs from the same file

```bash
dcmdump +P 0010,0020 +P 0020,000D +P 0020,000E +P 0008,0018 /path/to/sample.dcm
```

Collect:

- `PatientID` (`0010,0020`)
- `StudyInstanceUID` (`0020,000D`)
- `SeriesInstanceUID` (`0020,000E`)
- `SOPInstanceUID` (`0008,0018`)

### 5) Check file storage hierarchy

Stored files use old-style hierarchy under `./data/storage`:

`PatientID/StudyInstanceUID/SeriesInstanceUID/SOPInstanceUID.dcm`

### 6) Retrieve through WADO-RS

```bash
curl -u dicoogle:dicoogle -H "Accept: application/dicom" -o retrieved.dcm \
"http://localhost:8080/api/dicom-web/studies/<StudyUID>/series/<SeriesUID>/instances/<SOPUID>"

curl -u dicoogle:dicoogle \
"http://localhost:8080/api/dicom-web/studies/<StudyUID>/series/<SeriesUID>/instances/<SOPUID>/metadata"
```

### 7) Negative test

```bash
curl -i -u dicoogle:dicoogle \
"http://localhost:8080/api/dicom-web/studies/1.2.3/series/4.5.6/instances/7.8.9"
```

Expected: `404` with `application/problem+json`.

### 8) Query through QIDO-RS

Study-level search:

```bash
curl -u dicoogle:dicoogle \
  "http://localhost:8080/api/dicom-web/studies?PatientName=FELIX&limit=10"
```

Series-level search inside a study:

```bash
curl -u dicoogle:dicoogle \
  "http://localhost:8080/api/dicom-web/studies/<StudyUID>/series?Modality=MR"
```

Instance-level search inside a series:

```bash
curl -u dicoogle:dicoogle \
  "http://localhost:8080/api/dicom-web/studies/<StudyUID>/series/<SeriesUID>/instances?includefield=PatientName&includefield=PatientID"
```

Supported QIDO query parameters:

- Matching keys via DICOM keyword or tag form (e.g. `PatientName`, `StudyDate`, `00100020`).
- `fuzzymatching=true|false` (mapped to PN fuzzy behavior).
- `limit` and `offset` for paging.
- `includefield=all` or repeated `includefield=<Keyword>` for projected responses.

### 9) C-FIND examples (findscu)

Standard Study Root by UID:

```bash
findscu -v -S -k QueryRetrieveLevel=STUDY -k StudyInstanceUID=<StudyUID> \
  -aet TESTSCU -aec DICOOGLE localhost 1045
```

Mixed free-text + keyword filter on same request (old Dicoogle style):

```bash
findscu -v -S -k QueryRetrieveLevel=STUDY -k "PatientName=brain modality:MR" \
  -aet TESTSCU -aec DICOOGLE localhost 1045
```

### 10) C-MOVE example (movescu)

```bash
movescu -v -S -k QueryRetrieveLevel=STUDY -k StudyInstanceUID=<StudyUID> \
  -aet TESTSCU -aec DICOOGLE localhost 1045 DEST_AE
```

### Local CT and segmentation round trip

From `backend/`, run the opt-in case with the Maven wrapper.

```sh
./mvnw -DlocalCtSeg=true -Dtest=DicomwebSegmentationTest -Dsurefire.failIfNoSpecifiedTests=false test
```

Check the report for one passing test with zero skips. The test uses Spring MockMvc,
a temporary file store and a fresh Lucene index. It needs no running archive or
patient data. It starts with files on disk, so it covers QIDO-RS queries and
WADO-RS instance retrieval, excluding upload and network transport.

The [synthetic fixtures](https://github.com/ayaanrustagi/ScanFuzz/tree/2142170799118b78999a9a5a01a9333cacd177b6/scanfuzz/cases/odd-multi-frame)
in `dicoogle-next/src/test/resources/ct-seg/` contain three CT slices and one
binary SEG. Each 7 × 9 mask uses 63 bits, so the second and third frames
start inside a byte. The test checks both series' instance sets, retrieved
identifiers, pixel bytes and decoded mask positions. The frames reference
CT slices 3, 2 and 1 in that order. Comparing each reference separately
catches a swap even when every pixel stays the same.
