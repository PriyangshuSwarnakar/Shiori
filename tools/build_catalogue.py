"""Turns anime-offline-database.jsonl.zst into the compact SQLite file bundled with the app.

usage: python build_catalogue.py <anime-offline-database.jsonl.zst> <catalogue.bin>
needs: pip install zstandard
"""
import collections, gzip, io, json, math, os, re, sqlite3, sys, tempfile
import zstandard

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import franchises

# Order is the bit position in anime.genres. Only ever append. Kept in step with Genre.kt.
GENRES = {
    "Action": ["action"], "Adventure": ["adventure"], "Comedy": ["comedy"], "Drama": ["drama"],
    "Fantasy": ["fantasy"], "Romance": ["romance"],
    "Sci-Fi": ["sci-fi", "sci fi", "science fiction", "science-fiction"],
    "Slice of Life": ["slice of life", "iyashikei"], "Mystery": ["mystery"], "Horror": ["horror"],
    "Psychological": ["psychological", "psychological drama"], "Thriller": ["thriller", "suspense"],
    "Supernatural": ["supernatural", "supernatural drama"], "Sports": ["sports"], "Music": ["music"],
    "Mecha": ["mecha", "real robot", "super robot", "piloted robot"],
    "Magical Girl": ["magical girl", "mahou shoujo"], "Historical": ["historical"],
    "Isekai": ["isekai", "person in a strange world"], "Military": ["military"],
    "Martial Arts": ["martial arts"], "School": ["school", "school life", "high school"],
}
THEMES = {
    "Time travel": ["time travel", "time manipulation", "time loop"],
    "Coming of age": ["coming of age"], "Post-apocalyptic": ["post-apocalyptic", "post apocalyptic"],
    "Cyberpunk": ["cyberpunk"], "Space": ["space", "outer space", "space opera"],
    "Detective": ["detective", "detectives"], "Crime": ["crime", "organized crime"],
    "Revenge": ["revenge"], "Survival": ["survival", "survival game", "death game"],
    "Super powers": ["super power", "superpowers", "super powers"],
    "Dark fantasy": ["dark fantasy"], "Urban fantasy": ["urban fantasy", "contemporary fantasy"],
    "Vampires": ["vampire", "vampires"], "Demons": ["demon", "demons"], "Youkai": ["youkai"],
    "Samurai": ["samurai"], "Ninja": ["ninja"], "Pirates": ["pirates", "pirate"],
    "Dragons": ["dragons", "dragon"], "Mythology": ["mythology"], "Idols": ["idol", "idols"],
    "Band": ["band", "bands"], "Food": ["food", "cooking", "gourmet", "food and beverage"],
    "Travel": ["travel"], "Family": ["family life", "found family"], "Work life": ["work", "workplace"],
    "Love triangle": ["love triangle"], "Tragedy": ["tragedy"], "Politics": ["politics", "political"],
    "War": ["war"], "Robots & AI": ["artificial intelligence", "robots & android", "android"],
    "Reincarnation": ["reincarnation"], "Tournament": ["tournament", "tournaments"],
    "Games": ["video games", "video game", "strategy game", "virtual reality", "virtual world"],
    "Healing": ["iyashikei", "heart-warming"], "Anti-hero": ["anti-hero"],
    "Philosophy": ["philosophy"], "Amnesia": ["amnesia"], "Cats": ["cats"],
    "Shounen": ["shounen"], "Shoujo": ["shoujo"], "Seinen": ["seinen"], "Josei": ["josei"],
    "Kids": ["kids"],
}


def is_adult(tags):
    # Single loose tags such as "pornography" are attached to ordinary shows (Hunter x Hunter),
    # so anything short of "hentai" needs a second opinion.
    return "hentai" in tags or {"erotica", "adult audience only"} <= tags


# Says nothing about what a show is like, or is not something to browse by.
NOISE = set("""japanese production|present|place|time|earth|asia|japan|new|tropes|manga|novel|game|season|ending|past|
    future|indefinite|stereotypes|the arts|ganbatte|original work|foreign|promotional|other|unknown|speculative fiction|
    based on a manga|cast|setting|elements|themes|content indicators|maintenance tags|dynamic|storytelling|plot continuity|
    japanese|origin|anime influenced|multi anime projects|television programme|source material|target audience""".replace("\n", "").split("|"))
NOISE = {n.strip() for n in NOISE}
UNSUITABLE = re.compile(r"sex|breast|nud|pantsu|panty|porn|hentai|erotic|bounce|incest|loli|shota|bdsm|rape|fetish|"
                        r"18 restrict|adult audience|masturb|orgy|skimpy|bondage|oral|prostitut|suicide|underwear|harassment")
