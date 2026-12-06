#!/usr/bin/env python3
"""FF6Recomp lift driver (pcrecomp lift32, global-register model).

Copied from FF7Recomp tools/run_lift.py (bhuiyah/ff7-recomp-android, GPL-3.0), which adapted
nfsu2-recompiled scripts/run_lift.py (MIT). FF6 changes: table names (ff6_*); manifests here are
patch manifests for Atma Weapon's .dif/.ips code patches to ff6.exe (same format as FFNx's).

Adapted from codepdbh/nfsu2-recompiled scripts/run_lift.py (MIT License).

  run_lift.py catalog  <analysis.exe> <seeds.json> <catalog.json> [--recover-seeds]
      Recursive descent (pcrecomp disasm32) to a catalog that keeps every
      function's BASIC BLOCK ranges, so lifting can re-decode without paying
      for the whole discovery again (it takes ~12 minutes on SPEED2.EXE).

  run_lift.py catalog-seeds  <analysis.exe> <seeds.json> <catalog.json>
      Add the seeds an existing catalog dropped (a function right after a jump table, hidden
      by a bogus decode of the table), in place: seconds instead of a whole rediscovery.
      --recover-seeds does the same within `catalog`. Data-section seeds only (FF6.exe), not
      ff6_seeds.py --all-pointers ones (see missing_seed_functions).

  run_lift.py lift  <analysis.exe> <catalog.json> <outdir> [--split N] [--names names.json] [--prefix P]
                    [--manifests a.json,b.json]   FFNx patch manifests (see manifest_patches)
      Lift every catalogued function with lift32.Lifter and write:
        recomp_NNNN.c          the functions, N per file
        recomp_funcs.h         declarations
        recomp_dispatch.c      sorted VA -> function table (binary search)
        recomp_imports.c       IAT slot VA -> "dll!name" (for crash trails)
        recomp_variants.c      patched-code variants lifted (checked by ff6_patches (src/host))
        recomp_extents.c       guest ranges each function's body covers (tools/gen_extents.py)
        lift_stats.json        counts for docs/LIFT_REPORT.md
      --chunk-bytes B  end a file once its C reaches B bytes (default 3000000; with only
                       --split given, every N functions instead):
                       even files, so parallel compiles finish together
      --shard I/N      lift every Nth function from the I-th (several processes at once, the
                       on-device build): files recomp_I###.c, written whole (temp + rename) so
                       a compile can start on each as it appears; shard 0 writes the tables
                       (recomp_funcs.h first); recomp_extents.c is left to gen_extents.py
      --resume         with --shard: go on after the last file this shard wrote (its
                       recomp_I.progress), so an interrupted on-device build (the app paused or
                       stopped by the system, GitHub #53) does not lift from the start again.
                       The files are the same as an uninterrupted lift's; only lift_stats.json
                       then counts just the functions lifted in this run.
      --prefix P names a second module's output (P + every file and table
      above, e.g. server_recomp_dispatch_table for server.dll) so it links
      next to SPEED2.EXE's.

  run_lift.py serve  <analysis.exe> <catalog.json> <outdir> [--prefix P] [--manifests a.json,b.json]
                     [--chunk-bytes B]
      The on-device build's lift (tools/build_on_device.py): load the module once, then lift each
      file the build names on stdin ("lift K") in a worker forked from this process, so the
      workers share FF6.exe's 1.1 GB of catalog and lifter. Prints "@plan N c0 .. cN-1" (each
      file's estimated bytes of C), "@done K" per file and "@fail K why"; "finish" writes the tables,
      recomp_extents.c and lift_stats.json, then prints "@finished". The files are --shard's
      (default --chunk-bytes 3145728), the same however many workers lift them.

Everything written here is derived from the game binary and is gitignored.
"""
import bisect, contextlib, gzip, json, os, re, sys, time, collections

HERE = os.path.dirname(os.path.abspath(__file__))
PCRECOMP = os.environ.get("PCRECOMP", os.path.normpath(os.path.join(HERE, "..", "external", "pcrecomp")))
for sub in ("pe", "disasm", "lift"):
    sys.path.insert(0, os.path.join(PCRECOMP, "tools", sub))
sys.path.insert(0, HERE)        # gen_extents (run as `python -I`, the script dir is not on sys.path)

from capstone import Cs, CS_ARCH_X86, CS_MODE_32  # noqa: E402
from pe_analyze import analyze_pe, build_iat_map   # noqa: E402
import disasm32                                     # noqa: E402
from disasm32 import Disassembler, Function, BasicBlock, Instruction  # noqa: E402


def cmd_catalog(exe, seeds_path, out, recover_seeds=False):
    info = analyze_pe(exe)
    iat = build_iat_map(info)
    data = open(exe, "rb").read()
    seeds = {info.image_base + info.entry_point_rva}
    for e in json.load(open(seeds_path)):
        a = e.get("address") if isinstance(e, dict) else e
        seeds.add(int(a, 0) if isinstance(a, str) else a)
    dis = Disassembler(data, info.image_base, info.sections)
    t = time.time()
    funcs = dis.find_functions(info.code_start, info.code_end, iat, seeds=seeds,
                               release_operands=True)
    print(f"[*] {len(funcs)} functions in {time.time() - t:.0f}s")
    if recover_seeds:
        for f in missing_seed_functions(dis, iat, info, seeds, funcs):
            funcs[f.address] = f
    doc = {"exe": os.path.basename(exe), "image_base": info.image_base,
           "code_start": info.code_start, "code_end": info.code_end,
           "functions": [catalog_entry(f) for f in sorted(funcs.values(), key=lambda f: f.address)]}
    json.dump(doc, open(out, "w"))
    print(f"[*] wrote {out}")


def catalog_entry(f):
    return {
        "address": f.address, "end": f.end, "size": f.size,
        "entry_kind": f.entry_kind, "is_thunk": f.is_thunk,
        "jump_targets": sorted(f.jump_targets),
        "calls_to": sorted(f.calls_to),
        "blocks": [[b.start, b.end, sorted(set(b.successors)), int(b.is_exit)]
                   for b in sorted(f.blocks.values(), key=lambda b: b.start)],
    }


