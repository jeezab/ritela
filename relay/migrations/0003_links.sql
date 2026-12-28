-- Public page loads never read or mutate this table.
CREATE TABLE invite_links (
  slot TEXT PRIMARY KEY,
  owner TEXT NOT NULL,
  guest TEXT,
  offer TEXT NOT NULL,
  reply TEXT,
  owner_ok INTEGER NOT NULL DEFAULT 0,
  guest_ok INTEGER NOT NULL DEFAULT 0,
  expires INTEGER NOT NULL
);
CREATE INDEX invite_links_expiry ON invite_links(expires);
CREATE INDEX invite_links_owner ON invite_links(owner);
