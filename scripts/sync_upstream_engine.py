#!/usr/bin/env python3
"""Sync the Android Rust engine with a stable upstream PdfCraft release.

Usage (from anywhere; Python 3.11+ and Git):

    python3 scripts/sync_upstream_engine.py --to v0.23.2            # merge into the working tree
    python3 scripts/sync_upstream_engine.py --to v0.23.2 --dry-run  # only print the plan

The base is the release pinned in docs/android-engine-provenance-lock.json. For every file under
the engine's crates/ and vendor/ paths this is a per-file three-way merge, the method of the
earlier syncs (docs/ANDROID_ENGINE_0.23.0_UPGRADE.md):

- base:   the pinned release (and the craft-libs revision it used),
- ours:   this checkout,
- theirs: the new release (and the craft-libs revision it pins).

Files Android never changed take the new release; files upstream did not change stay as they are;
files both sides changed go through `git merge-file`, and a conflict leaves its markers in the
file. Where the shared sources come from:

- crates/<name>, vendor/lopdf, vendor/vello_*  <- storytold/pdfcraft at the release tag
- vendor/hayro*                                 <- storytold/craft-libs vendor/hayro*
- vendor/craft-pdf                              <- storytold/craft-libs crates/pdf

The root Cargo.toml (and engine crate manifests) get the new craft-libs revision and workspace
version. Upstream's root Cargo.toml is mostly the desktop app's, so its changes go into the report
for review instead of being merged.

Afterwards the inventory and the provenance lock name the new release, its file hashes and every
file that still differs from it. An adaptation without a recorded reason gets a "TODO(sync)"
reason, which scripts/verify_android_engine_source.py refuses, so CI stays red until each is
explained. A report for docs/ANDROID_ENGINE_<version>_UPGRADE.md is written to
target/engine-sync/<version>.md.

Nothing is committed and nothing is pushed. Upstream sources are cached in
~/.cache/pdfcraft-sync (override with --cache).
"""
from __future__ import annotations

import argparse
import difflib
import hashlib
import json
import os
import re
import subprocess
import sys
import tempfile
from dataclasses import dataclass, field
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
INVENTORY = ROOT / "docs/android-engine-source.json"
LOCK = ROOT / "docs/android-engine-provenance-lock.json"
PDFCRAFT_URL = "https://github.com/storytold/pdfcraft"
CRAFT_LIBS_URL = "https://github.com/storytold/craft-libs"
TODO = "TODO(sync)"
STABLE_TAG = re.compile(r"^v(\d+)\.(\d+)\.(\d+)$")
CRAFT_REV = re.compile(r'(git = "https://github\.com/storytold/craft-libs"[^}\n]*?rev = ")([0-9a-f]{40})(")')


