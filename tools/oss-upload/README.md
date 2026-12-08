# OSS 日志授权服务

服务只签发上传授权。日志从车机直接传入 civic-openhc 在北京地域的私有 OSS 桶。

启用前，给服务提供仅允许 oss:PutObject 的 RAM/STS 权限，资源范围为 acs:oss:*:*:civic-openhc/diagnostics/*。服务从 ALIBABA_CLOUD_ACCESS_KEY_ID、ALIBABA_CLOUD_ACCESS_KEY_SECRET 和可选的 ALIBABA_CLOUD_SECURITY_TOKEN 读取当前角色凭证。使用会到期的 STS 凭证时，由部署环境负责刷新凭证和实例。

运行 python issuer.py serve --bind 0.0.0.0 --port 9000 时，将它放在 HTTPS 网关后面，开放 POST /grant。多实例部署在网关加统一限流。脚本每实例每分钟最多签 12 份授权，每份有效 5 分钟，签名限制对象路径及 5 MB 大小。在 OSS 控制台可另设 diagnostics/ 前缀的保留期。保护网关默认访问日志，避免记录请求体。

车友直接上传时，在授权服务设置 `OPENHC_UPLOAD_PUBLIC=1`，在 APK 构建环境设置 `OPENHC_OSS_GRANT_URL` 为完整的 HTTPS 授权接口地址（含 `/grant`）。车机在预览后直接申请授权。此模式的接口可签发向指定前缀写入的授权，部署时应配置网关统一限流和用量告警。

小范围测试可改用 `OPENHC_UPLOAD_CODE`（至少 16 个字符）。构建时留空 `OPENHC_OSS_GRANT_URL`，然后在车机的临时授权界面填写 HTTPS 地址和上传码。授权成功后，车机把脱敏 ZIP 直传 OSS 并显示反馈编号。

单次试传可运行 `python issuer.py put --minutes 30` 生成临时 PUT 链接，再粘贴到车机的临时授权界面。程序从环境读取凭证，也可以用不回显的交互提示输入。链接用于上传 `application/zip`，只对应一个随机对象。到期后需要重新生成。
