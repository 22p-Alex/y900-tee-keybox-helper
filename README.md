# Y900 TEE 证书辅助模块

模块 `teesim_keybox_helper` 提供到期提醒和下载后的自动导入。原证书由 https://keybox.kowx712.cc/ 提供；该站下载接口需要 Turnstile / reCAPTCHA，辅助模块不下载证书、不获取或规避验证令牌，也不提供 CA 续签。

当前版本 v1.1.1 增加模块 WebUI 文件选择和导入，并兼容下载提供器把 XML 判成未知 MIME 类型的情况。v1.0.2 安装后的在线复检、部署核验和负载记录见 [2026-11-19 验证记录](docs/verification-2026-11-19.md)。

## 模块页面选择文件

平板打开 **ReSukiSU → 模块 → TEE Keybox 到期提醒与自动导入**，点击卡片左下角第二个页面图标（三角运行按钮右侧）进入 WebUI。点击“选择 keybox 文件”打开系统文件选择器，选中已下载的 XML，再点击“校验并导入”。页面显示当前到期时间、提醒时间和导入结果。XML 不要求特定文件名，也不要求保存到 Download；取消选择保留当前选择，选择文件本身不修改证书。实机文件选择及结果显示见 [WebUI 验证记录](docs/webui-verification-2026-11-19.md)。

界面导入与后台自动导入共用完整校验和备份事务。文件以小块传入 root-only 临时目录，处理后删除；只允许导入该目录中生成的普通文件，拒绝任意路径和符号链接。Google 撤销检查不可用时保留当前证书，打开 FlClash 后在页面重试。页面退出后没有新的后台服务；原 6 小时提醒和 Download 自动导入继续运行。

默认提前 3 天提醒，每 6 小时检查一次。系统通知给出原网站地址，请在**平板**浏览器打开、完成网站验证，把 `keybox.xml`（或 `keybox (1).xml` 等名字）保存到 `Download`。辅助模块只处理安装之后下载的文件；文件写入完成或移入目录时触发验证，网络检查未完成时每 6 小时重试。提醒每天最多一次，不申请 WakeLock，息屏时不保证准点执行，设备唤醒或启动后继续。

候选 ECDSA 链必须完整、签名有效、时间有效、CA 与 keyCertSign 约束有效，私钥必须匹配叶证书，Google 撤销检查必须成功，根证书必须匹配配置中的 SHA-256。新证书必须延长现有有效期，且剩余超过 3 天。保留当前 RSA 链，忽略下载文件中的 RSA。校验通过后原子替换，旧文件以 root-only 权限备份；管理接口核验失败则回退。成功通知后仍建议手动运行在线 Play Integrity 测试。

健康检查不联网。常驻组件只有 shell 服务、timeout 和 busybox inotifyd；Java 仅在检查或下载事件时短暂运行。不会重启 teesim、keystore2、Google 服务或整台设备。现有 TEE 模拟层的 `harvestFailed=true` 仍表示原硬件采集没有恢复，在线三项通过不构成原厂 TEE 修复的证明。

## 位置

- 模块：`/data/adb/modules/teesim_keybox_helper`
- 配置：模块内 `config.json`，默认 3 天、21600 秒。
- 状态：`/data/adb/teesim-keybox-helper/status.json`
- 备份：`/data/adb/teesim-keybox-helper/previous-keybox.xml`（含私钥，仅 root 可读，不提交 Git）。
- 当前证书：`/data/adb/teesim/keybox.xml`。

手动检查：`su -c /data/adb/modules/teesim_keybox_helper/action.sh`。通知测试：`su -c '/data/adb/modules/teesim_keybox_helper/run.sh notify-test'`。停用或移除辅助模块后重启，停止提醒和导入；已导入的证书保留。不要删除 `teesim`、`playintegrityfix`、Zygisk/Vector 以尝试关闭本辅助功能。

## 构建、验证、安装

`sh build.sh` 使用已存在的 Android 35 jar 和 D8；可用环境变量 `TEE_TOOLCHAIN` 指定工具链目录。`python3 tests/run.py` 用临时生成的测试密钥验证签名、过期、撤销、私钥错配、根固定、RSA 保留、原子备份、激活回退与中断恢复。测试依赖固定版本 org.json 20240303，仅下载到忽略的 `build/deps`；也可通过 `TEE_JSON_JAR` 指定本地文件。

确认源码和配置已提交且工作区干净后运行 `python3 deploy.py --serial <ADB地址>`；升级已有辅助模块使用 `--upgrade`，保留原后台 watcher 及 TEE 进程。安装器仅从 Git HEAD 读取配置与脚本，检查设备序列号，核验每个文件的 SHA-256，并在安装前验证现有 ECDSA/RSA 签名和私钥匹配。构建产物、证书、备份与运行状态不进 Git。

## 2026-11-19 基线与来源

16:26:11（北京时间）新发起的 Play Integrity 请求三项通过；设备 HA2Q67G1，API 37，TEE 模拟模块 v4.0 (34-f63eaae-release)，PID 7349，5.12 秒采样 0 ticks。当前 ECDSA 最近到期是北京时间 2026-11-27 07:59:11，默认提醒阈值为 2026-11-24 07:59:11。Google 撤销列表中无当前 ECDSA 链序列号。

Gemini 在已有 `teesim/classes.dex` 中把日志过滤 `*:I` 改为 `*:S`，把一个周期等待从 2000ms 改为 30000ms；证书是网站 ECDSA 与本地 RSA 合并。新的辅助功能是独立模块，不再修改原 TEESimulator。当前无已启用的 TrickyStore；keystore2 的映射中只有 libteesim_keymint，没有 TrickyStore。`playintegrityfix` / Shamiko / Zygisk / Vector 分别承担不同职责，删除影响需独立 A/B 验证，当前不删除。

接口来源：设备 TEESimulator `webroot/js/data/keyadmin.js` 的 `/status`、`/keybox/inspect`；网站前端 `/assets/index-N09zGnhy.js` 的 Turnstile/reCAPTCHA 下载流程；[仓库集成协议](https://github.com/KOWX712/Tricky-Addon-Update-Target-List/blob/main/webui/src/keybox/repo/repo-api.md)；[Google 证书撤销状态](https://android.googleapis.com/attestation/status)。
