"""Works out what every title is about, for search by description and recommendations.

usage: python build_ai.py <catalogue.db> <synopses.jsonl> <output folder> light
       python build_ai.py <catalogue.db> <synopses.jsonl> <output folder> standard|strong <model folder>
needs: pip install numpy scipy safetensors tokenizers onnx

catalogue.db    the unpacked catalogue.bin
synopses.jsonl  one {"id": kitsu id, "s": synopsis} a line. They are only read here; the app gets numbers, not texts.
model folder    standard: all-MiniLM-L6-v2 as model.fp16.safetensors; strong: bge-small-en-v1.5 as onnx/model.onnx. Both with tokenizer.json

Writes <name>.shiori-ai: the model with one byte a weight (none in light), then what every title is about. AiPacks.kt, Reader.kt and Meaning.kt
have to match, and AiPacks.kt holds the size and fingerprint printed at the end.
"""
import collections, hashlib, json, math, os, pickle, re, sqlite3, struct, sys, unicodedata
from concurrent.futures import ThreadPoolExecutor
import numpy as np
from safetensors.numpy import load_file
from scipy.sparse import csr_matrix
from scipy.sparse.linalg import svds
from scipy.special import erf
from tokenizers import Tokenizer

GENRES = ("Action|Adventure|Comedy|Drama|Fantasy|Romance|Sci-Fi|Slice of Life|Mystery|Horror|Psychological|Thriller|Supernatural|Sports|Music|"
          "Mecha|Magical Girl|Historical|Isekai|Military|Martial Arts|School").split("|")
FEEL = 96
PLAIN = set(("a an the and or of to in on at by for with from is are was were be been being it its this that these those who whom whose which what "
             "when where how he she his her him they them their i you your we our as but not no so if than then there into about after before while "
             "during all any each some such only own same very can will just do does did has have had having anime show series movie something "
             "someone one two up down out over under again more most other also").split())
ENDINGS = [("iness", "y"), ("ational", "ate"), ("ations", "ate"), ("ation", "ate"), ("fulness", "ful"), ("ies", "y"), ("ied", "y"), ("ing", ""),
           ("edly", ""), ("ed", ""), ("ers", "er"), ("es", ""), ("s", "")]


def root(w):
    for end, instead in ENDINGS:
        if w.endswith(end) and len(w) - len(end) >= 3 and not w.endswith("ss"):
            w = w[:-len(end)] + instead
            if end in ("ing", "ed") and len(w) > 3 and w[-1] == w[-2] and w[-1] not in "ls": w = w[:-1]
            break
    return w[:-1] if len(w) > 4 and w.endswith("e") else w


def roots(text):
    text = "".join(c for c in unicodedata.normalize("NFD", text.lower()) if not unicodedata.combining(c)).replace("'s", "").replace("’s", "")
    return [root(w) for w in re.findall("[a-z0-9]+", text) if len(w) > 1 and w not in PLAIN]


def fnv(word):
    h = 0x811C9DC5
    for b in word.encode(): h = ((h ^ b) * 16777619) & 0xFFFFFFFF
    return h - (1 << 32) if h >> 31 else h


