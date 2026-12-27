# Region Builder Pipeline

Implemented on 2026-12-20 for Milestone 2 of the v1 open-core plan. The region builder turns an OpenStreetMap extract into one downloadable region pack: a stripped vector map, compressed Valhalla routing tiles, a place search database and a manifest that describes them. Free users download one state or metro-sized pack (150-350 MB target); the packs are rebuilt monthly on an ephemeral Google Cloud or Hetzner VM and published to a private Cloudflare R2 bucket behind the presigned-URL Worker.

Everything lives in [`tools/region-builder/`](../tools/region-builder/) and runs inside one Docker image, so a laptop build and the monthly server build use the same tool versions.

## Quick start

Run these from the repository root. Docker must be running; the first `build.sh` call builds the image, which takes a few minutes, mostly Maven building the Protomaps profile.

```bash
tools/region-builder/build.sh build --region mc-monaco              # build the image, then one pack
tools/region-builder/build.sh --no-build build --region in-goa      # reuse the image
tools/region-builder/build.sh --no-build verify --pack /data/out/in-goa/<build_id>
tools/region-builder/build.sh --no-build catalog --output /data/out/catalog.json
tools/region-builder/build.sh --no-build --dev test                 # unit and smoke tests inside the image
tools/region-builder/build.sh --no-build list-regions --enabled-only
```

`/data` inside the container is `RIDEHUD_DATA_DIR` on the host (default `.tmp/region-builder/`). It holds `cache/` (downloaded extracts and Planetiler's global sources, reused across builds), `work/` (scratch, removed after a successful build unless `--keep-work`) and `out/<region_id>/<build_id>/` (finished packs). `--dev` mounts the source tree over the image's copy so code edits need no rebuild. `RIDEHUD_THREADS`, `RIDEHUD_JAVA_HEAP` and the `R2_*` variables are passed into the container by name, never on a command line.

The first build on a machine also downloads Planetiler's global sources (land and water polygons, Natural Earth, QRank; 2.3 GB) into `cache/`. A state the size of Tamil Nadu builds with a 4 GB Java heap; give Docker Desktop at least 8 GB of memory.

## Files

| Path | Role |
|---|---|
| [`Dockerfile`](../tools/region-builder/Dockerfile) | Builds the patched Protomaps profile with Maven, then layers Java 21, osmium, pyosmium, shapely, jsonschema, rclone, zstd, sqlite3 and a checksum-pinned `pmtiles` CLI onto the pinned Valhalla 3.9.3 image |
| [`build.sh`](../tools/region-builder/build.sh) | Host wrapper: builds the image and runs a subcommand with the data directory mounted |
| [`monthly-build.sh`](../tools/region-builder/monthly-build.sh) | Monthly build on an ephemeral VM and R2 publish, for any provider in `infra/` |
| [`build-region-packs.yml`](../.github/workflows/build-region-packs.yml) | Monthly build on free GitHub runners, published to staging only |
| [`infra/`](../tools/region-builder/infra/README.md) | One-time setup of the R2 bucket (`r2/r2.sh`) and of each VM provider, and the provider scripts the monthly build drives (`gcp/gcp.sh`, `hetzner/hetzner.sh`) |
| [`config/regions.json`](../tools/region-builder/config/regions.json) | Region catalog: source extracts, clip, verification route and searches |
| [`config/tile-profile.json`](../tools/region-builder/config/tile-profile.json) | Map layers, kept attributes and rider overlay kinds |
| [`config/place-categories.json`](../tools/region-builder/config/place-categories.json) | Search categories, keywords and importance weights |
| [`schemas/`](../tools/region-builder/schemas/) | JSON Schemas for the manifest, catalog and region config, and `places.sql` for the search database |
| [`patches/protomaps-multi-layer.patch`](../tools/region-builder/patches/protomaps-multi-layer.patch) | Lets the Protomaps `--layer` flag take a comma-separated list, so unused sources (landcover) are never downloaded |
| [`patches/protomaps-roundabout-oneway.patch`](../tools/region-builder/patches/protomaps-roundabout-oneway.patch) | Marks untagged roundabouts as one way |
| `ridehud_region_builder/cli.py` | Subcommands `build`, `verify`, `catalog`, `fetch-catalog`, `publish`, `publish-catalog`, `check-r2`, `check-storage`, `fetch-sources`, `fetch-extracts`, `list-regions` |
| `ridehud_region_builder/source.py` | Download, snapshot time, clip and admin fallback |
| `ridehud_region_builder/maptiles.py`, `mvt.py`, `rider_overlay.py`, `turn_restrictions.py` | Map stage |
| `ridehud_region_builder/routing.py` | Routing stage |
| `ridehud_region_builder/places.py` | Search stage |
| `ridehud_region_builder/manifest.py`, `publish.py`, `storage.py` | Manifest, catalog, R2 upload and the total storage limit |
| `tests/` | Offline unit and smoke tests (`build.sh --no-build --dev test`) |

## Pipeline

`build --region <id>` runs these stages in order and stops at the first failure. Each stage's seconds are written to `build-report.json` next to the pack.

1. **source**: download the extract(s), read the OSM snapshot time, clip to the region and write the admin fallback. A cached extract is refetched only when Geofabrik has a newer one (`curl -z`), and curl retries every HTTP error, because Geofabrik briefly answers 404 while it swaps in a new daily extract. If that check still fails and the cached copy's data is under two days old (curl `-R` sets its mtime to the server's Last-Modified), the stage logs a warning and builds from the cache; with no cache, or an older one, the region fails.
2. **map**: Planetiler with the patched Protomaps profile, rider overlay, attribute stripping, PMTiles conversion.
3. **routing**: Valhalla admins, tiles and an indexed tile extract, compressed with zstd.
4. **search**: SQLite places database with FTS5 and R-Tree indexes, compressed with zstd.
5. **verify**: reopens every artifact the way the phone will and runs the region's sample route and searches.
6. **hash**: SHA-256 and byte counts of every file, compressed and uncompressed.
7. **manifest**: `manifest.json`, validated against its schema; then the staging directory is renamed to `out/<region_id>/<build_id>/` in one step, so a half-built pack never appears in the output tree.

