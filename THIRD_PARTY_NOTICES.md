# Third-Party Open Source Notices

FreezerX uses the following open-source libraries and components. All copyrights and license terms remain with their respective authors.

## Android Client Libraries

| Component | License | Source |
|---|---|---|
| Kyant0/AndroidLiquidGlass (`backdrop`) | Apache License 2.0 | https://github.com/Kyant0/AndroidLiquidGlass |
| Kyant0/Capsule (`capsule`) | Apache License 2.0 | https://github.com/Kyant0/Capsule |
| AndroidX Jetpack Compose & Material 3 | Apache License 2.0 | https://developer.android.com/jetpack/compose |
| AndroidX Core / Activity / Lifecycle | Apache License 2.0 | https://developer.android.com/jetpack/androidx |
| Kotlin Standard Library & `kotlinx.serialization` | Apache License 2.0 | https://github.com/Kotlin/kotlinx.serialization |
| JUnit 4 (test only) | Eclipse Public License 1.0 | https://junit.org/junit4/ |

## Native Daemon (`daemon/freezerx-daemon`) & eBPF (`daemon/freezerx_binder.bpf.o`)

The native daemon and eBPF object are licensed under **GNU General Public License v2.0 (GPL-2.0)** and statically link the following libraries during CI builds on Ubuntu ARM64:

| Component | License | Notes |
|---|---|---|
| `libbpf` | LGPL-2.1 OR BSD-2-Clause | https://github.com/libbpf/libbpf |
| `libelf` (`elfutils`) | GPL-2.0+ OR LGPL-3.0+ | ELF/BTF parsing for eBPF object loading |
| `zlib` | zlib License | Compression dependency of `libelf`/`libbpf` |
| `libzstd` | BSD-3-Clause OR GPL-2.0 | Compression dependency of `libelf` |
| Linux Kernel UAPI Headers (`linux/bpf.h`, `linux/types.h`) | GPL-2.0 WITH Linux-syscall-note | Kernel eBPF ABI definitions |
