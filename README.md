# Iunx

名字 Iunx（读作 /jʌŋks/，首字母是大写的 i）来自希腊语，有「远程操作」的寓意。它在 Android 手机上使用电脑里的 DeepSeek Harness：电脑上跑一个反向代理网关，手机 App 里保存电脑列表，点一下就打开**原版 DSH 网页**：原会话、工作区、输入框、发图全部保留，只是多了手机样式和一个顶栏。

## 它长什么样

| 我的设备 | 新会话 |
|---|---|
| ![设备列表](docs/screenshots/list.png) | ![新会话](docs/screenshots/home.png) |

## 架构

```
手机 App ── 局域网 http://<电脑IP>:8765 ──▶ 电脑上的网关 ──▶ 本机 DSH Host
```

网关把手机的页面、静态资源、HTTP 接口和 WebSocket 原样转给本机 DSH Host，只改写 Host/Origin，并附上一个用桌面 `~/.dsh/.credentials.yaml` 签出来的浏览器会话 cookie。所以手机不需要登录链接，看到的就是电脑上那个 DSH。

## App

浅灰底色，首页是「我的设备」：电脑按在线、离线分组，每台一张带封面的卡片，底部只有一个「我的设备」。

| 界面 | 交互 |
|---|---|
| 我的设备 | 电脑分在「在线设备」「离线设备」两组里，点组名可折叠；点卡片进入它的 DSH。每次回到首页都会重新探测各台电脑的网关是否应答 |
| 封面 | 在线时是这台电脑上 DSH 当前会话的实时画面，像低帧率直播一样跟着画面变化更新，最高每秒 10 帧，角标显示「实时」；拿不到画面时显示你选的图片，否则是按电脑地址生成的一套配色。长按卡片可选或移除图片 |
| 添加电脑 | 右上角「添加电脑」，填 `ip:端口`（只填 ip 时默认 8765），可选名称，点「检测并保存」 |
| 长按菜单 | 重新检测、选择或移除封面、删除这台电脑 |
| 顶栏 | 左侧菜单打开 DSH 自己的侧栏，中间显示会话标题，右侧的小房子图标回到电脑列表 |
| 输入框 | 沿用 DSH 的草稿、模型选择、发送和停止控件；相机按钮打开系统图片选择器 |

App 原生侧只做三件事：电脑探测与保存、全屏 WebView（含系统文件选择器的 `ClipData` 解析）、`window.Iunx` 的 JS 桥（回到首页）。

## 快速开始

1. 电脑上打开 DSH，在仓库根目录启动网关（自动发现 DSH 网页端口）：

   ```powershell
   node proxy/iunx-server.mjs
   ```

   默认监听 `0.0.0.0:8765`。首次运行时 Windows 若弹出防火墙提示，允许专用网络即可；也可手动放行端口：`New-NetFirewallRule -DisplayName 'Iunx 8765' -Direction Inbound -Protocol TCP -LocalPort 8765 -Action Allow`。

2. 手机安装 [docs/Iunx.apk](docs/Iunx.apk)，和电脑连同一个 Wi-Fi，点「添加电脑」，填电脑 IP 和端口，例如 `192.168.130.135:8765`。

3. 点列表里那台电脑，进入 DSH。电脑 IP 固定的话，这个列表只用配一次。

同一网段（10.x、172.16-31.x、192.168.x）内的设备都可以直接访问网关，只在自己的可信网络使用。不想走 Wi-Fi 时也可以用 `adb reverse tcp:8765 tcp:8765`，然后在 App 里添加 `127.0.0.1:8765`。

## 自己构建

### 网关

无依赖，直接跑 `node proxy/iunx-server.mjs`，也可以双击 `scripts\start.bat`。

