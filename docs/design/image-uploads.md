# Image uploads: task photos and proof photos

Status: design, P2. Flyway range `V40–V49`.

## Problem

- A **task photo** helps people recognise what a task means ("this is the laser cutter lens, it's behind the
  flap"). It also makes the kiosk and the QR sheet friendlier.
- A **proof photo** on a claim ("here's the empty bin") keeps everyone honest. For some tasks it's just nice to
  look at ("look how clean the workbench is").

Phone photos are large, come in odd formats (HEIC) and carry metadata, including the GPS position of whoever took
them. The backend is now stateless (stream C), so a file on one instance's disk isn't visible to the other instances.

## User-visible behaviour

- **Task form** (manage): an optional "Photo" file input. The task page shows the photo. The index and kiosk show a
  small thumbnail. "Remove photo" is a checkbox.
- **Per-task proof setting:** `NONE` (default), `OPTIONAL` or `REQUIRED`.
  - With `OPTIONAL` or `REQUIRED`, the claim block gains a "Add a photo" input. On phones this opens the camera
    (see *Camera capture*).
  - `REQUIRED` refuses a claim without a photo, with a friendly message in the UI and a 400 on the API.
- **History:** a claim with a photo shows a thumbnail. Click it for the full image.
- **Celebration page:** it shows the proof photo ("Before/after" is out of scope).
- **Who sees proof photos:** see *Security*. By default, logged-in members only, even when public-read is on.
- **Retention:** proof photos are deleted after `hackspace.images.proof-retention` (default 90 days). The history
  then shows "photo expired". Task photos stay until they're replaced, or until 30 days after the task is archived.

## Storage

The backend must be stateless, so local disk only works for a single instance.

| Option | Pros | Cons |
|---|---|---|
| **Database** (`bytea` on Postgres, `blob` on H2) | Zero extra infrastructure. Backups already cover it. Works multi-instance. Transactional with the claim. | Bigger DB and backups. Serving goes through the app. |
| **Filesystem** | Simple. Cheap to serve. | Needs a shared volume (NFS) for more than one instance. Not transactional. Backups are separate. |
| **S3-compatible** (MinIO, Garage, Ceph RGW, AWS) | Scales. Can serve via presigned URLs. | Another service to run and secure. Not transactional. Needs an SDK dependency (or hand-rolled SigV4). |

**Recommendation: store in the DB by default, behind an `ImageStore` interface with an optional S3 implementation.**

- After re-encoding, a proof photo is about 150–300 KB (1600 px JPEG) plus a 15 KB thumbnail.
- At a busy hackspace (say 3,000 photo claims a year), with 90-day retention, that's under 300 MB in the table. That
  is fine for Postgres, and it removes all the "which instance has the file" problems.
- Filesystem storage becomes an `ImageStore` implementation that people can opt into (`fs`). The docs say it's
  single-instance or shared-volume only.
- S3 is a later implementation (`s3`), and the interface is shaped so it fits:

```java
public interface ImageStore {
    void put(String id, Variant variant, byte[] jpeg);   // called inside the claim/task transaction
    Optional<Resource> get(String id, Variant variant);  // streamed to the client
    void delete(String id);                              // idempotent
}
```

With the DB store, images go through `JdbcTemplate` (stream bytes, not loaded into a JPA entity), so the `Task` and
`Completion` entities never carry blobs.

S3 is not transactional. Write the object before commit, and register a `TransactionSynchronization` that deletes it
on rollback. A daily sweep deletes objects that no `image` row refers to and that are more than a day old (this
covers crashes between the put and the commit).

## Processing pipeline (server side, always)

1. **Size limit at the servlet.**
   - Set `spring.servlet.multipart.max-file-size=10MB` and `max-request-size=12MB`. Boot's defaults are 1 MB and
     10 MB, which is too small for phone photos.
   - Raise Tomcat's `max-swallow-size` to match, so an oversized upload gets a clean 413 page instead of a reset
     connection.
   - Make both configurable: `hackspace.images.max-upload` sets both.
2. **Sniff the content type from the magic bytes.** Ignore the client's `Content-Type` and the filename.
   - Accept JPEG (`FF D8 FF`), PNG (`89 50 4E 47 0D 0A 1A 0A`), WebP (`RIFF....WEBP`) and HEIC/HEIF (`ftypheic`,
     `ftypmif1` at offset 4).
   - Everything else gets a 415 with a friendly message. GIF and SVG are refused (no animation, and SVG is a script
     vector).
3. **Check dimensions before decoding** (decompression bombs).
   - Read the header with `ImageIO.getImageReaders(...)` and `reader.getWidth(0)/getHeight(0)`.
   - Refuse anything over 50 megapixels.
   - Decode with `ImageReadParam.setSourceSubsampling` so that a 48 MP photo is read at about 2× the target size,
     not at full size (memory stays around 20 MB per decode).
   - Limit concurrent decodes with a small semaphore (2 per instance), so that a burst of uploads can't exhaust the
     heap.
4. **Apply EXIF orientation, then drop all metadata.**
   - Read the orientation tag first (`com.drewnoakes:metadata-extractor`, small and dependency-free). Otherwise
     portrait phone photos come out sideways once the tag is gone.
   - Rotate or flip the pixels.
   - **Re-encode** to a fresh JPEG with `ImageIO`, writing no metadata at all. That removes EXIF (GPS, camera
     serial), XMP, IPTC and embedded thumbnails (which can show the un-cropped original). Re-encoding also defuses
     polyglot files and malformed-segment exploits aimed at viewers.
5. **Variants:** `full` (long side ≤ 1600 px, quality 0.82) and `thumb` (long side ≤ 320 px). Convert to sRGB.
   Flatten PNG transparency onto white.
6. **Format support:**
   - JDK `ImageIO` reads JPEG (not CMYK) and PNG.
   - Add **TwelveMonkeys** `imageio-jpeg` (CMYK and broken JPEGs) and `imageio-webp` (read). Both are pure Java and
     BSD-licensed.
   - **HEIC** has no good pure-Java decoder. Two things mostly make this moot:
     - iOS Safari converts HEIC to JPEG when a file input's `accept` doesn't list HEIC.
     - Android cameras produce JPEG.
     - So `accept="image/jpeg,image/png,image/webp"`, and a server-side HEIC upload gets a 415 ("please share as
       JPEG").
   - Open question below.

Do this work **before** taking the task row lock in `TaskService.claim`. It's CPU-heavy, and the lock should be held
for milliseconds.

## Data model

```sql
-- V40__images.sql
create table image (
    id          varchar(36)  not null,          -- random UUID; also the URL key (unguessable, not sequential)
    kind        varchar(8)   not null,          -- TASK | PROOF
    width       integer      not null,
    height      integer      not null,
    bytes       integer      not null,          -- size of the full variant
    sha256      varchar(64)  not null,          -- of the full variant; ETag, and dedupe if ever wanted
    store       varchar(8)   not null,          -- DB | FS | S3 (where the bytes live)
    created_at  timestamp(6) with time zone not null,
    created_by  varchar(255) not null,
    primary key (id)
);
create index image_kind_created on image (kind, created_at);

alter table task add column image_id varchar(36);
alter table task add column photo_proof varchar(8) default 'NONE' not null;  -- NONE | OPTIONAL | REQUIRED
alter table completion add column photo_id varchar(36);                      -- claimer's row only, like data
```

```sql
-- db/vendor/postgresql/V41__image_data.sql   (h2: same, with "blob" instead of "bytea")
create table image_data (
    image_id varchar(36) not null,
    variant  varchar(8)  not null,   -- FULL | THUMB
    data     bytea       not null,
    primary key (image_id, variant),
    constraint image_data_image_fk foreign key (image_id) references image (id) on delete cascade
);
```

Use plain `bytea`, not Postgres large objects: large objects need `lo_unlink` or `vacuumlo`, or they leak. Leave out
foreign keys from `task.image_id`/`completion.photo_id` to `image`, because retention deletes `image` rows while the
completion stays. The views treat a missing image as "expired".

## API and UI changes

**UI (no-JS first):**
- The task form and claim form become `enctype="multipart/form-data"`. CSRF should keep working: the hidden
  `_csrf` field is in the multipart body, and Spring Security's documentation covers this case. This hasn't been
  verified in this app, though, so it's covered by an explicit MockMvc test (see *Test plan*). If it fails, add
  Spring's `MultipartFilter` ahead of the security filter chain.
- The claim stays a single POST, with the photo in the same form as the co-claimers and extra data, and then the
  usual POST-redirect-GET to the celebration page. So there's no two-step upload in the UI and no orphan images.
- htmx: a boosted form with `enctype="multipart/form-data"` is sent by htmx as `FormData`. `hx-disabled-elt` already
  stops double submits. Add an optional `<progress>` bound to `htmx:xhr:progress` (JS only).
- **Refused claim (dead time, validation, required photo missing):** the image is not stored (the transaction rolls
  back, and for S3 the rollback hook deletes it). The no-JS page says "your photo wasn't saved, please attach it
  again". This is the same limitation A already notes for extra data. Keeping the file across a redirect would need
  server state, which we refuse to add.

**Camera capture (PWA and mobile):**
```html
<input type="file" name="photo" accept="image/jpeg,image/png,image/webp" capture="environment">
```
- `capture="environment"` opens the rear camera directly on Android and iOS, which is right for "proof". It also
  means you can't pick an old photo from the gallery. That's a feature for proof photos. Leave it off the task
  photo input.
- Desktop browsers ignore `capture`.
- An optional JS enhancement downscales in a `<canvas>` before upload, to save mobile data. The server still
  re-encodes everything, because it never trusts the client's processing.
- The service worker (stream B) caches static assets by path allowlist. `/img/**` must **not** be added: proof
  photos are authenticated content.

**Serving:**
- `GET /img/{id}.jpg` and `GET /img/{id}.thumb.jpg`, permission-checked (see *Security*). Headers:
  - `Content-Type: image/jpeg` (we only ever serve our own re-encoded JPEGs)
  - `X-Content-Type-Options: nosniff`
  - `Content-Disposition: inline; filename="<id>.jpg"`
  - `Content-Security-Policy: default-src 'none'; sandbox` (harmless for images, and kills anything else)
  - `Cross-Origin-Resource-Policy: same-origin`
  - `Cache-Control: private, max-age=86400, immutable` for proof photos. Use `public` for task photos only under
    public-read. IDs never change content, so `immutable` is safe.
  - `ETag` = sha256.
- With S3, still serve through the app (simple, and permission checks stay in one place). Presigned redirects are a
  later optimisation.

**API (additive):**
- `POST /api/v1/tasks/{slug}/claim` also accepts `multipart/form-data`, with a `request` part (the existing
  `ClaimRequest` JSON) and a `photo` part. The JSON body keeps working unchanged. One request means no orphans, and
  the photo is stored atomically with the claim.
- `PUT /api/v1/tasks/{slug}/image` (multipart `photo`, manage) and `DELETE /api/v1/tasks/{slug}/image` (manage).
- Task JSON gains `imageUrl` (null if none) and `photoProof`. History and completion JSON gain `photoUrl`.
- `task.claimed` events gain `photoUrl` in the JSON payload only (no change to the `PointsEvent` record, so plugins
  compiled against it keep working). Discord/Slack can't fetch an authenticated URL, so the webhook sinks link to it
  rather than embedding it.

## Security and permissions

| Action | Permission (both modes) |
|---|---|
| Set or remove a task photo | `manage` on the task |
| Attach a proof photo | part of the claim: `claim` on the task |
| View a task photo | same as viewing the task (public under public-read) |
| View a proof photo | logged in **and** (`claim` or `manage` on that task), or the photo's own uploader |
| Delete a proof photo early | the uploader, or `delete` on the task |

- UMA mode: no new scopes. Viewing a proof photo costs one UMA decision per task per request. History pages showing
  many thumbnails should call `permissionsOn(auth, task)` once per page and pass the result down, not once per image.
- Proof photos can show people's faces, so they're never public by default. `hackspace.images.public-proof=true`
  opts in to "proof follows public-read".
- Image IDs are random UUIDs, but the permission check is what protects them. Treat unguessability as defence in
  depth only.
- Refuse uploads from a member who isn't allowed to claim **before** reading the body into the decoder (the
  permission check comes first in `claim`). The servlet size cap still bounds what an unauthenticated client can
  make the server buffer.
- Spring's multipart temp files go to `java.io.tmpdir`. Temp files are request-scoped, so that's fine for
  statelessness. Make sure the container has a few tens of MB of tmp.

## Multi-instance and stateless

- With the DB store, any instance can serve any image, writes are transactional with the claim, and there's no
  shared disk.
- **Retention sweep** (daily, every instance): `delete from image where kind='PROOF' and created_at < ?`. It's
  idempotent, so two instances running it at once is harmless (each deletes what's left). S3 objects are deleted
  after the row delete commits. Orphan sweep as above.
- Decoding is CPU-bound and per request, with no shared state. The decode semaphore is per instance on purpose.

## Test plan

- Unit tests:
  - magic-byte sniffing (each accepted type, plus GIF, SVG, HTML disguised as `.jpg`, and a truncated file)
  - dimension guard (a crafted 30,000×30,000 PNG header gets a 400 without allocating)
  - orientation (a fixture with EXIF orientation 6 comes out portrait)
  - **metadata stripped** (a fixture with GPS EXIF; re-read the output with metadata-extractor and assert no
    GPS/EXIF/XMP directories)
  - CMYK JPEG
  - WebP
- `ImageStore` contract tests run against the DB store on H2, the DB store on Postgres (the vendor migration) and
  the FS store.
- MockMvc tests:
  - multipart claim with CSRF: with a token (passes) and without (403)
  - claim with photo during dead time gets 409, and no `image` row is left
  - `REQUIRED` without a photo gets 400
  - an oversized upload gets 413 and a friendly page, with Boot's default limit raised as configured
  - the API claim accepts JSON and multipart
  - serving headers
  - proof photo: anonymous under public-read gets 401/redirect, a member without claim gets 403, a member with
    claim gets 200
- UMA-mode test: proof view denied when Keycloak says no.
- Browser (`dev/e2e`): claim with photo, JS on and off (the boosted multipart form). Check that the history
  thumbnail renders. Check `capture` on the input. Check that the SW never caches `/img/**`.
- Two-instance check: upload via instance A, view via instance B.
- Retention: with a fixed clock, the sweep removes old proof photos and the history shows "photo expired".

## Size estimate

**M**, about 3–4 agent-days:
- the pipeline and `ImageStore` (DB and FS)
- schema
- task form, claim form and history
- serving and permissions
- API multipart
- tests

S3 adds about 1 day (hand-rolled SigV4 PUT/GET/DELETE is about 150 lines, or the AWS SDK at roughly 10 MB of jars).

## Open questions for the humans

- **Storage backend?** Recommend **the DB by default**, FS as an opt-in for single instances, and S3 only if
  someone asks.
- **Who can see proof photos?** Recommend **logged-in members with claim/manage on the task**, never anonymous by
  default (faces), with a `public-proof` opt-in.
- **Retention for proof photos?** Recommend **90 days**, configurable, and 0 = keep forever.
- **HEIC uploads:** refuse with "share as JPEG", or add a native decoder (libheif via a sidecar)? Recommend
  **refuse**. iOS converts for us when `accept` omits HEIC.
- **Force the camera (`capture`) on proof photos?** Recommend **yes** for proof (stops reusing old photos), and
  **no** for task photos.
- **Photo on joint claims:** claimer only, or each participant? Recommend **claimer only**, like extra data.
- **Should a task's `REQUIRED` proof apply to sensor completions** (see sensors-spi.md)? Recommend **no**: sensors
  are exempt.