`build_id` is the UTC start time, `YYYYMMDDTHHMMSSZ`. The builder checks the ID format before starting work and writes the report into the staging directory before the final rename. An existing pack directory is never overwritten.

### Source stage

Each region in `config/regions.json` names one Geofabrik extract (`source.url`) and an optional clip:

| Clip | Effect |
|---|---|
| `{"iso3166_2": ["IN-TN"], "buffer_km": 10, "fill_holes": true}` | The union of the named boundary relations, holes filled (so enclaves such as Puducherry's Karaikal stay in Tamil Nadu's pack), buffered outward so riders near a border still have roads, simplified to 100 m |
| `{"bbox": [minLon, minLat, maxLon, maxLat]}` | A plain rectangle |
| none | The whole extract |

The clip is applied with `osmium extract --strategy smart -S types=multipolygon,boundary`, which keeps ways that cross the edge whole and keeps boundary relations complete for the routing admins. The OSM snapshot time comes from the extract's `osmosis_replication_timestamp` header and is written back into the clipped file.

Some states sit on the edge of a Geofabrik zone. Goa's boundary relation has two coastline ways that only the southern-zone extract holds, and its 10 km buffer reaches into Karnataka, which is also in the southern zone. `source.extra_urls` lists further extracts from the same snapshot; the stage clips each one and merges the results with `osmium merge`, which writes objects that several extracts share only once. Extracts from different snapshots are refused, because merging them would keep two versions of the same object. Without the extra extract the stage stops with "no closed boundary polygon for IN-GA ... add the neighbouring extract to source.extra_urls".

The stage also writes `admin-fallback.osm.pbf` for the routing stage. Zone extracts hold the India country relation but only 15 of its 1,531 border ways, so Valhalla cannot build India's polygon: the routing tiles would carry no country or state codes and no per-country defaults, and every edge would get Valhalla's default for uncovered roads (left-hand), which is right for India only by accident and wrong for a right-hand country. The fallback is a synthetic country relation that carries the real relation's tags (Valhalla 3.9.3 decides the drive side from the country `name` or `name:en`, not from `driving_side`). Its outline is the clip area joined with every same-country state that is complete in the clipped extract, padded by 1 km, because Valhalla gives a state the country's drive side only when the country polygon covers the whole state. The routing stage uses it only when the extract has no country polygon of its own.

## Pack contents

A pack directory holds `map.pmtiles`, `valhalla_tiles.tar.zst`, `places.sqlite.zst`, `manifest.json` and `build-report.json` (build evidence; not uploaded). All `.zst` files are single zstd frames at level 19 with a window of at most 8 MiB (`--zstd=wlog=23`) and a content checksum, so a phone can stream-decompress them with bounded memory.

### map.pmtiles

PMTiles v3, MVT tiles gzip-compressed, zoom 0-14, built from Protomaps basemap commit `42ffaaa4` (tiles schema 4.15.2, Planetiler 0.10.2). Readers already use `min(target zoom, header maxZoom)`, so capping at 14 needs no app change: `PmtilesRoutingProvider` reads zoom 14 (the lowest zoom with `oneway`) and the MapLibre style overzooms past 14.

| Layer | Kept |
|---|---|
| `roads` | `kind`, `kind_detail`, `name`, `name:en`, `ref`, `oneway`, `access`, `is_bridge`, `is_tunnel` |
| `water` | `kind` |
| `earth` | geometry only |
| `boundaries` | `kind`, `kind_detail` |
| `landuse` | `kind`, only for the green kinds the HUD fills (park, forest, grass, nature reserve and similar) |
| `buildings` | `height`, `min_height` for extrusions, footprints to zoom 14; the zoom 15 detail is gone with the cap |
| `places` | `kind`, `kind_detail`, `name`, `name:en`, `min_zoom` |
| `pois` | `kind`, `kind_detail`, `name`, `name:en`, `min_zoom`, only for rider kinds (below) and a few orientation landmarks (station, bus station, aerodrome, hospital, university, stadium, peak, attraction) |
| `restrictions` | `kind`, `profile`, `from_bearing`, `to_bearing`; added by RideHud at zoom 14 only (below) |

These are all the attributes the app's style and offline router read. Dropped entirely: Protomaps `transit` and `landcover` (Daylight landcover is never downloaded), every other attribute including the `name:xx` translations, and non-green landuse. [`config/tile-profile.json`](../tools/region-builder/config/tile-profile.json) is the single list; change it there.

Protomaps puts most fuel, parking and charging POIs at zoom 15 or 16 and never emits traffic signals, speed cameras or level crossings, so a zoom 14 cap would lose exactly the points a rider needs. A single pyosmium pass collects them from the clipped extract and writes them into zooms 13 and 14 of the `pois` layer with `kind`, `name`, `name:en` and `min_zoom` 13: `fuel`, `charging_station`, `drinking_water`, `motorcycle_repair`, `bicycle`, `bicycle_repair_station`, `parking`, `motorcycle_parking`, `bicycle_parking`, `speed_camera`, `traffic_signals`, `level_crossing`, `railway_crossing`, `hospital`, `clinic`, `pharmacy`, `police`, `toilets`, `restaurant`, `fast_food`, `cafe`, `food_court`, `atm`, `bank`, `hotel`, `motel`, `guest_house`, `hostel`, `station` (also small railway halts), `bus_station`, `aerodrome`. The app's `RIDER_POI_KINDS` and `HAZARD_POI_KINDS` decide which of them are drawn, and from which zoom. An area gets its marker at the same interior point Protomaps uses, so a hospital that Protomaps already emits is not drawn twice. The archive's metadata records the overlay counts and sample locations under `ridehud` so verification needs no PBF.

