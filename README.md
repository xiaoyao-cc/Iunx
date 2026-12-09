<div align="center">

<img src="android/icon-512.png" alt="Iunx" width="128" height="128">

# Iunx

/jʌŋks/

在 Android 手机上使用电脑里的 DeepSeek Harness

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

2. 手机装上 [Iunx.apk](https://github.com/xiaoyao-cc/Iunx/releases/latest/download/Iunx.apk)，连上和电脑同一个 Wi-Fi。

3. 打开 Iunx，点右上角「添加电脑」，填电脑的 IP（比如 `192.168.1.5`），点「检测并保存」。只填 IP 就行，端口默认是 8765。

4. 点列表里那台电脑，就进到 DSH 了。电脑上的会话、工作区原样都在；顶栏左边是会话列表，右边的小房子回设备列表。

电脑 IP 固定的话，添加一次就够了，以后打开 App 点一下直接用。

## 注意

网关没有密码，同一个网络里连得到这台电脑的设备，都能直接用你的 DSH。所以**只在自己信任的网络里用**，比如家里的 Wi-Fi。公共 Wi-Fi 别开，更不要把端口暴露到公网。

如需公网使用，请自行使用内网穿透等技术实现该目的，本项目暂不提供此功能。

## License

MIT