MAINTENANCE = re.compile(r"needs improvement|staff missing|to be deleted$")
SEASON = {"WINTER": 0, "SPRING": 1, "SUMMER": 2, "FALL": 3}
SERVICES = {"mal": r"myanimelist\.net/anime/(\d+)", "anilist": r"anilist\.co/anime/(\d+)",
            "kitsu": r"kitsu\.\w+/anime/(\d+)", "anidb": r"anidb\.net/anime/(\d+)",
            "simkl": r"simkl\.com/anime/(\d+)"}
LATIN = re.compile(r"^[\u0000-\u024f\u2000-\u206f\u2600-\u26ff]+$")


def service_ids(sources):
    joined = "\n".join(sources)
    out = {}
    for name, pattern in SERVICES.items():
        m = re.search(pattern, joined)
        out[name] = int(m.group(1)) if m else None
    return out


def index_tags(rows):
    """Themes first, then every other tag in reasonable use, with spelling variants merged."""
    names = list(THEMES)
    ids = {}
    for tid, aliases in enumerate(THEMES.values(), 1):
        for a in aliases:
            ids.setdefault(a, set()).add(tid)
    taken = set(ids) | {a for aliases in GENRES.values() for a in aliases}
    use = collections.Counter(t for r in rows if not is_adult(set(r["tags"])) for t in r["tags"] if t not in taken)
    variants = collections.defaultdict(list)
    for tag in use:
        if MAINTENANCE.search(tag):
            continue
        # "gun - to be split and deleted" is still about guns.
        flat = re.sub(r"[-\s]+", " ", re.sub(r"\s-+ (do not use|to be ).*", "", tag)).strip()
        if flat not in NOISE and not UNSUITABLE.search(flat):
            variants[re.sub(r"s$", "", flat)].append(tag)
    for spellings in sorted(variants.values(), key=lambda v: -sum(use[t] for t in v)):
        if sum(use[t] for t in spellings) < 12:
            continue
        best = max(spellings, key=use.get)
        best = re.sub(r"\s-+ to be .*", "", best)
        names.append(best[:1].upper() + best[1:])
        for t in spellings:
            ids.setdefault(t, set()).add(len(names))
    return names, ids


def tidy_company(name):
    name = re.sub(r",?\s*(co\.?,?\s*ltd\.?|inc\.?|ltd\.?|k\.k\.)$", "", name).strip()
    return " ".join(w if w[:1].isdigit() else w[:1].upper() + w[1:] for w in name.split())