**Turn restrictions.** Protomaps has none, so `turn_restrictions.py` turns OSM `type=restriction` relations into points of a `restrictions` layer at the via node, for the app's cross-region router. `kind` is `no` (this turn is banned) or `only` (every other turn is). `from_bearing` is the course a rider arrives on and `to_bearing` the one they would leave on, in whole degrees, sampled over 15 m like the router's own. `profile` is `motorcycle` or `bicycle` when the ban covers only one of them (from `restriction:motorcycle`, `restriction:bicycle`, `except` and similar tags) and is missing when it covers both. Left out: restrictions through a via way, timed ones, and those whose way passes through the junction, which leaves the arm unclear. The Valhalla tiles read the OSM relations themselves and do not use this layer.

**Roundabouts.** OSM treats `junction=roundabout` as one way even without a `oneway` tag. `patches/protomaps-roundabout-oneway.patch` writes `oneway=yes` for those, so the router does not go round the wrong way.

### valhalla_tiles.tar.zst

A Valhalla 3.9.3 tile extract (`valhalla_build_extract -O`): a tar of graph tiles plus `index.bin`, so the phone opens tiles by offset without scanning the tar. M3's `:offline-valhalla` module pins the same Valhalla version, so the tile format matches. Decompressed, it is used in place; nothing else is needed on the device because the admin polygons are baked into the tiles at build time.

| Build setting | Value | Why |
|---|---|---|
| `include_driving`, `include_bicycle` | true | The app's two costings, `motorcycle` and `bicycle` |
| `include_pedestrian`, `include_platforms`, `include_construction` | false | Riders never use them; dropping pedestrian ways alone saves 17-58% of the file |
| `include_driveways` | true | Trips start and end on driveways; dropping them saved under 2% |
| `hierarchy`, `shortcuts` | true | Fast long routes on the phone |
| `data_processing.use_admin_db` | true | Drive side, country and state codes, per-country access defaults |
| elevation, traffic, transit, landmarks, timezones | off | Not shipped; the phone computes ETAs from device time |

Turn restrictions, street names, roundabouts and oneways come from OSM unchanged; the routing tests build a fixture with each and check the route honours it (a banned left turn forces a detour, a oneway is only routed one way, a roundabout produces "Enter the roundabout and take the 2nd exit onto ...", a footway is never used).

The manifest's routing `content` carries `config_hints`, the minimal object the phone merges into its Valhalla config:

```json
{"mjolnir": {"tile_extract": "{pack_dir}/valhalla_tiles.tar", "tile_dir": "", "traffic_extract": "", "admin": "",
             "timezone": "", "landmarks": "", "hierarchy": true, "shortcuts": true},
 "placeholders": {"{pack_dir}": "directory holding the decompressed pack files on the device"}}
```

