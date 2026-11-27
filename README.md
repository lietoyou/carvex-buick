# carvex-buick

面向别克无线 CarPlay 车机的小米 CarWith 投屏桥接应用。它将 CarWith 的画面和音频送到车机，支持自定义投屏画布、音乐与导航卡片，以及触摸和媒体按键回传。

本项目是基于 [CarVeX](https://github.com/iamr0s/carvex-android) 的非官方分支，沿用 [GPLv3](LICENSE)。首个公开版本为小米版 `v0.9.34`（2026-11-27）。[下载 APK](../../releases/tag/v0.9.34) · [English](README.en.md)

**音频初定版：小米 v0.9.23**（versionCode `20041`，构建提交 `6eb3526`，2026-11-26）。默认使用配置：在 **CarWith** 中开启「音频融合」。音乐、导航播报和小爱回答由 CarWith 混入分类 `1`，App 不再拆分，统一以 `PCM16` 通过 CarPlay 的 `100/media` 播放。实车已听到音乐，日志记录为 `PCM16 / 48 kHz / 双声道`。这里的「所有音频」指混合播放，不包括车机麦克风回传或蜂窝电话。

**BOX OFF 小米移植版**：以 GitHub 上游 `aa7b750` 和原包 `8.1.1-carplay.C+modes3`（SHA-256
`f7a2ffed8dcfbad6125a6bae3712392a1e7f8379b638db58abecba7f2edff0a8`）为基线。编译不读取旧 APK，不使用其他本地 CarVex 分支。
小米 v0.9.28 设备页「CarPlay-蓝牙」只操作选中车机的经典蓝牙，不打开 CarWith 设置。Android 17 及以上已连接则不重复拨号，未连接则向系统请求连接该地址；请求已提交不代表已连上。首次可能需要确认该车机的系统设备关联。取消即停止；旧系统、请求不可用或系统拒绝时提示在系统蓝牙设置中手动连接。只有收到 CarWith 宿主启动请求才开始 iAP2 握手。车机接受视频 `RECORD` 后才注册投屏及 PCM 回调，把输入 Surface 交给 CarWith。无显示屏时仅接入音频，不请求投屏。App 把 CarWith 的 UI 合成到底层画布并做一次 H.264 编码；没有启动页或本地桌面回退。首帧写入不代表车机已显示。
控制服务发布完成后，已认证的当次 iAP `0x4301` 地址直接用于连接，不等未出现的 Bonjour 或邀请。已观察到的 Bonjour 记录仍参与校验；直连不可达时使用发现地址和对应端口，没有 `0x4301` 时仍需发现。蓝牙握手、配对校验和编码参数不变。
v0.9.12 修复了拒绝车机 `changeModes` 后仍发送空 `modesChanged`、引发 422 并断开的问题。只有已接受并提交的资源变更才通知车机；不改变资源仲裁策略，也不调整蓝牙探测、Wi-Fi 或控制流断开后的处理。
v0.9.13 小米版使用 modes3-B 的蓝牙建连顺序：手机先主动连接所选车机，RFCOMM 建立失败才等待该车机反连。首轮等待车机检测和 SYN；仅同步静默时关闭旧连接，同方向重开 RFCOMM，由手机发起第二轮。按原包实测路径先认证再识别；车机声明两组无线交接消息时，先发 `4300` 再发 `5702`。不发布未实现的 USB 通道，不因认证失败而换向或换轮。车机屏幕接管、借用和归还按原包的优先级及借用标识仲裁，切换屏幕不拆媒体链路。Wi-Fi、配对和 CarWith 媒体仍使用本项目实现。待实车验证。
v0.9.14 小米版优先复用已连接的车机 Wi-Fi，不重复申请加入。热点名被隐藏时，只用当次握手报告的特定链路本地 IPv6 地址确认车机是否在这个接口上，不按频段猜测。无法确认时，一次启动最多向系统申请一次精确热点名连接；支持时附上信道扫描提示，系统仍可能要求确认。取消或超时后可重新发起投屏。日志 `Wi-Fi path` 显示复用还是新申请、投屏网络是否通过外网验证，以及它是否为系统默认网络。本应用不修改手机的默认路由。
v0.9.16 小米版「设置 → 编码设置 → CarPlay 音乐渠道」提供 `100/media`（默认）、`102/media` 和 `100/compatibility`。下次连接生效。升级保留 v0.9.15 的音乐渠道，旧的手动编码和采样率不再使用。应用只在所选渠道内自动协商车机 `/info` 声明的输出格式；没有双方支持的格式时提示音乐不可用，不改道。导航和语音助手仍独立协商。
车机通过 iAP2 声明媒体按键组件时，App 按该组件的描述符解析上一首、下一首，转成 CarWith 按键 `8101`、`8102`。按住和松开不额外切歌。这条输入路径不依赖音乐音频渠道。日志 `iAP track key` 表示识别到按键，`queued=true` 只表示已进入转发队列；实车播放器切歌仍待验证。
v0.9.18 在「设备 → 编码信息」实时显示车机昼夜模式、来源、本地接收时间和本次连接的上报次数。初始 `/info.nightMode` 和随后每条有效 `setNightMode` 都记入诊断，包括重复值；未上报不默认为日间。最近 128 条车机记录独立保留，重启后仍可导出，清除日志会一并删除。CarWith 自己的主题变化不计入。
v0.9.19 在「壁纸设置 → 自动切换」新增「跟随车机昼夜（CarPlay）」。白天使用指定栏位，夜间使用另一张；本次连接尚无有效值时用手选栏位。切换不改变编辑预览或导出栏位。无论壁纸策略或开关如何，小米版都会在 CarWith 绑定后同步本次最新的有效值，随后仅在值改变时通知。未知值只记录，不改变主题；重连不沿用旧值。CarWith 4.0.21 的 `classes6.dex`（`com.xiaomi.ucar.carlife.j.r`，`+0x35b` 起）接收 `carlife_change_theme`，整数 `mode=0` 为白天、`1` 为夜间，仅在其 `day_night_mode=0` 时采用。日志 `Host vehicle theme request` 记录 Binder 调用结果，不代表画面已切换；待实车验证。
v0.9.20 只在手选 `102/media` 且实际协商为 AAC-LC 48 kHz 双声道时，将 `SETUP.audioLatencyMs` 从 100 改为同车 iPhone 实际请求的 1000 毫秒。发送节奏、其他音乐格式、导航和语音不变。`Music host PCM first nonzero block` 表示 CarWith 送来了非全零媒体数据；`Music receiver feedback` 只观察当前 102 流的回报，`advancing` 表示车机报告的采样位置前进，不等于扬声器出声。
v0.9.21 小米版移除了音乐渠道选择，升级后忽略旧选项。音频不预建：CarWith 明确上报分类 `1` 开/停才建立/拆除 `100/media`，不改试 `102/media` 或 `100/compatibility`；分类 `2` 只走 `101/default`。CarWith 自行混音、只交付分类 `1` 时，音乐、导航播报和助手回答共用这一条播放流，不在 App 里再拆分。麦克风回传不是混音播放的一部分。
v0.9.22 保持上述路由。`100/media` 使用 PCM 和已协商的 RED 时，只有在车机 Wi-Fi 链路的 MTU 内放得下才附加上一块声音；放不下时仍用同一 RED 格式发送完整的当前块。链路未报告 MTU 时按 1280 字节估算。日志增加第二个音乐包实际大小、系统提供的进程退出说明和复用 Wi-Fi 的丢失预警（如有）。尚未在实车确认音乐出声或断网原因。
v0.9.23 小米版「设置 → CarPlay 连接后保留蓝牙」默认开启，与旧版一样不主动要求断开。关闭后，下次投屏交接完成且运行期 iAP 控制已认证，才会按原包和 iPhone 日志的 `disableBluetooth` 请求车机释放本手机的蓝牙，一次且不重试。两种模式都不切换系统蓝牙或强连电话免提。`Vehicle HFP` 日志只观察所选车机的免提连接，不代表通话音频已经路由或可听。
助手播放 `3` 与宿主的车机麦克风唤醒请求共用 `100/speechRecognition`，两项均停止才拆。按键、PCM 到达或暂时静音都不改变开停状态。若同号通知交错，新的请求等旧用途停止且单流 `TEARDOWN` 获车机确认后才建立；拆流未确认，该编号在本次连接不再复用。测试音只借用正在播放的音乐通道，不代替 CarWith 开流。实车出声待验证。
诊断日志区分宿主入口绑定、视频就绪、媒体回调注册、Surface 交付和首帧写入。若只绑定了宿主、从未请求投屏，则释放绑定而不调用 `stopCast()`。
Android 11 及以上导出日志时还会列出系统保留的本应用主进程近期退出记录，请按时间与会话对照；页面重新打开本身不是崩溃证据。
「设置 → 视频尺寸」可分别填写底层画布和 CarWith 画布的宽高，以及 CarWith 左下角的位置。坐标以底层画布左下角为原点，X 向右、Y 向上，单位为像素。任意一组宽高同时留空就跟随车机 `/info`；默认两层均跟随车机，位置为 `(0,0)`。保存后下次连接生效。壁纸只在边框可见。
若窗口在本次车机上越界，或 AVC 编码器不支持自定义底层尺寸，则本次恢复 `/info` 全屏合成，不覆盖已保存的布局。升级时保留旧版已启用且明确保存的布局，将“距顶边”换算成“距底边”；未手动保存则使用自动值。
仍请求 `viewAreas`。触摸按最终布局逆向换算，边框不触发 CarWith。
小米 CarLife+ 组件 8.8.5 的宿主回调区分 `1` 媒体、`2` TTS（如导航播报）、`3` VR（语音助手播放）。桥接保留三类 PCM 和各自的启停状态；车机输出仍由 CarVex 按接收端能力协商，不保证三路同时播放。可指定手机麦克风，否则按上游能力协商。
小米 v0.9.27：「设置 → 导航卡片」默认开启，连接中可切换。车机原生卡片顶部仅用 CarWith HUD 的转向、路口距离和下一条路名；底栏仅用已授权的高德 Link 全程剩余距离和耗时，到达时刻按收到回报时的时间加剩余秒数换算，不使用路段距离或车速估算。高德数据暂缺时仍发送顶部。结束或关闭时向已订阅组件撤下卡片，再同步导航模式；不发车道信息，不改变投屏和导航播报。待实车验证。
v0.9.28 也处理已认证 Wi-Fi 运行链路的 `5200`/`5203`。订阅生效后才向对应组件发送 `5201` 路线和 `5202` 转向；退订后停止，不沿用上一次连接的订阅。
v0.9.29 将封面文件编号和已订阅的当前曲目信息放进同一条 `5001`，后续媒体项更新保留该关联。`Artwork SETUP` 记录 JPEG 短哈希，可在切歌时区分相同大小的图片；不改变音频流，未验证仪表显示。
v0.9.30 小米版修正上面的 v0.9.28 手动入口：在受支持的系统上，目标经典蓝牙已连接就启动桥接服务；新请求要等目标实际连上才启动。取消、被拒、等待超时不启动，不打开 CarWith 设置。服务仍绑定真实 CarWith、按现有顺序握手并交付媒体。
音乐卡片保留 CarWith 的歌词标题。当已观察到歌名和艺人组成的固定标识时，只换歌词行不再重置封面；识别到新曲目后，即使图片内容相同，也为它重新传输文件。`Artwork item` 和 `Artwork source` 可对照曲目序号和输入图片摘要，`Artwork SUCCESS` 不代表仪表已经绘制。音频路由不变，待实车验证。
v0.9.31：导航卡片在 HUD 更新或车机订阅时发送，不再等下一次 `/feedback`；路口距离同时更新路线和转向信息，底栏仍只用高德 Link。车载音乐 Intent 的标题用于显示（包括歌词），单独变化不当作换歌；有可读的当前曲目封面地址时优先于缓存位图。主音频在车机手中时，保留 CarWith 的有效开流请求，等车机归还后再处理；不会自动按播放、重试被拒的 SETUP 或复用未确认拆除的流。`Vehicle HFP audio` 只表示免提音频链路变化，`Media window` 是本次会话累计媒体输入和非静音块数。实车效果待验证。
小米 v0.9.26：车机在已认证的 iAP2 链路订阅封面并协商文件通道后，App 将 CarWith 当前曲目的封面送给车机原生音乐卡片，歌名和音频不等图片。支持宿主位图、受限大小的图片字节、已授权的 `content:` 地址，以及指定音乐 CDN 的 HTTPS 封面，不跟随跳转或下载其他网址。同图去重，过期的压图结果丢弃。日志 `Artwork SETUP`、`START`、`SUCCESS` 分别代表发出传输请求、车机开始取图、车机确认接收，均不等于仪表已经显示。无图时不强制清除车机缓存。尚待实车验证。

小米版「设置 → 编码设置 → 底层画布输出帧率」接受 1–240 的整数，留空为自动，下次连接生效。手填值直接决定合成时钟与 H.264 目标帧率，可以高于车机 `/info` 的 `maxFPS`；仅自动模式参考车机和手机编码器的能力。升级保留以前手选的帧率数字，但作为固定输出目标。CarWith 自己决定输入帧率，第一张画面抵达后才开始合成：例如输入 15、输出 60，每个输出时刻取最新画面，没有新画面就重用上一张，不做运动插帧。来不及渲染时跳过错过的时刻，不突发补发。
关键帧间隔、Profile（Baseline、Main、High）、Level（3.0 至 5.2 的常用档位）、码率控制模式（VBR、CBR）作用于底层画布的编码器，不被 CarWith 的编码建议覆盖。目标码率仍可自适应；仅选 Profile 或 Level 时补齐兼容搭配。手机在当前画布无法编码手选帧率或参数组合时明确报错，不静默换档。设备页分别展示输入回调、画布合成、编码输出、写入 CarPlay 的帧率以及实际 SPS；这些读数都不证明车机屏幕实际刷新率。
连接后可在「设备 → 编码信息」查看各通道实际使用的输出格式和采样率。输入与输出采样率不同时由桥接重采样；当前 PCM16 发送路径不支持 44.1 kHz。麦克风输入独立协商。
小米版「设备 → 编码信息」显示本次生效的画布尺寸与左下角坐标。累计次数与每秒速率分别在 CarWith 输入 Surface 回调、底层画布成功提交和编码器输出三个位置采样；静止画面补帧不算新的输入回调，三者都不是车机显示帧率。面板同时显示 H.264 配置与输出 SPS、三类已建立的音频输出参数，以及车机 `/info` 的显示和音频能力摘要。断开后不保留上一台车机的实时读数。
v0.9.7 起，小米版「设置 → 壁纸设置」打开独立页面。顶部固定预览和图片资料（名称、原始尺寸、格式、可取得的文件大小），下方菜单独立滚动。壁纸 1、2 均可从相册或文件管理器选图，分别保存摆放和调色。保留自由 1:1、等比铺满、变形铺满和纯色；仅纯色显示颜色设置。未选图或图片失效时显示中性底色，不使用原包壁纸。升级保留原图及摆放，不再使用旧版投屏或导出透明度。
两张壁纸可手动固定、按分钟交替或按地区/经纬度随日出日落切换，极昼极夜使用白天图；切换在当前会话生效。CarWith 全屏时看不见底图。导出的是**所选栏位**在 CarWith 窗口下方的区域，不含 CarWith UI。连接时按实际窗口裁剪；离线须手动指定两层尺寸才能导出。PNG 保存在 `Pictures/BOXOFF`，需要在 CarWith 中手动选用。本次不改变连接、音频或编码协议。
v0.9.10 的壁纸设置页将「启用壁纸」勾选框固定在左上角返回键旁、预览图上方。点方框或文字都能切换；关闭时仍显示空框，升级保留原有启用状态。预览紧接顶栏，按底层画布宽高比显示，不为超宽画布额外预留上下边距。
v0.9.11 修复预览底色越界覆盖顶栏的问题：预览只绘制在自己的矩形内，不改变顶栏位置、壁纸设置或投屏输出。
「自动切换 → 按日出日落」中，经度在左、纬度在右，均可手填。也可输入地名并搜索：优先查内置城市，其余尝试系统地点服务。唯一结果自动填入两框；多个结果点选后填入。无结果或查询失败不覆盖已有坐标。
v0.9.9 起，有效坐标下方直接显示当天预计日出、日落（24 小时制），并标注日期及手机时区。读数与壁纸切换共用计算；极昼、极夜只显示对应状态，不虚构时间。
v0.9.5 增加 BOX OFF 增强版的「四角吸附」与「图片高级参数」。自由和等比铺满模式下，所选图角与底层画布的同一角对齐；可继续按像素微调，尺寸跟随车机时仍按所选角定位。图像 1、图像 2 各有互不覆盖的底层与导出调色配置：曝光、高光、阴影、色温、伽马、亮度、对比度、饱和度、左侧边缘融合与蒙版补偿，支持原色对照、大联屏预设和复位。「保存」才应用修改；旧配置默认不调色。导出融合从裁图左侧开始，底层融合从整张画布左侧开始，不处理 CarWith 的 UI。
当前没有移植原包的辅助功能服务、ESP 外设或专用蓝牙 Hook，也未证明实车互通。
APK 仍为 `com.baidu.carlife.xiaomi`，不能与原包并装；在备用手机测试，勿直接卸载唯一可用版本。

[中文](README.md) | [English](README.en.md)

[![Android signed APK](https://github.com/lietoyou/carvex-buick/actions/workflows/android.yml/badge.svg)](https://github.com/lietoyou/carvex-buick/actions/workflows/android.yml)
[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)

> 面向多协议车机互联的 Android 实现；CarPlay 是当前首个按 iPhone 固件复现的协议。
>
> 状态：研究预览。CarPlay 路径最完整；HiCar、CarLife、ICCOA 等尚未实现。本地测试与编译不代表真实车机互通，没有证据的内容保持 `OPEN`。

小米 v0.9.32：设备页「按键/触摸」在 CarWith 投屏首帧写入后启用。触摸板映射到 CarWith 输入画布，不包含壁纸；单指点击、滑动和双指捏合按原始手势传给宿主，是否缩放取决于当前页面。主页和媒体键发给 CarWith，返回键只退出遥控器。断开投屏不会保留待发指令。

小米 v0.9.33 保留手动蓝牙入口的主动握手。车机接受视频通道后，应用在收到本次 CarWith 启动请求时交付投屏，等待超过 15 秒则提示原因。切歌时先更新文字，暂缓发送与上一首完全相同的图片，直到收到不同的图片或从新封面地址确认共用图。歌曲时长先变、随后补齐歌手时，按一次切歌处理。实车效果待验证。

## 为什么做这件事

时代仿佛越开越阔，也越收越紧。各家以协议为藩篱，以生态为绳缆，口称开放，实则圈地；用户被高高捧起，又常被用完即弃，如祭祀中的刍狗。

我们想把互通重新落回协议本身：不靠某家的配置表，不把用户拴进某个生态，而是按协议栈、协商字段和能力位，让手机与车机尽可能广泛地连接。

> “这些墙很有意思。起初你恨它，后来你习惯它；日子够久，你会发现自己离不开它。这就叫体制化。”
>
> —— 瑞德，《肖申克的救赎》

## 捐赠

如果这个项目对你有帮助，欢迎自愿捐赠以示感谢。捐赠不构成任何支持承诺。

<p align="center">
  <img src="assets/donation/alipay.jpg" width="200" alt="支付宝">
  <img src="assets/donation/wxpay.jpg" width="200" alt="微信支付">
  <img src="assets/donation/binance.jpg" width="200" alt="Binance Pay">
</p>

<p align="center">支付宝 · 微信支付 · Binance Pay</p>

## 交流群

CarVeX 开发者交流群，欢迎一起讨论协议适配、车机兼容性与实车调试。

<p align="center">
  <a href="https://qm.qq.com/cgi-bin/qm/qr?k=KyWBLDmahaZW2TKDU51x3hs-6irSn6UX&amp;jump_from=webapi&amp;authKey=qFX04xLs8pXluNhr7O18mECpkt8MP3ooZzKf81NPWjq9C4QDf42TixqzTWrEXQG1">
    <img src="https://pub.idqqimg.com/wpa/images/group.png" alt="CarVeX开发者交流群">
  </a>
</p>

## 这是什么

CarVeX 是多协议车机互联的 Android 实现，当前以 CarPlay 为主。项目目标不是只适配 CarPlay，而是在同一套会话、平台和宿主框架下接入 HiCar、CarLife、ICCOA 等协议。当前已展开的 CarPlay 链路与 docset 中记录的一致：

协议研究、连接分析和固件证据位于独立仓库：[`iamr0s/carvex-carplay-research`](https://github.com/iamr0s/carvex-carplay-research)。

```text
Bluetooth RFCOMM
  -> iAP2 link
  -> Identification / Authentication
  -> Wi-Fi handoff
  -> AirPlay control
  -> RTSP SETUP
  -> video / audio / microphone
  -> normal teardown and reconnect
```

工程分层让协议逻辑可以在纯 JVM 上测试，Android 传输能力留在平台模块中。应用同时内置
CarLife mixing 宿主适配器，使同一套会话可以从多个厂商的车机生态中启动。

Android 侧是分模组设计：`:protocol-api` 定义协议契约，`:protocol-carplay` 实现 CarPlay，
`:bridge` 只负责会话编排，`:platform-android` 提供平台能力，`:app` 负责组装和宿主注入。
新增 HiCar、CarLife、ICCOA 等协议时，新增独立 `:protocol-*` 模块并接入 `:bridge`/`:app`，
不需要改动 CarPlay 协议实现；`:protocol-carlife` 目前只是预留骨架。宿主/投屏实现也走独立
`:host-*` 模块，小米 CarWith、OPPO CAR+ 等生态通过宿主插件接入，不改动协议栈。

本仓库也可以放在更大的研究目录 `D:\carvex-research\android` 下；在这种布局中，
父目录的 `AGENT.md` 同样适用。

## 当前 CarPlay 能力

- 已配对设备列表、显式连接/断开、单设备设置与诊断。
- iAP2 链路建立、Identification 流程与控制会话路由。
- Wi-Fi handoff 与 AirPlay control / RTSP SETUP 流程。
- 视频、音频、麦克风、RTP 时序与重传相关的协议与管线模块。车载音频与麦克风传输尚未
  实现；视频、触摸与兼容性仍需实车验收。
- 小米、OPPO、vivo、三星的 CarLife mixing 宿主；荣耀仅用于打包。
- 结构化桥接日志，支持复制与导出。
- 在系统不暴露蓝牙 MAC 时，可通过 Shizuku 读取手机蓝牙 MAC，供身份握手使用。
- 非小米版保留本地投屏页（连接建立页与无宿主页）。
- 浅色/深色/跟随系统主题，以及权限引导流程。

## 连接方式与当前限制

界面列出三种连接方式，但当前活动桥接只支持一种：

| 界面方式 | 桥接状态 |
|---|---|
| `CarPlay-Bluetooth` | 已支持：`ConnectionMode.CARPLAY_BLUETOOTH` |
| `CarPlay-WIFI` | 仅在界面列出；没有独立的桥接模式 |
| `CarPlay-USB` | 仅在界面列出；没有独立的桥接模式 |

认证仍属实验阶段。界面会说明实验连接流程验证 challenge 签名、配对签名和加密数据，
但生产级证书链信任尚未建立。某一个环境连接成功只是一个数据点，不代表通用兼容性。

## 环境要求

- Android 10 及以上（`minSdk 29`）；`compileSdk` 与 `targetSdk` 为 37。
- 具备蓝牙的设备；Wi-Fi handoff 还需要 Wi-Fi 与本地网络权限。
- Android SDK platform 37 与 build-tools 36.0.0。
- JDK 17 及以上用于 Gradle。CI 使用 Temurin 17，Android Studio 自带 JBR 也可。
- 使用仓库内的 Gradle Wrapper；Kotlin 2.4.21，AGP 9.4.1。
- 签名密钥库随仓库公开。Debug 与 Release 有意共用同一把密钥。

Shizuku 是可选项，只用于在系统限制 `Settings.Secure.bluetooth_address` 时读取手机
蓝牙 MAC。

## 构建

1. 配置 SDK 路径。若缺少 `local.properties`，创建并写入：

   ```properties
   sdk.dir=C\:\\Users\\<你>\\AppData\\Local\\Android\\Sdk
   ```

2. 签名材料已随仓库提供：`.signing/keystore.properties` 与 `.signing/release.jks`。
   构建会直接使用它们；只有需要更换密钥时才复制 `.signing/keystore.properties.example`。

   `storeFile` 相对仓库根目录解析，也可以写绝对路径。属性文件、四个值或密钥库缺任何
   一项，构建都会在配置阶段直接失败。这是有意设计：静默产出未签名或 debug 签名的包，
   只会在更晚、更难定位的地方失败。

3. 编译并运行协议测试：

   ```powershell
   .\gradlew.bat :protocol-carplay:testDebugUnitTest :app:compileXiaomiDebugKotlin
   ```

4. 构建单个品牌：

   ```powershell
   .\gradlew.bat :app:assembleXiaomiDebug --no-daemon
   ```

5. 构建五个品牌并运行宿主测试：

   ```powershell
   .\gradlew.bat :host-carlife-mixing:test :app:assembleXiaomiDebug :app:assembleOppoDebug `
     :app:assembleVivoDebug :app:assembleSamsungDebug :app:assembleHonorDebug --no-daemon
   ```

APK 产物：

```text
app/build/outputs/apk/<brand>/<debug|release>/CarVex_<brand>_<buildType>_<version>.apk
```

`versionCode` 和默认 `versionName` 都是 `20000 + git 提交数`。构建小米命名版：
`.\gradlew.bat -PxiaomiVersionName=v0.9 :app:assembleXiaomiRelease`。只有小米版的展示版本名和产物名会改变，
安装升级仍按 `versionCode` 判断。请从有完整 Git 历史的签出构建分发包。Debug 与 Release 共用同一把密钥。

Release 构建开启 R8 与资源压缩。Lint 配置为 `abortOnError = true`，导致 lint 失败的
告警会直接令构建失败。

## CI 与签名

`.github/workflows/android.yml` 在推送 `main`、Pull Request 和手动触发时运行，分三部分：

- `protocol-tests`：`:protocol-carplay`、`:pcm-core`、`:host-api`、`:bridge`、
  `:host-carlife-mixing` 的纯 JVM 测试。
- `apk`：按 flavor 展开的矩阵，每个品牌一个 job 并行执行自己的单测、lint 和打包
  （`:app:test<Brand>DebugUnitTest`、`:app:lint<Brand>Release`、
  `:app:assemble<Brand>Release`）。lint 必须点名到 flavor：`:app` 有 flavor 后 AGP
  只生成 `lint<Brand>Release`，没有聚合的 `lintRelease`。`fail-fast: false`，
  一个品牌失败不会取消其它品牌。
- `publish`：收集五个 job 的 APK，打包成 `CarVex_all_flavors_release_<version>.zip`
  （版本从 APK 文件名派生，与散装包同源），生成 `SHA256SUMS` 与 `build-info.txt`，
  非 PR 运行再发预发布版本。

CI 直接使用仓库内公开的 `.signing/keystore.properties` 与 `.signing/release.jks`，
不再依赖 secrets；fork PR 也使用同一份公开签名材料。

每次非 PR 运行都会把散装 APK、`CarVex_all_flavors_release_<version>.zip` 与
`SHA256SUMS` 作为 `build-<run>` 预发布版本上传到 GitHub Releases。这些是实验构建：
车载音频与麦克风传输尚未实现，视频、触摸与兼容性仍需实车验收。

本仓库有意公开 `.signing/keystore.properties` 与 `release.jks`，用于可复现构建；
它们不是安全边界。仍不要提交 `local.properties`、设备私有日志或真实用户数据。

## 模块分层

```text
:protocol-carplay    carplay.core 原语 + Android CarPlay 会话
:pcm-core            纯 JVM PCM 转换与重采样
:platform-android    蓝牙、网络、NSD 和 Surface 适配
:protocol-api        协议契约（纯 JVM）
:protocol-carlife    CarLife 协议预留骨架
:host-api            宿主契约
:core                共享状态、事件与诊断
:bridge              会话编排；不依赖任何宿主
:host-carlife-mixing 各品牌共用的 CarLife mixing 宿主
:app                 应用、UI、Service、flavor 与宿主接线
```

依赖方向严格向下。`:bridge` 不依赖宿主模块，由 `:app` 通过 `SessionController` 注入；
`:protocol-carplay` 不得依赖 `:app`、`:bridge`，也不得依赖 Koin 或 Compose。

## 扩展新协议与宿主

新增 HiCar、CarLife、ICCOA 等协议时：

1. 新建 `:protocol-<name>` 模块，实现 `:protocol-api` 契约。
2. 平台差异放 `:platform-android` 或新增 platform 模块；宿主 Service/权限放 `:host-*`。
3. `:bridge` 只通过契约编排，`:app` 负责组装和 flavor。
4. 不改动 `:protocol-carplay` 的现有状态机。

新增小米 CarWith、OPPO CAR+ 等投屏生态时，扩展或新建 `:host-*` 适配器，不改动
`:protocol-*`。`:protocol-carlife` 目前是预留骨架，不能当作已实现的 CarLife 连接。

## 品牌 flavor

每个 flavor 改变 applicationId 并选择宿主插件。未知 flavor 会报错，不会自动回退到小米。

| Flavor | 包名 | 宿主包 | Service |
|---|---|---|---|
| `xiaomi` | `com.baidu.carlife.xiaomi` | `com.miui.carlink` | `com.xiaomi.ucar.carlife.CarlifeConnService` |
| `oppo` | `com.baidu.carlife.oppo` | `com.oplus.ocar` | `com.oplus.ocar.connect.carlife.CarlifeCastManagerService` |
| `vivo` | `com.baidu.carlife.vivo` | `com.vivo.car.networking` | `com.vivo.vivo_car_service.CarLifeMixingService` |
| `samsung` | `com.baidu.carlife.samsung` | `com.samsung.android.carlink` | `com.samsung.android.carlink.mixing.CarLifeMixingService` |
| `honor` | `com.baidu.carlife.honor` | `com.hihonor.auto` | 尚无已确认的公开 mixing endpoint |

荣耀 flavor 可以构建用于打包，但宿主插件明确返回不可用。“APK 已安装”不能证明第三方
应用可以绑定荣耀系统服务。

## 测试

```powershell
.\gradlew.bat :protocol-carplay:testDebugUnitTest
.\gradlew.bat :pcm-core:test :host-api:test :bridge:testDebugUnitTest
.\gradlew.bat :host-carlife-mixing:testDebugUnitTest
.\gradlew.bat :app:testXiaomiDebugUnitTest
```

测试只证明被检查的条件，不能替代车机抓包或实车测试。

## 状态与非目标

- 本仓库不修改车机固件，也不修改第三方接收端软件。
- 不按车型硬编码；兼容性必须依据协商字段，而不是车型名称。
- 不因一次成功就关闭连接问题。
- 状态机由协议栈框架和协商字段决定，不是按车型或配置表切换的状态机。
- 研究目录中严格区分 `CONFIRMED`、`INFERRED`、`OPEN`。本 README 只是概述，不是协议规范。
- 修改代码前先读 [`AGENT.md`](AGENT.md)，其中包含模块、证据、签名与测试规则。

## 许可

GNU General Public License v3.0，详见 [`LICENSE`](LICENSE)。

本项目与 Apple、百度及任何手机、汽车、车机厂商无隶属关系。CarPlay 是 Apple Inc. 的商标。