def main(src, dst):
    with open(src, "rb") as raw:
        lines = io.TextIOWrapper(zstandard.ZstdDecompressor().stream_reader(raw), encoding="utf8")
        meta = json.loads(next(lines))
        rows = [json.loads(l) for l in lines if l.strip()]

    genre_of = {}
    for bit, aliases in enumerate(GENRES.values()):
        for a in aliases:
            genre_of.setdefault(a, 0)
            genre_of[a] |= 1 << bit
    tag_names, tags_of = index_tags(rows)

    # The dataset has no popularity figure. Being listed in many places under many translated
    # titles tracks it well, and damps scores that rest on a handful of votes.
    for r in rows:
        r["pop"] = min(len(r["synonyms"]), 50) + 2 * len(r["sources"])
    scored = [r["score"]["arithmeticMean"] for r in rows if r.get("score")]
    mean = sum(scored) / len(scored)

    for r in rows:
        score = r["score"]["arithmeticMean"] if r.get("score") else None
        confidence = r["pop"] / (r["pop"] + 25)
        if score and score > 9.3:  # no widely watched show averages this; it means a few fans voted
            confidence /= 4
        # Scores given before a show has aired are wishes, not ratings.
        if r["status"] == "UPCOMING":
            score = None
        r["rank"] = confidence * score + (1 - confidence) * mean if score else 0
        r["shown"] = score

    # Most popular first, so that ids and default order agree.
    rows.sort(key=lambda r: (-r["pop"], r["title"]))
    by_url = {u: i for i, r in enumerate(rows, 1) for u in r["sources"]}

    members = collections.defaultdict(list)
    for r, g in zip(rows, franchises.group(rows)):
        members[g].append(r)
    for group in members.values():
        first = franchises.face(group)
        group.sort(key=lambda r: (r is not first, -r["rank"]))
        # Entries known to neither big service are mostly duplicates, so they do not count.
        listed = sum(any("myanimelist" in u or "anilist" in u for u in r["sources"]) for r in group)
        for place, r in enumerate(group):
            r["series"] = (first, place, max(1, listed))

    tmp = tempfile.mktemp(suffix=".db")
    db = sqlite3.connect(tmp)
    db.executescript("""
        PRAGMA page_size=4096; PRAGMA journal_mode=OFF;
        CREATE TABLE meta(k TEXT PRIMARY KEY, v TEXT) WITHOUT ROWID;
        CREATE TABLE anime(
          id INTEGER PRIMARY KEY, uid TEXT NOT NULL UNIQUE, title TEXT NOT NULL, type TEXT NOT NULL,
          episodes INTEGER NOT NULL, status TEXT NOT NULL, season INTEGER, year INTEGER,
          minutes INTEGER, score REAL, rank REAL NOT NULL, pop INTEGER NOT NULL, picture TEXT,
          studios TEXT NOT NULL, genres INTEGER NOT NULL, synonyms TEXT NOT NULL,
          mal INTEGER, anilist INTEGER, kitsu INTEGER, anidb INTEGER, simkl INTEGER,
          adult INTEGER NOT NULL,
          -- series: id of the entry that stands for it. place: 0 for that entry. series_size: listed entries.
          series INTEGER NOT NULL, place INTEGER NOT NULL, series_size INTEGER NOT NULL);
        CREATE TABLE tag(id INTEGER PRIMARY KEY, name TEXT NOT NULL, theme INTEGER NOT NULL, uses INTEGER);
        CREATE TABLE anime_tag(tag INTEGER, anime INTEGER, PRIMARY KEY(tag, anime)) WITHOUT ROWID;
        CREATE TABLE relation(anime INTEGER, other INTEGER, PRIMARY KEY(anime, other)) WITHOUT ROWID;
        CREATE VIRTUAL TABLE search USING fts5(title, synonyms, content='', columnsize=0,
          prefix='1 2 3', tokenize='unicode61 remove_diacritics 2');
    """)
    db.executemany("INSERT INTO meta VALUES(?,?)", [("lastUpdate", meta["lastUpdate"]), ("schema", "2")])
    db.executemany("INSERT INTO tag VALUES(?,?,?,0)",
                   [(i, n, int(i <= len(THEMES))) for i, n in enumerate(tag_names, 1)])
    row_id = {id(r): i for i, r in enumerate(rows, 1)}
    for i, r in enumerate(rows, 1):
        tags = set(r["tags"])
        ids = service_ids(r["sources"])
        # A name for the entry that survives rebuilding the catalogue; user data will refer to it.
        uid = next((f"{s}:{ids[s]}" for s in SERVICES if ids[s]), r["sources"][0].split("//")[1])
        year = r["animeSeason"].get("year")
        quarter = SEASON.get(r["animeSeason"]["season"])
        genres = 0
        for t in tags:
            genres |= genre_of.get(t, 0)
        dur = r.get("duration")
        syn = sorted({s for s in r["synonyms"] if s.lower() != r["title"].lower()},
                     key=lambda s: (not LATIN.match(s), s))
        db.execute(f"INSERT INTO anime VALUES({','.join('?' * 25)})", (
            i, uid, r["title"], r["type"], r["episodes"], r["status"],
            year * 4 + quarter if year and quarter is not None else None, year,
            max(1, round(dur["value"] / 60)) if dur else None, r["shown"], r["rank"], r["pop"],
            None if "no_pic" in r["picture"] else r["picture"],
            "\n".join(tidy_company(s) for s in r["studios"]), genres,
            "\n".join(syn),
            ids["mal"], ids["anilist"], ids["kitsu"], ids["anidb"], ids["simkl"], int(is_adult(tags)),
            row_id[id(r["series"][0])], r["series"][1], r["series"][2]))
        db.execute("INSERT INTO search(rowid,title,synonyms) VALUES(?,?,?)", (i, r["title"], "\n".join(syn)))
        db.executemany("INSERT INTO anime_tag VALUES(?,?)",
                       {(t, i) for tag in tags for t in tags_of.get(tag, ())})
        db.executemany("INSERT INTO relation VALUES(?,?)",
                       {(i, by_url[u]) for u in r["relatedAnime"] if u in by_url and by_url[u] != i})
    db.executescript("CREATE INDEX a_season ON anime(season); CREATE INDEX a_rank ON anime(rank);"
                     "CREATE INDEX a_series ON anime(series, place); CREATE INDEX t_anime ON anime_tag(anime);"
                     "UPDATE tag SET uses=(SELECT count(*) FROM anime_tag JOIN anime ON id=anime WHERE tag=tag.id AND adult=0);"
                     "INSERT INTO search(search) VALUES('optimize'); ANALYZE;")
    db.commit(); db.execute("VACUUM"); db.close()
    os.makedirs(os.path.dirname(dst) or ".", exist_ok=True)
    with open(tmp, "rb") as f, gzip.GzipFile(dst, "wb", 9, mtime=0) as g:
        g.write(f.read())
    print(f"{len(rows)} entries, {os.path.getsize(tmp) / 1e6:.1f} MB, {os.path.getsize(dst) / 1e6:.1f} MB gzipped")
    os.remove(tmp)


main(*sys.argv[1:])
