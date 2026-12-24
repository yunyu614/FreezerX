# FreezerX Environment Add-on

An optional, minimal Magisk / KernelSU module that goes with the FreezerX Xposed module.
The Xposed module works without it.

## What it does

| File | When it runs | Purpose |
|---|---|---|
| `customize.sh` | install | Sets permissions and prints the setup hint. Mounts nothing. |
| `post-fs-data.sh` | early boot | **Off by default.** If `/data/adb/freezerx/vendor_freezer_off` exists, switches off the device vendor's own background freezer so it does not compete with FreezerX. |
| `service.sh` | late boot | Writes `/data/adb/freezerx/environment.txt` with the kernel version, Android version, SELinux state and whether the vendor switch is on. |

No file on the system partition is replaced or overlaid.

## Enable the vendor-freezer switch

```
adb shell su -c 'mkdir -p /data/adb/freezerx && touch /data/adb/freezerx/vendor_freezer_off'
adb reboot
```

To turn it off again, delete that file and reboot. Changes made by the switch live in memory
only, so the vendor's original settings return by themselves.

## Before release

- `post-fs-data.sh` currently handles Xiaomi devices only. The property names come from public
  device knowledge and have **not** been verified on a real device. Verify them, and add blocks
  for other vendors, each guarded by a property that only that vendor sets.
- If the management app shows the kernel channel as `ERROR`, system_server was denied access to
  a netlink socket. Capture the denial with `adb shell dmesg | grep avc`, derive a rule with
  `audit2allow`, and add it as `sepolicy.rule`. Ship no rule that has not been derived from a
  real denial.

## Build the zip

Zip the contents of this directory (with `module.prop` at the top level):

```
cd magisk-addon && zip -r ../freezerx-addon.zip .
```
