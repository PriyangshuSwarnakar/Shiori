"""Groups seasons, films and spin-offs of one series.

The dataset only says that two entries are "related", which also covers crossovers, shared studios and
adverts; following every relation puts 5,700 unrelated titles in one group. So a relation counts only
when the names agree as well.
"""
import collections, re, unicodedata

CROSSOVER = re.compile(r"\s[x×✕]\s|\bvs\b|\bcollab|mameshiba|jump festa|\bcms?\b|isekai quartet|kaginado|"
                       r"anime-?gatari|super robot|carnival phantasm|manner movie|animator mihonichi|animator expo", re.I)
# Real titles that only look like crossovers.
NOT_CROSSOVER = re.compile(r"^(gekijouban )?(hunter x hunter|spy x family|haikyuu)", re.I)
SEQUEL = re.compile(r"\b(2nd|3rd|[4-9]th|second|third|final|season|part|cour|ii+|iv|recap|movie|special|ova|pv|gaiden|"
                    r"kai|specials|mini|the final)\b|\b[2-9]$|[!'][!']", re.I)
LATIN = re.compile(r"^[\u0000-\u024f\u2000-\u206f\u2600-\u26ff]+$")
LEADING = {"gekijouban", "eiga", "movie", "the", "tv", "manga", "ova"}
# Too common as a first word to mean anything on its own.
GENERIC = set("""the a an gekijouban gekijou eiga ova tv movie new shin isekai mahou ore boku watashi kimi my i no
    sekai super little tokubetsu manga anime chibi mini ai koi yume love bai wo tian xiao da world hello dear happy
    star minna otona kodomo inu neko saikyou tensei tantei bishoujo kidou uchuu dai ani one two gakuen shoujo shounen
    seirei hoshi yoru haru natsu fuyu aki sora ao aoi kuro kuroi shiro shiroi akai death black white blue red dream
    magic high shinseiki mobile kikou choujin chou seikimatsu""".split())
# Series whose parts share no opening word.
ALIASES = [
    (re.compile(r"^((bake|nise|neko|hana|tsuki|koyomi|kizu)monogatari|(zoku )?owarimonogatari|monogatari series)\b"),
     ("monogatari", "series")),
    (re.compile(r"^(shin(seiki)? )?evangelion"), ("evangelion", "series")),
]


def words(text):
    text = "".join(c for c in unicodedata.normalize("NFD", text) if not unicodedata.combining(c)).lower()
    return re.findall(r"[^\W_]+", text)


def names(titles):
    out = set()
    for title in titles:
        w = words(title)
        while len(w) > 1 and w[0] in LEADING:
            w = w[1:]
        if w:
            out.add(tuple(w))
            out.update(alias for pattern, alias in ALIASES if pattern.search(" ".join(w)))
    return out


def open_alike(a, b):
    k = 0
    while k < min(len(a), len(b)) and a[k] == b[k]:
        k += 1
    if k == 0:
        return False
    if k == min(len(a), len(b)) and (k > 1 or len(a[0]) > 3):
        return True
    return (k >= 2 and sum(map(len, a[:k])) > 5) or (a[0] not in GENERIC and len(a[0]) >= 4)


def group(rows):
    """Returns a list with the group number of each row."""
    url = {u: i for i, r in enumerate(rows) for u in r["sources"]}
    edges = {(min(i, url[u]), max(i, url[u])) for i, r in enumerate(rows)
             for u in r["relatedAnime"] if u in url and url[u] != i}
    main = [names([r["title"]]) for r in rows]
    every = [names([r["title"], *filter(LATIN.match, r["synonyms"])]) for r in rows]
    main_words = [{w for n in m for w in n} for m in main]
    all_words = [{w for s in [r["title"], *r["synonyms"]] for w in words(s)} for r in rows]
    seen = collections.Counter(w for s in all_words for w in s)
    crossover = [bool(CROSSOVER.search(r["title"])) and not NOT_CROSSOVER.search(r["title"]) for r in rows]

    parent, size = list(range(len(rows))), [1] * len(rows)

    def find(x):
        while parent[x] != x:
            parent[x] = parent[parent[x]]
            x = parent[x]
        return x

    def join(i, j):
        i, j = find(i), find(j)
        if i != j:
            if size[i] < size[j]:
                i, j = j, i
            parent[j] = i
            size[i] += size[j]

    usable = sorted(e for e in edges if not crossover[e[0]] and not crossover[e[1]])
    rest = []
    for i, j in usable:
        if any(open_alike(a, b) for a in main[i] for b in every[j]) or \
                any(open_alike(a, b) for a in main[j] for b in every[i]):
            join(i, j)
        else:
            rest.append((i, j))
    # A rare shared word is weaker evidence: enough to bring in a stray, not to merge two series.
    for i, j in rest:
        shared = main_words[i] & all_words[j] | main_words[j] & all_words[i]
        if any(len(w) > 4 and seen[w] <= 60 for w in shared) and min(size[find(i)], size[find(j)]) <= 3:
            join(i, j)
    return [find(i) for i in range(len(rows))]


def face(members):
    """The entry that stands for the series: well rated, and a beginning rather than a sequel."""
    aired = [r["animeSeason"].get("year") or 9999 for r in members if r["type"] == "TV" and r["status"] != "UPCOMING"
             and any("myanimelist" in u or "anilist" in u for u in r["sources"])]
    start = min(aired, default=0)

    def key(r):
        value = r["rank"] or 0
        if r["type"] == "TV":
            value += 0.5
        if (r["animeSeason"].get("year") or 9999) > start:
            value -= 0.6
        if SEQUEL.search(r["title"]):
            value -= 1.5
        if r["type"] not in ("TV", "MOVIE", "ONA", "OVA") or r["status"] == "UPCOMING":
            value -= 3
        return -value, r["animeSeason"].get("year") or 9999
    return min(members, key=key)
