# OpenHC-Wired

面向 Android 4.1～4.4（API 16～19）老车机的 OpenHC 社区分支，专注 USB 有线连接。目标是兼容蓝牙权限受限、没有 Wi‑Fi 热点的车机；不维护无线投屏。

[下载与版本说明](../../releases) · [兼容性记录](docs/COMPATIBILITY.md) · [反馈问题](../../issues/new/choose) · [参与和同步上游](CONTRIBUTING.md)

**首发是源码和安装预览。预览包没有手机连接所需的身份文件，可测试安装、启动和设置界面，不能连接 HiCar。** 它采用独立包名 `org.openhc.wired.preview` 和调试签名，不作为可连接版的更新包使用。如果你只想投屏，请等待有可分发身份材料并完成实车验证的版本。

项目由车主发起并维护，本分支的代码修改与构建主要借助 AI 完成。维护者提出需求、组织实车测试并决定发布；每个版本区分电脑测试与实车结果。

## 目前验证到哪一步

维护者反馈，早期的私测 **test1** 曾在十代思域原车车机（Android 4.2.2 / API 17）首次有线连接并出画。此记录不能证明所有车型兼容。**v102 的免码回连、车机重启后恢复和长期稳定性仍待实车验证。** 安装预览只能报告能否安装和打开，请勿用它测试连手机。

本分支保留了旧 Android 的 USB 接口切换适配和车主主动导出的诊断日志，并移除了无线界面和启动入口。电脑构建检查不会替代原车 USB 控制器、投屏、音频和触控测试。车机测试请在停车时进行。

## 构建

使用 JDK 17、Android SDK Platform 36、Build Tools 35.0.0 和 NDK `23.2.8568313`；仓库的 Gradle Wrapper 使用 Gradle 8.13。在 Windows 以 `gradlew.bat` 替换下面的 `./gradlew`。

```sh
./gradlew '-Popenhc.installPreview=true' :app:assembleRelease
./gradlew :app:testDebugUnitTest :platform:testDebugUnitTest :core:auth:test :core:session:test :core:session:animalsnifferMain
```

预览构建强制忽略外部连接身份和正式签名配置。只有已经取得可用于自己构建的连接身份时，才为本地测试自行配置正式构建；仓库不提供真实身份文件、签名密钥或获取第三方凭据的说明。文件格式用 [全零示例](docs/identity.example.json) 说明。维护者不会在 Issues 收集连接身份、签名或配对材料。

## 反馈和参与

请通过 GitHub Issue 提交车机型号、安卓版本、APK 版本、复现步骤和脱敏结果。软件下载、问题反馈无需付款或加群。

直接上游是 [LinkeZhang/OpenHC 的 Android 4.x 分支](https://github.com/LinkeZhang/OpenHC/tree/android4-support)，原始项目为 [GGBondLab/OpenHC](https://github.com/GGBondLab/OpenHC)。感谢 DiPlay、237337942-netizen 和相关贡献者；详见 [致谢及来源](ACKNOWLEDGEMENTS.md)。

代码沿用 [GPL-3.0-only](LICENSE)，第三方材料的许可见 [第三方声明](docs/THIRD_PARTY_NOTICES.md)。`docs/ARCHITECTURE.md` 是上游架构说明，其中无线章节不代表本分支仍提供无线功能。HiCar 是华为技术有限公司的商标；本项目与华为及车企无隶属关系，未获其认证或背书。

## 自愿赞赏

如果愿意支持项目维护，请维护者喝咖啡，可以用微信扫描下方的赞赏码，也可以访问 [CNB 维护者主页](https://cnb.cool/u/cnb.dcYMeVyugLA)。赞赏完全自愿，下载和问题反馈均免费；赞赏不代表购买软件、技术支持或车型适配服务。

<a href="docs/wechat-appreciation.png"><img src="docs/wechat-appreciation.png" alt="medicine 的微信赞赏码（点击查看原图）" width="360"></a>
