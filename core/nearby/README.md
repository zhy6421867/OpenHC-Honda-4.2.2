# core:nearby —— 发现与控制通道

手机和车机建立连接的第一层，纯协议逻辑，不碰 USB/蓝牙/网络 API（那些在 `:platform`）。

- **carInfo**：车机经 USB 控制传输发给手机的 91 字节结构（TLV 布局、设备 ID 的算法），手机据此切到 USB 网卡模式。
- **控制帧**：USB 网卡的第一条 TCP（通道 6）上的帧格式（帧头、类型、TLV、长度、校验）与载荷加解密。
- 密钥材料来自身份资产（`IdentityAssets.nearbyKeys`），代码里不写任何常量。

## 对外接口

会话入口是 NearbySession，输出动作或事件。帧、TLV 和各层消息的编解码是内部实现。

- `NearbySession.carInfo(host, bluetoothAddress, hostIp, port)`：生成 91 字节 carInfo。
  控制传输参数是 `CAR_INFO_REQUEST_TYPE`（0x40）、`CAR_INFO_REQUEST`（0x34）、`CAR_INFO_VALUE`（0）、
  `CAR_INFO_INDEX`（0xA0），长度 `CAR_INFO_LENGTH`（91）。
- `NearbySession.deviceId(host, bluetoothAddress)`：本机 deviceId（64 位大写十六进制）。认证、设备会话里的本机标识都用它。
  算法（含取不到蓝牙地址时的退化规则）在 core:common 的 `identity.DeviceId`，这里转调。
- `NearbySession(host, keys, bluetoothAddress, random)`：一条控制连接一个对象，不做 I/O。
  - `start(nowMillis)`：连接建立后立刻调用，发明文 connectId 并开始 5 秒握手计时；
  - `feed(bytes, offset, length)`：喂入读到的字节，半帧、粘包都可以；
  - `onTick(nowMillis)`：到 `nextTickAtMillis` 时调用，握手超时会返回 `HandshakeTimedOut`；
  - `acceptSocket(request, port)` / `rejectSocket(request)`：回应手机的建 socket 请求，可以晚回；
    手机可能为同一业务重复发请求，每个事件都要回，回同一个已在监听的端口。
- `carInfo`、`deviceId` 和会话构造要传同一个车机蓝牙地址，三处的 deviceId 才同源。
- 每个方法都返回 `List<NearbyAction>`，按顺序处理：`NearbyAction.Send` 是要写到控制通道上的一帧，
  `NearbyEvent` 是事件（握手完成、超时、对端蓝牙地址、建 socket 请求、自动拒绝、未处理条目以及丢弃的数据）。

## 与认证、设备会话的边界

**认证消息不在 nearby 控制通道上。** 握手完成后，手机在控制通道上发「建 socket」请求（业务号 19、标签 `hicarAuth`），
车机新开一个 TCP 监听，用 `acceptSocket`把端口回给手机；手机连上这个端口，之后的配对认证数据是这条新 TCP 上的裸字节，
直接交给 core:auth，nearby 不再经手。设备会话同理：业务号 20（标签 `DMSDP`）的请求要等认证完成后再接受，
新 TCP 上的数据交给 core:dmsdp。什么时候接受、拒绝哪些业务，由串联各层的调用方决定。

## 还不确定的地方

- carInfo 头部 9 个固定字节的含义未知，按实测固定值写。
- 车机蓝牙地址取不到时：deviceId 的哈希改用 6 个 0 字节（已知规则）；但线上的地址字段、握手里回的 deviceId 文本、
  报给手机的蓝牙地址文本填什么没有确认，目前统一按 `02:00:00:00:00:00` 和退化后的 deviceId 处理。
- 消息层其他命令、外层类型 1、手机首包里的 16 和 18 格式未知，以 `NearbyEvent.Unhandled` 原样交出
  （有线通道上的数据通道协商命令也照旧这样交出）。
