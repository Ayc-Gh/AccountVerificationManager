# 账号验证管家 Android

Android **1.11.0** 支持账号分组、标签、多词搜索和组合筛选。离线解析账号、密码和 2FA，按需使用官方网页登录与账号信息刷新。[本次更新、迁移与回退](../docs/v1.11.0发布说明.md)

**Android 更换了发布证书，旧版不能直接覆盖升级。** 先在旧版导出密码加密的 `.avmx` 到应用外，重新选取文件并输入密码，确认能看到完整的记录列表后取消导入。核对无误再卸载旧版、安装 1.11.0 并导入。卸载会清除本机历史和登录，导入后需重新授权。[安装步骤与新证书指纹](../docs/v1.11.0发布说明.md#android-安装与升级)

[Android v1.11.0 APK](https://github.com/Ayc-Gh/AccountVerificationManager/releases/download/android-v1.11.0/AccountVerificationManager-android-v1.11.0.apk) · [Windows v1.11.0](https://github.com/Ayc-Gh/AccountVerificationManager/releases/download/v1.11.0/AccountVerificationManager-v1.11.0-win-portable.zip) · [统一项目接手说明](../docs/项目接手.md)

支持 Android 8.0 及以上，解析与验证码离线运行，官方网页登录按需联网。一次性自动填充需要 Android 12 及以上。Android 8 至 11 默认使用官方网页手动登录。二维码解码使用内置 ZXing，拍照文件使用 AndroidX FileProvider。界面支持系统深色模式。

## 账号分组、标签与筛选

1. 打开“账号管理”，从“管理分类”新建分组和标签。点账号卡片的“分类”可选一个分组和最多五个标签，取消会丢弃本次编辑草稿。旧账号默认在“未分组”。
2. 在搜索框输入多个词，例如 `工作 开发`。每个词都须匹配名称、账号标识、服务名、分组或标签之一。搜索不读取密码、密钥、验证码或登录令牌，退出账号管理时清空。
3. 点卡片上的标签快速筛选。在“筛选”里选择任一或全部标签，还可叠加保存期限、本机 2FA 状态和置顶条件。七天按 168 小时计算，包含边界。清除条件会保留当前分组。
4. “多选导出”只列出当前结果，默认未勾选。备份所有账号前先切到“全部”并清除条件。带分类时使用 AVMX0002，新旧版本互通时可勾选“兼容旧版”省略分类。Android 不支持 HOTP。

分组栏可以横向滑动。筛选和编辑使用受保护的底部面板，返回时先关闭键盘或面板。设备上限为八个自定义分组、二十个标签，所有分组共用十个账号名额。

## 账号信息与用量

在账号记录的管理菜单打开“账号信息与登录”。顶部显示所选账号，无需网页登录即可复制本机保存的账号、密码和验证码。点击时重新核对该记录并计算验证码，缺失字段或失效记录不会写入剪贴板。复制内容使用系统敏感标记。

打开“账号管理”，点击“添加账号”保存账号，密码可留空。需要二次验证时，在官方登录页面填写从邮箱、短信或外部身份验证器获得的验证码。手动添加的账号可加密互导。旧版兼容文件中的手动账号需要接收端至少为 1.10.3，带分类的备份需要 1.11.0 或更高版本。

在“账号信息与登录”选择“官方网页登录”，再在 OpenAI 网页选择它提供的邮箱、Google 或手机号方式。使用 Google 登录时可只填写登录邮箱。ChatGPT 账号也可只保存带国际区号的手机号，或使用该账号已绑定的邮箱记录。手机号记录只有在授权返回匹配的已验证号码时才保留会话。[两端使用说明](../README.md#账号信息与用量)

从账号记录的管理菜单打开“账号信息与登录”。完成 ChatGPT / OpenAI（Codex）授权后，可查看当前授权的工作空间、套餐、订阅与用量。点“查看成员与席位”可在应用内逐页查看有权限读取的名单，点“账单详情”查看订阅和账单信息。工作空间所有者可按官方权限查看近期发票。点击“刷新”查询最新信息，服务端确认有可用卡时可点击“使用重置卡”。再次打开同一条记录可恢复 Keystore 保护的本机登录，点击“退出登录”清除该记录的本机授权。[两端使用说明](../README.md#账号信息与用量)

## 更换 2FA

先识别或从历史恢复目标账号，点击验证码卡片右上角“更换 2FA”。可复制旧验证码，粘贴新密钥或导入二维码，预览并复制新验证码；确认服务端换绑完成后点击“保存替换”。Windows 支持上传图片，Android 支持拍照和上传。

更换保留原记录的账号、密码、名称、排序和时间。纯密钥沿用当前 TOTP 参数，URI 使用新参数且不覆盖当前账号。取消、无效输入或保存失败保留原记录；其他窗口已更新的记录会拒绝覆盖。

带自定义参数的账号记录会以末项 URI 保留参数，重新识别不会退回默认值。新版更换后的记录请继续使用 1.8.0 或后续版本。

## 二维码导入

点击“拍照识别二维码”调用系统相机，确认照片后识别；点击“上传二维码图片”从系统文件选择器选择图片。图像在本机解码，支持纯密钥与标准 TOTP URI，保留算法、位数和周期。同图多个有效二维码可选择一条。取消不会改动当前结果，失败会使旧复制按钮失效。已恢复防截图、录屏及最近任务预览保护，复制内容使用敏感标记隐藏系统预览。

两端版本统一为 1.11.0，Android `versionCode` 为 `11100`。1.9.x 的期限管理与加密备份已包含。[历史管理与加密导入导出](../docs/v1.9.0历史管理与加密导入导出.md)

## 历史命名

在历史记录右侧点击“命名 / 改名”，输入最多 40 个字符并保存。留空恢复默认显示，取消不保存；同一条记录再次识别时保留名称，名称随历史在本机加密保存。

## 功能

- **智能识别**：直接粘贴完整账号记录、纯 Base32 2FA 密钥或 `otpauth://totp/...`，自动区分类型。
- **Authenticator URI**：解析账号、发行方、密钥、算法、位数和周期；支持 SHA1/SHA256/SHA512、6/8 位、正整数秒周期。省略参数时采用 SHA1 / 6 位 / 30 秒。
- **纯密钥**：支持大小写、分组空白和标准 Base32 填充，按 SHA1 / 6 位 / 30 秒生成验证码。
- 自动识别连续 3 个及以上标点/符号，支持不同长度横线、全角符号、混合符号和 Unicode 表情；保留手动精确匹配。
- 使用第一处和最后一处分隔符；保留密码中的内部符号、大小写、首尾空格。
- 账号记录沿用 SHA1 / 6 位 / 30 秒 TOTP；URI 验证码和倒计时遵从其实际参数。
- 逐项复制与复制全部；复制时计算当前验证码，敏感剪贴板标记隐藏系统预览。
- 所有分组共用 10 条记录，重复识别保留原分类和置顶状态，存满后先确认将被替换的账号。
- Android Keystore AES-256-GCM 加密持久化、原子写入、禁用备份；损坏文件不会被解析操作覆盖。
- 输入或解析模式变更立即清除旧结果，防止复制到旧账号的验证码。
- 只展示实际存在的账号、密码和发行方；URI 可一键复制为包含全部验证码参数的规范化 URI。
- 兼容 v1.0.0 加密历史；新记录保留类型和完整 TOTP 参数，重启恢复后不丢失。

## 输入示例

下面均为公开标准测试密钥和虚构账号。

```text
demo@example.com------Demo%_Password*-----GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ
GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ
otpauth://totp/Example:alice%40example.com?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ&issuer=Example&algorithm=SHA256&digits=8&period=60
```

URI 仅在本机解析，不打开链接或访问网络。缺少 `secret`、参数重复、发行方冲突、不支持的算法/位数和无效周期均会给出明确提示。

## 构建

Windows PowerShell 7、JDK 21、Android SDK platform 37 和 build-tools 37.0.0。

```powershell
.\build.ps1 -JdkPath 'C:\path\jdk-21' -SdkPath 'C:\path\android-sdk'
# 依赖已缓存时
.\build.ps1 -Offline
```

构建正式版前，请从私有备份恢复 `android/signing/release.jks` 和 `release.properties`。正式构建会核对1.11.0 使用的新发布证书，并在导出到 `release/` 前验证 APK 签名。签名材料应单独备份，源码包排除了整个签名目录。脚本同时执行单元测试和发布版 Lint，输出文件按版本号命名，例如 `release/账号验证管家-v1.11.0.apk`。[签名证书指纹](../docs/v1.11.0发布说明.md#android-安装与升级)

仅开发或测试时，可在配置好 JDK、SDK 后从 `android/` 运行 `.\build.ps1 -Qa`，或从仓库根目录运行 `.\verify.ps1 -Platform Android -Qa`。这会执行单元测试和 QA 版 Lint，生成独立 QA 包与设备测试 APK，使用调试签名。依赖已缓存时可加 `-Offline`。

维护发布流程时可运行 `.\test-release-signing.ps1`。该检查在临时目录验证缺失、错误及匹配证书的情形，并检查正式产物的复制时机。依赖已缓存时可加 `-Offline`。

## 真实设备测试

独立 QA 包会清空自己的测试历史。只测分组功能时，安装下方的两个 QA 包，再运行 `adb shell am instrument -w -e organization true cn.local.accountmanager.qa.test/cn.local.accountmanager.AcceptanceInstrumentation`。这条路径使用虚构数据，不访问剪贴板。如需单独验证 Android Keystore、旧历史读取、分类写入和加密导入，可将 `-e organization true` 改为 `-e organizationStorage true`，无需启动界面。完整回归包含复制、文件和登录模拟，适合在隔离测试设备上运行。

```powershell
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest
adb install -r app\build\outputs\apk\debug\app-debug.apk
adb install -r app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk
adb shell am force-stop cn.local.accountmanager.qa
adb shell am instrument -w cn.local.accountmanager.qa.test/cn.local.accountmanager.AcceptanceInstrumentation
```

测试目标包为 `cn.local.accountmanager.qa`，与正式包 `cn.local.accountmanager` 的数据完全分开。上述 instrumentation 使用虚构数据，在成功后清除 QA 历史。设备验收保留应用的截图和录屏保护。`build.ps1 -DeviceTests` 会附加生成两个测试 APK，设备执行仍使用上述 adb 命令。单元测试报告在 `app/build/reports/tests/testDebugUnitTest`；功能对应关系见 [迁移分析](docs/项目理解与功能对应.md)。

文件选址和进程回收的专项回归由电脑端驱动。先启动带系统文件选择器和浏览器的 QA 模拟器，在该模拟器安装本次 debug APK，然后从 `android/` 用 PowerShell 7 运行以下两项。将参数替换为实际模拟器的序列号和 AVD 名称。若 adb 未加入 PATH，可另传 `-AdbPath`。脚本读取 `ANDROID_ADB_SERVER_PORT`，也可用 `-AdbPort` 显式指定本地 ADB 端口。

```powershell
pwsh -File ./test-json-picker.ps1 -Serial emulator-5554 -AvdName My_QA_AVD
pwsh -File ./test-json-process-recovery.ps1 -Serial emulator-5554 -AvdName My_QA_AVD
```

第一项在系统选择器等待选址时旋转，并从 Downloads 读回 CPA 和 sub2api 文件。第二项在选择器前台时终止后台 QA 进程，再从选择器返回并发起一次新的手动登录。两项均使用虚构账号和独立文件名，可以在离线模拟器上运行。

1.10.0 发布产物及验收范围见 [登录与文件生成](../docs/v1.10.0登录与文件生成.md)；[早期验证报告](docs/验证报告.md) 保留历史验收范围。[纯密钥](docs/preview-secret.png)、[Authenticator URI](docs/preview-uri.png)、[URI 识别结果](docs/preview-uri-details.png)、[三种类型历史](docs/preview-smart-history.png) 均为虚构数据的真机窗口截图。

## 结构

`core/SmartParser` 区分三种输入，`AuthenticatorUri` 解析和生成 URI，`AccountParser` 保留原账号分隔规则，`OtpParameters` 和 `Totp` 处理实际验证码参数。`HistoryCodec` 写入含分类的 v5 数据并兼容读取 v1 至 v4；加密文件封装、Keystore 别名和密钥保持兼容。`storage/` 串行异步读写，`MainActivity` 提供原生视图与生命周期处理。修改屏幕方向时仅在内存保留当前结果，进程退出后从历史手动恢复；不将凭据写入 Activity Bundle。

## 边界

Windows 的 DPAPI 历史无法直接在 Android 解密，两端可通过密码加密的 `.avmx` 文件互导支持的 TOTP 记录。支持单条 TOTP URI 及其二维码，不支持 HOTP 或 Google Authenticator 批量迁移 URI/二维码。手机需保持正确的系统时间。卸载会删除本机历史。复制内容受系统和输入法剪贴板设置影响。

实现参考：[Authenticator Key URI](https://github.com/google/google-authenticator/wiki/Key-Uri-Format)、[Android Keystore AES-GCM](https://developer.android.com/reference/android/security/keystore/KeyGenParameterSpec)、[敏感剪贴板](https://developer.android.com/develop/ui/views/touch-and-input/copy-paste)、[RFC 6238](https://www.rfc-editor.org/rfc/rfc6238)。
