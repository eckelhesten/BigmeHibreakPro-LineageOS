#!/usr/bin/env bash
# Check that every patch series under patches/ still applies to the tip of LineageOS, without a
# build. Each patched path is looked up in LineageOS's own manifest (github.com/LineageOS/android,
# default.xml and its includes) to get the repository and branch or tag a `repo sync` would use;
# the repository is cloned shallow (blobs fetched only for the files the patches touch) and the
# series applied with `git am --3way`, as scripts/ci/apply-patches.sh does on the build server.
#
#   scripts/ci/check-patches.sh                check all series
#   scripts/ci/check-patches.sh --list-repos   print "path url revision" per patched path
#   scripts/ci/check-patches.sh --state [PATH...]
#                                              print the upstream state (manifest and every
#                                              patched path, plus PATHs, as name=sha12;) without
#                                              cloning: upstream-watch compares it between weeks
#   LINEAGE_BRANCH=lineage-23.2                manifest branch (default lineage-23.2)
#   STRICT=1                                   also fail when a patch only applies by 3-way merge
#   WORK=dir                                   clone into dir (default: a temporary directory)
#
# Per patch it reports ok, 3way (applies, but only by merging: the context moved, refresh it
# before it breaks) or FAILED. Exit status 1 when a series does not apply, a path is not in the
# manifest or a repository cannot be fetched (with STRICT=1 also when one needed a merge).
set -euo pipefail
export LC_ALL=C
here="$(cd "$(dirname "$0")" && pwd)"
repo_root="$(cd "$here/../.." && pwd)"
patches="$repo_root/patches"
branch="${LINEAGE_BRANCH:-lineage-23.2}"
manifest_url="https://github.com/LineageOS/android"

series_paths() {
  find "$patches" -name '*.patch' -exec dirname {} \; | sed "s|^$patches/||" | sort -u
}

# resolve: prints "path url revision" for each path given on stdin, from LineageOS's manifest
# ("path - -" and exit status 1 for a path it does not list).
resolve_py=$(cat <<'PY'
import sys, urllib.request, xml.etree.ElementTree as ET

base, branch = sys.argv[1], sys.argv[2]
raw = "https://raw.githubusercontent.com/" + base.split("github.com/", 1)[1] + "/" + branch + "/"

remotes, default, projects = {}, {}, {}

def load(name):
    with urllib.request.urlopen(raw + name, timeout=60) as r:
        root = ET.fromstring(r.read())
    for el in root:
        if el.tag == "remote":
            remotes[el.get("name")] = el.attrib
        elif el.tag == "default":
            default.update(el.attrib)
        elif el.tag == "include":
            load(el.get("name"))
        elif el.tag == "remove-project":
            for path, p in list(projects.items()):
                if p.get("name") == el.get("name"):
                    del projects[path]
        elif el.tag == "project":
            projects[el.get("path") or el.get("name")] = el.attrib

load("default.xml")

def fetch_base(remote):
    fetch = remotes[remote]["fetch"]
    if fetch.startswith(".."):   # relative to the manifest repository's own URL
        return base.rsplit("/", 2)[0] + fetch[2:]
    return fetch.rstrip("/")

status = 0
for path in sys.stdin.read().split():
    p = projects.get(path)
    if p is None:
        print(f"{path} - -")
        status = 1
        continue
    remote = p.get("remote") or default.get("remote")
    rev = p.get("revision") or remotes[remote].get("revision") or default.get("revision")
    rev = rev.removeprefix("refs/heads/").removeprefix("refs/tags/")
    print(f"{path} {fetch_base(remote)}/{p['name']} {rev}")
sys.exit(status)
PY
)
resolve() {
  python3 -I -c "$resolve_py" "$manifest_url" "$branch"
}

case "${1:-}" in
  --list-repos)
    series_paths | resolve
    exit
    ;;
  --state)
    shift
    state="manifest=$(git ls-remote "$manifest_url" "refs/heads/$branch" | cut -c1-12);"
    while read -r path url rev; do
      [[ "$url" != - ]] || { echo "not in the manifest: $path" >&2; exit 1; }
      line="$(git ls-remote "$url" "refs/heads/$rev" "refs/tags/$rev" | head -1)"
      [[ "$line" =~ ^[0-9a-f]{40} ]] || { echo "cannot read $url $rev" >&2; exit 1; }
      state+="$path=${line:0:12};"
    done < <( { series_paths; printf '%s\n' "$@"; } | sort -u | resolve)
    echo "$state"
    exit
    ;;
esac

work="${WORK:-$(mktemp -d)}"
mkdir -p "$work"
failed=0 merged=0
while read -r path url rev; do
  if [[ "$url" == - ]]; then
    echo "FAILED $path: not in LineageOS's manifest ($branch); is the patch directory right?"
    failed=1
    continue
  fi
  dir="$work/${path//\//_}"
  if [[ -d "$dir/.git" ]]; then
    git -C "$dir" am --abort >/dev/null 2>&1 || true
    ok=0
    git -C "$dir" fetch -q --depth 1 --filter=blob:none "$url" "$rev" &&
      git -C "$dir" checkout -q --detach FETCH_HEAD && ok=1
  else
    ok=0
    git clone -q --depth 1 --filter=blob:none -b "$rev" "$url" "$dir" 2>/dev/null && ok=1
  fi
  if (( !ok )); then
    echo "FAILED $path: cannot fetch $url ($rev)"
    failed=1
    continue
  fi
  echo ">> $path ($url $rev $(git -C "$dir" rev-parse --short=12 HEAD))"
  for patch in "$patches/$path"/*.patch; do
    title="$(basename "$patch")"
    if out="$(git -C "$dir" -c user.name=ci -c user.email=ci@localhost am --3way "$patch" 2>&1)"; then
      if grep -q "Falling back to patching base and 3-way merge" <<<"$out"; then
        echo "   3way   $title"
        merged=1
      else
        echo "   ok     $title"
      fi
    else
      echo "   FAILED $title"
      grep -v -e "^ *$" -e "^hint:" <<<"$out" | head -20 | sed 's/^/          /'
      git -C "$dir" am --abort >/dev/null 2>&1 || true
      failed=1
      break   # the rest of the series builds on this patch
    fi
  done
done < <(series_paths | resolve || true)

echo
if (( failed )); then
  echo "Some patch series do not apply to LineageOS $branch: refresh them (out/src, git am,"
  echo "format-patch; docs/lessons-learned.md)."
elif (( merged )); then
  echo "All series apply to LineageOS $branch; the 3way ones only by merging: refresh them."
else
  echo "All series apply cleanly to LineageOS $branch."
fi
if (( failed )) || { [[ "${STRICT:-0}" == 1 ]] && (( merged )); }; then
  exit 1
fi
