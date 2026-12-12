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
#   JOBS=6                                     parallel jobs for --state and repo checks (default 6)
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
jobs="${JOBS:-6}"
[[ "$jobs" =~ ^[1-9][0-9]*$ ]] || { echo "invalid JOBS='$jobs'" >&2; exit 2; }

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
    try:
        with urllib.request.urlopen(raw + name, timeout=60) as r:
            root = ET.fromstring(r.read())
    except Exception as e:
        print(f"error loading manifest {raw + name}: {e}", file=sys.stderr)
        sys.exit(2)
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
    manifest_sha="$(git ls-remote "$manifest_url" "refs/heads/$branch" | head -1)"
    [[ "$manifest_sha" =~ ^[0-9a-f]{40} ]] || { echo "cannot read manifest $manifest_url $branch" >&2; exit 1; }
    state="manifest=${manifest_sha:0:12};"
    resolved="$({ series_paths; printf '%s\n' "$@"; } | sort -u | resolve)"
    [[ -n "$resolved" ]] || { echo "resolved manifest list is empty" >&2; exit 1; }
    state_work="$(mktemp -d)"
    trap 'rm -rf "$state_work"' EXIT
    state_rc=0
    idx=0
    pids=()
    while read -r path url rev; do
      [[ -n "$path" ]] || continue
      [[ "$url" != - ]] || { echo "not in the manifest: $path" >&2; exit 1; }
      i=$idx
      idx=$((idx + 1))
      (
        if [[ "$rev" =~ ^[0-9a-fA-F]{40}$ ]]; then
          line="$(printf '%s' "$rev" | tr 'A-F' 'a-f')"
        else
          line="$(git ls-remote "$url" "refs/heads/$rev" "refs/tags/$rev" | sed -n '1p')" || line=""
          if ! [[ "$line" =~ ^[0-9a-f]{40} ]]; then
            echo "cannot read $url $rev" >&2
            exit 1
          fi
        fi
        printf '%s=%s;' "$path" "${line:0:12}" > "$state_work/$i.part"
      ) &
      pids+=("$!")
      if (( ${#pids[@]} >= jobs )); then
        for pid in "${pids[@]}"; do
          wait "$pid" || state_rc=1
        done
        pids=()
      fi
    done <<<"$resolved"
    if (( ${#pids[@]} > 0 )); then
      for pid in "${pids[@]}"; do
        wait "$pid" || state_rc=1
      done
    fi
    (( state_rc == 0 )) || exit 1
    for (( j=0; j<idx; j++ )); do
      state+="$(cat "$state_work/$j.part")"
    done
    echo "$state"
    exit
    ;;
esac

run_tmp="$(mktemp -d)"
if [[ -n "${WORK:-}" ]]; then
  work="$WORK"
  mkdir -p "$work"
  trap 'rm -rf "$run_tmp"' EXIT
else
  work="$(mktemp -d)"
  trap 'rm -rf "$work" "$run_tmp"' EXIT
fi

rc=0
resolved="$(series_paths | resolve)" || rc=$?
if (( rc > 1 )) || [[ -z "$resolved" ]]; then
  echo "FAILED: could not resolve patch series against LineageOS manifest ($branch)" >&2
  exit 1
fi

check_one() {
  local idx=$1 path=$2 url=$3 rev=$4
  local out_file="$run_tmp/$idx.out"
  local status_file="$run_tmp/$idx.status"
  local dir ok patch title out status="ok"

  if [[ "$url" == - ]]; then
    echo "FAILED $path: not in LineageOS's manifest ($branch); is the patch directory right?" > "$out_file"
    echo "failed" > "$status_file"
    return 0
  fi
  dir="$work/${path//\//_}"
  if [[ -d "$dir/.git" ]]; then
    git -C "$dir" am --abort >/dev/null 2>&1 || true
    ok=0
    git -C "$dir" fetch -q --depth 1 --filter=blob:none "$url" "$rev" &&
      git -C "$dir" checkout -q --detach FETCH_HEAD && ok=1
  else
    ok=0
    if [[ "$rev" =~ ^[0-9a-fA-F]{40}$ ]]; then
      mkdir -p "$dir" && git -C "$dir" init -q &&
        git -C "$dir" fetch -q --depth 1 --filter=blob:none "$url" "$rev" &&
        git -C "$dir" checkout -q --detach FETCH_HEAD && ok=1
    else
      git clone -q --depth 1 --filter=blob:none -b "$rev" "$url" "$dir" 2>/dev/null && ok=1
    fi
  fi
  if (( !ok )); then
    echo "FAILED $path: cannot fetch $url ($rev)" > "$out_file"
    echo "failed" > "$status_file"
    return 0
  fi
  {
    echo ">> $path ($url $rev $(git -C "$dir" rev-parse --short=12 HEAD))"
    for patch in "$patches/$path"/*.patch; do
      title="$(basename "$patch")"
      if out="$(git -C "$dir" -c user.name=ci -c user.email=ci@localhost am --3way "$patch" 2>&1)"; then
        if grep -q "Falling back to patching base and 3-way merge" <<<"$out"; then
          echo "   3way   $title"
          status="3way"
        else
          echo "   ok     $title"
        fi
      else
        echo "   FAILED $title"
        { grep -v -e "^ *$" -e "^hint:" <<<"$out" | head -20 | sed 's/^/          /'; } || true
        git -C "$dir" am --abort >/dev/null 2>&1 || true
        status="failed"
        break   # the rest of the series builds on this patch
      fi
    done
  } > "$out_file"
  echo "$status" > "$status_file"
}

checked=0
pids=()
while read -r path url rev; do
  [[ -n "$path" ]] || continue
  check_one "$checked" "$path" "$url" "$rev" &
  pids+=("$!")
  checked=$((checked + 1))
  if (( ${#pids[@]} >= jobs )); then
    for pid in "${pids[@]}"; do
      wait "$pid" || true
    done
    pids=()
  fi
done <<<"$resolved"
if (( ${#pids[@]} > 0 )); then
  for pid in "${pids[@]}"; do
    wait "$pid" || true
  done
fi

if (( checked == 0 )); then
  echo "FAILED: 0 patch series checked" >&2
  exit 1
fi

failed=0 merged=0
for (( j=0; j<checked; j++ )); do
  cat "$run_tmp/$j.out"
  case "$(cat "$run_tmp/$j.status" 2>/dev/null || echo failed)" in
    failed) failed=1 ;;
    3way) merged=1 ;;
    ok) ;;
    *) failed=1 ;;
  esac
done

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
