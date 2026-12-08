#!/usr/bin/env bash
# Mantiene le tre build APK pubblicate più recenti senza eliminare i tag Git.
set -euo pipefail

case "${1:-}" in
  ''|--dry-run) ;;
  *) echo "Uso: $0 [--dry-run]" >&2; exit 2 ;;
esac
repo=${GITHUB_REPOSITORY:?Imposta GITHUB_REPOSITORY nel formato proprietario/repository}
keep=3

# Acquisisci tutte le pagine prima di cancellare, per non alterare la paginazione.
releases=$(gh api --paginate "repos/$repo/releases?per_page=100" --jq '
  .[] | select(.draft == false and .prerelease == false)
      | select(.tag_name | test("^build-[1-9][0-9]*$"))
      | [(.tag_name | ltrimstr("build-")), .id, .tag_name] | @tsv' | sort -k1,1nr)
[ -n "$releases" ] || exit 0

index=0
while IFS=$'\t' read -r _ id tag; do
  index=$((index + 1))
  if (( index <= keep )); then
    printf 'Mantengo %s\n' "$tag"
  elif [[ ${1:-} == --dry-run ]]; then
    printf 'Da eliminare: %s\n' "$tag"
  else
    gh api --method DELETE "repos/$repo/releases/$id"
    printf 'Eliminata %s\n' "$tag"
  fi
done <<< "$releases"
