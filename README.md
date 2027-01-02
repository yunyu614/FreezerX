<div align="center">
  <img src="docs/banner.jpg" alt="FreezerX Banner" width="100%" style="border-radius: 18px;" />
  <br /><br />
  <h1>FreezerX</h1>
  <p><strong>静默压制后台 · 实时洞察能效</strong></p>
  <p>面向 Android 12–17 的原生 eBPF + cgroup v2 后台智冻与全链路能效分析中心</p>
  <p>
    <img src="https://img.shields.io/badge/Version-v2.4.3-007AFF?style=flat-square" alt="Version v2.4.3" />
    <img src="https://img.shields.io/badge/Android-12--17-10B981?style=flat-square&logo=android&logoColor=white" alt="Android 12-17" />
    <img src="https://img.shields.io/badge/APK-~4.5MB-F59E0B?style=flat-square" alt="APK Size" />
    <img src="https://img.shields.io/badge/Engine-Native%20eBPF-6366F1?style=flat-square" alt="Native eBPF" />
  </p>
  <p>
    <a href="https://freezerx.liancan.top/"><strong>🌐 项目官网</strong></a>
    &nbsp;&nbsp;|&nbsp;&nbsp;
    <a href="https://github.com/yunyu614/FreezerX/releases/latest"><strong>📦 GitHub 正式版下载 (v2.4.3)</strong></a>
    &nbsp;&nbsp;|&nbsp;&nbsp;
    <a href="https://wwbko.lanzn.com/im5iv4lixsza"><strong>☁️ 蓝奏云下载（提取码 eqv9）</strong></a>
    &nbsp;&nbsp;|&nbsp;&nbsp;
    <a href="https://www.coolapk.com/u/39429613"><strong>💬 酷安主页</strong></a>
  </p>
</div>

---

> [!TIP]
> **即装即用，全 Root 管理器适配**：无需 LSPosed、无需刷第三方 ReKernel 内核、无需重启；仅需 ARM64 + Linux 5.8+（GKI 推荐）及 Root 权限（Magisk / KernelSU / SukiSU / KernelSU Next / APatch 全适配）即可 1 秒激活原生 ARM64 静态 eBPF 守护进程。本仓库原生守护进程（`daemon/`）遵循 **GPL-2.0**，Android 客户端（`app/`、`common/`）为**源码可见专有许可**，详见 [LICENSE](LICENSE) 与 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

## ✨ 核心特性（v2.4.3）

- **🧊 轻量液态玻璃 UI**：基于 `Kyant0/AndroidLiquidGlass` 与 `Capsule` 打造，悬浮四底栏支持液态透镜折射、单次刻度震动、再点回顶与平板横屏适配，内置 **6 套浅/深色自适应主题壁纸**。
- **⚡ 原生 eBPF 毫秒级唤醒与守护加固**：独立 ARM64 静态 C 守护进程挂载内核 `binder_transaction` 探针，内置单实例锁、异常重启/卸载前全量自解冻、无 eBPF 时默认安全保护、`oom_adj ≥ 250` 保护及隐藏包名 Root 管理器防误冻。
- **💬 微信 / QQ 保通知与双开分身独立托管**：退后台保留 `:push` / `:MSF` 消息通道，冻结小程序与冗余子进程；双开/工作空间分身支持独立策略；四大厂商系统推送（MiPush / 欢太 MCS / vivo / 荣耀华为）默认免冻保护。
- **📊 系统权威周期 + Daemon 单源全链路能效中心**：周期亮/息屏总时长与耗电直接锚定 `system_server`（`dumpsys batterystats`）权威源，覆盖小米 / OPPO / 一加 / vivo / 三星，100% 免疫 AOD 息屏显示、杀后台与深度休眠断档；实时功耗曲线与前台应用排行由 `freezerx-daemon` 单一数据源采集并持久化锁定 µA/mA 单位，支持双电芯串联电压、Android 14+ 原生循环次数、唤醒榜溯源、7 日趋势与近 30 个历史周期明细。
- **💊 极简磨砂微胶囊（永久免费）**：通过系统前台服务持续实时同步功耗、温度与已冻数；支持高温/高耗预警变色、全屏横屏瞬时隐藏与 Android 12–17 触控穿透保护。
- **☁️ 本地免费 + Pro 云端 3 日滚动备份**：本地 JSON 导入/导出永久免费；Pro 云端备份默认关闭、需手动开启，单条上限 **128 KB**，按最近 3 个有备份日期滚动保留，卸载不自动清空，支持按日恢复及单条/一键清空。
- **🧩 内置防掉模块与前台自动更新提醒**：App 内一键自动适配刷入 KernelSU / APatch / Magisk 开机自启防掉模块（含看门狗与卸载清理）；切回前台自动检测新正式版并弹窗展示完整更新内容，关于页同步提供更新内容专栏。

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

- **永久免费**：原生 eBPF 冻结引擎、双开分身独立策略、互拉拦截/息屏低耗/ZRAM 冷页回写/高温控温、均衡/极致/消息优先三大方案、基础微胶囊悬浮窗、实时功耗图表与近 3 天历史周期、本地 JSON 导入导出、开机自启防掉模块。
- **Pro 专属**（新设备免费畅享 **7 天全功能试用**，应用内「偏好 → 激活与 Pro 授权」自助开通，硬件级一机一码刷机自动恢复，支持每 30 天自助换机解绑）：
  - 微信 / QQ 保通知专项
  - 云端一键推荐
  - 高级微调（切后台 `1~15s` / 熄屏 `0.5~10s` / 回冻 `1~15s`）
  - 低电量 / 夜间 / 移动数据自动切极致省电
  - 唤醒溯源明细、7 日趋势、完整 30 天历史周期与微胶囊进阶定制
  - 6 款液态玻璃壁纸与 Pro 云端 3 日滚动快照备份（仅正式 Pro）

---

## 🏗️ 仓库结构

- `app/` — Android Jetpack Compose 客户端（液态玻璃 UI、能效监控、权限中心、守护控制）
- `common/` — 跨模块配置模型、运行时快照与 IPC 协议
- `daemon/` — 独立 ARM64 C + eBPF 守护进程源码
- `magisk-helper/` — 内置开机自启保活与崩溃恢复/卸载清理模块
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
> FreezerX 原生守护进程与 eBPF 探针（`daemon/`）遵循 **GPL-2.0** 协议；Android 客户端应用、能效分析界面与品牌图标为作者原创专有作品（All Rights Reserved），未经书面许可禁止二次打包、绕过授权校验或商业倒卖；第三方开源库与静态链接库详见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。本软件的功耗与进程数据均在设备本地处理，**默认不向服务器发送非 Pro 用户的设备标识**，仅在用户主动激活/恢复 Pro 授权、提交订单、已激活 Pro 设备迁移硬件码或手动开启云备份时与授权服务器通信。
>
> **高权限免责提示**：Root 后台冻结属于高权限系统操作，不同品牌 ROM 与系统更新存在个体差异，请按需配置白名单与策略；继续使用即表示您已了解并自愿承担操作后果。
