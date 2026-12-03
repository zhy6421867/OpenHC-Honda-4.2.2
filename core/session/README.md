# core:session —— 会话编排

用 ReceiverSession 把 nearby、auth、dmsdp、hisight 四层串成一次有线投屏连接。纯 Kotlin/JVM，不引用安卓类；
是唯一同时依赖这四层的 core 模块。交接顺序、动作与事件的完整说明见
[docs/ARCHITECTURE.md「会话编排」](../../docs/ARCHITECTURE.md#会话编排)。

| 类型 | 作用 |
|---|---|
| `ReceiverConfig` / `DisplaySettings` | 本机配置：身份资产、车机蓝牙地址与 IP、控制端口、显示能力、认证外层版本、信任库。构造时把各层配置试建一遍，参数错误提前报出 |
| `ReceiverSession` | 编排器：持有四层的会话对象，负责层间交接。不做 I/O，输入 I/O 结果、输出动作和事件 |
| `SessionLogic` | 编排器对执行器的接口（`ReceiverSession` 实现它） |
| `SessionAction` / `SessionEvent` / `EndReason` | 统一的动作（监听、连接、写、关、UDP）、事件和结束原因 |
| `SocketRunner` | 用 java.net 阻塞 I/O 执行动作的执行器，安卓和电脑通用 |

## 用法

```kotlin
val config = ReceiverConfig(identity, bluetoothAddress, localIp, controlPort, display, authEnvelopeVersion, trustStore)
val carInfo = config.carInfo()            // 经 USB 发给手机（平台层或外部脚本负责）
val session = ReceiverSession(config) { unit -> decoder.queue(unit) }   // 视频帧：同步回调，缓冲区复用
val runner = SocketRunner(session, { event -> ui.show(event) })
runner.start()                            // 先开控制监听；收到 SessionEvent.ControlListening 后再发 carInfo
// …
runner.close()                            // 本机结束：按协议收尾（TEARDOWN），由上到下关闭全部连接
```

- 时间一律是单调时钟毫秒，由执行器传入；投屏控制消息 Date 头用的墙上时间来自 `ReceiverConfig.wallClock`。
- 视频帧在协议线程上经 `AccessUnitSink` 同步交出，不另外复制；要留到回调之后用，自己 `copyBytes()`。
- 触摸、按键：在协议线程上调用 `ReceiverSession.sendInput`，例如 `runner.submit { session.sendInput(input) }`。
- 认证外层消息的 `version` 取值由调用方提供（`authEnvelopeVersion`），仓库里不写。
- 声音（实验）：`ReceiverConfig(audio = AudioSettings())` 声明扬声器（默认不声明），再把音频出口交给编排器：
  `ReceiverSession(config, videoSink, audioListener)`。状态、原始字节和音频包都在协议线程上经
  `AudioStreamListener` 同步交出；车机这边的焦点变化用 `runner.submit { session.sendAudioFocus(change) }` 告诉手机。
  见下文「声音」。
- 车机麦克风（实验）：`ReceiverConfig(mic = MicSettings())` 声明麦克风（默认不声明），麦克风的状态出口作为第四个参数：
  `ReceiverSession(config, videoSink, audioListener, micListener)`。收到 `MicEvent.Started` 就开采集，
  采到的声音在协议线程上送：`runner.submit { now -> session.sendMicAudio(chunk, 0, chunk.size, now) }`，见下文「车机麦克风」。

## 声音（实验）

手机触发音频数据会话时，dmsdp 层先回 200，再要求开端口（`DmsdpAction.OpenAudioListeners`）。编排器在车机 IP 上
开数据端口的 TCP 监听：偶数 P（20000～59998 里随机挑），开好才交回 dmsdp 发 SETUP
（`client_port=P--1`：第二个是 RTCP 口，必须写 -1，否则手机建不起发送端）；开不了（端口被占）就换一个，
8 次都不行就告诉 dmsdp 放弃这次（不发 SETUP）。手机先回 200 再连 P，这条连接是 `SessionChannel.AUDIO`，
字节原样交给 dmsdp 拆包；分流时音乐和导航两路交错在这一条连接上。

`AudioSettings` 的几项：`transport`、`codec`（默认 AAC，应用的设置默认 PCM）、`multiBus`（声明多音频总线，默认开）、
`aacPhones`（要退回 AAC 的手机编号，应用按「PCM 不出声」记下的）。`sendAudioFocus` 把车机的焦点变化写到设备控制连接
（module 4），设备会话还没加密时什么都不发。

音频的监听、连接出错或被手机关掉**只影响声音**：关掉这一条、出诊断，会话照常继续（其他资源出错仍然结束会话）。
手机拆除数据会话时 dmsdp 要求关掉音频资源；会话结束时音频的连接和监听排在投屏之后、设备会话之前关闭。

## 车机麦克风（实验）

流程还没有在真机上验证过，dmsdp 层的诊断会把手机发来的头部原样记下来，见 [core/dmsdp/README.md「麦克风」](../dmsdp/README.md#麦克风实验)。

手机要录音（打电话、语音助手）时触发麦克风数据会话：dmsdp 层回 200、发能力协商；手机发 SETUP 后 dmsdp 要求开端口，
编排器在车机 IP 上开一个 TCP 监听（端口由系统分配，`SessionChannel.MIC`），开好交回 dmsdp 回 200（带 `server_port`）。
手机连上这个端口后，`sendMicAudio` 送来的声音由 dmsdp 打包、写到这条连接上；连接还没建立时送的直接丢掉。
麦克风的监听、连接出错或被手机关掉**只影响麦克风**：关掉这一条、出诊断，会话照常继续。
手机拆除时 dmsdp 要求关掉麦克风资源；会话结束时麦克风的连接和监听排在扬声器之后、设备会话之前关闭。

## 测试

- `ReceiverSessionTest`：用假的层验证交接顺序（与参考实现一致）和各种异常、关闭路径。
- `RealLayersFlowTest`：真实的 dmsdp、hisight 层走完设备会话与投屏（手机侧数据按格式现场构造，
  投屏部分用 `session-vectors.json`，摘自 core:hisight 的合成对照向量），另测认证、nearby 的正式接线。
- `SocketRunnerTest`：执行器在本机回环上的监听、连接、收发、UDP、强制关闭和线程回收。
- `SessionOverSocketsTest`：编排器跑在真实执行器上，对端是回环上的脚本「手机」。
- `AudioSessionTest`：音频端口开好才发 SETUP、端口被占换一个、音频出错不结束会话、收尾顺序、焦点变化发给手机；
  另用真实的 dmsdp 层从触发到拆除走一遍，手机侧的加密帧和音频包在测试里现场构造。
- `MicSessionWiringTest`：真实的 dmsdp 层走麦克风：SETUP 后开监听、开好才回 200、送出的声音写到麦克风连接（JCE 解开核对）、
  麦克风出错或被关不结束会话、收尾顺序。