def missing_seed_functions(dis, iat, info, seeds, have):
    """Seeds (code pointers held in data: vtables, callback tables) that discovery dropped.

    A function placed right after a switch jump table can lose its entry: a bogus decode of the
    table bytes (an earlier candidate) runs an instruction over the real entry, which is then
    'inside an instruction' and never decoded on its own (FF6.exe: 0x0041D780, reached through
    a callback table, stopped the game as an ICALL to an unlifted VA). A seed is strong evidence,
    so each missing one is decoded as its own function, entry kind 'seed'.

    Only for seeds that are all code pointers held in data sections (FF6.exe). With
    ff6_seeds.py --all-pointers (msvcp120.dll) many seeds are vtables and other data merged
    into .text, which discovery rightly rejects: do not recover those."""
    out = []
    for a in sorted(seeds):
        if a in have or not (info.code_start <= a < info.code_end):
            continue
        f = dis.disassemble_function(a, iat)
        if f and f.blocks:
            f.entry_kind = "seed"
            out.append(f)
    print(f"[*] {len(out)} seeds dropped by discovery added as functions: "
          + " ".join(f"0x{f.address:08X}" for f in out[:16]) + (" ..." if len(out) > 16 else ""))
    return out


def cmd_catalog_seeds(exe, seeds_path, catalog):
    """Add the seeds an existing catalog is missing (see missing_seed_functions), in place,
    without repeating the whole discovery."""
    info = analyze_pe(exe)
    iat = build_iat_map(info)
    data = open(exe, "rb").read()
    doc = json.load(open(catalog))
    seeds = {info.image_base + info.entry_point_rva}
    for e in json.load(open(seeds_path)):
        a = e.get("address") if isinstance(e, dict) else e
        seeds.add(int(a, 0) if isinstance(a, str) else a)
    have = {fd["address"] for fd in doc["functions"]}
    dis = Disassembler(data, info.image_base, info.sections)
    add = missing_seed_functions(dis, iat, info, seeds, have)
    doc["functions"] = sorted(doc["functions"] + [catalog_entry(f) for f in add],
                              key=lambda fd: fd["address"])
    json.dump(doc, open(catalog, "w"))
    print(f"[*] {catalog}: {len(doc['functions'])} functions")


def decode_block(md, image, reference, start, delta):
    if reference is None:
        yield from md.disasm(image, start)
        return
    # The catalog was discovered in the reference image. A relocation can change an opcode
    # in bytes that discovery misread as code. Preserve that decode and apply relocations only
    # to complete 32-bit operands. Relative branches already use the new VA passed to Capstone.
    for ins in md.disasm(reference, start):
        offset = ins.address - start
        original = bytes(ins.bytes)
        relocated = image[offset:offset + ins.size]
        if original == relocated:
            yield ins
            continue
        code = bytearray(original)
        for at, width in ((ins.disp_offset, ins.disp_size), (ins.imm_offset, ins.imm_size)):
            if width != 4 or at + width > ins.size:
                continue
            old = int.from_bytes(original[at:at + width], "little")
            new = int.from_bytes(relocated[at:at + width], "little")
            if ((new - old) & 0xFFFFFFFF) == delta:
                code[at:at + width] = relocated[at:at + width]
        yield next(md.disasm(code, ins.address, count=1)) if code != original else ins


def rebuild(md, img, base, fd, reference=None, delta=0):
    """A disasm32.Function with full capstone operands, from a catalog entry."""
    f = Function(address=fd["address"], end=fd["end"], size=fd["size"],
                 name=f"sub_{fd['address']:08X}", is_thunk=fd["is_thunk"],
                 entry_kind=fd["entry_kind"])
    f.jump_targets = set(fd["jump_targets"])
    f.calls_to = set(fd["calls_to"])
    for s, e, succ, ex in fd["blocks"]:
        b = BasicBlock(start=s, end=e, successors=list(succ), is_exit=bool(ex))
        first, last = s - base, e - base
        ref = reference[first:last] if reference is not None else None
        for ins in decode_block(md, img[first:last], ref, s, delta):
            b.instructions.append(Instruction(ins.address, ins.size, ins.mnemonic,
                                              ins.op_str, bytes(ins.bytes),
                                              list(ins.operands)))
        f.blocks[s] = b
    return f


def read_va_list(path):
    out = {}
    if path and os.path.exists(path):
        for line in open(path):
            line = line.split("#", 1)[0].strip()
            if line:
                parts = line.split(None, 1)
                out[int(parts[0], 16)] = parts[1] if len(parts) > 1 else ""
    return out


DWORD_VALUE_KINDS = {"patch_code_uint", "patch_code_dword", "patch_code_int"}