class Model:
    """The model with the weights the phone will have, so that both sides see the same."""

    def __init__(self, folder, strong):
        self.first = strong  # Whether the first token speaks for the sentence, or the mean of all.
        self.prefix = "Represent this sentence for searching relevant passages: " if strong else ""  # Goes before what people type, not before descriptions.
        w = onnx_weights(os.path.join(folder, "onnx", "model.onnx")) if strong else {
            k.replace("bert.", ""): v.astype(np.float32) for k, v in load_file(os.path.join(folder, "model.fp16.safetensors")).items() if v.dtype.kind == "f"}
        depth = 1 + max(int(k.split(".")[2]) for k in w if k.startswith("encoder.layer."))
        self.tokenizer = Tokenizer.from_file(os.path.join(folder, "tokenizer.json"))
        self.tokenizer.truncation = None; self.tokenizer.padding = None
        self.vocabulary = json.load(open(os.path.join(folder, "tokenizer.json")))["model"]["vocab"]
        self.tokenizer = self.tokenizer.compile()
        self.file = bytearray(b"SHIREAD2" + struct.pack("<iii", depth, self.first, len(self.prefix)) + self.prefix.encode())
        words = "\n".join(sorted(self.vocabulary, key=self.vocabulary.get)).encode()
        self.file += struct.pack("<i", len(words)) + words
        norm = lambda n: (self.plain(w[n + ".weight"]), self.plain(w[n + ".bias"]))
        dense = lambda n: (self.grid(w[n + ".weight"]), self.plain(w[n + ".bias"]))
        self.words = self.grid(w["embeddings.word_embeddings.weight"])
        # There is only one kind of text here, so its constant goes into the first bias of all: the places.
        self.places = self.grid(w["embeddings.position_embeddings.weight"] + w["embeddings.token_type_embeddings.weight"][0])
        self.start = norm("embeddings.LayerNorm")
        self.layers = []
        for i in range(depth):
            p = f"encoder.layer.{i}."
            self.layers.append([dense(p + "attention.self.query"), dense(p + "attention.self.key"), dense(p + "attention.self.value"),
                                dense(p + "attention.output.dense"), norm(p + "attention.output.LayerNorm"), dense(p + "intermediate.dense"),
                                dense(p + "output.dense"), norm(p + "output.LayerNorm")])

    def grid(self, m):
        scale = np.maximum(np.abs(m).max(1), 1e-9) / 127
        q = np.round(m / scale[:, None]).astype(np.int8)
        self.file += struct.pack("<ii", *m.shape) + scale.astype("<f4").tobytes() + q.tobytes()
        return q.astype(np.float32) * scale[:, None].astype(np.float32)

    def plain(self, v):
        self.file += v.astype("<f4").tobytes()
        return v

    def read(self, texts, longest=128):
        ids = [i if len(i) <= longest else i[:longest - 1] + [102] for i in (self.tokenizer.encode(t).ids for t in texts)]
        n = max(map(len, ids)); a = np.zeros((len(ids), n), int); mask = np.zeros((len(ids), n), np.float32)
        for r, i in enumerate(ids): a[r, :len(i)] = i; mask[r, :len(i)] = 1
        def norm(x, n):
            m = x.mean(-1, keepdims=True); return (x - m) / np.sqrt(x.var(-1, keepdims=True) + 1e-12) * n[0] + n[1]
        lin = lambda x, d: x @ d[0].T + d[1]
        x = norm(self.words[a] + self.places[:n], self.start); hide = (1 - mask)[:, None, None, :] * -1e9
        for query, key, value, out, out_norm, wide, narrow, last in self.layers:
            h = lambda d: lin(x, d).reshape(len(ids), n, 12, 32).transpose(0, 2, 1, 3)
            s = h(query) @ h(key).transpose(0, 1, 3, 2) / math.sqrt(32) + hide
            s = np.exp(s - s.max(-1, keepdims=True)); s /= s.sum(-1, keepdims=True)
            x = norm(x + lin((s @ h(value)).transpose(0, 2, 1, 3).reshape(len(ids), n, 384), out), out_norm)
            y = lin(x, wide); y = (y * 0.5 * (1 + erf(y / math.sqrt(2)))).astype(np.float32)
            x = norm(x + lin(y, narrow), last)
        e = x[:, 0] if self.first else (x * mask[..., None]).sum(1); return e / np.linalg.norm(e, axis=1, keepdims=True)


def onnx_weights(path):
    """An exported model calls its matrices by number, but the steps that use them still have their names."""
    import onnx
    from onnx import numpy_helper
    graph = onnx.load(path).graph
    all = {i.name: i for i in graph.initializer}; out = {}
    for name, i in all.items():
        if name.startswith(("embeddings.", "encoder.")) and i.data_type == 1: out[name] = numpy_helper.to_array(i)
    for node in graph.node:
        if node.op_type != "MatMul": continue
        for name in node.input:
            if name in all: out[node.name.strip("/").replace("/MatMul", "").replace("/", ".") + ".weight"] = numpy_helper.to_array(all[name]).T
    return out


def load(db, synopses):
    texts = {}
    for line in open(synopses):
        d = json.loads(line)
        t = re.sub(r"\((Source|Written)[^)]*\)|\[(Written|Source)[^\]]*\]|Source:.*$", "", d["s"], flags=re.S)
        texts[d["id"]] = re.sub(r"\s+", " ", t).strip()
    c = sqlite3.connect(db)
    names = dict(c.execute("SELECT id, name FROM tag")); tags = collections.defaultdict(list)
    for t, a in c.execute("SELECT tag, anime FROM anime_tag"): tags[a].append(names[t])
    rows = []
    for id, title, bits, kitsu, pop, series, rank in c.execute("SELECT id, title, genres, kitsu, pop, series, rank FROM anime WHERE adult = 0 ORDER BY id"):
        row = dict(id=id, title=title, genres=[g for i, g in enumerate(GENRES) if bits >> i & 1], tags=tags[id], text=texts.get(kitsu, ""), pop=pop, series=series, rank=rank)
        # With neither a description nor a few tags there is nothing to go by.
        if len(row["text"]) >= 40 or len(row["genres"]) + len(row["tags"]) >= 4: rows.append(row)
    return rows


