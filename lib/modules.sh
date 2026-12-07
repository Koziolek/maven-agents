# shellcheck shell=bash
# modules.sh: wspólne rozpoznawanie modułu dla skryptów z scripts/ (dołączane przez source).
# Opcja -m / --module przyjmuje katalog modułu albo artifactId (także w formie :artifactId).

pom_artifact_id() { # $1 = pom.xml; wypisuje artifactId samego projektu (nie parenta ani zależności)
  awk '
    { s = s " " $0 }
    END {
      while ((a = index(s, "<!--")) > 0) {
        b = index(substr(s, a + 4), "-->")
        if (b == 0) break
        s = substr(s, 1, a - 1) substr(s, a + b + 6)
      }
      n = split(s, part, "<")
      for (i = 2; i <= n; i++) {
        c = substr(part[i], 1, 1)
        if (c == "?" || c == "!") continue
        if (c == "/") { depth--; continue }
        end = index(part[i], ">")
        if (end > 1 && substr(part[i], end - 1, 1) == "/") continue
        depth++
        name = part[i]
        sub(/[ \t\r\/>].*/, "", name)
        if (depth == 2 && name == "artifactId") {
          value = substr(part[i], end + 1)
          gsub(/^[ \t\r]+|[ \t\r]+$/, "", value)
          print value
          exit
        }
      }
    }' "$1" 2>/dev/null
}

find_module_dir() { # $1 = katalog projektu, $2 = artifactId; wypisuje katalog modułu ("." = główny)
  local pom
  while IFS= read -r pom; do
    if [[ "$(pom_artifact_id "$1/$pom")" == "$2" ]]; then
      pom="${pom#./}"
      if [[ "$pom" == "pom.xml" ]]; then echo "."; else echo "${pom%/pom.xml}"; fi
      return 0
    fi
  done < <(cd "$1" && find . \( -name target -o -name node_modules -o -name .git -o -name src \) -prune -o -name pom.xml -print | sort)
  return 1
}

module_dir() { # $1 = katalog projektu, $2 = wartość -m (można po przecinku); katalog ma pierwszeństwo
  local project="$1" item found out=() items=()
  IFS=, read -r -a items <<<"$2"
  for item in "${items[@]}"; do
    # wykluczenia (!, -, ?) i istniejące katalogi zostają bez zmian, tak jak nierozpoznane nazwy
    if [[ "$item" != [\!\?-]* && ! -f "$project/$item/pom.xml" ]] && found="$(find_module_dir "$project" "${item##*:}")"; then
      item="$found"
    fi
    out+=("$item")
  done
  (IFS=,; echo "${out[*]}")
}

module_artifact() { # $1 = katalog projektu, $2 = wartość -m; artifactId ma pierwszeństwo (tak działa pom-info.sh)
  local project="$1" name="${2##*:}" id
  if ! find_module_dir "$project" "$name" >/dev/null && [[ -f "$project/$2/pom.xml" ]]; then
    id="$(pom_artifact_id "$project/$2/pom.xml")"
    [[ -n "$id" ]] && name="$id"
  fi
  echo "$name"
}
