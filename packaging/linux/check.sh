#!/bin/bash
# Tries one package of the launcher on this system, as a player would use it (.github/workflows/linux.yml):
#   check.sh <LumoraLauncher-….deb | LumoraLauncher-….AppImage> <folder for reports>
# Needs root, Xvfb, ImageMagick and file. Nothing is played and no account is used.
set -euo pipefail
package=$(realpath "$1")
mkdir -p "$2"
reports=$(realpath "$2")
work=$(mktemp -d)
cd "$work"
export LUMORA_HOME="$work/home"

step() { echo "== $*"; }

step "Install"
case "$package" in
  *.deb)
    apt-get install -y --no-install-recommends "$package"
    dpkg-deb --info "$package"
    launcher=/usr/bin/lumora-launcher
    shipped="/usr/lib/Lumora Launcher"
    desktop=(/usr/share/applications/*umora*.desktop)
    cat "${desktop[@]}"
    grep -q '^Categories=.*Game' "${desktop[@]}"
    ;;
  *.AppImage)
    chmod +x "$package"
    launcher=$package
    "$package" --appimage-extract > /dev/null
    shipped="$work/squashfs-root/usr/lib/Lumora Launcher"
    # what the start script of the image sets (src/child.rs takes it away from the game)
    cat squashfs-root/apprun-hooks/* || true
    echo "Taken from this system and not there:"
    find squashfs-root/usr \( -name '*.so*' -o -name lumora-launcher \) -type f -print0 |
      LD_LIBRARY_PATH="$work/squashfs-root/usr/lib" xargs -0 ldd 2> /dev/null | grep 'not found' | sort -u || echo "nothing"
    # the licences of the libraries in it
    ls squashfs-root/usr/share/doc | tee "$reports/libraries.txt"
    test "$(wc -l < "$reports/libraries.txt")" -gt 20
    ;;
  *) echo "Unknown package: $package"; exit 1 ;;
esac
"$launcher" --version

step "Every shipped file with the hash of the index"
test -f "$shipped/licenses/THIRD_PARTY_LAUNCHER.txt"
test -f "$shipped/licenses/LICENSE-GPL-3.0.txt"
sed -n 's/^ *"\(.*\)": "\([0-9a-f]\{128\}\)",\{0,1\}$/\2  \1/p' "$shipped/bundled/bundled-mods.json" > files.txt
grep -q ' lumora-loader.jar$' files.txt
(cd "$shipped/bundled" && sha512sum --check --quiet "$work/files.txt")
echo "$(wc -l < files.txt) files"

step "Prepare versions (no game start, no account)"
# both at the same time, each in a folder of its own
prepare() {
  LUMORA_HOME="$work/home-$1" "$launcher" --install-only --profile "$1" > "install-$1.txt" 2>&1 || return 1
  local java
  java=$(sed -n 's/^OK: .* installed, java=//p' "install-$1.txt")
  test -n "$java" || return 1
  { file "$java" && "$java" -version; } >> "install-$1.txt" 2>&1
}
declare -A jobs_of
for profile in 26.3 1.8.9; do prepare "$profile" & jobs_of[$profile]=$!; done
failed=0
for profile in "${!jobs_of[@]}"; do
  wait "${jobs_of[$profile]}" || { failed=1; echo "Failed: $profile"; }
  cat "install-$profile.txt"
done
test "$failed" -eq 0

step "Start the window"
# by the program file: the start script of an AppImage gives the process another name
running() { for p in /proc/[0-9]*; do [[ "$(readlink "$p/exe" || true)" != */lumora-launcher ]] || echo "${p#/proc/}"; done; }
Xvfb :99 -screen 0 1600x1000x24 > xvfb.txt 2>&1 &
display=$!
trap 'kill $(running) $display 2> /dev/null || true; cp "$LUMORA_HOME"/logs/*.log app.txt "$reports/" 2> /dev/null || true' EXIT
export DISPLAY=:99
for _ in {1..50}; do [[ ! -S /tmp/.X11-unix/X99 ]] || break; sleep 0.2; done
"$launcher" > app.txt 2>&1 &
# an empty window has a handful of colours
colours=0
for _ in {1..45}; do
  sleep 1
  import -window root "$reports/app.png"
  colours=$(identify -format %k "$reports/app.png")
  [[ "$colours" -le 500 ]] || break
done
# now with its pictures
sleep 3
import -window root "$reports/app.png"
cat app.txt
echo "$colours colours"
test "$colours" -gt 500
test "$(running | wc -l)" -eq 1
test -f "$LUMORA_HOME/logs/launcher-tauri.log"
# a second start only shows the window of the first one and ends
timeout 30 "$launcher"
test "$(running | wc -l)" -eq 1

if [[ "$package" == *.deb ]]; then
  step "Remove"
  kill $(running)
  apt-get remove -y lumora-launcher
  test ! -e "$launcher"
  test ! -e "$shipped"
fi
step "Done"