def run(*args: str, cwd: Path | None = None, check: bool = True, input: bytes | None = None) -> bytes:
    result = subprocess.run(args, cwd=cwd, input=input, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if check and result.returncode != 0:
        raise SystemExit(f"command failed: {' '.join(args)}\n{result.stderr.decode(errors='replace')}")
    return result.stdout


def blob_sha(data: bytes) -> str:
    return hashlib.sha1(b"blob %d\0" % len(data) + data).hexdigest()


class Repo:
    """A bare cache of one upstream repository, holding only the commits a sync needs."""

    def __init__(self, path: Path, url: str):
        self.path, self.url = path, url
        if not (path / "HEAD").exists():
            path.mkdir(parents=True, exist_ok=True)
            run("git", "init", "-q", "--bare", str(path))

    def commit(self, rev: str) -> str:
        """The commit id of a tag or commit, fetched (one commit deep) when not yet cached."""
        found = run("git", "rev-parse", "--verify", "-q", f"{rev}^{{commit}}", cwd=self.path, check=False).strip()
        if not found:
            ref = f"refs/tags/{rev}:refs/tags/{rev}" if not re.fullmatch(r"[0-9a-f]{40}", rev) else rev
            run("git", "fetch", "-q", "--depth=1", "--no-tags", self.url, ref, cwd=self.path)
            found = run("git", "rev-parse", "--verify", f"{rev}^{{commit}}", cwd=self.path).strip()
        return found.decode()

    def tree(self, commit: str, prefix: str) -> dict[str, str]:
        """Path (relative to prefix) -> blob id for every file under prefix at commit."""
        # an empty prefix lists the files at the repository root only
        out = run("git", "ls-tree", *(["-r"] if prefix else []), "-z", commit, *(["--", prefix] if prefix else []), cwd=self.path)
        files = {}
        for entry in out.split(b"\0"):
            if not entry:
                continue
            meta, name = entry.split(b"\t", 1)
            mode, kind, sha = meta.split()
            if kind == b"blob":
                files[name.decode()[len(prefix):]] = sha.decode()
        return files

    def read(self, sha: str) -> bytes:
        return run("git", "cat-file", "blob", sha, cwd=self.path)

    def file(self, commit: str, path: str) -> bytes:
        return run("git", "show", f"{commit}:{path}", cwd=self.path)


@dataclass
class Plan:
    taken: list[str] = field(default_factory=list)        # ours == base: new release copied in
    added: list[str] = field(default_factory=list)        # new upstream file
    removed: list[str] = field(default_factory=list)      # deleted upstream, unchanged here
    merged: list[str] = field(default_factory=list)       # both changed, merged cleanly
    conflicts: list[str] = field(default_factory=list)    # both changed, markers left
    kept_local: list[str] = field(default_factory=list)   # deleted upstream but changed here: kept, review
    already: list[str] = field(default_factory=list)      # ours already equals the new release


# vendor/craft-pdf leaves out craft-libs' fuzzing and contract-test packages and carries the
# licence files of the craft-libs repository root.
CRAFT_PDF_SKIP = ("fuzz/", "read-only-contract/")
CRAFT_PDF_ROOT_FILES = ("LICENSE-APACHE", "LICENSE-MIT")


def upstream_tree(repo: "Repo", commit: str, local: str, upstream: str) -> dict[str, str]:
    files = repo.tree(commit, upstream)
    if local == "vendor/craft-pdf/":
        files = {p: s for p, s in files.items() if not p.startswith(CRAFT_PDF_SKIP)}
        root = repo.tree(commit, "")
        files.update({name: root[name] for name in CRAFT_PDF_ROOT_FILES})
    return files


def sources(inventory: dict) -> list[tuple[str, str, str]]:
    """(local prefix, repository key, upstream prefix) for every engine path."""
    out = [(f"crates/{c}/", "pdfcraft", f"crates/{c}/") for c in inventory["crates"]]
    for vendor in inventory["vendors"]:
        if vendor == "craft-pdf":
            out.append(("vendor/craft-pdf/", "craft", "crates/pdf/"))
        elif vendor.startswith("hayro"):
            out.append((f"vendor/{vendor}/", "craft", f"vendor/{vendor}/"))
        else:
            out.append((f"vendor/{vendor}/", "pdfcraft", f"vendor/{vendor}/"))
    return out


def craft_rev(cargo_toml: str) -> str:
    """The craft-libs revision a release pins for craft-pdf (and the patched hayro crates)."""
    match = re.search(r'^craft-pdf = \{[^}\n]*rev = "([0-9a-f]{40})"', cargo_toml, re.M)
    if not match:
        raise SystemExit("could not find the craft-pdf craft-libs revision in upstream Cargo.toml")
    return match.group(1)


def tracked(prefix: str) -> set[str]:
    out = run("git", "ls-files", "-z", "--", prefix, cwd=ROOT)
    return {p.decode() for p in out.split(b"\0") if p}


def merge_file(ours: bytes, base: bytes, theirs: bytes, label: str) -> tuple[bytes, int]:
    with tempfile.TemporaryDirectory() as tmp:
        paths = []
        for name, data in (("ours", ours), ("base", base), ("theirs", theirs)):
            p = Path(tmp, name)
            p.write_bytes(data)
            paths.append(str(p))
        result = subprocess.run(
            ["git", "merge-file", "-p", "-L", f"android:{label}", "-L", "base", "-L", "upstream", *paths],
            stdout=subprocess.PIPE, stderr=subprocess.PIPE,
        )
        if result.returncode < 0 or result.returncode > 127:
            raise SystemExit(f"git merge-file failed on {label}: {result.stderr.decode(errors='replace')}")
        return result.stdout, result.returncode


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--to", help="upstream stable tag, e.g. v0.23.2 (default: the newest stable tag)")
    parser.add_argument("--dry-run", action="store_true", help="print the plan, change nothing")
    parser.add_argument("--cache", type=Path, default=Path(os.environ.get("XDG_CACHE_HOME", Path.home() / ".cache")) / "pdfcraft-sync")
    parser.add_argument("--allow-dirty", action="store_true", help="run even with uncommitted engine changes")
    args = parser.parse_args()

    inventory = json.loads(INVENTORY.read_text(encoding="utf-8"))
    lock = json.loads(LOCK.read_text(encoding="utf-8"))
    base_tag, base_commit = lock["source_tag"], lock["source_commit"]
    base_craft = {k: v["commit"] for k, v in lock["component_sources"].items()}
    if len(set(base_craft.values())) != 1:
        raise SystemExit("component sources pin more than one craft-libs revision; this tool expects one")
    base_craft_rev = next(iter(base_craft.values()))

    if not args.allow_dirty and not args.dry_run:
        dirty = run("git", "status", "--porcelain", "--", "crates", "vendor", "Cargo.toml", "Cargo.lock", "docs", cwd=ROOT).strip()
        if dirty:
            raise SystemExit("crates/, vendor/, Cargo.* or docs/ have uncommitted changes; commit or stash them first (or --allow-dirty)")

    target = args.to
    if not target:
        tags = run("git", "ls-remote", "--tags", "--refs", PDFCRAFT_URL).decode().split()
        stable = sorted(
            (tuple(int(x) for x in m.groups()), m.group(0))
            for t in tags if t.startswith("refs/tags/") and (m := STABLE_TAG.match(t.removeprefix("refs/tags/")))
        )
        target = stable[-1][1]
    if not STABLE_TAG.match(target):
        raise SystemExit(f"{target} is not a stable release tag (vX.Y.Z); syncs take stable releases only, never main or nightlies")
    if target == base_tag:
        print(f"Already on {base_tag}; nothing to sync.")
        return 0

    print(f"Fetching {base_tag} and {target} into {args.cache} ...")
    pdfcraft = Repo(args.cache / "pdfcraft.git", PDFCRAFT_URL)
    craft = Repo(args.cache / "craft-libs.git", CRAFT_LIBS_URL)
    if pdfcraft.commit(base_tag) != base_commit:
        raise SystemExit(f"upstream {base_tag} no longer points at the pinned {base_commit}: stop and investigate")
    target_commit = pdfcraft.commit(target)
    base_manifest = pdfcraft.file(base_commit, "Cargo.toml").decode()
    target_manifest = pdfcraft.file(target_commit, "Cargo.toml").decode()
    if craft_rev(base_manifest) != base_craft_rev:
        raise SystemExit("the lock's craft-libs revision is not the one the base release pins")
    target_craft_rev = craft_rev(target_manifest)
    craft.commit(base_craft_rev)
    craft.commit(target_craft_rev)
    repos = {"pdfcraft": (pdfcraft, base_commit, target_commit), "craft": (craft, base_craft_rev, target_craft_rev)}

    omitted: dict[str, str] = dict(lock["intentionally_omitted"])
    additions: dict[str, str] = dict(lock["allowed_local_additions"])
    reasons: dict[str, str] = dict(lock["allowed_adaptations"])
    plan = Plan()
    writes: dict[str, bytes | None] = {}
    new_blobs: dict[str, str] = {}
    base_blobs: dict[str, str] = {}

    for local, key, upstream in sources(inventory):
        repo, b_rev, t_rev = repos[key]
        base_files = upstream_tree(repo, b_rev, local, upstream)
        target_files = upstream_tree(repo, t_rev, local, upstream)
        ours_files = {p[len(local):] for p in tracked(local)}
        for rel, sha in target_files.items():
            new_blobs[local + rel] = sha
        for rel, sha in base_files.items():
            base_blobs[local + rel] = sha
        for rel in sorted(set(base_files) | set(target_files) | ours_files):
            path = local + rel
            b, t = base_files.get(rel), target_files.get(rel)
            ours_data = (ROOT / path).read_bytes() if rel in ours_files else None
            o = blob_sha(ours_data) if ours_data is not None else None
            if b is None and t is None:
                continue  # Android-only file
            if path in omitted:
                continue  # deliberately left out; stays out
            if o == t:
                if b != t:
                    plan.already.append(path)
                continue
            if b == t:
                continue  # upstream did not touch it
            if o == b:
                writes[path] = repo.read(t) if t else None
                (plan.taken if t else plan.removed).append(path)
                continue
            if t is None:
                plan.kept_local.append(path)  # changed here, deleted upstream
                continue
            if o is None:
                writes[path] = repo.read(t)
                plan.added.append(path)
                continue
            merged, conflicts = merge_file(ours_data, repo.read(b) if b else b"", repo.read(t), path)
            writes[path] = merged
            (plan.conflicts if conflicts else plan.merged).append(path)

    # The base trees must be exactly what the lock recorded, or the merge base is wrong.
    if base_blobs != lock["upstream_blobs"]:
        missing = sorted(set(lock["upstream_blobs"]) ^ set(base_blobs))
        differ = sorted(p for p in set(base_blobs) & set(lock["upstream_blobs"]) if base_blobs[p] != lock["upstream_blobs"][p])
        raise SystemExit(f"the pinned base does not reproduce the lock: {len(missing)} paths differ in presence "
                         f"(e.g. {missing[:3]}), {len(differ)} in content (e.g. {differ[:3]})")

    # Root manifest: the new craft-libs revision and version. Upstream's own manifest is mostly the
    # desktop app's, so its changes are listed in the report for review rather than merged.
    manifest = (ROOT / "Cargo.toml").read_text(encoding="utf-8").replace(base_craft_rev, target_craft_rev)
    old_version = re.search(r'^version = "([^"]+)"', manifest, re.M).group(1)
    manifest = re.sub(r'^(version = ")[^"]+(")', rf"\g<1>{target.removeprefix('v')}\g<2>", manifest, count=1, flags=re.M)
    # internal path dependencies carry the workspace version too
    manifest = re.sub(r'^(.*path = "(?:crates|apps)/[^"]*".*version = ")' + re.escape(old_version) + '"',
                      rf'\g<1>{target.removeprefix("v")}"', manifest, flags=re.M)
    # revision-only lines are left out: the bump above already covers them
    manifest_diff = "\n".join(difflib.unified_diff(
        base_manifest.replace(base_craft_rev, target_craft_rev).splitlines(), target_manifest.splitlines(),
        f"{base_tag}/Cargo.toml", f"{target}/Cargo.toml", n=1, lineterm=""))

    print(f"\n{base_tag} ({base_commit[:12]}) -> {target} ({target_commit[:12]}); craft-libs {base_craft_rev[:8]} -> {target_craft_rev[:8]}")
    for name, items in (
        ("taken from upstream", plan.taken), ("added upstream", plan.added), ("removed with upstream", plan.removed),
        ("merged cleanly", plan.merged), ("CONFLICTS (markers left)", plan.conflicts),
        ("deleted upstream but adapted here (kept; review)", plan.kept_local), ("already matching", plan.already),
    ):
        print(f"  {len(items):4d} {name}")
        if name.startswith(("CONFLICTS", "deleted")):
            for p in items:
                print(f"         {p}")
    if args.dry_run:
        print("\nDry run: nothing written.")
        return 0

    for path, data in writes.items():
        dest = ROOT / path
        if data is None:
            dest.unlink(missing_ok=True)
            continue
        dest.parent.mkdir(parents=True, exist_ok=True)
        dest.write_bytes(data)
    (ROOT / "Cargo.toml").write_text(manifest, encoding="utf-8")
    for local, _, _ in sources(inventory):  # crate manifests pinning craft-libs directly
        for path in tracked(local):
            if path.endswith("Cargo.toml"):
                text = (ROOT / path).read_text(encoding="utf-8")
                bumped = text.replace(base_craft_rev, target_craft_rev)
                if bumped != text:
                    (ROOT / path).write_text(bumped, encoding="utf-8")

    # Provenance: the new release's hashes, and a reason for every file that still differs.
    present = set()
    for local, _, _ in sources(inventory):
        present |= tracked(local)
    present |= {p for p, d in writes.items() if d is not None}
    present -= {p for p, d in writes.items() if d is None}
    omitted = {p: r for p, r in omitted.items() if p in new_blobs}
    additions = {p: r for p, r in additions.items() if p not in new_blobs and p in present}
    adaptations: dict[str, str] = {}
    for path, sha in sorted(new_blobs.items()):
        if path in omitted or path not in present:
            continue
        if blob_sha((ROOT / path).read_bytes()) != sha:
            adaptations[path] = reasons.get(path) or f"{TODO}: explain why the Android file differs from {target}."
    for path in plan.kept_local:
        additions.setdefault(path, f"{TODO}: deleted upstream in {target}; explain why Android keeps it.")
    for path in sorted(present - set(new_blobs) - set(additions)):
        additions[path] = f"{TODO}: explain this Android-only file."

    pins = {"source_tag": target, "source_commit": target_commit}
    for doc in (inventory, lock):
        doc.update(pins)
        for comp in doc["component_sources"].values():
            comp["commit"] = target_craft_rev
    lock["description"] = f"PdfCraft {target} mobile core with the published shared PDF and Hayro sources pinned separately."
    lock["upstream_blobs"] = dict(sorted(new_blobs.items()))
    lock["allowed_adaptations"] = adaptations
    lock["intentionally_omitted"] = omitted
    lock["allowed_local_additions"] = additions
    for path, doc in ((INVENTORY, inventory), (LOCK, lock)):
        path.write_text(json.dumps(doc, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")

    todo = sorted(p for p, r in {**adaptations, **additions}.items() if r.startswith(TODO))
    report = ROOT / f"target/engine-sync/{target.removeprefix('v')}.md"
    report.parent.mkdir(parents=True, exist_ok=True)
    lines = [
        f"# Android engine {target}", "",
        f"Upstream `{PDFCRAFT_URL}` {base_tag} (`{base_commit}`) -> {target} (`{target_commit}`);",
        f"craft-libs `{base_craft_rev[:8]}` -> `{target_craft_rev[:8]}`.", "",
        "## Method", "",
        f"Per-file three-way merge (scripts/sync_upstream_engine.py): base {base_tag}, ours the Android tree, theirs {target}.",
        f"{len(plan.taken)} files taken, {len(plan.added)} added, {len(plan.removed)} removed with upstream, "
        f"{len(plan.merged)} merged cleanly, {len(plan.conflicts)} conflicted, {len(plan.kept_local)} kept though deleted upstream.", "",
    ]
    for title, items in (("Conflicts to resolve", plan.conflicts),
                         ("Kept though deleted upstream", plan.kept_local), ("Merged cleanly (review)", plan.merged),
                         ("Reasons to write in the provenance lock", todo)):
        if items:
            lines += [f"## {title}", ""] + [f"- `{p}`" for p in items] + [""]
    if manifest_diff.strip():
        lines += ["## Upstream Cargo.toml changes (review; add what the engine crates need)", "", "```diff", manifest_diff.strip(), "```", ""]
    lines += ["## Next steps", "",
              "1. Resolve every conflict marker (`git diff --check` and `grep -rn '^<<<<<<<' crates vendor Cargo.toml`).",
              "2. `cargo update -w` to refresh Cargo.lock, then `cargo build --locked` and the CI test commands.",
              f"3. Replace each `{TODO}` reason in docs/android-engine-provenance-lock.json.",
              "4. `python3 scripts/verify_android_engine_source.py`.",
              f"5. Move this report to docs/ANDROID_ENGINE_{target.removeprefix('v')}_UPGRADE.md with what changed upstream and what was verified.", ""]
    report.write_text("\n".join(lines), encoding="utf-8")
    print(f"\nWrote the merge, the inventory, the provenance lock and {report.relative_to(ROOT)}.")
    print(f"{len(todo)} provenance reasons to write; next steps are in the report.")
    return 1 if plan.conflicts else 0


if __name__ == "__main__":
    sys.exit(main())
