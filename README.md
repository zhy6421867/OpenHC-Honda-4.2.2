# OpenHC-Honda-4.2.2

**本田 Android 4.2.2 车机的无线 + 有线 HiCar。** 以本田车机（Android 4.2.2 / API 17）为主要适配目标。USB 数据线走有线连接，车机热点等方式走无线连接。

[下载 v213 安装预览](https://github.com/zhy6421867/OpenHC-Honda-4.2.2/releases/tag/v213-install-preview) · [历史版本](https://github.com/zhy6421867/OpenHC-Honda-4.2.2/releases) · [兼容性记录](docs/COMPATIBILITY.md) · [反馈问题](https://github.com/zhy6421867/OpenHC-Honda-4.2.2/issues/new/choose)

v213 公开预览使用独立包名，安装后可检查启动、界面和设置。无线及有线功能都需要合法取得的 HiCar 连接身份，本次公开预览未包含连接身份，无法连接手机。十代思域实车记录见兼容性表，通话、方向盘按键和长时间无线连接仍需逐项验证。

## 构建

使用 JDK 17、Android SDK Platform 36、Build Tools 35.0.0、NDK 23.2.8568313 和本仓库的 Gradle Wrapper。在 Windows 将下面的命令替换为 gradlew.bat。

    ./gradlew :app:assembleDebug
    ./gradlew :app:testDebugUnitTest :platform:testDebugUnitTest :core:dmsdp:test :core:session:test :core:session:animalsnifferMain

要复现 Release 中的安装预览，设置 OPENHC_CIVIC_PREVIEW_KEYSTORE 指向本机现有的 Android 调试密钥库，再运行 :app:assembleRelease。预览构建要求连接身份和正式签名配置均为空。已合法取得连接身份的开发者可查看 [配置格式示例](docs/identity.example.json)，请将实际材料保存在仓库外。

## 反馈和参与

请通过 GitHub Issue 提交车机型号、Android 版本、OpenHC 版本、复现步骤和脱敏结果。v213 支持导出诊断、车机系统和 Recovery 日志。请从报告中删去序列号、网络密码及配对数据。

项目由车主发起并维护，主要适配工作借助 AI 完成。直接上游是 [LinkeZhang/OpenHC 的 Android 4.x 分支](https://github.com/LinkeZhang/OpenHC/tree/android4-support)，原始项目为 [GGBondLab/OpenHC](https://github.com/GGBondLab/OpenHC)。详见 [致谢及来源](ACKNOWLEDGEMENTS.md) 和 [第三方声明](docs/THIRD_PARTY_NOTICES.md)。

代码沿用 [GPL-3.0-only](LICENSE)。HiCar 是华为技术有限公司的商标。本项目与华为及本田无隶属关系。\r\n\r\n## 自愿赞赏

如果愿意支持项目维护，请维护者喝咖啡，可以用微信扫描下方的赞赏码，也可以访问 [CNB 维护者主页](https://cnb.cool/u/cnb.dcYMeVyugLA)。赞赏完全自愿，下载和问题反馈均免费；赞赏不代表购买软件、技术支持或车型适配服务。

<a href="docs/wechat-appreciation.png"><img src="docs/wechat-appreciation.png" alt="medicine 的微信赞赏码（点击查看原图）" width="360"></a>