It also records `admin_source` (`osm` when the extract had the country polygon, `fallback` when the source stage's synthetic country was used, `none` otherwise) and the level-2 admins with their drive side. Valhalla 3.9.3 builds every edge that no country polygon covers as left-hand traffic, so without the fallback a right-hand country whose extract lost its country relation would route on the wrong side. Verification catches that: every region sets `verify.route.expect_drive_on_right`, and the route's edges are checked one by one.

Valhalla 3.9.3 intermittently segfaults when `valhalla_build_tiles` runs multi-threaded in this image, mostly in the filter step that removing pedestrian edges triggers (6 crashes in 25 threaded runs). The stage runs the filter step single-threaded and the rest threaded (1 crash in 66 runs), and if a step dies on a signal it rebuilds once fully single-threaded. Watch the monthly logs for `died on signal`.

`valhalla_build_admins` prints many `NOT NULL constraint failed: admin_access.admin_id` errors on anything smaller than the planet; Valhalla's own message says to ignore them.

### places.sqlite.zst

An SQLite database (schema version 1) that M3's `:offline-valhalla` `SqlitePlaceSearch` opens read-only after decompressing. It needs SQLite 3.35 or newer with FTS5; R-Tree is optional. [`schemas/places.sql`](../tools/region-builder/schemas/places.sql) is the only definition:

```sql
-- RideHud offline places database (places.sqlite), the single source of truth for its schema.
-- Bump user_version on any change a reader could notice; places.py copies it into meta.schema_version.
PRAGMA user_version = 1;
-- "RADR" in ASCII, so a reader can tell this file from any other SQLite database.
PRAGMA application_id = 1380009042;

CREATE TABLE meta (
    key   TEXT PRIMARY KEY NOT NULL,
    value TEXT NOT NULL
) WITHOUT ROWID;

-- One row per search category; keywords are lowercase words a rider may type to mean that category.
CREATE TABLE categories (
    category TEXT PRIMARY KEY NOT NULL,
    label    TEXT NOT NULL,
    keywords TEXT NOT NULL
) WITHOUT ROWID;

CREATE TABLE places (
    id              INTEGER PRIMARY KEY,
    name            TEXT NOT NULL,
    -- English name when OSM has a different name:en, else NULL.
    name_en         TEXT,
    -- Other names (not name or name_en) joined with ';' (no spaces around it), NULL when there are none.
    alt_names       TEXT,
    category        TEXT NOT NULL,
    kind            TEXT NOT NULL,
    lat             REAL NOT NULL,
    lon             REAL NOT NULL,
    -- 0..1, higher is more prominent; see docs for how it is derived.
    importance      REAL NOT NULL,
    -- Display subtitle such as "Anna Nagar, Chennai"; NULL when no settlement is near.
    context         TEXT,
    -- 1 when name is a category label ("Fuel station") because OSM has no name or brand.
    is_generic_name INTEGER NOT NULL DEFAULT 0,
    osm_type        TEXT NOT NULL CHECK (osm_type IN ('n', 'w', 'r')),
    osm_id          INTEGER NOT NULL
);

-- Fallback for readers built without the R-Tree module.
CREATE INDEX places_lat_lon ON places (lat, lon);

-- External content: the index stores no copy of the text, places holds it.
-- Marks (M*) are token characters so Tamil and other Indic vowel signs and viramas stay inside their words.
CREATE VIRTUAL TABLE places_fts USING fts5 (
    name,
    name_en,
    alt_names,
    content = 'places',
    content_rowid = 'id',
    tokenize = "unicode61 remove_diacritics 2 categories 'L* N* Co M*'",
    prefix = '2 3'
);

-- Points are stored as zero-size boxes; R-Tree coordinates are 32-bit floats (about 1 m at worst).
CREATE VIRTUAL TABLE places_rtree USING rtree (
    id,
    min_lat, max_lat,
    min_lon, max_lon
);
```

`meta` keys: `schema_version`, `region_id`, `build_id`, `osm_timestamp`, `generator`, `tokenizer`, `sqlite_version`, `row_count`, `bbox` (`minLon,minLat,maxLon,maxLat`), `name_languages`, `categories_version`. A reader should check `PRAGMA application_id` is 1380009042 and `PRAGMA user_version` is a version it knows.

What goes in, from [`config/place-categories.json`](../tools/region-builder/config/place-categories.json):

- **Settlements**: `place` city, town, borough, suburb, village, quarter, neighbourhood, hamlet, locality, island, islet, square, isolated dwelling, farm. The last three have `yields` in the config: an object that a main rule also matches, such as a farm with a guest house, keeps that row instead.
- **Streets**: named ways from motorway to service. Ways with the same name within 200 m are merged into one row (split again past 8 km), placed at the middle of the longest merged line. Unnamed motorway to secondary roads are indexed by `ref`, so "NH 66" and "NH66" both find the highway.
- **Rider places**, in the categories `fuel`, `charging`, `parking`, `vehicle_service`, `health`, `emergency`, `toilets`, `drinking_water`, `food`, `lodging`, `viewpoint` (including mountain passes), `transport` and `landmark` (including named beaches). An unnamed fuel or charging station takes its brand or operator, else the category label with `is_generic_name = 1`; the app should show its own localized label for those.
- **Shops**: every other `shop=*` with a name or a brand, in the category `shop` with the OSM value as `kind` ("bakery", "mobile_phone"), and every named `craft=*`. A rule for a specific tag always wins, so a tyre shop stays in `vehicle_service` and a mall in `landmark`. OSM lists far fewer small shops than there are. On 2026-12-23 this added 9,064 rows and 0.6 MiB of download to Tamil Nadu, and 728 rows and 0.06 MiB to Puducherry.
- **Other named places**: schools, banks, dentists, bus stops, cinemas, offices, factories, rivers, lakes, dams, housing areas, buildings and the rest of the named objects a rider could look for, each in a category of its own kind. Their rules are marked `fallback` in the config: they run in file order, and only when no main rule matches, so they never change a row that was already there. When OSM lists several values (`tyres;car_repair`), a rule for any one of them applies. ATMs are listed even without a name. A category word returns its whole category, so give a category `keywords` only when they fit every place in it. For a `key=*` rule, `kind_from_value: false` stores one fixed kind instead of the OSM value, `except` skips values for that rule only, and a rule with `"kind": null` leaves the object out (wastewater ponds).
- **House numbers**: any object with `addr:housenumber` and `addr:street` (or `addr:place`) adds a row named "12 Gandhi Road" in the category `address`, kind `house`, next to the row for the place itself. The category has no keywords.
- **Left out**: values in `ignored_values` (`fixme`, `construction`, `disused` and similar), and tags without a rule, such as rail tracks and platforms, stop positions, substations, farmland, administrative boundaries, streams, and street furniture such as benches.
- **Names**: `name`; `name_en` when OSM's `name:en` differs; `alt_names` from `alt_name`, `old_name`, `short_name`, `official_name` and similar keys (also their language-tagged forms such as `alt_name:ta`) plus local-script `name:xx` (for India: Tamil, Hindi, Telugu, Kannada, Malayalam and the other scheduled languages present; elsewhere a language needs 5% of the named streets, settlements and rider places), at most 12 per row.
- **importance** 0-1: a base by kind plus bonuses for wikidata, capital, population (log scale) and street length.
- **context**: "local settlement, nearest major settlement", for example "Anna Nagar, Chennai".
- Rows outside the region's clip polygon are dropped (smart extracts pull in far-away members of large relations), then near-duplicates are merged. A river or canal mapped in pieces keeps one row per 10 km. A building or land area is dropped when a place of the same name lies within 300 m, unless that place is only named after it, such as a bus stop, a gate or an ATM.

The tokenizer keeps combining marks inside words (`categories 'L* N* Co M*'`). The default `unicode61` splits Tamil words at every vowel sign and virama, which makes prefix searches match unrelated words. Names are NFC-normalized at build time; **the app must NFC-normalize the query too**. `remove_diacritics 2` folds Latin accents, so "cafe rene" finds "Cafe Rene" with its accents.

**Building the FTS query.** Split the NFC-normalized input into runs of letters, digits and marks, wrap each token in double quotes and add `*`: `Anna nag` becomes `"Anna"* "nag"*`. Quoting keeps FTS5 operators (`AND`, `-`, `NEAR`, `:`) out of user input.

**Autocomplete** ranks by text match, a whole-name bonus, importance and distance. `:q` is the FTS query above; `:name` is the typed text, NFC-normalized and trimmed with single spaces; `:lat` and `:lon` may be NULL; `:coslat` is `cos(radians(:lat))`. bm25 is negative, so dividing by the best score gives a 0-1 text quality. `name_match` is 1 when the typed text is the whole name, English name or one alt name and 0.5 when it starts one, so "ooty" puts the town Udhagamandalam (alt name Ooty) above roads called "Gudallur-Ooty Road". Streets with the same name and kind collapse to the best-scoring one, so a highway split into 8 km rows shows once:

```sql
WITH hits AS MATERIALIZED (
    SELECT rowid AS id, bm25(places_fts, 10.0, 10.0, 4.0) AS bm
    FROM places_fts WHERE places_fts MATCH :q
),
best AS (SELECT min(bm) AS bm FROM hits),
typed AS (SELECT lower(:name) AS key),
matched AS (
    SELECT p.id, p.name, p.name_en, p.category, p.kind, p.context, p.lat, p.lon, p.importance,
           hits.bm / best.bm AS bm_quality,
           CASE WHEN lower(p.name) = typed.key OR lower(p.name_en) = typed.key
                     OR instr(';' || lower(p.alt_names) || ';', ';' || typed.key || ';') > 0 THEN 1.0
                WHEN substr(lower(p.name), 1, length(typed.key)) = typed.key
                     OR substr(lower(p.name_en), 1, length(typed.key)) = typed.key
                     OR instr(';' || lower(p.alt_names), ';' || typed.key) > 0 THEN 0.5
                ELSE 0.0 END AS name_match,
           CASE WHEN :lat IS NULL THEN NULL ELSE
               111.32 * (max(abs(p.lat - :lat), abs(p.lon - :lon) * :coslat)
                         + 0.41 * min(abs(p.lat - :lat), abs(p.lon - :lon) * :coslat)) END AS dist_km
    FROM hits, best, typed JOIN places p ON p.id = hits.id
),
ranked AS (
    SELECT *, max(bm_quality, name_match) AS text_quality,
           0.30 * max(bm_quality, name_match) + 0.30 * name_match + 0.25 * importance
           + 0.15 * coalesce(10.0 / (dist_km + 10.0), 0.0) AS score
    FROM matched
),
pool AS (SELECT * FROM ranked ORDER BY score DESC, id LIMIT max(200, 4 * :limit)),
deduped AS (
    SELECT *, row_number() OVER (
               PARTITION BY CASE WHEN category = 'street' THEN lower(name) || '|' || kind ELSE id END
               ORDER BY score DESC, id) AS copy
    FROM pool
)
SELECT id, name, name_en, category, kind, context, lat, lon, importance, text_quality, name_match, dist_km, score
FROM deduped WHERE copy = 1
ORDER BY score DESC, id
LIMIT :limit
```

**Exact name** (name, English name or any one alt name). `:phrase` is the quoted tokens joined with ` + `, so FTS narrows the rows first:

```sql
SELECT p.id, p.name, p.name_en, p.category, p.kind, p.context, p.lat, p.lon, p.importance
FROM places_fts JOIN places p ON p.id = places_fts.rowid
WHERE places_fts MATCH :phrase
  AND (p.name = :name COLLATE NOCASE OR p.name_en = :name COLLATE NOCASE
       OR instr(';' || lower(p.alt_names) || ';', ';' || lower(:name) || ';') > 0)
ORDER BY p.importance DESC, p.id
LIMIT :limit
```

**Nearby** within a radius, optionally one category (`:category` NULL for any). Set `:dlat = :radius_km / 111.32` and `:dlon = :dlat / max(0.01, :coslat)`:

```sql
SELECT * FROM (
    SELECT p.id, p.name, p.name_en, p.category, p.kind, p.context, p.lat, p.lon, p.importance,
           111.32 * (max(abs(p.lat - :lat), abs(p.lon - :lon) * :coslat)
                     + 0.41 * min(abs(p.lat - :lat), abs(p.lon - :lon) * :coslat)) AS dist_km
    FROM places_rtree r JOIN places p ON p.id = r.id
    WHERE r.min_lat <= :lat + :dlat AND r.max_lat >= :lat - :dlat
      AND r.min_lon <= :lon + :dlon AND r.max_lon >= :lon - :dlon
      AND (:category IS NULL OR p.category = :category)
) WHERE dist_km <= :radius_km
ORDER BY dist_km, id
LIMIT :limit
```

Without the R-Tree module, replace the `FROM` and box lines with `FROM places p WHERE p.lat BETWEEN :lat - :dlat AND :lat + :dlat AND p.lon BETWEEN :lon - :dlon AND :lon + :dlon`, which uses `places_lat_lon`. The distance is an octagonal approximation of the equirectangular distance, at most 8% long, which is enough for ranking and radius filters; no planned region crosses the antimeridian.

**Category words** such as "petrol" or "bunk" are app logic, not FTS: match the typed word against `categories.keywords` (lowercase, space-separated) and run the nearby query for that category.

`places.py` implements the same recipes (`search`, `exact`, `nearby`), and `verify_places` runs them on every build: integrity checks, the region's sample searches, and R-Tree and index queries returning identical rows.

### manifest.json

The manifest is the per-pack contract the app reads before downloading anything else. Schema: [`schemas/manifest.schema.json`](../tools/region-builder/schemas/manifest.schema.json) (JSON Schema 2020-12). `manifest.py` adds the checks a schema cannot express (bbox ordering, one file per role, country prefixes).

| Field | Meaning |
|---|---|
| `schema_version` | `1` |
| `region_id` | `^[a-z]{2}-[a-z0-9]+(-[a-z0-9]+)*$`, prefixed with the lowercase country code, e.g. `in-tamil-nadu` |
| `display_name`, `country_code`, `subdivision_codes` | From `regions.json`; `country_code` is ISO 3166-1 alpha-2 |
| `build_id`, `build_date` | UTC build start, as id and ISO 8601 |
| `bbox` | `[minLon, minLat, maxLon, maxLat]` of the clip area, rounded outward to 6 decimals |
| `osm_timestamp` | OSM snapshot time of the source extract |
| `attribution` | Text the app must show: OpenStreetMap (ODbL), Protomaps, Natural Earth |
| `source` | Extract URL, SHA-256 and size, any `extra` extracts, and the clip that was applied |
| `builder` | Pipeline version, git commit, and Protomaps, Planetiler, Valhalla and pmtiles versions |
| `files[]` | `filename`, `role` (`map`, `routing`, `search`), `sha256` and `compressed_bytes` of the file as downloaded, `uncompressed_bytes` and `uncompressed_sha256` after zstd, `compression` (`none` or `zstd`), and a role-specific `content` object |

The app should check `sha256` after download and `uncompressed_sha256` after decompressing, and needs `compressed_bytes` plus `uncompressed_bytes` of free space during install.

## Catalog and R2 layout

`catalog` writes `catalog.json` from the newest pack of each region in `out/`. The monthly driver passes one `--pack <directory>` per successful build to limit the catalog to packs it will upload. Each entry repeats the manifest's identity, bbox and dates, adds `manifest_key`, `download_bytes` (sum of `compressed_bytes`), `install_bytes` (sum of `uncompressed_bytes`) and `tier` (`free`). With `--merge <published catalog>` it keeps every published region that this run did not rebuild, and never replaces a newer published build with an older one, so a run that builds one region cannot drop the others.

Objects in the bucket (with an optional `R2_PREFIX`):

| Key | Cache-Control |
|---|---|
| `packs/<region_id>/<build_id>/map.pmtiles`, `valhalla_tiles.tar.zst`, `places.sqlite.zst`, `manifest.json` | `public, max-age=31536000, immutable` |
| `packs/<region_id>/latest.json` (copy of the newest manifest) | `public, max-age=300` |
| `catalog/v1/catalog.json` | `public, max-age=300` |

The bucket itself, its lifecycle rule and the tokens are set up once with [`infra/r2/r2.sh`](../tools/region-builder/infra/r2/README.md); `check-r2` (run by `r2.sh keys`) writes, stats, reads and deletes a probe object under `_ridehud-probe/` with the builder's own S3 key and lists the prefix. Even when the write step fails, `check-r2` attempts to delete the probe (accepting "not found" if nothing was persisted) and sweeps timestamped probes older than one hour, including legacy names, under `_ridehud-probe/` once delete access is confirmed.

`fetch-catalog` lists the parent prefix to detect a first publish. If the remote catalog is absent and the output file already exists, it stops to avoid merging stale data.

`publish` checks every local artifact against its manifest size and SHA-256 before the first upload. It uploads in the order shown above and checks each object's size after upload, so a reader never sees a manifest or catalog entry whose files are not there yet. Build ids make every pack path immutable; a rebuilt region gets a new directory. Credentials come only from the environment (`R2_ACCOUNT_ID`, `R2_ACCESS_KEY_ID`, `R2_SECRET_ACCESS_KEY`, `R2_BUCKET`), through an rclone remote defined in environment variables with `--config /dev/null`, and are never written to disk or printed; `--dry-run` prints the upload plan with secrets redacted.

## Region config

[`config/regions.json`](../tools/region-builder/config/regions.json) is validated against [`schemas/regions.schema.json`](../tools/region-builder/schemas/regions.schema.json). Each region has `region_id`, `display_name`, `country_code`, `subdivision_codes`, `tier`, `enabled`, `source.url` (an https `.osm.pbf`), optional `source.extra_urls`, an optional `clip`, and `verify` with a sample `route` (`from`, `to`, `expect_drive_on_right`) and `search` names that must be found.

Enabled at launch (`--all-enabled` builds these): Tamil Nadu, Kerala, Karnataka, Andhra Pradesh, Telangana (ISO code `IN-TS` since 2023), Goa and Puducherry, all clipped from Geofabrik's India zone extracts. Disabled test regions: Monaco, Andorra, Luxembourg, Berlin, Greater London and Delaware; build them by id.

To add a region: find the smallest Geofabrik extract that holds it (`https://download.geofabrik.de/index-v1-nogeom.json`), check that its boundary relation has the expected `ISO3166-2` tag, add the entry with a sample route between two real towns and two or three place names, and build it locally once before enabling it.

## Monthly build

Staging packs are built by a [GitHub Actions workflow on free runners](github-workflows-infra.md#monthly-region-builds). The script below is the way to publish to the production bucket.

[`monthly-build.sh`](../tools/region-builder/monthly-build.sh) runs a whole monthly build on a VM that exists only for that run, on Google Cloud or Hetzner Cloud. The one-time setup of the R2 bucket and of each provider is in [`tools/region-builder/infra/`](../tools/region-builder/infra/README.md): [`r2/`](../tools/region-builder/infra/r2/README.md), [`gcp/`](../tools/region-builder/infra/gcp/README.md) and [`hetzner/`](../tools/region-builder/infra/hetzner/README.md). GCP is the default choice while there is no Hetzner account.

```bash
export R2_ACCOUNT_ID=... R2_ACCESS_KEY_ID=... R2_SECRET_ACCESS_KEY=... R2_BUCKET=ridehud-packs
mb() { tools/region-builder/monthly-build.sh --provider gcp --project my-ridehud-project "$@"; }
mb --all-enabled --dry-run                 # print the plan and the billing line, touch nothing
mb --regions in-goa --skip-publish         # a real VM and build, nothing uploaded
mb --all-enabled                           # the monthly run
```

For Hetzner, export `HCLOUD_TOKEN` and use `--provider hetzner` (with `--location` instead of `--project` and `--zone`).

| Flag or variable | Default | Purpose |
|---|---|---|
| `--provider`, `RIDEHUD_PROVIDER` | required | `gcp` or `hetzner`; there is no default, so a run never lands on the wrong cloud |
| `--regions a,b` or `--all-enabled` | required | Which regions to build |
| `--dry-run` | off | Validate flags and variables and print every command with secrets redacted, using the provider's `plan` |
| `--skip-publish` | off | Build and write `catalog.json` but upload nothing; R2 variables are then not needed |
| `--keep-server` | off | Leave the VM for debugging (billed until deleted); the driver prints the commands to log in and delete it |
| `--allow-dirty` | off | Start even with uncommitted changes under `tools/region-builder` (the VM still gets `git HEAD`) |
| `--machine-type T`, `--disk-gb N`, `--spot` | provider defaults | VM size; `--spot` is GCP only, `--disk-gb` is ignored on Hetzner (the disk comes with the server type) |
| `--project`, `--zone` (`RIDEHUD_GCP_PROJECT`, `RIDEHUD_GCP_ZONE`) | gcloud's project, `us-central1-b` | GCP only; the project is never hardcoded |
| `--location` (`HETZNER_LOCATION`) | `fsn1` | Hetzner only |
| `HCLOUD_TOKEN` | required for Hetzner | Hetzner Cloud project token, Read & Write |
| `R2_ACCOUNT_ID`, `R2_ACCESS_KEY_ID`, `R2_SECRET_ACCESS_KEY`, `R2_BUCKET` | required unless `--skip-publish` | R2 S3 key scoped to the bucket |
| `R2_PREFIX` | empty | Key prefix inside the bucket |
| `RIDEHUD_JAVA_HEAP` | `24g` | Planetiler heap |
| `RIDEHUD_THREADS` | all vCPUs | Builder threads |

| Provider | Default VM | Access |
|---|---|---|
| GCP | `c4a-highmem-8` (8 Axion arm64 vCPU, 64 GB) in `us-central1-b`, 200 GB Hyperdisk Balanced, Ubuntu 24.04 with Docker installed at boot | `gcloud compute ssh` through IAP; the VM has no service account and no inbound rule but SSH from IAP |
| Hetzner | `ccx43` (16 dedicated AMD vCPU, 64 GB, 360 GB NVMe) in `fsn1`, `docker-ce` image | A throwaway ed25519 key made for the run |

The driver calls the provider script as a subprocess with the same commands on both clouds (`vm-create`, `vm-exec`, `vm-wait`, `vm-delete`, `vm-list`, `plan`, `billing-note`), so adding a provider means writing one script. Local tools: `git`, `tar`, `python3`, and `gcloud` or `hcloud` plus `ssh`.

What a run does:

1. Refuses to start with uncommitted changes under `tools/region-builder` (the VM builds `git archive HEAD`, so the pack's `builder.git_commit` is exact), and warns about any leftover VM labelled `app=ridehud,role=region-builder`.
2. Installs an `EXIT` trap, creates the VM, waits for Docker on it, and ships the tool with `git archive` over SSH stdin.
3. Builds the image on the VM and builds each region in turn, with a log per region. A failed region is logged and skipped; the others still build and publish, and the script exits 1 at the end.
4. Streams the R2 credentials over SSH stdin into a mode 600 file in `/dev/shm`, fetches the published catalog, merges this run's packs into it, publishes each pack and then the catalog, and deletes the credentials file.
5. Copies manifests, build reports, `catalog.json` and logs to `tools/region-builder/out/<run_id>/` (gitignored), prints sizes, failures, elapsed hours and the provider's billing line, and the trap deletes the VM and its disk. If deletion fails, the driver reports the VM name and exits with an error. Check the provider status and run cleanup to avoid ongoing charges.

If the driver is killed with `SIGKILL`, loses its laptop, or ran with `--keep-server`, the provider's `status` lists what is left and `cleanup` deletes it after a prompt. A GCP spot VM can be preempted mid-build; the regions it had not finished fail, and their logs are lost with the VM.

Regions in the same run reuse source downloads. Allow disk space for the image, source extracts, one region working directory and all finished packs. Monitor R2 storage separately because each run adds immutable builds.

The driver reads R2 keys from the local environment and transfers them to the temporary file described above. See [Keychain setup](../tools/region-builder/infra/README.md#keeping-the-r2-keys-out-of-files) for a macOS wrapper.

## Measured sizes

Full `build` runs on 2026-12-20 from Geofabrik extracts with OSM snapshot 2026-12-18T21:21:19Z, in Docker Desktop on an arm64 Mac (10 CPUs, 8 GB VM) with `RIDEHUD_THREADS=6` and `RIDEHUD_JAVA_HEAP=4g`. Planetiler's global sources (land and water polygons, Natural Earth, QRank) were already cached; the first build on a machine downloads them once, 2.3 GB in all. Sizes in bytes; MiB = 1,048,576 bytes.

| Region | Clipped extract | map.pmtiles | valhalla_tiles.tar.zst (tar) | places.sqlite.zst (sqlite) | Download | Installed | Build |
|---|---:|---:|---:|---:|---:|---:|---:|
| Monaco (`mc-monaco`, no clip) | 708,856 | 204,534 | 168,666 (481,280) | 61,238 (225,280) | 0.41 MiB | 0.87 MiB | 81 s |
| Andorra (`ad-andorra`, no clip) | 3,507,426 | 1,937,533 | 1,039,726 (2,539,520) | 166,156 (552,960) | 3.0 MiB | 4.8 MiB | 86 s |
| Puducherry (`in-puducherry`, four enclaves) | 5,548,181 | 2,146,039 | 3,942,436 (12,359,680) | 298,645 (987,136) | 6.1 MiB | 14.8 MiB | 104 s |
| Goa (`in-goa`, two zone extracts) | 8,855,047 | 6,508,800 | 4,969,884 (14,510,080) | 654,640 (2,068,480) | 11.6 MiB | 22.0 MiB | 107 s |
| Tamil Nadu (`in-tamil-nadu`) | 127,177,211 | 96,785,885 | 147,549,328 (448,307,200) | 6,186,362 (21,536,768) | 238.9 MiB | 540.4 MiB | 292 s |

Small packs take 80-110 s because Planetiler spends about 70 s reading the global sources whatever the region size. Tamil Nadu is the largest launch state and lands at 239 MiB, inside the 150-350 MB budget. Routing is 59% of the download, the map 39% and search 2%. Its stage times were source 12 s, map 159 s, routing 86 s, search 32 s, verify and hash 4 s, and it ran in the 8 GB VM without running out of memory. On GCP's 8 vCPU `c4a-highmem-8` with a 24g heap, Goa took 396 s, most of it first-time downloads that later regions reuse, and came out at the same 11.6 MiB.

The same regions on free GitHub runners (4 vCPU, 16 GB, `RIDEHUD_JAVA_HEAP=4g`) on 2026-12-23, OSM snapshot 2026-12-22T21:21:12Z, with the world sources already cached. "Job" includes loading the shared image and inputs.

| Region | map | routing | search | Download | Installed | Job |
|---|---:|---:|---:|---:|---:|---:|
| Tamil Nadu | 92.3 MiB | 140.7 MiB | 5.9 MiB | 238.9 MiB | 540.4 MiB | 11 min 19 s |
| Karnataka | 90.5 MiB | 104.4 MiB | 5.8 MiB | 200.7 MiB | 427.9 MiB | 8 min 4 s |
| Andhra Pradesh | 82.9 MiB | 93.7 MiB | 5.0 MiB | 181.6 MiB | 382.2 MiB | 11 min 37 s |
| Kerala | 60.6 MiB | 67.8 MiB | 6.9 MiB | 135.2 MiB | 272.5 MiB | 9 min 38 s |
| Telangana | 53.1 MiB | 71.8 MiB | 2.5 MiB | 127.5 MiB | 288.3 MiB | 7 min 28 s |
| Goa | 6.2 MiB | 4.7 MiB | 0.6 MiB | 11.6 MiB | 22.0 MiB | 5 min 15 s |
| Puducherry | 2.0 MiB | 3.7 MiB | 0.3 MiB | 6.1 MiB | 14.8 MiB | 3 min 19 s |

The whole run took 15 min 29 s, and the seven packs add up to about 902 MiB. An earlier Tamil Nadu trial that downloaded everything itself peaked at 5.4 GB of memory and 7.0 GB of disk, against the 16 GB and 14 GB GitHub guarantees.

The other named places, house numbers and the hospital to hostel markers came later. On 2026-12-24, with OSM snapshot 2026-12-22T21:21:12Z, they took Tamil Nadu from 93,850 to 135,524 search rows and from 239.4 to 243.2 MiB of download (search 6.5 to 9.5 MiB, map 92.3 to 93.2 MiB), and Puducherry from 6.1 to 6.5 MiB with 7,768 rows.

What the stripping saves, measured on the Tamil Nadu z14 tiles (uncompressed MVT bytes): landuse 5.6 MB to 2.5 MB, POIs 1.7 MB to 0.9 MB (before the rider overlay adds 8,553 points), places 3.7 MB to 2.5 MB, roads 37.0 MB to 34.2 MB. Capping at zoom 14 removes the zoom 15 building and POI detail altogether. In Valhalla, turning pedestrian ways off cut the tile extract by 17-58% (Andorra, Monaco).

Verification evidence from the Tamil Nadu pack (in `build-report.json`): all eight layers present at zoom 14 and all 13 rider kinds at zooms 13 and 14; a 152.8 km motorcycle route from Chennai with 24 maneuvers on 1,039 edges, all left-hand, admins IN/TN and IN/PY; Tamil-script queries such as the Tamil spelling of Chennai find the city, and the prefix of Madurai in Tamil finds Maduravoyal, Madurai and Madukkarai; "anna nag" finds Anna Nagar; "ooty" finds Udhagamandalam first through its alt name; "marina" finds Marina Beach; a nearby search for fuel within 3 km of Chennai Central returns Bharat Petroleum and Indian Oil stations.

## Tests

The [region staging check](region-staging.md) takes two tiny fixture builds through publisher dry runs, local Worker grants and Android installation. It opens the installed files offline and runs both route profiles.

`tools/region-builder/build.sh --no-build --dev test` runs the whole suite inside the image without network access. The tests cover clipping (enclaves, buffers, a boundary split across two extracts, mixed snapshots), the admin fallback through a real `valhalla_build_admins`, the map codec and attribute filter, Valhalla builds of a fixture with a roundabout, a turn restriction, a oneway and a footway, the places schema, Tamil and accented search, R-Tree against index results, manifest and catalog validation and merging, the region config, the CLI with stubbed stages, an end-to-end offline fixture pack build/verify/catalog/publish flow (`test_pack_e2e.py`), and the R2 probe (including failed-write persisted-probe cleanup and stale `_ridehud-probe/` sweeping) against both a fake rclone and real rclone over a local FakeR2 HTTP server. The shell scripts (`monthly-build.sh`, `gcp.sh`, `hetzner.sh`, `r2.sh`) are tested against fake `gcloud`, `hcloud`, `ssh`, `curl` and `docker` binaries that record their argv: command quoting through `vm-exec`, binary stdin, exit codes, the build, publish and delete order, keep-going after a failed region, idempotent setup, and that no secret reaches an argv or a log. `RIDEHUD_SKIP_VALHALLA_E2E=1` skips the fixture Valhalla builds. The shell tests also pass on the host under macOS `/bin/bash` 3.2 (`RIDEHUD_TEST_BASH=/bin/bash`, with pytest from `uvx pytest`), which is what an operator's Mac runs the driver with.

## Known limits and follow-ups

- The first full GCP run published five of the seven launch states; Telangana and Puducherry still need a rerun (`--regions in-telangana,in-puducherry`), and Hetzner has not run live; see [`todo/progress.md`](../todo/progress.md).
- The rider overlay reads nodes and closed ways; a fuel station, parking or police station mapped only as a multipolygon relation is missed. Hospitals are not, because Protomaps emits those itself.
- `monthly-build.sh` ships `git archive HEAD`, so `tools/region-builder` must be committed before the first real run.
- Search ranking was tuned on Monaco, Andorra, Goa, the fixture and Tamil Nadu spot checks; tune it with real rider queries, including Tamil input. Same-named streets of the same kind in different towns collapse to the best-scoring one per result page, and one-letter prefixes take 20-36 ms on the dev VM.
- Context for a town can name a city up to 30 km away ("Margao, Panaji"); a district name may read better.
- Named objects with no other tag are left out, because nothing says what they are (about 1,700 in Tamil Nadu).
- Valhalla's bicycle costing uses tracks and paths; the app may want `use_roads` or `avoid_bad_surfaces` for road bikes.
- Timezones are not built into the routing tiles (an extra 100 MB+ download per build); no costing the app uses depends on time of day.
