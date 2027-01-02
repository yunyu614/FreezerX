#!/system/bin/sh
# Runs once when installed via Magisk, KernelSU (Official/Next/SukiSU/Zayu/MKSU/RKSU), or APatch.

SKIPUNZIP=0
SKIPMOUNT=1
PROPFILE=false
POSTFSDATA=false
LATESTARTSERVICE=true

ui_print "- FreezerX Helper v2.4.3"
ui_print "- Compatible with Magisk / KernelSU / SukiSU / ZayuKSU / APatch"
ui_print "- No system files are modified (boot service only)."

if type set_perm_recursive >/dev/null 2>&1; then
  set_perm_recursive "$MODPATH" 0 0 0755 0644
  set_perm "$MODPATH/service.sh" 0 0 0755
else
  chmod 0755 "$MODPATH" 2>/dev/null
  chmod 0644 "$MODPATH/module.prop" 2>/dev/null
  chmod 0755 "$MODPATH/service.sh" 2>/dev/null
fi
