#!/bin/bash
# Bootstrap locally with the maintainer's Git identity. CI only updates the existing feed.
# The feed has its own history. No app source or local commits enter the tree.
set -euo pipefail
if [[ "$#" != 1 || ( "$1" != --publish && "$1" != --actions ) ]]; then
    echo 'Usage: scripts/publish-tennis-roster.sh --publish' >&2
    exit 2
fi
cd "$(dirname "$0")/.."
remote=https://github.com/AyaanZaveri/navigator.git
ref=refs/heads/tennis-roster
file=TennisPlayers.tsv
checksum=TennisPlayers.sha256
folder=$(mktemp -d)
trap 'rm -rf "$folder"' EXIT
python3 scripts/tennis-roster.py --output "$folder/$file"
shasum -a 256 < "$folder/$file" | cut -d' ' -f1 > "$folder/$checksum"
# Publish both blobs in one commit, including when upgrading a roster-only feed.
blob=$(git hash-object -w --no-filters "$folder/$file")
digest=$(git hash-object -w --no-filters "$folder/$checksum")
tree=$(printf '100644 blob %s\t%s\n' "$digest" "$checksum" "$blob" "$file" | git mktree)
if [[ "$1" == --actions && ( "$GITHUB_REPOSITORY" != AyaanZaveri/navigator || "$GITHUB_REF" != refs/heads/main ) ]]; then
    exit 1
fi
previous=android/core/src/main/resources/$file
head=$(git ls-remote --heads "$remote" "$ref")
if [[ -n "$head" ]]; then
    git fetch --quiet --no-tags --no-write-fetch-head "$remote" "$ref"
    parent=$(printf '%s\n' "$head" | cut -f1)
    files=$(git ls-tree --name-only "$parent")
    if [[ "$files" != "$file" && "$files" != "$checksum"$'\n'"$file" ]]; then
        echo 'Unexpected files on the roster branch. Stopping.' >&2
        exit 1
    fi
    if [[ "$(git rev-parse "$parent^{tree}")" = "$tree" ]]; then
        echo 'Roster is unchanged.'
        exit 0
    fi
    previous="$folder/previous"
    git show "$parent:$file" > "$previous"
fi
for tour in ATP WTA; do
    before=$(awk -v tour="$tour" '$2 == tour {n++} END {print n+0}' "$previous")
    after=$(awk -v tour="$tour" '$2 == tour {n++} END {print n+0}' "$folder/$file")
    if (( after * 10 < before * 9 )); then
        echo "$tour lost over 10% of its players. Check the source before publishing." >&2
        exit 1
    fi
done
if [[ "$1" == --actions ]]; then
    # This job may only fast-forward the original public feed. Use the identity
    # from its owner-created root commit for both fields, without changing Git config.
    seed=a11eba7b11bdec21e1a5fa5baa6266612a89c5fb
    [[ -n "$head" ]]
    git merge-base --is-ancestor "$seed" "$parent"
    repo=repos/AyaanZaveri/navigator/git
    created=$(jq -n --rawfile roster "$folder/$file" --rawfile digest "$folder/$checksum" \
        '{tree: [{path:"TennisPlayers.tsv",mode:"100644",type:"blob",content:$roster},
                 {path:"TennisPlayers.sha256",mode:"100644",type:"blob",content:$digest}]}' |
        gh api "$repo/trees" --input - --jq .sha)
    [[ "$created" == "$tree" ]]
    commit=$(jq -n --arg tree "$tree" --arg parent "$parent" \
        --arg date "$(date -u +%FT%TZ)" --arg name "$(git show -s --format=%an "$seed")" --arg email "$(git show -s --format=%ae "$seed")" \
        '{message:"Refresh tennis player countries",tree:$tree,parents:[$parent],
          author:{name:$name,email:$email,date:$date},committer:{name:$name,email:$email,date:$date}}' |
        gh api "$repo/commits" --input - --jq .sha)
    gh api --method PATCH "$repo/refs/heads/tennis-roster" -f sha="$commit" -F force=false --silent
    exit 0
fi
if [[ -n "$head" ]]; then
    commit=$(git commit-tree "$tree" -p "$parent" -m 'Refresh tennis player countries')
else
    commit=$(git commit-tree "$tree" -m 'Publish tennis player countries')
fi
git push "$remote" "$commit:$ref"
