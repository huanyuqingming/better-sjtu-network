<div align="center">
  <img src="assets/logo.svg" alt="better-sjtu-network logo" width="112" height="112" />
  <h1>better-sjtu-network</h1>
  <p>面向交大校园网的 <strong>Windows &amp; Android 极轻量夜间自动 DNS 切换工具</strong><br/>00:00–08:00 自动启用加密 DNS（DoH / DoT），其余时间自动无损恢复原有网络设置</p>

  <p>
    <a href="https://github.com/huanyuqingming/better-sjtu-network/actions/workflows/build-android-apk.yml"><img src="https://github.com/huanyuqingming/better-sjtu-network/actions/workflows/build-android-apk.yml/badge.svg" alt="Build & Release" /></a>
    <a href="https://github.com/huanyuqingming/better-sjtu-network/releases"><img src="https://img.shields.io/github/v/release/huanyuqingming/better-sjtu-network?include_prereleases" alt="Latest Release" /></a>
    <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-blue.svg" alt="MIT License" /></a>
    <img src="https://img.shields.io/badge/Windows-10%2F11-0078D6" alt="Windows 10/11" />
    <img src="https://img.shields.io/badge/Android-9%2B-3DDC84" alt="Android 9+" />
  </p>
</div>

---

## 背景与特性

交大校园网在 **00:00–08:00** 会对部分视频、游戏类域名实施 DNS 层面屏蔽。

本工具的设计原则是 **极简、原生、零常驻、无副作用**：

- **定时自动切换**：默认 `00:00` 开启夜间加密 DNS，`08:00` 自动恢复原有配置（时段可自定义）。
- **兼容新老宿舍网 & IPv6**：Windows 使用系统原生 **DoH**（同时覆盖 IPv4/IPv6），Android 使用系统原生 **私人 DNS（DoT）**，有效避开明文 UDP 53 丢包与 IPv6 DNS 泄漏。
- **无损快照还原**：切换前自动备份原有配置（无论是 DHCP 自动获取还是自定义静态 DNS / 私人 DNS），白天自动精确恢复并刷新缓存。
- **零后台驻留**：Windows 仅注册系统任务计划，Android 仅使用系统 `AlarmManager` 定时唤醒——**不常驻内存、不占 VPN 通道、不额外耗电**。
- **零第三方依赖**：Windows 仅原生 PowerShell 脚本；Android 仅原生系统 API，R8 压缩后 APK 体积极小。

---

## 快速下载

