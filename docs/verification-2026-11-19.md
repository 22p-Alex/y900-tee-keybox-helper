# 2026-11-19 安装与复检记录

## 交付版本

- 辅助模块：`teesim_keybox_helper` v1.0.2 / versionCode 3。
- 设备安装源码提交：`227cd849d3bdea4b48024a8a4fafe7a8ba84c007`。
- 设备：Lenovo Y900，序列号 HA2Q67G1，Android API 37。
- 最终核验：设备的 6 个脚本/配置文件及 classes.dex 与该提交和构建清单逐项哈希一致，source-commit.txt 对应一致。
- 原有 `teesim`、`playintegrityfix`、`zygisk_shamiko`、`zygisksu`、`zygisk_vector` 均保留，没有 disable/remove 标志；辅助模块同样启用。
- TEE PID 7349、keystore2 PID 1117 保持未重启。

## 安装后的在线复检

在 Play Integrity API Checker 中重新点击 CHECK。新结果时间戳从 `1795079234033` 更新为 `1795079401421`，晚于点击前设备时间 `1795079400` 秒，确认结果来自新请求。

北京时间 **2026-11-19 17:10:01.421** 的请求三项均通过：

- `MEETS_BASIC_INTEGRITY`
- `MEETS_DEVICE_INTEGRITY`
- `MEETS_STRONG_INTEGRITY`

这证明当前模拟层的在线检测通过。TEESimulator 的原硬件采集仍报告 `harvestFailed=true`，不能据此认定原厂 TEE 已恢复。

## 提醒与导入行为

当前 ECDSA 全链最近到期时间为北京时间 **2026-11-27 07:59:11**；默认提前 3 天，**2026-11-24 07:59:11** 起进入提醒窗口。每 6 小时检查，在窗口内每天最多提醒一次，不申请 WakeLock；深睡后会在恢复执行时检查，不保证阈值时刻准点通知。

请在平板打开 https://keybox.kowx712.cc/，完成网站验证，将新 `keybox.xml` 或 `keybox (1).xml` 等文件下载到 Download。关闭写入或移入目录的事件触发自动校验。通过完整链签名、有效期、私钥匹配、固定 Google 根和在线撤销检查，且延长有效期、剩余超过 3 天后，才会保留原 RSA 链、备份旧文件并原子替换。Google 网络不可用时保留原证书，每 6 小时重试。

现有 TEE 的 WebUI 采用原子写入导入，daemon 含有监视配置/keybox 变化的逻辑。辅助模块使用 KeyAdmin `/keybox/inspect` 核验新文件的链和叶证书序列号，并检查 `/status`；核验失败回退。该接口是文件检查接口，成功后仍建议发起新的在线 Play Integrity 请求。

系统通知测试已实际显示（shell 通知标识 `0|com.android.shell|2020|tee-keybox-helper|2000`）。通知提供网站文本地址；当前 ROM 的 shell PendingIntent 路径不支持可靠的点按打开网站。

## 验证覆盖及边界

此前 18 项生成证书的集成验证通过，覆盖链签名、过期/未生效、错私钥、撤销、根固定、XXE/UTF16 XXE、RSA 保留、备份、管理核验失败回退、中断恢复和提醒阈值。

实机以不含私钥的无效 XML 验证了 Download 文件事件触发及候选拒绝。测试文件和测试拒绝状态已清理。当前没有导入另一份有效网站证书，因此真实新证书的在线通过结果尚未实测；有效导入与回退路径由生成证书测试覆盖。当前 ECDSA/RSA 签名、私钥匹配和 Google 撤销状态已实机核验。

当前 keybox 的 SHA-256 在整个安装和复检期间保持为 `23a55651ec2ff10ac624cdd92d2a76201cf565a68814bea9182674b72e1e8eca`。证书和私钥未纳入源码仓库。

## 待机负载

安装后 5.23 秒采样，辅助模块的 busybox shell、timeout、inotifyd 三个进程均为 0 CPU ticks，合计 PSS 为 **1376 kB，约 1.34 MiB**。合计 RSS 为 7372 kB，其中共享内存会重复计数。原 TEE、keystore2 和 TEE service 均为 0 ticks，原日志进程为 2 ticks。

这是短时待机样本，不表示检查和导入时没有负载。正常检查不联网；Java 仅在周期检查或候选文件事件时短暂运行，网站下载仍由用户完成。

## 源码保存

独立 Git 仓库为 `/Users/22p/Documents/ChatGPT/Andriod-tee`，不混入 pen、color 或 archive。安装使用已提交源码和配置；本记录作为独立文档提交保存。