def manifest_patches(manifest_paths, img, base, md, fds):
    """FFNx's code patches (src/ffnx_port/patch_recomp.cpp manifests, one per FFNx config)
    -> (patch_sites, code_variants) for lift32.Lifter.

    dword value writes become patch_sites: the instruction reads that operand from memory,
    so whatever FFNx writes at run time takes effect. Every other write (opcodes, NOPs,
    copied instruction sequences, a call written over a non-call) becomes a variant: the
    patched instructions, lifted next to the original ones and chosen at run time by
    comparing the bytes in memory (dword values masked out)."""
    patch_sites, variants = set(), {}
    if not manifest_paths:
        return patch_sites, variants
    # Original instruction boundaries of every catalogued function.
    starts, ends = set(), set()
    blocks = {(start, end) for fd in fds for start, end, _, _ in fd["blocks"]}
    for start, end in blocks:
        for address, size, _, _ in md.disasm_lite(img[start - base:end - base], start):
            starts.add(address)
            ends.add(address + size)
    sorted_starts = sorted(starts)
    import bisect

    def insn_start_containing(a):
        i = bisect.bisect_right(sorted_starts, a) - 1
        return sorted_starts[i] if i >= 0 else None

    def decode_one(buf_get, a):
        chunk = bytes(buf_get(a + k) for k in range(16))
        for ins in md.disasm(chunk, a):
            return ins
        return None

    def add_regions(overlay, struct, dyn):
        orig = lambda a: img[a - base]
        patched = lambda a: overlay.get(a, img[a - base])
        todo = sorted(struct)
        done = set()
        for a in todo:
            if a in done:
                continue
            s = insn_start_containing(a)
            if s is None:
                print(f"[!] patch at 0x{a:08X}: not inside lifted code, skipped")
                continue
            hi = a                                   # last patched byte the region must cover
            po = pp = s
            ok = True
            while not (po == pp and po > hi):
                if po <= pp:
                    i = decode_one(orig, po)
                    if not i: ok = False; break
                    po += i.size
                else:
                    i = decode_one(patched, pp)
                    if not i: ok = False; break
                    pp += i.size
                # patched bytes further on within the region extend it
                hi = max([hi] + [b for b in struct if s <= b < max(po, pp)])
                if max(po, pp) - s > 256:
                    ok = False; break
            if not ok:
                print(f"[!] patch at 0x{a:08X}: original and patched code do not resynchronise, skipped")
                continue
            e = po
            done.update(b for b in struct if s <= b < e)
            if e not in starts and e not in ends:
                print(f"[!] patch region 0x{s:08X}-0x{e:08X} does not end on an instruction, skipped")
                continue
            pbytes = bytes(patched(x) for x in range(s, e))
            mask = bytes(0 if x in dyn else 0xFF for x in range(s, e))
            insns = [Instruction(i.address, i.size, i.mnemonic, i.op_str, bytes(i.bytes), list(i.operands))
                     for i in md.disasm(pbytes, s)]
            v = {"end": e, "insns": insns, "bytes": pbytes, "mask": mask}
            lst = variants.setdefault(s, [])
            if not any(x["bytes"] == pbytes and x["mask"] == mask and x["end"] == e for x in lst):
                lst.append(v)

    for path in manifest_paths:
        m = json.load(open(path))
        overlay, dyn, struct = {}, set(), set()
        for w in m.get("code_writes", []):
            off = int(w["offset"], 16)
            data = bytes.fromhex(w["bytes"])
            for k, b in enumerate(data):
                overlay[off + k] = b
            if w["kind"] in DWORD_VALUE_KINDS and len(data) == 4:
                patch_sites.add(off)
                dyn.update(range(off, off + 4))
            elif w["kind"] == "replace_call_function" and len(data) == 5:
                struct.add(off)                      # the E8; its rel32 is the hook's business
                dyn.update(range(off + 1, off + 5))
            else:
                struct.update(range(off, off + len(data)))
        add_regions(overlay, struct, dyn)
        # Per-frame stepped values (patch_recomp.cpp step_fraction / step_alternate): each
        # value a site can hold, lifted as the manifest's patched code plus that one write.
        for cv in m.get("code_variants", []):
            off = int(cv["offset"], 16)
            data = bytes.fromhex(cv["bytes"])
            ov = dict(overlay)
            for k, b in enumerate(data):
                ov[off + k] = b
            add_regions(ov, set(range(off, off + len(data))), dyn)

    nv = sum(len(v) for v in variants.values())
    print(f"[*] FFNx manifests: {len(patch_sites)} live dword operands, {nv} patched-code variants at {len(variants)} sites")
    return patch_sites, variants


# ---- shared regions (FF6Recomp; docs/NOTES.md 2026-11-30 and 2026-12-03) --------------------------
# lift32 lifts an entry as every block reachable from it. When many entries reach the same blocks
# (FF6.exe: an interpreter-style function of 1,151 blocks with ~100 entries that are real runtime
# targets), each entry became a full copy. Entries whose bodies overlap are lifted once instead, as
# region_<first entry>(entry) over the union of their blocks -- the lifter labels every block, so a
# switch on the entry VA picks the start -- and every entry keeps its sub_<va> as a one-line
# wrapper (callers and the dispatch table are unchanged).
#
# The bodies need not be identical. An entry in the middle of a block splits it (its own body
# starts a block there; the others run straight through), and an entry can reach a few blocks the
# others do not. The union's blocks are cut at every member's block boundaries, so that each entry
# starts a block and no two blocks overlap. Cutting a block in two changes no code: lift32 lays the
# blocks out in address order, so the first part falls through into the second, and a block start
# reads the flags from the runtime copy every flag setter writes (all but ftst: no cut follows an
# ftst). A cut must be an instruction boundary of the block it splits; a member that would need any
# other cut keeps a body of its own.
REGION_MIN_BLOCKS = 64
REGION_OVERLAP = 0.9    # bodies sharing this much of the smaller one's code are lifted once
REGION_GROWTH = 1.25    # a region holds at most this much more code than its largest member
REGION_NO_LABEL = "region: entry has no label"


def code_ranges(blocks):
    """The address ranges a list of catalog blocks covers, merged and sorted."""
    out = []
    for s, e in sorted((b[0], b[1]) for b in blocks):
        if out and s <= out[-1][1]:
            out[-1][1] = max(out[-1][1], e)
        else:
            out.append([s, e])
    return out


def code_size(ranges):
    return sum(e - s for s, e in ranges)


def shared_size(a, b):
    i = j = n = 0
    while i < len(a) and j < len(b):
        lo, hi = max(a[i][0], b[j][0]), min(a[i][1], b[j][1])
        if lo < hi:
            n += hi - lo
        if a[i][1] < b[j][1]:
            i += 1
        else:
            j += 1
    return n