前往 [**Releases 页面**](https://github.com/huanyuqingming/better-sjtu-network/releases) 直接下载打包好的文件（无需配置开发环境）：

| 平台 | 下载文件 | 适用系统 |
| --- | --- | --- |
| Windows | `better-sjtu-network-windows.zip` | Windows 11（推荐，原生 DoH）/ Windows 10 |
| Android | `better-sjtu-network-android.apk` | Android 9 (API 28) 及以上 |

> 也可以在 [Actions 页面](https://github.com/huanyuqingming/better-sjtu-network/actions) 下载最新一次自动构建的 Artifacts。

---

## 一、Windows 端使用指南

源码位于 [`windows/`](windows/) 目录。

### 1. 安装与开启

1. 下载并解压 `better-sjtu-network-windows.zip` 到一个固定目录（例如 `D:\Tools\better-sjtu-network\`，**安装后请勿随意移动该目录**）。
2. 双击运行 **`管理工具.bat`**，在 UAC 弹窗中点击「是」授予管理员权限。
3. 在菜单中输入 **`2`** 回车，即可完成自动定时任务安装：
   - 每天 **`00:00`** 自动备份当前物理网卡原始 DNS，启用阿里 IPv4 + IPv6 原生 DoH 并刷新系统缓存；
   - 每天 **`08:00`** 自动恢复原有 DNS 并刷新缓存；
   - **开机 / 登录 / 休眠唤醒 / 切换 Wi-Fi 与有线网** 时自动按当前时间校准状态；
   - 如果安装时正处于 `00:00–08:00`，会**立即生效**。
4. 安装完成后按 `0` 关闭窗口即可，无需常驻运行。

### 2. 命令行用法（管理员 PowerShell）

```powershell
cd windows
.\sjtu-night-dns.ps1 -Action status       # 查看当前状态、物理网卡 DNS 与定时任务
.\sjtu-night-dns.ps1 -Action install      # 安装定时任务并立即按当前时间同步
.\sjtu-night-dns.ps1 -Action uninstall    # 恢复原有设置并彻底卸载定时任务
.\sjtu-night-dns.ps1 -Action enable       # 立即手动开启夜间模式（可加 -DryRun 预演）
.\sjtu-night-dns.ps1 -Action restore      # 立即手动恢复原有设置
.\sjtu-night-dns.ps1 -Action test         # 对比系统当前 DNS 与阿里 DoH 解析 B 站的结果
```

### 3. 自定义配置（`windows/config.json`）

```json
{
  "startTime": "00:00",
  "endTime": "08:00",
  "ipv4Dns": ["223.5.5.5", "223.6.6.6"],
  "ipv6Mode": "doh",
  "ipv6Dns": ["2400:3200::1", "2400:3200:baba::1"],
  "enableDoh": true,
  "dohTemplate": "https://dns.alidns.com/dns-query",
  "allowUdpFallback": false,
  "adapters": []
}
```

| 字段 | 说明 |
| --- | --- |
| `startTime` / `endTime` | 自动生效时段（支持跨午夜，例如 `23:30`–`08:00`）。修改后请重新执行菜单 `[2]` 更新计划任务时间 |
| `ipv4Dns` / `ipv6Dns` | 夜间使用的 DNS 服务器列表（默认阿里云公共 DNS） |
| `ipv6Mode` | `doh`（默认，IPv6 启用 DoH，兼顾 IPv6 能力与防屏蔽）/ `disable`（夜间临时禁用 IPv6 绑定，白天恢复）/ `plain`（明文 IPv6 DNS）/ `keep`（保持不变） |
| `enableDoh` / `dohTemplate` | Windows 11 原生 DoH 开关与模板地址（默认 `https://dns.alidns.com/dns-query`，也可改为腾讯 `https://doh.pub/dns-query`） |
| `allowUdpFallback` | 默认 `false`，强制加密查询以兼容新宿舍网 UDP 53 丢包 |
| `adapters` | 留空 `[]` 时自动识别已连接的真实物理网卡（自动跳过 VPN / 加速器 / 蓝牙等虚拟网卡）；也可手动指定，如 `["以太网", "WLAN"]` |

> **路由器用户提示**：通过宿舍路由器上网时，本工具在电脑上启用 DoH 依然直接有效；如果希望宿舍内所有设备统一生效，也可以同步在路由器后台修改 DNS / DoH。

---

## 二、Android 端使用指南

源码位于 [`android/`](android/) 目录。

### 1. 安装 APK

从 [Releases](https://github.com/huanyuqingming/better-sjtu-network/releases) 下载 `better-sjtu-network-android.apk` 并安装到手机。

### 2. 一次性授予系统权限（无需 Root，重启也永久有效）

Android 限制普通应用直接修改系统「私人 DNS」，需要一次性授予 `WRITE_SECURE_SETTINGS` 权限（不占 VPN 槽位）：

#### 方式 A：电脑连接数据线执行 ADB（最通用）
1. 手机开启开发者选项（设置 → 关于手机 → 连点版本号 7 次），打开 **USB 调试**：
   - **小米 / Redmi（MIUI / HyperOS）**：需同时开启 **USB 调试（安全设置）**
   - **OPPO / 一加 / realme（ColorOS）**：需同时开启 **禁止权限监控**
2. 电脑下载 Google 官方 [Platform-Tools](https://developer.android.com/tools/releases/platform-tools)（约 6 MB，解压即用）。
3. 数据线连接手机并在手机弹窗点「允许 USB 调试」，在 `platform-tools` 目录打开终端执行：
   ```bash
   adb shell pm grant edu.sjtu.nightdns android.permission.WRITE_SECURE_SETTINGS
   ```
   无报错即授权成功，之后可拔掉数据线。

#### 方式 B：免电脑（Shizuku）
使用无线调试启动 **Shizuku** 后，在支持 Shizuku 的终端（如 Termux + `rish`）中执行：
```bash
pm grant edu.sjtu.nightdns android.permission.WRITE_SECURE_SETTINGS
```

### 3. 开启自动切换

1. 打开手机上的 **SJTU 夜间 DNS**，确认顶部显示 **权限状态：已授权**。
2. Android 12+ 如出现橙色提示，点按钮允许 **「闹钟和提醒（精确闹钟）」** 权限，保证准点触发。
3. 打开 **「启用夜间自动切换」** 总开关即可（默认使用阿里 `dns.alidns.com`，界面内支持一键切换腾讯 `dot.pub` 或自定义 DoT 主机名；夜间若开启 FlClash 等 VPN 会自动恢复原有 DNS 避免冲突，关闭 VPN 后再自动切回夜间 DNS，白天与不开 VPN 时零后台进程）。
4. **系统防杀建议**：在系统 **应用信息 → 电池/省电策略** 中设为 **无限制** 并允许 **自启动**，防止夜间系统休眠拦截 `AlarmManager` 定时唤醒。

> **覆盖安装免重授权提示**：在 GitHub 仓库 Secrets 里放一个固定签名证书，以后就能直接覆盖安装免重授权（具体配置步骤见下方 FAQ 第 4 条）。

---

## 常见问题（FAQ）

<details>
<summary><strong>1. 开启夜间模式后，浏览器里之前打开的网站还是打不开？</strong></summary>

浏览器自身有独立的 DNS 缓存。请刷新页面、重启浏览器，或在 Chrome / Edge 地址栏打开 `chrome://net-internals/#dns` 点击 **Clear host cache**。
</details>

<details>
<summary><strong>2. 移动了 Windows 文件夹的位置怎么办？</strong></summary>

任务计划记录的是安装时的脚本绝对路径。移动文件夹后，双击新位置的 `管理工具.bat` 再执行一次 `[2]` 即可自动更新路径。
</details>

<details>
<summary><strong>3. 如何彻底卸载？</strong></summary>

- **Windows**：双击 `管理工具.bat` 选 `[3]`，会自动恢复原有网络配置并删除系统任务计划，之后直接删掉文件夹即可。
- **Android**：先在 App 内关闭「启用夜间自动切换」（会自动恢复原有私人 DNS），再正常卸载 App。
</details>

<details>
<summary><strong>4. 如何在 GitHub 仓库 Secrets 中配置固定签名证书，实现后续直接覆盖安装免重授权？</strong></summary>

CI 默认在未配置证书时使用每次构建临时生成的 debug 签名（便于零配置直接侧载），但不同次构建的签名不一致，更新时需先卸载再重新 ADB 授权。

在 GitHub 仓库 Secrets 里放一个固定签名证书，以后就能直接覆盖安装免重授权：

1. 本地生成一次签名证书（需 JDK 的 `keytool`）：
   ```bash
   keytool -genkeypair -v -keystore release.jks -keyalg RSA -keysize 2048 -validity 10000 -alias release
   ```
2. 将 `release.jks` 转为 Base64 字符串：
   ```powershell
   # Windows PowerShell
   [Convert]::ToBase64String([IO.File]::ReadAllBytes("release.jks")) | Set-Clipboard
   ```
   ```bash
   # Linux / macOS
   base64 -w 0 release.jks
   ```
3. 打开仓库 **Settings → Secrets and variables → Actions → New repository secret**，添加以下 4 个 Secrets：
   - `ANDROID_KEYSTORE_BASE64`：上一步生成的 Base64 字符串
   - `ANDROID_KEYSTORE_PASSWORD`：keystore 密码
   - `ANDROID_KEY_ALIAS`：alias 名称（如 `release`）
   - `ANDROID_KEY_PASSWORD`：key 密码（通常与 keystore 密码一致）

配置完成后，后续每次 GitHub Actions 构建的 APK 都会使用该固定签名证书，直接覆盖安装即可保留原有权限和设置。
</details>

---

## 本地构建与项目结构

```text
better-sjtu-network/
├── assets/logo.svg                        # 项目图标
├── windows/
│   ├── 管理工具.bat                        # 双击运行的轻量启动器（自动 UAC 提权）
│   ├── sjtu-night-dns.ps1                 # 核心 PowerShell 脚本与交互菜单
│   └── config.json                        # 时段、DNS、DoH 与 IPv6 策略配置
├── android/                               # 纯原生 Kotlin Android 工程（minSdk 28 / targetSdk 35）
└── .github/workflows/build-android-apk.yml # 自动构建 APK / Windows 压缩包与发布 Release
```

本地编译 Android Release APK（需 JDK 17 + Android SDK）：

```bash
cd android
gradle assembleRelease
```

---

## 许可

本项目仅调用 Windows / Android 操作系统官方公开的标准加密 DNS（DoH / DoT）接口，基于 [MIT License](LICENSE) 开源。
