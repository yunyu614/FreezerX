<div align="center">
  <img src="docs/banner.jpg" alt="FreezerX Banner" width="100%" style="border-radius: 16px;" />
  <br /><br />
  <h1>FreezerX</h1>
  <p><strong>静默压制后台 · 实时洞察能效</strong></p>
  <p>面向 Android 12–17 玩机用户的原生 C + eBPF 后台智冻与功耗分析中心</p>
  <p>
    <img src="https://img.shields.io/badge/Android-12--17-0EA5E9?style=flat-square&logo=android&logoColor=white" alt="Android 12-17" />
    <img src="https://img.shields.io/badge/Engine-Native%20eBPF-10B981?style=flat-square" alt="Native eBPF" />
    <img src="https://img.shields.io/badge/Version-v1.0.3-6366F1?style=flat-square" alt="Version" />
    <img src="https://img.shields.io/badge/Trial-7天全功能免费-F59E0B?style=flat-square" alt="7 Days Trial" />
  </p>
  <p>
    <a href="https://yunyu614.github.io/FreezerX/"><strong>🌐 官方网站</strong></a>
    &nbsp;&nbsp;|&nbsp;&nbsp;
    <a href="https://github.com/yunyu614/FreezerX/releases/latest"><strong>📦 下载最新版</strong></a>
    &nbsp;&nbsp;|&nbsp;&nbsp;
    <a href="https://afdian.com/a/liancan"><strong>⚡ 爱发电获取 Pro</strong></a>
  </p>
</div>

---

> [!TIP]
> **零门槛即装即用**：无需 LSPosed、无需刷第三方 ReKernel 内核、无需重启；仅需 Root 权限（KernelSU / APatch / Magisk）即可 1 秒激活原生 eBPF 守护进程。

## ✨ 核心亮点

- **⚡ 原生 eBPF 毫秒级唤醒**：独立 ARM64 C 守护进程直接挂载内核 `binder_transaction` 探针，同步跨进程调用毫秒解冻，不卡死、不丢响应。
- **💬 微信 / QQ 保通知专项**：前台、发图与语音通话全量放行；退后台 12 秒后仅保留 `:push` / `:MSF` 推送进程收消息，自动冻结小程序与冗余子进程。
- **📊 全链路实时能效中心**：功耗 / 电量 / 温度三线叠加图、前台应用图标时间轴、真实放电耗电榜（自动过滤充电期 0W）、eBPF 唤醒榜与电池健康度。
- **💊 镜头旁极简磨砂微胶囊**：超小半透明磨砂胶囊贴合挖孔区域，实时展示功耗、温度与已冻数量。
- **🛡️ 三重系统防黑屏护栏**：硬编码核心系统黑名单 + 持久化进程豁免 + 底层 `oom_score_adj >= 200` 红线，绝不误冻系统关键服务。
- **🧩 内置开机自启辅助模块**：无需单独下载 zip，App 内一键自动识别并刷入 KernelSU / APatch / Magisk。

---

## 🎯 一键省电方案

| 方案 | 切后台延迟 | 息屏加速 | 唤醒回冻 | 适用场景 |
| :--- | :---: | :---: | :---: | :--- |
| **均衡省电（推荐）** | 3 秒 | 1 秒 | 3 秒 | 日常主力机，流畅与续航平衡 |
| **极致续航（Pro）** | 1 秒 | 1 秒 | 2 秒 | 追求极限待机与低温表现 |
| **消息优先** | 8 秒 | 3 秒 | 6 秒 | 高频多任务切换、重度消息用户 |

---

## 🧩 四个应用托管策略

| 策略 | 适用范围 | 行为说明 |
| :--- | :--- | :--- |
| 🟢 **自由运行** | 代理/VPN、输入法、无障碍、闹钟 | 完全不管控，永不冻结 |
| 🔵 **智能托管** | 浏览器、地图导航、音乐、下载工具 | 退后台自动冻结，听歌/导航/下载/前台服务自动豁免 |
| 🟠 **强力省电** | 淘宝/拼多多/抖音/B站/知乎/游戏 | 退后台无视音频与常驻通知直接快速冻结 |
| 🔴 **严格隔离** | 清理工具、检测类、极少使用的工具 | 彻底锁死，拦截后台自启与非同步唤醒 |

---

## 🔑 试用与 Pro 授权

- **免费体验**：新设备自动享有 **7 天全功能免费试用**。
- **7 天后**：免费版继续保留基础后台冻结、智能托管与均衡方案；**微信/QQ 专项、微胶囊悬浮窗、极致续航、配置导入导出** 可通过一机一码永久激活码解锁。
- **官方支持渠道**：[https://afdian.com/a/liancan](https://afdian.com/a/liancan)

---

## 📜 版权与免责声明

> [!IMPORTANT]
> Copyright © 2026 **yunyu614 (liancan)**. All Rights Reserved.
>
> FreezerX 全部源代码、界面设计、图标资源与内置 eBPF 守护进程均为作者原创作品。未经作者书面授权，禁止反编译、二次打包、绕过授权校验或用于商业倒卖。本软件仅在本地采集功耗与进程状态，不上传任何个人隐私数据。

## 📄 授权

本项目为专有软件，保留所有权利，仅供个人使用；免费/Pro 边界见上文「试用与 Pro 授权」，完整条款见 [LICENSE](LICENSE)。反馈渠道：[GitHub Issues](https://github.com/yunyu614/FreezerX/issues)。