class Partition:
    """The blocks of several overlapping bodies, cut into one set of blocks that do not overlap."""

    def __init__(self, img, base, md):
        self.img, self.base, self.md = img, base, md
        self.blocks = {}        # (start, end) -> (successors, is_exit) of the members' catalog blocks
        self.cuts = []          # every block's start and end, sorted
        self.decoded = {}

    @staticmethod
    def inside(cuts, s, e):
        return cuts[bisect.bisect_right(cuts, s):bisect.bisect_left(cuts, e)]

    def cuttable(self, s, e, inner):
        """Whether the block [s, e) can be cut at the addresses `inner`."""
        if not inner:
            return True
        if (s, e) not in self.decoded:
            starts, ftst, end = set(), [], s
            for a, size, mnemonic, _ in self.md.disasm_lite(bytes(self.img[s - self.base:e - self.base]), s):
                starts.add(a)
                if mnemonic == "ftst":
                    ftst.append(a)
                end = a + size
            self.decoded[(s, e)] = (starts, min(ftst, default=e)) if end == e else None
        decoded = self.decoded[(s, e)]
        return decoded is not None and decoded[1] > max(inner) and all(c in decoded[0] for c in inner)

    def add(self, fd):
        """Take in fd's blocks if every block, fd's and the others', can be cut where any of them
        starts or ends. Returns whether it did."""
        new = {(b[0], b[1]): (b[2], b[3]) for b in fd["blocks"] if (b[0], b[1]) not in self.blocks}
        known = set(self.cuts)
        new_cuts = sorted({x for block in new for x in block} - known)
        cuts = sorted(known.union(new_cuts))
        if not all(self.cuttable(s, e, self.inside(cuts, s, e)) for s, e in new):
            return False
        if not all(self.cuttable(s, e, self.inside(cuts, s, e)) for s, e in self.blocks
                   if self.inside(new_cuts, s, e)):
            return False
        self.blocks.update(new)
        self.cuts = cuts
        return True

    def cut(self):
        """The blocks, cut: catalog-style [start, end, successors, is_exit], by address."""
        out = {}
        for (s, e), (successors, is_exit) in self.blocks.items():
            points = [s, *self.inside(self.cuts, s, e), e]
            for a, b in zip(points, points[1:]):
                piece = out.setdefault((a, b), [set(), 0])
                piece[0].update(successors if b == e else (b,))
                piece[1] |= int(b == e and bool(is_exit))
        blocks = sorted(out.items())
        for ((_, end), _), ((start, _), _) in zip(blocks, blocks[1:]):
            if start < end:
                raise RuntimeError(f"region blocks overlap at 0x{start:08X}")
        return [[s, e, sorted(successors), is_exit] for (s, e), (successors, is_exit) in blocks]


def find_regions(fds, overrides, excluded, img, base, md):
    """Entries whose bodies are lifted once. Returns region_of {entry: first entry}, region_entries
    {first entry: entries}, region_blocks {first entry: the union's blocks, cut} and region_jumps
    {first entry: the members' jump targets}."""
    candidates = [fd for fd in fds if fd["address"] not in overrides and fd["address"] not in excluded
                  and len(fd["blocks"]) >= REGION_MIN_BLOCKS]
    ranges = {fd["address"]: code_ranges(fd["blocks"]) for fd in candidates}
    size = {a: code_size(r) for a, r in ranges.items()}
    # Bodies that overlap, by address: each joins the open group it shares most of its code with.
    groups, active = [], []
    for fd in sorted(candidates, key=lambda fd: (ranges[fd["address"]][0][0], fd["address"])):
        a = fd["address"]
        lo = ranges[a][0][0]
        active = [g for g in active if g["end"] > lo]
        best, best_shared = None, 0
        for g in active:
            shared = shared_size(ranges[a], g["ranges"])
            if shared >= REGION_OVERLAP * min(size[a], code_size(g["ranges"])) and shared > best_shared:
                best, best_shared = g, shared
        if best is None:
            best = {"members": [], "ranges": [], "end": 0}
            groups.append(best)
            active.append(best)
        best["members"].append(fd)
        best["ranges"] = code_ranges(best["ranges"] + ranges[a])
        best["end"] = max(best["end"], ranges[a][-1][1])
    region_of, region_entries, region_blocks, region_jumps = {}, {}, {}, {}
    for g in groups:
        if len(g["members"]) < 2:
            continue
        members = sorted(g["members"], key=lambda fd: (-size[fd["address"]], fd["address"]))
        part, taken, limit = Partition(img, base, md), [], REGION_GROWTH * size[members[0]["address"]]
        for fd in members:
            if code_size(code_ranges([*part.blocks, *fd["blocks"]])) <= limit and part.add(fd):
                taken.append(fd)
        if len(taken) < 2:
            continue
        rep = min(fd["address"] for fd in taken)
        region_entries[rep] = sorted(fd["address"] for fd in taken)
        region_blocks[rep] = part.cut()
        region_jumps[rep] = sorted({t for fd in taken for t in fd["jump_targets"]})
        for fd in taken:
            region_of[fd["address"]] = rep
    return region_of, region_entries, region_blocks, region_jumps


def region_wrapper(entry, rep):
    return f"void sub_{entry:08X}(void) {{ region_{rep:08X}(0x{entry:08X}u); }}  /* entry of region_{rep:08X} */"


def make_region(code, rep, ents):
    """Turn the lift of `rep` into region_<rep>(entry) + rep's wrapper. Returns (code, unlabeled)."""
    head = f"void sub_{rep:08X}(void) {{"
    enter = f"RECOMP_ENTER(0x{rep:08X}u);"
    if code.count(head) != 1 or code.count(enter) != 1:
        raise RuntimeError(f"region 0x{rep:08X}: unexpected function shape")
    present = [e for e in ents if f"\nL_{e:08X}:" in code]
    cases = " ".join(f"case 0x{e:08X}u: goto L_{e:08X};" for e in present)
    switch = (f"switch (_entry) {{ {cases} default: RECOMP_UNIMPL(_entry, \"{REGION_NO_LABEL}\"); "
              f"RECOMP_RETURN(); }}")
    code = code.replace(head, f"void region_{rep:08X}(uint32_t _entry) {{", 1)
    pre, post = code.split(enter, 1)
    jump = f"goto L_{rep:08X};"
    stripped = post.lstrip()
    if stripped.startswith(jump):                 # the prologue's jump to the entry block
        post = post[:len(post) - len(stripped)] + stripped[len(jump):]
    code = pre + "RECOMP_ENTER(_entry);\n    " + switch + post
    return code + "\n\n" + region_wrapper(rep, rep), len(ents) - len(present)