| 变量 | 默认 | 说明 |
|---|---|---|
| `IUNX_PORT` | 8765 | 网关端口 |
| `DSH_WEB_ORIGIN` | 自动发现 | 指定本机 DSH Web 的 HTTP 来源（如 `http://127.0.0.1:61297`） |
| `IUNX_MODE` | attach | `attach` 接管桌面 host；`spawn` 自起一个独立的 `web` 配置实例（会话与桌面互斥） |
| `IUNX_PROFILE` | web | `spawn` 模式下自起实例用的配置名 |
| `IUNX_BACKEND_PORT` | 0 | `spawn` 模式下自起实例的端口，`0` 表示随机 |
| `IUNX_CWD` | 当前目录 | `spawn` 模式下自起实例的工作目录 |
| `DSH_BIN` | 安装目录 | `spawn` 模式下 DSH 的 `bin.js` 路径 |
| `DSH_HOME` | `~/.dsh` | DSH 的数据目录，网关从其中的 `.credentials.yaml` 读取签发会话用的密钥 |
| `IUNX_PREVIEW` | 开 | 设为 `0` 关闭实时封面 |
| `IUNX_PREVIEW_DIR` | 系统临时目录 | 实时封面所用的浏览器配置目录，其下为 `iunx-preview` |
| `DSH_DESKTOP_PROFILE` | `%APPDATA%\@deepseek-ai\dsh-desktop` | 桌面 DSH 的数据目录，实时封面从这里得知它当前打开的会话 |

### 实时封面

网关在电脑上启动一个无头浏览器（Edge 或 Chrome），用桌面版布局打开 DSH 页面。手机首页可见时，网关保持着一条数据流：页面每变化一次就截一张图推给手机，最高每秒 10 帧，延迟大约零点几秒；页面静止时不截图，只每 2 秒补发一帧表示连接还在。它在独立环境里渲染，所以电脑上的 DSH 窗口最小化也照常刷新；60 秒没人观看就自动关闭。

- 画面是**桌面 DSH 当前打开的会话**。网关读取桌面 DSH 数据目录里的记录得知会话，电脑上一切换会话，封面两秒左右跟着切换。
- 预览浏览器第一次打开时会遇到 DSH 的「用户须知」。网关只对「一个复选框加一个按钮」的弹窗自动勾选并继续，其他弹窗一律不碰。
- 电脑上没有 Edge 或 Chrome、或读不到桌面 DSH 的记录时，卡片回到静态封面。
- **实测开销**（i5-14600KF、一加 Ace 6）：电脑端预览浏览器占约 350MB 内存，页面静止时用 0.09 个核，DSH 持续输出时 0.27 个核；手机端页面静止时用不到 1% 的单核，10 帧/秒时约 8%，流量约 180KB/s。

### APK

不需要 Gradle，用 SDK 自带的 `aapt2` + `d8` + `apksigner` 手工打包，输出到 `docs/Iunx.apk`：

```powershell
.\scripts\build-apk.ps1 -SdkRoot "C:\Android\Sdk"
```

前置：JDK 17+、`platforms;android-35`、任一版本的 `build-tools`（脚本自动选最新）。签名密钥默认在 `D:\ai_temp_files\android-build\app\debug.keystore`，不存在时自动生成；换密钥后手机需先卸载旧包。

## 已知限制

- **不直接调相机**：Android 14+ / ColorOS 对第三方 App 启动相机 Activity 有 `checkStartAnyActivityPermission` 校验，且 OPPO 相机不接受未授权的 `MediaStore` URI。所以只用系统照片选择器（左上角就有「拍照」入口），不申请相机权限；功能等价，多一步。
- **在线只代表网关在应答**：首页探测的是电脑上的 `/_phone/health`，所以网关开着而 DSH 没开时电脑仍算在线，点进去才会看到「等待电脑上的 DSH」。
- **实时封面只在首页可见时播放**：离开首页就停止接收画面，8 秒内收不到新画面时会退回「在线」。
- **DSH 持续输出时电脑会多花一些 CPU**：画面连续变化时，网关每秒最多截 10 张图。
- 网关签发会话依赖本机 `~/.dsh/.credentials.yaml` 中的 `client-connection/browser-session` 记录；DSH 重装或清空数据后重新启动网关即可。若某个 DSH 版本不接受签发的会话，页面会退回到粘贴登录链接的表单。

## 协议说明

本项目通过官方 Web 接口与本机 DSH 通信，不修改其代码；只在你自己的机器、自己的账号范围内使用。请勿把它暴露到公网。

## License

MIT
