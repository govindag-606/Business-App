#!/usr/bin/env bash
# Detect compiled .class files with no matching source. gmavenplus doesn't sweep
# these on incremental builds, so a rename or move can leave a phantom bean class
# in target/classes that Spring will still scan — usually surfacing as a
# ConflictingBeanDefinitionException at test/app boot.
#
# Handles Groovy's multi-class-per-file: a .groovy declaring 'class Foo' also
# produces Foo.class even if it lives inside Bar.groovy. So a class is "matched"
# if either (a) same-named source file exists, or (b) any .groovy in the same
# package declares that class/enum/interface.
#
# Run from repo root:  scripts/check-stale-classes.sh
# Exit 0 = clean.  Exit 1 = orphans found (list printed).

set -euo pipefail

REPO_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
CLASSES_DIR="$REPO_ROOT/target/classes"
SRC_DIRS=("$REPO_ROOT/src/main/groovy" "$REPO_ROOT/src/main/java")

if [[ ! -d "$CLASSES_DIR" ]]; then
    echo "No target/classes — nothing to check. Run 'mvn compile' first."
    exit 0
fi

# Returns 0 if the class file at $1 has a matching source anywhere.
has_matching_source() {
    local stem="$1"                  # e.g. com/trading/app/entity/ledger/PaymentType
    local leaf="${stem##*/}"         # e.g. PaymentType
    local pkg_dir="${stem%/*}"       # e.g. com/trading/app/entity/ledger  (or same as stem if no /)
    [[ "$pkg_dir" == "$stem" ]] && pkg_dir=""

    for src in "${SRC_DIRS[@]}"; do
        # (a) same-named source
        if [[ -f "$src/${stem}.groovy" || -f "$src/${stem}.java" ]]; then
            return 0
        fi
        # (b) any .groovy in the same package declares this class/enum/interface
        if [[ -n "$pkg_dir" && -d "$src/$pkg_dir" ]]; then
            if grep -qE "^(class|abstract class|enum|interface|@Entity[^\n]*class)\s+${leaf}\b|^(class|enum|interface)\s+${leaf}\b" "$src/$pkg_dir"/*.groovy 2>/dev/null; then
                return 0
            fi
        fi
    done
    return 1
}

orphans=()
while IFS= read -r cls; do
    rel="${cls#"$CLASSES_DIR"/}"
    stem="${rel%.class}"
    # Skip nested/anonymous — they compile off the enclosing source
    [[ "$stem" == *'$'* ]] && continue
    if ! has_matching_source "$stem"; then
        orphans+=("$stem")
    fi
done < <(find "$CLASSES_DIR" -name '*.class' -type f)

if (( ${#orphans[@]} == 0 )); then
    echo "OK — no stale classes."
    exit 0
fi

echo "Stale .class files with no source (probably left over from a rename or delete):"
printf '  %s.class\n' "${orphans[@]}"
echo
echo "Fix: mvn clean, then re-run the build."
exit 1
