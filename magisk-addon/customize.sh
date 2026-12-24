#!/system/bin/sh
# Runs once when the add-on is installed from Magisk or KernelSU.
#
# The add-on replaces no system file, so nothing has to be copied or mounted.
# It only prepares its own settings directory.

SKIPUNZIP=0
SKIPMOUNT=1
PROPFILE=false
POSTFSDATA=false
LATESTARTSERVICE=true

ui_print "- FreezerX add-on"
ui_print "-  No system files are modified."
ui_print "-  Vendor freezer switching is OFF by default."
ui_print "-  To turn it on:  touch /data/adb/freezerx/vendor_freezer_off"
ui_print "-  (create that file, then reboot)"

set_perm_recursive "$MODPATH" 0 0 0755 0755
