<div align="center">
  <img src="docs/banner.jpg" alt="FreezerX Banner" width="100%" style="border-radius: 18px;" />
  <br /><br />
  <h1>FreezerX</h1>
  <p><strong>静默压制后台 · 实时洞察能效 · 轻量液态玻璃体验</strong></p>
  <p>面向 Android 12–17 的原生 eBPF + cgroup v2 后台智冻与全链路功耗分析中心</p>
  <p>
    <img src="https://img.shields.io/badge/Version-v1.1.1-007AFF?style=flat-square" alt="Version v1.1.1" />
    <img src="https://img.shields.io/badge/Android-12--17-10B981?style=flat-square&logo=android&logoColor=white" alt="Android 12-17" />
    <img src="https://img.shields.io/badge/APK-~3.7MB-F59E0B?style=flat-square" alt="APK Size" />
    <img src="https://img.shields.io/badge/Engine-Native%20eBPF-6366F1?style=flat-square" alt="Native eBPF" />
  </p>
  <p>
    <a href="https://yunyu614.github.io/FreezerX/"><strong>🌐 官方网站</strong></a>
    &nbsp;&nbsp;|&nbsp;&nbsp;
    <a href="https://github.com/yunyu614/FreezerX/releases/latest"><strong>📦 下载 v1.1.1 正式版</strong></a>
    &nbsp;&nbsp;|&nbsp;&nbsp;
    <a href="https://afdian.com/a/liancan"><strong>⚡ 爱发电获取 Pro</strong></a>
  </p>
</div>

---

> [!TIP]
> **零门槛即装即用**：无需 LSPosed、无需刷第三方 ReKernel 内核、无需重启；仅需 Root 权限（KernelSU / APatch / Magisk）即可 1 秒激活原生 eBPF 守护进程。

## ✨ v1.1.0 核心特性

- **🧊 轻量液态玻璃 UI（~3.7 MB 极速小包）**：基于 `Kyant0/AndroidLiquidGlass` 与 `Capsule` 打造的真光学折射悬浮底栏与顶栏，内置 **6 套浅/深色自适应流光壁纸**，兼顾高级观感与 120fps 低功耗流畅度。
- **⚡ 原生 eBPF 毫秒级唤醒**：独立 ARM64 C 守护进程直接挂载内核 `binder_transaction` 探针，同步跨进程调用毫秒解冻，不卡死、不丢响应。
- **💬 微信 / QQ 保通知专项**：退后台仅放行 `:push` / `:MSF` 消息推送通道，自动冻结小程序与冗余子进程，收消息不漏且杜绝后台偷跑。
- **📊 全链路实时能效中心**：功耗 / 电量 / 温度三线叠加图、前台应用图标时间轴、真实放电耗电榜、**跨厂商实时唤醒榜**、7 日续航趋势与底层电池健康度。
- **📱 全主流厂商深度适配**：内置多系统权限与防杀引导，原生适配 **HyperOS / MIUI、ColorOS / 一加、OriginOS / vivo、HarmonyOS / 荣耀、OneUI、Pixel / AOSP**。
- **🧩 内置开机自启防掉模块**：无需外部下载 zip，App 内一键自动识别并刷入 KernelSU / APatch / Magisk。

---

## 🎯 一键省电方案

| 方案 | 切后台延迟 | 息屏加速 | 唤醒回冻 | 适用场景 |
| :--- | :---: | :---: | :---: | :--- |
| **均衡省电（推荐）** | 3 秒 | 1 秒 | 3 秒 | 日常主力机，流畅与续航最平衡 |
| **极致续航（Pro）** | 1 秒 | 1 秒 | 2 秒 | 追求极限待机与低温控耗 |
| **消息优先** | 8 秒 | 3 秒 | 6 秒 | 高频多任务切换、重度消息用户 |

---

## 🧩 四档应用托管策略

| 策略 | 适用范围 | 行为说明 |
| :--- | :--- | :--- |
| 🟢 **自由运行** | 代理/VPN、输入法、无障碍、闹钟 | 完全不管控，永不冻结 |
| 🔵 **智能托管** | 浏览器、地图导航、音乐、下载工具 | 退后台自动冻结，听歌/导航/下载/前台服务自动豁免 |
| 🟠 **强力省电** | 淘宝/拼多多/抖音/B站/知乎/游戏 | 退后台无视音频与常驻通知直接快速冻结 |
| 🔴 **严格隔离** | 清理工具、检测类、低频工具应用 | 彻底锁死，拦截后台自启与非同步唤醒 |

---

## 🏗️ 仓库结构

- `app/` — Android Jetpack Compose 客户端（液态玻璃 UI、能效监控、权限中心、守护控制）
- `common/` — 跨模块配置模型、运行时快照与 IPC 协议
- `engine/` — 后台冻结状态机、豁免规则与核心单元测试
- `daemon/` — 独立 ARM64 C + eBPF 守护进程源码
- `kernel/` & `xposed/` — 内核事件桥接与可选 Hook 适配层
- `magisk-helper/` — 内置开机自启防掉模块
- `docs/` — GitHub Pages 官网与自动更新清单

---

## 🙏 开源致谢

- [Kyant0/AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass) (`Apache-2.0`) — 轻量低功耗 Compose Liquid Glass 实时光学折射库
- [Kyant0/Capsule](https://github.com/Kyant0/Capsule) (`Apache-2.0`) — 苹果连续曲率超椭圆圆角
- [AndroidX Jetpack Compose & Material 3](https://developer.android.com/jetpack/compose) (`Apache-2.0`)
- [libbpf](https://github.com/libbpf/libbpf) 及 KernelSU / APatch / Magisk 开源社区

---

## 📜 版权与免责声明

> [!IMPORTANT]
> Copyright © 2026 **yunyu614 (liancan)**. All Rights Reserved.
>
> FreezerX 核心冻结引擎、能效分析模块、原生 eBPF 守护进程与品牌图标均为作者原创作品，未经书面许可禁止二次打包、绕过授权校验或商业倒卖；第三方 UI 开源库保留其各自 Apache-2.0 许可。本软件所有数据均在设备本地处理，绝不上传任何个人隐私。