@contextlib.contextmanager
def whole(path):
    """A file that appears whole: the on-device build compiles each as soon as it sees it, and clang
    crashed on one still being written."""
    with open(path + ".tmp", "w", newline="\n") as fh:
        yield fh
    os.replace(path + ".tmp", path)


def lift_setup(exe, catalog, prefix="", manifests=None, names_path=None, reference_exe=None):
    """Everything needed to lift one module, loaded once before `serve` forks its workers."""
    import pefile
    from types import SimpleNamespace
    from lift32 import Lifter
    info = analyze_pe(exe)
    iat = build_iat_map(info)
    pe = pefile.PE(exe, fast_load=True)
    base = pe.OPTIONAL_HEADER.ImageBase
    img = pe.get_memory_mapped_image()
    reference, delta = None, 0
    if reference_exe is not None:
        reference_pe = pefile.PE(reference_exe, fast_load=True)
        reference = reference_pe.get_memory_mapped_image()
        delta = (base - reference_pe.OPTIONAL_HEADER.ImageBase) & 0xFFFFFFFF
    cat = json.load(gzip.open(catalog, "rt") if catalog.endswith(".gz") else open(catalog))
    fds = cat["functions"]
    names = {}
    if names_path and os.path.exists(names_path):
        names = {int(k, 16): v for k, v in json.load(open(names_path)).items()}
    cfg = os.path.join(HERE, "..", "config")
    # A second module (--prefix msvcp120_) has its own lists: config/msvcp120_exclude.txt etc.
    overrides = read_va_list(os.path.join(cfg, f"{prefix}overrides.txt"))
    excluded = read_va_list(os.path.join(cfg, f"{prefix}exclude.txt"))
    hooks = read_va_list(os.path.join(cfg, f"{prefix}hooks.txt"))
    md = Cs(CS_ARCH_X86, CS_MODE_32)
    md.detail = True
    region_of, region_entries, region_blocks, region_jumps = find_regions(
        fds, overrides, excluded, reference if reference is not None else img, base, md)
    patch_sites, code_variants = manifest_patches(manifests, img, base, md, fds)
    lifter = Lifter(iat_map=iat, func_names={}, lifted={fd["address"] for fd in fds}, precise_carry=True,
                    hook_sites=set(hooks), patch_sites=patch_sites, code_variants=code_variants)
    return SimpleNamespace(module=os.path.basename(exe), prefix=prefix, iat=iat, img=img, base=base,
                           reference=reference, delta=delta,
                           fds=fds, names=names, overrides=overrides, excluded=excluded,
                           region_of=region_of, region_entries=region_entries, region_blocks=region_blocks,
                           region_jumps=region_jumps, md=md,
                           patch_sites=patch_sites, code_variants=code_variants, lifter=lifter)


class Tally:
    """What a lift counts for lift_stats.json."""

    def __init__(self):
        self.stats = collections.Counter()
        self.unimpl = collections.Counter()
        self.unimpl_sites = collections.defaultdict(list)
        self.failed = []
        self.lines = 0

    def to_json(self):
        return {"stats": self.stats, "unimpl": self.unimpl, "unimpl_sites": self.unimpl_sites,
                "failed": self.failed, "lines": self.lines}

    def add(self, part):
        self.stats.update(part["stats"])
        self.unimpl.update(part["unimpl"])
        for key, sites in part["unimpl_sites"].items():
            self.unimpl_sites[key].extend(sites[:10 - len(self.unimpl_sites[key])])
        self.failed.extend(tuple(f) for f in part["failed"])
        self.lines += part["lines"]


def lift_one(job, fd, tally):
    """One catalogued function's C."""
    a = fd["address"]
    stats = tally.stats
    try:
        if a in job.overrides:
            code = (f"/* OVERRIDE: {job.overrides[a]} */\n"
                    f"void sub_{a:08X}(void) {{ recomp_func_t _f = recomp_lookup_manual(0x{a:08X}u);"
                    f" if (_f) {{ _f(); return; }} RECOMP_UNIMPL(0x{a:08X}u, \"override missing\"); }}")
            stats["overridden"] += 1
        elif a in job.excluded:
            code = (f"/* EXCLUDED: {job.excluded[a]} */\n"
                    f"void sub_{a:08X}(void) {{ RECOMP_UNIMPL(0x{a:08X}u, \"excluded: not code\"); }}")
            stats["excluded"] += 1
        elif a in job.region_of and job.region_of[a] != a:
            code = region_wrapper(a, job.region_of[a])
            stats["region_entries"] += 1
        else:
            if a in job.region_entries:     # the body of the whole region
                fd = dict(fd, blocks=job.region_blocks[a], jump_targets=job.region_jumps[a])
            f = rebuild(job.md, job.img, job.base, fd, job.reference, job.delta)
            code = job.lifter.lift_function(f)
            if a in job.region_entries:
                code, unlabeled = make_region(code, a, job.region_entries[a])
                stats["regions"] += 1
                stats["region_entries"] += 1
                stats["region_entries_without_label"] += unlabeled
    except Exception as ex:  # noqa: BLE001
        tally.failed.append((a, repr(ex)))
        code = (f"/* LIFT FAILED: {ex!r} */\n"
                f"void sub_{a:08X}(void) {{ RECOMP_UNIMPL(0x{a:08X}u, \"lift failed\"); }}")
    for line in code.splitlines():
        if "RECOMP_UNIMPL(" in line and REGION_NO_LABEL not in line:
            key = line.split('RECOMP_UNIMPL(', 1)[1].split('"')[1].split()[0] if '"' in line else "?"
            tally.unimpl[key] += 1
            if len(tally.unimpl_sites[key]) < 10:
                tally.unimpl_sites[key].append(f"{a:08X}")
        if "RECOMP_ICALL(" in line: stats["icall_sites"] += 1
        if "RECOMP_ITAIL(" in line: stats["itail_sites"] += 1
    if job.names.get(a):
        code = f"/* {job.names[a]} */\n" + code
    return code


