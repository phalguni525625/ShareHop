#!/usr/bin/env bash
# Builds the licence text shown in the app (Settings -> Open-source licences) from THIRD_PARTY_LICENSES.md + LICENSE.
set -euo pipefail
cd "$(dirname "$0")/.."
out=app/src/main/assets/third_party_licenses.txt
mkdir -p "$(dirname "$out")"
{
  echo "ShareHop open-source licences"; echo "============================="; echo
  cat THIRD_PARTY_LICENSES.md; echo; echo
  echo "Apache License 2.0 (full text, applies to ShareHop and every Apache-2.0 component listed above)"
  echo "------------------------------------------------------------------------------------------"
  cat LICENSE
} > "$out"
