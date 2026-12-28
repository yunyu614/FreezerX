<div align="center">
  <img src="docs/banner.jpg" alt="FreezerX Banner" width="100%" style="border-radius: 18px;" />
  <br /><br />
  <h1>FreezerX</h1>
  <p><strong>静默压制后台 · 实时洞察能效 · 轻量液态玻璃体验</strong></p>
  <p>面向 Android 12–17 的原生 eBPF + cgroup v2 后台智冻与全链路功耗分析中心</p>
  <p>
    <img src="https://img.shields.io/badge/Version-v2.0.0-007AFF?style=flat-square" alt="Version v2.0.0" />
    <img src="https://img.shields.io/badge/Android-12--17-10B981?style=flat-square&logo=android&logoColor=white" alt="Android 12-17" />
    <img src="https://img.shields.io/badge/APK-4.1MB-F59E0B?style=flat-square" alt="APK Size" />
    <img src="https://img.shields.io/badge/Engine-Native%20eBPF-6366F1?style=flat-square" alt="Native eBPF" />
  </p>
  <p>
    <a href="https://freezerx.liancan.top/"><strong>🌐 项目官网</strong></a>
    &nbsp;&nbsp;|&nbsp;&nbsp;
    <a href="https://freezerx.liancan.top/downloads/FreezerX-v2.0.0-release.apk"><strong>⚡ 国内直链下载 (v2.0.0)</strong></a>
    &nbsp;&nbsp;|&nbsp;&nbsp;
    <a href="https://wwbko.lanzn.com/id6T04l2u2bg"><strong>☁️ 蓝奏云下载（提取码 g2ew）</strong></a>
    &nbsp;&nbsp;|&nbsp;&nbsp;
    <a href="https://github.com/yunyu614/FreezerX/releases/latest"><strong>📦 GitHub Releases</strong></a>
    &nbsp;&nbsp;|&nbsp;&nbsp;
    <a href="https://www.coolapk.com/u/39429613"><strong>💬 酷安主页</strong></a>
  </p>
</div>

---

> [!TIP]
> **零门槛即装即用**：无需 LSPosed、无需刷第三方 ReKernel 内核、无需重启；仅需 Root 权限（Magisk / KernelSU / SukiSU / 杂鱼 KSU / KernelSU Next / APatch 全适配）即可 1 秒激活原生 eBPF 守护进程。本仓库为**源码可见专有许可（Source-Available，非开源）**，详见 [LICENSE](LICENSE)。

## ✨ 核心特性

- **🧊 轻量液态玻璃 UI（4.1 MB 极速小包）**：基于 `Kyant0/AndroidLiquidGlass` 与 `Capsule` 打造，悬浮四底栏支持按住/拖动**液态透镜水滴折射与单次刻度震动**、再点回顶与平板横屏居中适配，内置 **6 套浅/深色自适应流光壁纸**。
- **⚡ 原生 eBPF 毫秒级唤醒**：独立 ARM64 C 守护进程挂载内核 `binder_transaction` 探针，同步跨进程调用毫秒解冻，不卡死、不丢响应。
- **💬 微信 / QQ 保通知专项**：退后台保留 `:push` / `:MSF` 消息推送通道，自动冻结小程序与冗余子进程，收消息不漏且杜绝后台偷跑。
- **📊 全链路实时能效中心**：实时整机功耗、亮/息屏待机均耗与守护战报、功耗/电量/温度三线叠加图、前台应用时间轴、**按日持久化的实时唤醒榜（升级不清零）**、内存 Top 10 一键冻结/强力托管与底层电池健康度。
- **💊 极简磨砂微胶囊（永久免费）**：顶部悬浮显示实时功耗、温度与已冻应用数，支持自由调节位置、字号、透明度与显示项，默认横屏自动隐藏。
- **☁️ 本地免费 + Pro 云端 3 日滚动备份**：本地 JSON 导入/导出永久免费；Pro 云端备份单条上限 **128 KB**，按最近 3 个有备份的日期滚动保留（久未操作或卸载永不自动清空），支持每日自动云备份开关、按日恢复及单条/一键清空。
- **🧩 内置开机自启防掉模块**：无需外部找 zip，App 内一键自动适配并刷入 KernelSU / APatch / Magisk；应用内支持国内直链静默检查与一键下载更新。