def funcs_header(job):
    return ("/* AUTO-GENERATED. DO NOT EDIT. */\n#pragma once\n#include <stdint.h>\n"
            + "".join(f"void sub_{fd['address']:08X}(void);\n" for fd in job.fds)
            + "".join(f"void region_{r:08X}(uint32_t entry);\n" for r in sorted(job.region_entries)))


def source_text(job, body):
    return (f"/* AUTO-GENERATED from {job.module} by run_lift.py (pcrecomp lift32). DO NOT EDIT, DO NOT COMMIT. */\n"
            + f'#define RECOMP_GENERATED_CODE\n#include "recomp_types.h"\n#include "{job.prefix}recomp_funcs.h"\n#include <math.h>\n#include <string.h>\n\n'
            + body)


def write_if_changed(outdir, name, text):
    # An unchanged file keeps its timestamp, so a re-lift recompiles only what changed.
    dest = os.path.join(outdir, name)
    try:
        with open(dest, newline="\n") as fh:
            if fh.read() == text:
                return
    except OSError:
        pass
    tmp = os.path.join(outdir, name + ".tmp")
    with open(tmp, "w", newline="\n") as fh:
        fh.write(text)
    os.replace(tmp, dest)


# Files end where the program's own code says (about chunk_bytes of C, estimated from the
# catalog), not where the C's length does: a function that lifts differently in an update then
# changes its own file only, and the rest need not be compiled again. A lifted function has about
# C_PER_CODE bytes of C per byte of its blocks (FF6.exe: median 24.8); an excluded, overridden or
# region-entry function is a one-line stub, however large its catalogued blocks.
C_PER_CODE = 25
STUB_C = 200


def c_estimate(job, fd):
    a = fd["address"]
    if a in job.overrides or a in job.excluded or job.region_of.get(a, a) != a:
        return STUB_C
    return C_PER_CODE * sum(b[1] - b[0] for b in job.region_blocks.get(a, fd["blocks"]))


def file_plan(job, chunk_bytes):
    """The file of each function and each file's estimated C (--shard and serve). A file ends
    before the function that would take it past chunk_bytes, so the files are about even (only a
    single larger function is larger) and the same however many processes lift them."""
    file_of, sizes, w = [], [], 0
    for fd in job.fds:
        c = c_estimate(job, fd)
        if not sizes or w and w + c > chunk_bytes:
            sizes.append(0)
            w = 0
        file_of.append(len(sizes) - 1)
        sizes[-1] += c
        w += c
    return file_of, sizes


def write_tables(job, outdir, entries):
    prefix = job.prefix
    with whole(os.path.join(outdir, f"{prefix}recomp_dispatch.c")) as fh:
        fh.write(f'/* AUTO-GENERATED. DO NOT EDIT. */\n#include "recomp_types.h"\n#include "{prefix}recomp_funcs.h"\n\n')
        fh.write(f"const recomp_dispatch_entry_t {prefix}recomp_dispatch_table[] = {{\n")
        for a in sorted(entries):
            fh.write(f"    {{ 0x{a:08X}u, sub_{a:08X} }},\n")
        fh.write("};\n")
        fh.write(f"const uint32_t {prefix}recomp_dispatch_count = {len(entries)};\n")
    with whole(os.path.join(outdir, f"{prefix}recomp_imports.c")) as fh:
        fh.write("/* AUTO-GENERATED: IAT slot -> import name, for diagnostics. */\n#include <stdint.h>\n")
        fh.write("typedef struct { uint32_t slot; const char* name; } ff6_import_name_t;\n")
        fh.write(f"const ff6_import_name_t {prefix}ff6_import_names[] = {{\n")
        for slot, (dll, nm) in sorted(job.iat.items()):
            fh.write(f'    {{ 0x{slot:08X}u, "{dll}!{nm}" }},\n')
        fh.write("    { 0, 0 } };\n")
    # Patched-code variants the lift has (src/host/ff6_patches (src/host) checks mod hext code writes
    # against these: a write with no matching variant cannot take effect).
    def cstr(b):
        return '"' + "".join(f"\\x{x:02X}" for x in b) + '"'
    with whole(os.path.join(outdir, f"{prefix}recomp_variants.c")) as fh:
        fh.write("/* AUTO-GENERATED: lifted patched-code variants (start, end, bytes, mask). */\n#include <stdint.h>\n")
        fh.write("typedef struct { uint32_t start, end; const char *bytes, *mask; } ff6_code_variant_t;\n")
        rows = [(s, v) for s, vs in sorted(job.code_variants.items()) for v in vs]
        fh.write(f"const ff6_code_variant_t {prefix}ff6_code_variants[] = {{\n")
        for s, v in rows:
            fh.write(f"    {{ 0x{s:08X}u, 0x{v['end']:08X}u, {cstr(v['bytes'])}, {cstr(v['mask'])} }},\n")
        if not rows:
            fh.write("    { 0, 0, 0, 0 },\n")
        fh.write("};\n")
        fh.write(f"const uint32_t {prefix}ff6_code_variant_count = {len(rows)};\n")
        # Dword operands the lift reads live (the manifests' patch_code_dword/int/uint sites):
        # FFNx's write to any other dword is not seen by the lifted code, so
        # src/ffnx_port/patch_recomp.cpp runs the function holding it interpreted (GitHub #23).
        sites = sorted(job.patch_sites)
        fh.write(f"const uint32_t {prefix}ff6_live_dword_sites[] = {{\n")
        for a in sites:
            fh.write(f"    0x{a:08X}u,\n")
        if not sites:
            fh.write("    0,\n")
        fh.write("};\n")
        fh.write(f"const uint32_t {prefix}ff6_live_dword_site_count = {len(sites)};\n")


