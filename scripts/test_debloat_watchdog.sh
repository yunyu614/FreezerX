#!/usr/bin/env bash
set -euo pipefail

# Mock end-to-end verification of the 3-bootloop anti-brick watchdog (Magisk / KSU / APatch)
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

MODDIR="$TMP/modules/freezerx_debloat"
GUARD_DIR="$TMP/guard"
BIN_DIR="$TMP/bin"
mkdir -p "$MODDIR/system/app/BloatA" "$GUARD_DIR" "$BIN_DIR"
touch "$MODDIR/system/app/BloatA/.replace"
printf 'com.example.bloat1\ncom.example.bloat2\n' > "$GUARD_DIR/debloat_pkgs.txt"

PM_LOG="$TMP/pm.log"
BOOT_STATE="$TMP/boot_completed"
echo "0" > "$BOOT_STATE"

cat > "$BIN_DIR/getprop" <<EOF
#!/usr/bin/env bash
if [ "\$1" = "sys.boot_completed" ]; then
  cat "$BOOT_STATE"
fi
EOF
cat > "$BIN_DIR/pm" <<EOF
#!/usr/bin/env bash
echo "\$*" >> "$PM_LOG"
EOF
cat > "$BIN_DIR/sleep" <<'EOF'
#!/usr/bin/env bash
# Fast-forward sleep in mock test
exit 0
EOF
chmod +x "$BIN_DIR/getprop" "$BIN_DIR/pm" "$BIN_DIR/sleep"

# Render test copies of post-fs-data.sh and service.sh matching RomDebloatManager.kt logic
cat > "$MODDIR/post-fs-data.sh" <<EOF
#!/usr/bin/env bash
export PATH="$BIN_DIR:\$PATH"
MODDIR="$MODDIR"
GUARD_DIR="$GUARD_DIR"
COUNT_FILE="\$GUARD_DIR/.debloat_boot_count"
mkdir -p "\$GUARD_DIR"
if [ -f "\$MODDIR/disable" ] || [ -f "\$GUARD_DIR/.debloat_rolled_back" ]; then
  exit 0
fi
CNT=0
[ -f "\$COUNT_FILE" ] && CNT=\$(cat "\$COUNT_FILE" 2>/dev/null | tr -dc '0-9')
[ -z "\$CNT" ] && CNT=0
CNT=\$((CNT + 1))
echo "\$CNT" > "\$COUNT_FILE"
if [ "\$CNT" -ge 3 ]; then
  touch "\$MODDIR/disable"
  rm -rf "\$MODDIR/system"
  echo "0" > "\$COUNT_FILE"
  date > "\$GUARD_DIR/.debloat_rolled_back"
  if [ -f "\$GUARD_DIR/debloat_pkgs.txt" ]; then
    while IFS= read -r pkg; do
      [ -z "\$pkg" ] && continue
      pm enable "\$pkg" >/dev/null 2>&1 || true
    done < "\$GUARD_DIR/debloat_pkgs.txt"
    rm -f "\$GUARD_DIR/debloat_pkgs.txt"
  fi
  exit 0
fi
EOF

cat > "$MODDIR/service.sh" <<EOF
#!/usr/bin/env bash
export PATH="$BIN_DIR:\$PATH"
MODDIR="$MODDIR"
GUARD_DIR="$GUARD_DIR"
if [ -f "\$MODDIR/disable" ] || [ -f "\$GUARD_DIR/.debloat_rolled_back" ]; then
  exit 0
fi
WAITED=0
while [ "\$(getprop sys.boot_completed 2>/dev/null)" != "1" ] && [ "\$WAITED" -lt 120 ]; do
  sleep 2
  WAITED=\$((WAITED + 2))
done
if [ "\$(getprop sys.boot_completed 2>/dev/null)" != "1" ]; then
  exit 0
fi
echo "0" > "\$GUARD_DIR/.debloat_boot_count"
if [ -f "\$GUARD_DIR/debloat_pkgs.txt" ]; then
  while IFS= read -r pkg; do
    [ -z "\$pkg" ] && continue
    pm disable-user --user 0 "\$pkg" >/dev/null 2>&1 || true
  done < "\$GUARD_DIR/debloat_pkgs.txt"
fi
EOF
chmod +x "$MODDIR/post-fs-data.sh" "$MODDIR/service.sh"

# Boot 1: hung (sys.boot_completed=0) -> count MUST stay 1 (not reset to 0!)
bash "$MODDIR/post-fs-data.sh"
bash "$MODDIR/service.sh"
[ "$(cat "$GUARD_DIR/.debloat_boot_count")" = "1" ] || { echo "FAIL: Boot 1 count reset!"; exit 1; }

# Boot 2: hung -> count MUST stay 2
bash "$MODDIR/post-fs-data.sh"
bash "$MODDIR/service.sh"
[ "$(cat "$GUARD_DIR/.debloat_boot_count")" = "2" ] || { echo "FAIL: Boot 2 count reset!"; exit 1; }

# Boot 3: rollback triggers; simulate Magisk STILL invoking service.sh on boot 3
bash "$MODDIR/post-fs-data.sh"
echo "1" > "$BOOT_STATE"
bash "$MODDIR/service.sh"

[ -f "$MODDIR/disable" ] || { echo "FAIL: module not disabled on boot 3!"; exit 1; }
[ ! -d "$MODDIR/system" ] || { echo "FAIL: overlay system dir not removed!"; exit 1; }
[ -f "$GUARD_DIR/.debloat_rolled_back" ] || { echo "FAIL: rollback notice clobbered by service.sh!"; exit 1; }
grep -q "enable com.example.bloat1" "$PM_LOG" || { echo "FAIL: bloat1 not re-enabled!"; exit 1; }
grep -q "enable com.example.bloat2" "$PM_LOG" || { echo "FAIL: bloat2 not re-enabled!"; exit 1; }
if grep -q "disable-user" "$PM_LOG"; then
  echo "FAIL: service.sh re-disabled packages after rollback!"
  exit 1
fi

echo "PASS: 3-bootloop anti-brick watchdog & Magisk/KSU rollback verified!"