def about(r):
    return ", ".join(r["genres"]) + ". " + (r["text"] or ", ".join(r["tags"][:20]) + ".")


def feel(rows):
    """Squeezes genres and tags into few numbers: titles with much the same rare tags end up close."""
    count = collections.Counter(t for r in rows for t in set(r["genres"] + r["tags"]))
    index = {t: i for i, (t, n) in enumerate(count.items()) if n >= 5}
    at, to, v = [], [], []
    for i, r in enumerate(rows):
        for t in set(r["genres"] + r["tags"]):
            if t in index: at.append(i); to.append(index[t]); v.append(math.log(len(rows) / count[t]) * (1.3 if t in GENRES else 1))
    m = csr_matrix((v, (at, to)), (len(rows), len(index)), dtype=np.float32)
    length = np.sqrt(np.asarray(m.multiply(m).sum(1)).ravel()); m = m.multiply(1 / np.maximum(length, 1e-6)[:, None]).tocsr()
    u, s, _ = svds(m, FEEL, random_state=1)
    f = u * s; return (f / np.maximum(np.linalg.norm(f, axis=1, keepdims=True), 1e-6)).astype(np.float32)


def words(rows, k=1.2, b=0.6):
    """How much each word says about each title (BM25)."""
    docs = [collections.Counter(roots(" ".join([r["text"], *r["genres"], *r["tags"]]))) for r in rows]
    long = [sum(d.values()) for d in docs]; mean = sum(long) / len(docs); lists = collections.defaultdict(list)
    for i, d in enumerate(docs):
        for w, n in d.items(): lists[w].append((i, n * (k + 1) / (n + k * (1 - b + b * long[i] / mean))))
    for w, l in lists.items():
        idf = math.log(1 + (len(docs) - len(l) + 0.5) / (len(l) + 0.5)); lists[w] = [(i, v * idf) for i, v in l]
    return lists


def main(db, synopses, out, name, model=None):
    m = Model(model, name == "strong") if model else None
    if m:
        e = m.read(["That is a happy person", "That is a happy dog", "Today is a sunny day"])
        print("similarities, with standard near 0.695 and 0.257:", (e[0] @ e[1:].T).round(3), flush=True)
    rows = load(db, synopses); print(len(rows), "titles,", sum(len(r["text"]) >= 40 for r in rows), "with a description")
    text = read_all(m, rows, synopses + (".read" if name == "standard" else f".{name}.read")) if m else np.zeros((len(rows), 0))
    write(out, name, m, rows, text)


def read_all(m, rows, cache):
    # Reading takes a quarter of an hour, so what was read before is kept.
    known = pickle.load(open(cache, "rb")) if os.path.exists(cache) else {}
    todo = sorted({about(r) for r in rows} - known.keys(), key=len)
    parts = [todo[a:a + 32] for a in range(0, len(todo), 32)]
    with ThreadPoolExecutor(4) as pool:
        for i, (part, e) in enumerate(zip(parts, pool.map(m.read, parts))):
            known.update(zip(part, e))
            if i % 100 == 0: print(i * 32, "of", len(todo), flush=True)
    pickle.dump(known, open(cache, "wb"))
    return np.array([known[about(r)] for r in rows])


def write(out, name, m, rows, text):
    byte = lambda x: np.round(np.clip(x, -1, 1) * 127).astype(np.int8).tobytes()
    lists = {fnv(w): l for w, l in words(rows).items()}; keys = sorted(lists)
    scale = max(v for l in lists.values() for _, v in l) / 255
    packed, ends = bytearray(), []
    for h in keys:
        last = 0
        for i, v in lists[h]:
            d = i - last; last = i
            while d > 127: packed.append(d & 127 | 128); d >>= 7
            packed += bytes((d, max(1, round(v / scale))))
        ends.append(len(packed))
    ints = lambda x: np.array(x, "<i4").tobytes()
    data = b"SHIMEAN2" + struct.pack("<iiiif", len(rows), text.shape[1], FEEL, len(keys), scale) + ints([r["id"] for r in rows]) + ints(keys) + ints(ends) + byte(text) + byte(feel(rows)) + packed
    reader = bytes(m.file) if m else b""
    pack = b"SHIPACK1" + struct.pack("<i", len(reader)) + reader + data
    open(os.path.join(out, name + ".shiori-ai"), "wb").write(pack); print(name, len(pack), hashlib.sha256(pack).hexdigest())


if __name__ == "__main__":
    os.environ.setdefault("OPENBLAS_NUM_THREADS", "1"); main(*sys.argv[1:])
