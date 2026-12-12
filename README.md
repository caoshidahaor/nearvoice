# 近场对讲 · NearVoice

无路由器、无服务器、无账号的**近场语音对讲**。安卓（Rokid 眼镜 / 手机）和 iOS（iPad / iPhone）之间可以直接对讲。

- 安卓 ↔ 安卓：**Wi-Fi Direct** 直连（星形组网，组主天然做中继）
- iOS ↔ iOS：**MultipeerConnectivity** 直连（AWDL + 蓝牙，无路由器）
- 安卓 ↔ iOS：**局域网模式**（同一 Wi-Fi 下 mDNS 发现 + UDP 单播）

不需要路由器，不需要服务器，不依赖任何云服务；音频只在你自己的局域网里跑。

![眼镜](screenshots/glasses-direct.png)
![局域网连 iPad](screenshots/glasses-lan-ipad.png)

## 特性

|  |  |
|---|---|
| 三种传输 | Wi-Fi Direct / 局域网（Bonjour + UDP）/ MultipeerConnectivity |
| 音频 | 16 kHz 单声道 PCM16，20 ms 一包（640 B），无压缩、低延迟 |
| 半双工 | 自己开麦时不放音，防啸叫 |
| 在线名单 | 每 1.5 秒广播一次，能看到谁在线、谁在说话 |
| 角色切换 | 中心节点（建组、中继）/ 成员 / 局域网 |
| 界面 | 按屏幕短边比例自适应，480×380 眼镜屏到 iPad 都能用 |
| 输入 | 眼镜：单击 / 前滑 / 后滑 / 返回；手机：按钮 + 键盘 |

## 平台支持矩阵

| 组合 | Wi-Fi Direct | 局域网 | 直连（MPC） |
|---|---|---|---|
| 安卓 ↔ 安卓 | ✅ | ✅ | — |
| iOS ↔ iOS | — | ✅ | ✅ |
| 安卓 ↔ iOS | — | ✅ | — |

> iOS 没有 Wi-Fi Direct API；苹果的 P2P 方案只能连苹果设备。
> iOS 想和安卓互通，只能走「同一 Wi-Fi + UDP 单播」这一条路。

## 目录结构

```
android/           安卓工程（无 Gradle，build.ps1 直接调 aapt2/javac/d8）
  src/com/zrd/nearvoice/
    MainActivity.java   生命周期、权限、三种模式、按键
    P2pLink.java        Wi-Fi Direct 发现/连接/建组
    LanLink.java        mDNS（NsdManager）局域网发现
    VoiceEngine.java    麦克风 → UDP → 扬声器
    Presence.java       在线名单广播
    HudView.java        自适应界面
ios/               iOS 工程（SwiftUI，Xcode 项目）
  NearVoice/
    AppModel.swift      状态中枢
    LanLink.swift       Bonjour 发布/浏览
    MultipeerLink.swift MultipeerConnectivity
    AudioEngine.swift   AVAudioEngine 采集/播放
    UDPSocket.swift     裸 BSD socket
    ContentView.swift / IntroView.swift / Theme.swift / NearVoiceApp.swift
  codemagic.yaml         Codemagic 云构建
  azure-pipelines.yml    Azure Pipelines 云构建
.github/workflows/ios.yml   GitHub Actions 云构建
docs/              协议说明与移植记录
screenshots/
```

## 协议（详见 `docs/跨端协议.md`）

| 端口 | 用途 | 载荷 |
|---|---|---|
| UDP 40111 | 语音 | 裸 PCM，16 kHz / 单声道 / 16-bit / 640 字节一包 |
| UDP 40112 | 在线状态 | 文本 `NV\|名字\|0或1` |

- 发现：Bonjour 服务类型 `_nearvoice._udp`
- 局域网模式**只发单播**：iOS 收不到 UDP 广播（需要 Apple 单独授权），
  所以两端都按互相学到的 IP 点对点发

## 构建

### 安卓

依赖 Android SDK（build-tools 36.1.0、android-36.1）和 JDK 17：

```powershell
cd android
powershell -ExecutionPolicy Bypass -File .\build.ps1
# 产物：NearVoice.apk
```

`debug.keystore` 是标准的 Android 调试签名，密码 `android`，仅供本地安装使用。

### iOS

iOS 二进制只能在 macOS 上编。三种方式任选：

1. **GitHub Actions**（本仓库自带）：Fork/推到自己的仓库 → Actions → `build-ios-ipa` → Run → 下载 `NearVoice-unsigned` 产物
2. **Codemagic**（不需要 GitHub）：邮箱注册 → 连接一个免费仓库（Bitbucket/GitLab）→ 自动读 `ios/codemagic.yaml`
3. **本地 Xcode**：打开 `ios/NearVoice.xcodeproj`，签名后直接 Run

> ⚠️ runner 标签别用 `macos-13`：该镜像已于 2025-12-04 下线，任务会永远排队。
> 用 `macos-15-intel`（x86_64）或 `macos-15`（arm64，容量经常紧张）。

### 安装到 iOS 设备

产出的 `.ipa` 是**未签名**的，需要用 [iLoader](https://iloader.site/) / Sideloadly 配上自己的（免费）Apple ID 签名后安装。
免费账号 7 天过期，到期重签即可。

## 已知限制

- **iOS 与安卓只能走局域网**：需要一台设备开热点或共用路由器
- 局域网模式下多台设备互相单播，没有中心节点中继（Wi-Fi Direct 模式有）
- 半双工：说话时听不到对方（沿用防啸叫设计）
- 安卓端无 Gradle，构建脚本依赖固定的 SDK 路径，移植时需改 `build.ps1` 顶部变量
- 华为等系统对第三方开关 Wi-Fi / 后台运行限制较严

## 许可

[MIT](LICENSE)