---

## 🎯 一键省电方案（全部免费）

| 方案 | 切后台延迟 | 息屏加速 | 唤醒回冻 | 适用场景 |
| :--- | :---: | :---: | :---: | :--- |
| **均衡省电（默认）** | 3 秒 | 1 秒 | 3 秒 | 日常主力机，流畅与续航最平衡 |
| **极致续航** | 1.5 秒 | 0.5 秒 | 2 秒 | 追求极限待机与低温控耗 |
| **消息优先** | 8 秒 | 3 秒 | 6 秒 | 高频多任务切换、重度消息用户 |

---

## 🧩 四档应用托管策略

| 策略 | 适用范围 | 行为说明 |
| :--- | :--- | :--- |
| 🟢 **自由运行** | 代理/VPN、输入法、无障碍、闹钟 | 完全不管控，永不冻结 |
| 🔵 **智能托管** | 浏览器、地图导航、音乐、下载工具 | 退后台自动冻结，听歌/导航/下载/前台服务自动豁免 |
| 🟠 **强力省电** | 淘宝/拼多多/抖音/B站/知乎/游戏 | 退后台无视音频与常驻通知直接快速冻结 |
| 🔴 **严格隔离** | 清理工具、检测类、低频工具应用 | 彻底锁死，拦截后台自启与非同步唤醒 |

> 托管页支持右上角一键「批量设置」、全部应用按「全部 / 已冻结 / 用户 / 预装」+「策略下拉」零横滑精准筛选。

---

## 🔑 免费版与 Pro 权益说明

- **永久免费**：原生 eBPF 冻结引擎、均衡/极致/消息优先三大省电方案、应用托管与批量设置、极简磨砂微胶囊悬浮窗、实时功耗图表与唤醒榜、本地 JSON 导入导出、开机自启防掉模块。
- **Pro 专属**（新设备免费畅享 **7 天全功能试用**，应用内「偏好 → 激活与 Pro 授权」自助开通，硬件级一机一码刷机自动恢复，支持每 30 天自助换机解绑）：
  - 微信 / QQ 保通知专项
  - 高级微调（切后台 `1~15s` / 熄屏 `0.5~10s` / 回冻 `1~15s`）
  - 低电量 / 夜间自动切极致省电
  - Pro 云端 3 日滚动快照备份（仅正式 Pro）

---

## 🏗️ 仓库结构

- `app/` — Android Jetpack Compose 客户端（液态玻璃 UI、能效监控、权限中心、守护控制）
- `common/` — 跨模块配置模型、运行时快照与 IPC 协议
- `engine/` — 后台冻结状态机、豁免规则与核心单元测试
- `daemon/` — 独立 ARM64 C + eBPF 守护进程源码
- `kernel/` & `xposed/` — 内核事件桥接与可选 Hook 适配层
- `magisk-addon/` — 内置开机自启防掉模块
- `docs/` — 项目官网与自动更新清单

---

## 🙏 开源致谢

- [Kyant0/AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass) (`Apache-2.0`) — 轻量低功耗 Compose Liquid Glass 实时光学折射库
- [Kyant0/Capsule](https://github.com/Kyant0/Capsule) (`Apache-2.0`) — 苹果连续曲率超椭圆圆角
- [AndroidX Jetpack Compose & Material 3](https://developer.android.com/jetpack/compose) (`Apache-2.0`)
- [libbpf](https://github.com/libbpf/libbpf) 及 KernelSU / APatch / Magisk 开源社区

---

## 📜 版权与免责声明

> [!IMPORTANT]
> Copyright © 2026 **连灿 (yunyu614 / [liancan.top](https://liancan.top))**. All Rights Reserved.
>
> FreezerX 核心冻结引擎、能效分析模块、原生 eBPF 守护进程与品牌图标均为作者原创作品，未经书面许可禁止二次打包、绕过授权校验或商业倒卖；第三方 UI 开源库保留其各自 Apache-2.0 许可。本软件所有功耗与进程数据均在设备本地处理，绝不上传任何个人隐私。