def write_stats(outdir, prefix, functions, files, tally, seconds):
    stats, unimpl = tally.stats, tally.unimpl
    out = {"functions": functions, "files": files, "c_lines": tally.lines,
           "regions": stats["regions"], "region_entries": stats["region_entries"],
           "region_entries_without_label": stats["region_entries_without_label"],
           "lift_failures": len(tally.failed), "failures": tally.failed[:200],
           "unimplemented_total": sum(unimpl.values()),
           "unimplemented": dict(unimpl.most_common()),
           "unimplemented_sites": dict(tally.unimpl_sites),
           "overridden": stats["overridden"], "excluded": stats["excluded"],
           "icall_sites": stats["icall_sites"], "itail_sites": stats["itail_sites"],
           "seconds": round(seconds)}
    json.dump(out, open(os.path.join(outdir, f"{prefix}lift_stats.json"), "w"), indent=1)
    print(json.dumps({k: v for k, v in out.items() if k not in ("failures", "unimplemented_sites")}, indent=1))


def cmd_lift(exe, catalog, outdir, split=400, names_path=None, prefix="", manifests=None,
             chunk_bytes=0, shard=None, resume=False, on_source=None):
    job = lift_setup(exe, catalog, prefix, manifests, names_path)
    fds = job.fds
    si, sn = shard if shard else (0, 1)
    os.makedirs(outdir, exist_ok=True)

    # FF6Recomp: stale files are removed at the END (files this lift did not write), not all
    # up front: write() leaves an unchanged file alone, so a re-lift that changes a few functions
    # recompiles only their files (the whole lift is ~9 min to compile).
    written = set()

    def write(name, text):
        written.add(name)
        write_if_changed(outdir, name, text)

    # first: every file of the lift includes it
    if si == 0:
        write(f"{prefix}recomp_funcs.h", funcs_header(job))

    # With --shard the files of file_plan are the unit: process I of N lifts every Nth file, so the
    # files are the same however many processes there are.
    file_of = file_plan(job, chunk_bytes)[0] if shard and chunk_bytes else []

    # --resume (#53): after each file a shard writes "files last_function chunk_bytes shards"
    # to its progress file; a resumed lift skips the functions those files hold. Only when the
    # same chunk size and shard count wrote it (the files would end elsewhere otherwise).
    progress = os.path.join(outdir, f"{prefix}recomp_{si}.progress") if shard else None
    skip_to, start_idx = -1, 0
    if progress and resume and os.path.isfile(progress):
        try:
            f_idx, f_last, f_cb, f_sn = (int(x) for x in open(progress).read().split())
            last_file = os.path.join(outdir, f"{prefix}recomp_0{file_of[min(f_last, len(fds) - 1)]:03d}.c" if file_of else f"{prefix}recomp_{si}{f_idx - 1:03d}.c")
            if f_cb == chunk_bytes and f_sn == sn and f_idx > 0 and os.path.isfile(last_file):
                skip_to, start_idx = f_last, f_idx
        except (OSError, ValueError):
            pass
    if progress and skip_to < 0 and os.path.isfile(progress):
        os.remove(progress)

    tally = Tally()
    entries = []
    t0 = time.time()
    chunk, idx, chunk_len = [], start_idx, 0

    def flush(last=None):
        nonlocal chunk, idx, chunk_len
        if not chunk:
            return
        name = f"{prefix}recomp_0{file_of[last]:03d}.c" if file_of else f"{prefix}recomp_{si}{idx:03d}.c" if shard else f"{prefix}recomp_{idx:04d}.c"
        body = "\n\n".join(chunk)
        write(name, source_text(job, body))
        if on_source is not None:
            on_source(os.path.join(outdir, name))
        tally.lines += body.count("\n")
        idx += 1
        chunk, chunk_len = [], 0
        if progress and last is not None:
            write(os.path.basename(progress), f"{idx} {last} {chunk_bytes} {sn}\n")

    for n, fd in enumerate(fds):
        entries.append(fd["address"])
        if (file_of[n] if file_of else n) % sn != si:
            continue
        if n <= skip_to:
            if n + (1 if file_of else sn) > skip_to:
                print(f"[*] {n + 1}/{len(fds)} lifted (resumed after {idx} files)", flush=True)
            continue
        code = lift_one(job, fd, tally)
        chunk.append(code)
        chunk_len += len(code)
        if (n + 1 == len(fds) or file_of[n + 1] != file_of[n]) if file_of else (chunk_len >= chunk_bytes) if chunk_bytes else (len(chunk) >= split):
            flush(n)
            el = time.time() - t0
            print(f"[*] {n + 1}/{len(fds)} lifted ({el:.0f}s)", flush=True)
    flush(len(fds))
    if not shard:
        for fn in os.listdir(outdir):
            if fn.startswith(prefix + "recomp_") and fn.endswith(".c") and re.match(r".*recomp_\d{4}\.c$", fn) \
                    and fn not in written:
                os.remove(os.path.join(outdir, fn))
    if si != 0:
        print(f"[*] shard {si}/{sn}: {idx} files", flush=True)
        return

    write_tables(job, outdir, entries)
    # Which functions hold each guest address (inline copies included): ff6_patches (src/host) switches
    # every one of them to the interpreter for a patch the lift has no variant for.
    if shard:
        print(f"[*] shard {si}/{sn}: {idx} files, tables written", flush=True)
        return
    import gen_extents
    gen_extents.main(outdir, prefix)
    write_stats(outdir, prefix, len(entries), idx, tally, time.time() - t0)


