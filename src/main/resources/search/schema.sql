-- Stage 2 demo database (SQLite). Prices are VND per meter.
CREATE TABLE fabric (
    id              TEXT PRIMARY KEY,
    name            TEXT NOT NULL,
    price_per_meter INTEGER NOT NULL CHECK (price_per_meter > 0)
);

-- Every property of a fabric is one row. grp and tag are the catalog group and id
-- (the same ids the model translates phrases into), so a new catalog id needs no schema change.
CREATE TABLE fabric_tag (
    fabric_id TEXT NOT NULL REFERENCES fabric (id),
    grp       TEXT NOT NULL,
    tag       TEXT NOT NULL,
    PRIMARY KEY (fabric_id, grp, tag)
);
