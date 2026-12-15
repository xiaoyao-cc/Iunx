<div align="center">

<img src="android/icon-512.png" alt="Iunx" width="128" height="128">

# Iunx

/jʌŋks/

在 Android 手机上使用电脑里的 DeepSeek Harness

**Iunx 1.13 已适配 DSH 最新预发布版 `0.3.0-rc.2`，并于 2026 年 12 月 15 日通过 Android 真机验证。**

</div>

| 我的设备 | 新会话 |
|---|---|
| ![设备列表](docs/screenshots/list.png) | ![新会话](docs/screenshots/home.png) |

## 怎么用

1. 电脑上先把 DeepSeek Harness 打开，然后在仓库目录里启动网关：

   ```powershell
   node proxy/iunx-server.mjs
   ```

   需要 Node 18 以上。第一次运行 Windows 会问一次防火墙，允许专用网络就行。不想敲命令，双击 `scripts\start.bat` 也一样。

2. 在手机上安装 [Iunx 1.13（APK）](https://github.com/xiaoyao-cc/Iunx/raw/c6720c55b9ecd62203b751f6dc7b1a1112ab2a95/docs/Iunx.apk)，连上和电脑同一个 Wi-Fi。

3. 打开 Iunx，点右上角「添加电脑」，填电脑的 IP（比如 `192.168.1.5`），点「检测并保存」。只填 IP 就行，端口默认是 8765。

4. 点列表里那台电脑，就进到 DSH 了。电脑上的会话、工作区原样都在；顶栏左边是会话列表，右边的小房子回设备列表。

电脑 IP 固定的话，添加一次就够了。电脑重启后，记得打开 DSH 并重新运行 `scripts\start.bat`，使用期间保持网关窗口打开。

## 电脑显示离线怎么办

手机通过 `/_phone/health` 检测 Iunx 网关。网关和 DSH 是两个独立的进程，单独打开 DSH 不会启动网关。

| 手机上的状态 | 怎么处理 |
|---|---|
| 离线设备 | 在电脑上运行 `scripts\start.bat`。如果仍然离线，核对电脑当前的局域网 IP、端口和 Wi-Fi，确认防火墙允许专用网络访问。 |
| 在线，点开提示「等待电脑上的 DSH」 | 网关已连接。打开或等待 DSH 启动完成，再点「重试」。 |

Iunx 1.13 在设备列表可见时每 5 秒重新检测，点卡片也会立即检测。旧版可以退出设备列表再回来刷新。

## DSH 0.3.0-rc.2

新版网页仍由电脑上的 DSH 提供。更新电脑端网关并重启后，旧版 App 也能使用会话面板、文件和指令菜单。1.13 另修复了部分手机收起键盘后页面高度未恢复的问题。

如果希望由 DSH 验证每台手机，可以在仓库目录里用 PowerShell 启动网关。

```powershell
$env:IUNX_AUTH = 'dsh'
node proxy/iunx-server.mjs
```

在手机上用 DSH 的登录链接，或申请配对后在已登录的 DSH 网页端「设置 → 远程连接」核对配对码并批准。此模式关闭设备列表的实时封面，避免登录前显示会话内容。关闭这个 PowerShell 窗口后，下次双击 `scripts\start.bat` 仍按默认方式启动。

## 注意

网关默认免登录，同一个网络里连得到这台电脑的设备，都能直接用你的 DSH。即使启用 DSH 登录，局域网连接仍使用明文 HTTP。请**只在自己信任的网络里用**，比如家里的 Wi-Fi。公共 Wi-Fi 别开，更不要把端口暴露到公网。

只想让一台手机连接时，可在启动网关前设置 `$env:IUNX_PHONE_IP = '192.168.1.10'`，把示例 IP 换成手机的 IPv4 地址。本机仍能访问。手机 IP 变化时要更新该值并重启网关。IP 限制不能代替身份验证。

如需公网使用，请自行使用内网穿透等技术实现该目的，本项目暂不提供此功能。

## License

MIT