def cmd_serve(exe, catalog, outdir, prefix="", manifests=None, chunk_bytes=3 << 20, names_path=None,
              reference_exe=None):
    """The on-device build's lift (tools/build_on_device.py): read the module once, then lift each
    file the build names on stdin ("lift K") in a worker forked from this process, so the workers
    share the catalog and lifter instead of loading them each. Prints "@plan N c0 .. cN-1" (each
    file's estimated bytes of C) when ready, then "@done K" as file K is written, or "@fail K why" if its
    worker fails. "finish" writes the tables, recomp_extents.c and lift_stats.json, removes
    files no longer in the plan and prints "@finished". The files are file_plan's: the same
    however many workers lift them. End of input stops the workers."""
    import gc
    import select
    import signal
    import traceback
    job = lift_setup(exe, catalog, prefix, manifests, names_path, reference_exe)
    fds = job.fds
    os.makedirs(outdir, exist_ok=True)
    write_if_changed(outdir, f"{prefix}recomp_funcs.h", funcs_header(job))
    file_of, cost = file_plan(job, chunk_bytes)
    count = len(cost)
    members = [[] for _ in range(count)]
    for n, k in enumerate(file_of):
        members[k].append(n)
    names = [f"{prefix}recomp_{k:04d}.c" for k in range(count)]

    def tally_path(k):
        return os.path.join(outdir, f"{prefix}recomp_{k:04d}.tally")

    def lift_file(k):
        tally = Tally()
        body = "\n\n".join(lift_one(job, fds[n], tally) for n in members[k])
        tally.lines = body.count("\n")
        write_if_changed(outdir, names[k], source_text(job, body))
        with whole(tally_path(k)) as fh:
            json.dump(tally.to_json(), fh)

    t0 = time.time()
    print("@plan", count, *cost, flush=True)
    # The collector would otherwise touch every object of the setup in each worker, copying it.
    gc.freeze()
    workers = {}
    stdin = sys.stdin.fileno()

    def reap(block):
        while workers:
            pid, status = os.waitpid(-1, 0 if block else os.WNOHANG)
            if pid == 0:
                return
            k = workers.pop(pid)
            code = os.waitstatus_to_exitcode(status)
            if code:
                why = f"signal {-code}" if code < 0 else f"exit {code}"
                print(f"@fail {k} {names[k]}: worker ended with {why}", flush=True)

    pending = b""
    try:
        finishing = False
        while not finishing:
            reap(False)
            if not select.select([stdin], [], [], 0.25)[0]:
                continue
            data = os.read(stdin, 4096)
            if not data:
                raise SystemExit("serve: the build stopped")
            pending += data
            while b"\n" in pending:
                line, pending = pending.split(b"\n", 1)
                words = line.decode().split()
                if words[:1] == ["finish"]:
                    finishing = True
                elif words[:1] == ["lift"]:
                    k = int(words[1])
                    sys.stdout.flush()
                    sys.stderr.flush()
                    pid = os.fork()
                    if pid == 0:
                        try:
                            signal.signal(signal.SIGTERM, signal.SIG_DFL)
                            lift_file(k)
                            sys.stdout.flush()
                            os.write(1, f"@done {k}\n".encode())
                            os._exit(0)
                        except BaseException:  # noqa: BLE001
                            traceback.print_exc()
                            sys.stderr.flush()
                            os._exit(1)
                    workers[pid] = k
        reap(True)
    except BaseException:
        for pid in workers:
            try:
                os.kill(pid, signal.SIGKILL)
            except OSError:
                pass
        raise
    gc.unfreeze()

    tally = Tally()
    for k in range(count):
        with open(tally_path(k)) as fh:
            tally.add(json.load(fh))
    for fn in os.listdir(outdir):
        if fn.startswith(prefix + "recomp_") and (fn.endswith((".tally", ".progress", ".tmp"))
                                                  or re.match(r".*recomp_\d{4}\.c$", fn) and fn not in names):
            os.remove(os.path.join(outdir, fn))
    write_tables(job, outdir, [fd["address"] for fd in fds])
    import gen_extents
    gen_extents.main(outdir, prefix)
    write_stats(outdir, prefix, len(fds), count, tally, time.time() - t0)
    print("@finished", flush=True)


if __name__ == "__main__":
    a = sys.argv[1:]
    if a and a[0] == "catalog":
        cmd_catalog(a[1], a[2], a[3], "--recover-seeds" in a)
    elif a and a[0] == "catalog-seeds":
        cmd_catalog_seeds(a[1], a[2], a[3])
    elif a and a[0] == "lift":
        split = int(a[a.index("--split") + 1]) if "--split" in a else 400
        names = a[a.index("--names") + 1] if "--names" in a else None
        prefix = a[a.index("--prefix") + 1] if "--prefix" in a else ""
        manifests = a[a.index("--manifests") + 1].split(",") if "--manifests" in a else None
        # 3 MB of C per file unless told otherwise (FF6Recomp): with --split alone, FF6.exe's large
        # bodies land in 60 MB files that take far longer to compile than a balanced set.
        chunk_bytes = (int(a[a.index("--chunk-bytes") + 1]) if "--chunk-bytes" in a
                       else 0 if "--split" in a else 3000000)
        shard = tuple(int(x) for x in a[a.index("--shard") + 1].split("/")) if "--shard" in a else None
        cmd_lift(a[1], a[2], a[3], split, names, prefix, manifests, chunk_bytes, shard, "--resume" in a)
    elif a and a[0] == "serve":
        prefix = a[a.index("--prefix") + 1] if "--prefix" in a else ""
        manifests = a[a.index("--manifests") + 1].split(",") if "--manifests" in a else None
        chunk_bytes = int(a[a.index("--chunk-bytes") + 1]) if "--chunk-bytes" in a else 3 << 20
        reference = a[a.index("--reference-exe") + 1] if "--reference-exe" in a else None
        cmd_serve(a[1], a[2], a[3], prefix, manifests, chunk_bytes, reference_exe=reference)
    else:
        sys.exit(__doc__)
