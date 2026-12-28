# 无尽智斗 Android 局域网版

独立的 arm64 安卓 APK 集成工程。当前候选包内的游戏代码取自主仓库已提交的 `c252554`，对应游戏 `v3.4.0`。本工程不会覆盖 HBuilderX 项目，也不会更改游戏仓库中的源码或用户剧本。

## 精简内容

APK 从 DSH-Go v2.3.3 提取 Node.js、PRoot、对应系统库和 CA 证书，只保留手机启动游戏服务所需部分。DSH-Go 的 Flutter 客户端、语音和 OCR 模型、编辑工具及其余 Ubuntu 文件系统都不放进 APK。

当前候选 APK 约 32 MiB。首次启动会将压缩的 Node 运行环境展开到 App 私有目录，建议手机留出约 160 MiB 空间。APK 面向 arm64 安卓，最低 Android 8.0。

## 手机使用

两台手机连接同一个 Wi-Fi，或让玩家手机连上房主手机热点。打开 APK 后会自动准备本机游戏服务并进入新首页。房主点击“开一桌”，玩家可从首页扫码入席。首次准备环境可能要等一两分钟。APK 使用 3000 端口，若 DSH-Go 里还有旧 Node 服务在运行，先停止它再打开 APK。房主页需要 DeepSeek API Key 时，由房主在 App 内输入，Key 只保存在房主 App 的私有目录，不进入 APK。

玩家安装同一个 APK，点击“扫码加入房间”，扫描房主页的邀请二维码。安卓壳也接入了游戏的 JSON 剧本选择器，并通过系统文件选择器保存复盘文件。

## 构建与验证

本机需要 PowerShell 7、Git、Python 3.9 以上版本、Node.js 以及 HBuilderX 自带的 Java 17。还需要 Android SDK platform 和 build-tools 35，及 DSH-Go v2.3.3 官方 arm64 APK。构建脚本会校验官方压缩文件的 SHA-256 后再提取精简运行时，并测试从上一候选包升级时内置剧本是否刷新，同时保留玩家导入或修改的剧本。

在项目目录运行 `& 'D:\WujinLAN\tooling\build_apk.ps1'`。构建所用的 DSH-Go APK 保存在 `D:\Tools\WujinBuild\source\dsh-go-v2.3.3-arm64.apk`。需要指定其他官方版本时可传 `-DshApkPath '路径'`。脚本导出游戏 Git 提交快照、离线安装 npm 生产依赖、运行完整游戏测试和 HTTP/房间/二维码/WebSocket 冒烟测试，再编译并签名 APK。最后还会检查签名、16 KiB 原生库对齐、APK 文件清单和精简运行时内容。

当前候选包为 `D:\WujinLAN\dist\WujinZhidou-v1.0.0-rc5-arm64.apk`，Android versionCode 为 `104`。它和已测试候选包使用同一把本机调试签名，可覆盖安装。构建默认使用版本化文件名，并拒绝覆盖已有包。调试签名文件保存在 `D:\Tools\WujinBuild\keys`，可用于侧载测试和覆盖安装，不可用于应用商店发布。

APK 已使用用户提供的金线侦探图标。玩家行动页可以请求最多三条 AI 行动草稿，点选后由玩家自行检查和提交。服务重启时会清除中断遗留的房间和对局数据，导入剧本与 AI 配置会保留。

电脑端无法验证安卓上的 PRoot 和 Node 启动、真实扫码、手机热点互通及厂商后台策略，这几项仍需安卓手机实测。

## 第三方许可

DSH-Go v2.3.3 来源、压缩运行环境清单、Node.js 第三方许可和使用到的 PRoot、talloc、libandroid-shmem、XZ Java、ZXing 许可文本见 [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md) 及 `android-app/src/main/assets/licenses/`。发布任何修改版 APK 前需核对相关开源许可要求。DSH-Go 使用 AGPL-3.0，本工程附带了完整许可文本和上游来源链接。

## 作者

成's objection（致谢：adarksans）
