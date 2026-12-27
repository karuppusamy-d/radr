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
