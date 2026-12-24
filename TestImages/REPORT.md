# QcoreScanKit 测试图片与能力验证报告

测试集：`TestImages/`，共 **52** 张图片、12 个类别；验证汇总：**259/259 项必过检查全部通过**。

## 结论摘要

- 文件 API、内存数据 API、CGImage API 在清单标注的推荐档位下全部按预期解码或拒绝。
- 本轮新增 12 张真实场景与反色组合图（41–52），全部必过项通过；其中混合极性多码 `50_mixed_polarity_multi_2codes.png` 暴露出多码模式提前结束导致漏检第二张反色码的问题，已修复并新增回归单测 `testDetectAndDecodeMultiMixedPolarity`。
- `QCDetectorTests` 11 项单元测试全部通过；全量 `QCoreTests` 63 项中 62 项通过，仅 `QCQRTests testIssue1` 因历史夹具 `/Users/mars/Desktop/CarolApp/qcore-main/testdata/issue1.png` 缺失失败（与本次改动无关）。
- `QCoreKit` 与 `QCoreScanner` 全新 `xcodebuild analyze` 成功且无分析告警（顺带修复 CLAHE 输出缓冲失败分支的辅助表内存泄漏）。
- 负样本（空白、噪声、一维条码、超纠错破坏码）无任何误识别。
- 本轮针对用户反馈的两个场景完成修复：`25_glare_color_channel_deep.png` 的默认/Balanced/Deep 静态图片入口与实时扫描 Deep 帧均支持 R/G/B 彩色通道兜底；`20_lowcontrast_noise_speckle.png` 通过按冗余度分档限制 RS 软置信擦除（EC≥12 上限 3/4，小冗余块回退 1/2），消除噪声块被误纠成另一合法码字导致的乱码；3600 轮噪声+模糊扰动 fuzz 结果为 `wrong=0`。

## 本轮新增场景与修复（41–52）

- 反色组合：1080p 白底相机取景单码、23° 旋转、中等透视、低对比度 + 噪声、阴影梯度、白/黑中心遮挡、失焦模糊、JPEG Q60、远距离 1080p 小码。
- 混合极性多码：同一画幅左侧正向码 + 右侧暗底亮码，多码模式需同时输出两张码文本。
- 真实暗场：1080p 暗背景（灰度 30）中放置正常亮底二维码卡片。
- 检测器修复：`QCDetector.m` 多码无上限模式在正向码已解码且剩余定位图案不足时不再直接返回；先快速检查反色图中是否存在未归属定位图案候选，有则继续 Pass 2 反色/恢复任务。单正常码多码场景（如 52 号图）耗时仍保持约 28ms，未引入全量恢复任务开销。
- 低风险修复：`QCFilters.m` `QCCLAHE` 输出缓冲分配失败分支补齐辅助表释放，消除静态分析报告的内存泄漏。

## 复现方式

```bash
cd /Users/mars/Desktop/CarolApp/General-Library/QcoreScanKit
# 1. 构建 QCoreKit framework（脚本链接使用）
xcodebuild -project QcoreScanKit.xcodeproj -scheme QCoreKit -configuration Debug \
  -destination 'platform=macOS' -derivedDataPath /tmp/qcore-robust-tests build
# 2. 运行单元测试
xcodebuild -project QcoreScanKit.xcodeproj -scheme QCoreTests -configuration Debug \
  -destination 'platform=macOS' -derivedDataPath /tmp/qcore-robust-tests test
# 3. 编译并运行生成器 / 验证器（命令参数见脚本头部注释）
clang ... -o /tmp/generate_test_images Scripts/generate_test_images.m
DYLD_FRAMEWORK_PATH=/tmp/qcore-robust-tests/Build/Products/Debug \
  /tmp/generate_test_images TestImages
DYLD_FRAMEWORK_PATH=/tmp/qcore-robust-tests/Build/Products/Debug \
  /tmp/run_test_images TestImages > TestImages/test-results.json
```

## 逐图能力矩阵

图例：✓ 表示解码结果符合预期（或负样本无误识别）；— 表示该档位不是该图的推荐档位且未解码，不计为失败。`单码` 指文件 API + `multi=NO`；`数据API` 为 Balanced 档 `QCQRDecodeAllData`；`CGImage` 为 Deep 档 `QCQRDecode(CGImageRef)` 彩色单通道兜底验证。

| 文件 | 类别 | 场景说明 | 预期 | 推荐档位 | Fast | Balanced | Deep | 单码 | 数据API | CGImage |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| `01_clean_v1_numeric.png` | 基础编解码 | Version 1 / EC M / Numeric 模式，10px 模块，4 模块静区。 | 0123456789012345 | Fast,Balanced,Deep | ✓ | ✓ | ✓ | F:✓,B:✓,D:✓ | ✓ | — |
| `02_clean_v2_alnum.png` | 基础编解码 | Version 2 / EC M / Alphanumeric 模式。 | HELLO-QR-2026 | Fast,Balanced,Deep | ✓ | ✓ | ✓ | F:✓,B:✓,D:✓ | ✓ | — |
| `03_clean_v4_byte_url.png` | 基础编解码 | Version 4 / EC M / Byte 模式 URL。 | https://example.com/qcore/scan?id=2026 | Fast,Balanced,Deep | ✓ | ✓ | ✓ | F:✓,B:✓,D:✓ | ✓ | — |
| `04_clean_v5_utf8_cn.png` | 基础编解码 | Version 5 / EC M / UTF-8 Byte 段 + ECI 26 中文文本。 | 扫码识别测试-豆包办公-2026 | Fast,Balanced,Deep | ✓ | ✓ | ✓ | F:✓,B:✓,D:✓ | ✓ | — |
| `05_ecl_L_v3.png` | 基础编解码 | Version 3 / EC L，验证低纠错等级格式信息解析。 | EC-LEVEL-L-2026 | Fast,Balanced,Deep | ✓ | ✓ | ✓ | F:✓,B:✓,D:✓ | ✓ | — |
| `06_ecl_Q_v6.png` | 基础编解码 | Version 6 / EC Q，验证 Q 等级与版本 6 布局。 | EC-LEVEL-Q-2026 | Fast,Balanced,Deep | ✓ | ✓ | ✓ | F:✓,B:✓,D:✓ | ✓ | — |
| `07_ecl_H_v6.png` | 基础编解码 | Version 6 / EC H，验证 H 等级与版本 6 布局。 | EC-LEVEL-H-2026 | Fast,Balanced,Deep | ✓ | ✓ | ✓ | F:✓,B:✓,D:✓ | ✓ | — |
| `08_clean_v40_dense.png` | 基础编解码 | Version 40（177x177）/ EC M / 高密度 Byte 内容，覆盖最高版本、版本信息区与多块交织。 | https://example.com/v40-dense/seg00-abcdefghijklmnopqrstuvwxyz0123456789/seg01-abcdefghijklmnopqrstuvwxyz0123456789/seg02-abcdefghijklmnopqrstuvwxyz0123456789/seg03-abcdefghijklmnopqrstuvwxyz0123456789/seg04-abcdefghijklmnopqrstuvwxyz0123456789/seg05-abcdefghijklmnopqrstuvwxyz0123456789/seg06-abcdefghijklmnopqrstuvwxyz0123456789/seg07-abcdefghijklmnopqrstuvwxyz0123456789/seg08-abcdefghijklmnopqrstuvwxyz0123456789/seg09-abcdefghijklmnopqrstuvwxyz0123456789/seg10-abcdefghijklmnopqrstuvwxyz0123456789/seg11-abcdefghijklmnopqrstuvwxyz0123456789/seg12-abcdefghijklmnopqrstuvwxyz0123456789/seg13-abcdefghijklmnopqrstuvwxyz0123456789/seg14-abcdefghijklmnopqrstuvwxyz0123456789/seg15-abcdefghijklmnopqrstuvwxyz0123456789/seg16-abcdefghijklmnopqrstuvwxyz0123456789/seg17-abcdefghijklmnopqrstuvwxyz0123456789/seg18-abcdefghijklmnopqrstuvwxyz0123456789/seg19-abcdefghijklmnopqrstuvwxyz0123456789/seg20-abcdefghijklmnopqrstuvwxyz0123456789/seg21-abcdefghijklmnopqrstuvwxyz0123456789/seg22-abcdefghijklmnopqrstuvwxyz0123456789/seg23-abcdefghijklmnopqrstuvwxyz0123456789/seg24-abcdefghijklmnopqrstuvwxyz0123456789/ | Balanced,Deep | ✓ | ✓ | ✓ | B:✓,D:✓ | ✓ | — |
| `09_inverted.png` | 方向与极性 | 暗底亮码（反色），四周静区为深色背景。 | INVERTED-QR-2026 | Balanced,Deep | ✓ | ✓ | ✓ | B:✓,D:✓ | ✓ | — |
| `10_mirrored.png` | 方向与极性 | 水平镜像二维码，验证镜像码字还原。 | MIRRORED-QR-2026 | Balanced,Deep | ✓ | ✓ | ✓ | B:✓,D:✓ | ✓ | — |
| `11_rotated_23deg.png` | 方向与极性 | 平面二维码顺时针旋转 23 度（双线性/超采样抗锯齿）。 | ROTATED-23-DEGREES-2026 | Fast,Balanced,Deep | ✓ | ✓ | ✓ | F:✓,B:✓,D:✓ | ✓ | — |
| `12_rotated_180deg.png` | 方向与极性 | 倒置 180 度二维码。 | ROTATED-180-DEGREES | Fast,Balanced,Deep | ✓ | ✓ | ✓ | F:✓,B:✓,D:✓ | ✓ | — |
| `13_quiet_zone_2.png` | 方向与极性 | 仅 2 模块静区（低于标准 4 模块），验证近边缘定位图案检测。 | TIGHT-QUIET-ZONE-2 | Balanced,Deep | ✓ | ✓ | ✓ | B:✓,D:✓ | ✓ | — |
| `14_perspective_oblique.png` | 几何变形 | 600x520 画幅上的中等强度透视梯形（上边较短，四角定位图案完整）。 | PERSPECTIVE-OBLIQUE-2026 | Balanced,Deep | ✓ | ✓ | ✓ | B:✓,D:✓ | ✓ | — |
| `15_perspective_small.png` | 几何变形 | 340x280 小画幅 + 强透视 + 倾斜，模拟手机远距离斜拍。 | PERSPECTIVE-SMALL-2026 | Balanced,Deep | ✓ | ✓ | ✓ | B:✓,D:✓ | ✓ | — |
| `16_curved_surface.png` | 几何变形 | 纸张弯曲导致四边向内抛物弯曲（12px 弓形畸变）。 | CURVED-SURFACE-QR-2026 | Balanced,Deep | ✓ | ✓ | ✓ | B:✓,D:✓ | ✓ | — |
| `17_occlusion_white.png` | 遮挡与污损 | Version 4 / EC H，中心 16x16 模块不透明白色遮挡（约 23.5% 面积）。 | OCCLUSION-WHITE-2026 | Balanced,Deep | ✓ | ✓ | ✓ | B:✓,D:✓ | ✓ | — |
| `18_occlusion_black.png` | 遮挡与污损 | Version 4 / EC H，中心 16x16 模块不透明黑色遮挡（约 23.5% 面积）。 | OCCLUSION-BLACK-2026 | Balanced,Deep | ✓ | ✓ | ✓ | B:✓,D:✓ | ✓ | — |
| `19_shadow_gradient.png` | 遮挡与污损 | 从左上到右下递减的强阴影梯度并叠加低对比度压缩，模拟单侧背光。 | SHADOW-GRADIENT-QR-2026 | Balanced,Deep | ✓ | ✓ | ✓ | B:✓,D:✓ | ✓ | — |
| `20_lowcontrast_noise_speckle.png` | 遮挡与污损 | 低对比度（±12 噪声）+ 约 3% 黑白 3x3 污渍斑点；验证软置信擦除防误纠乱码。 | LOW-CONTRAST-NOISE-2026 | Balanced,Deep | ✓ | ✓ | ✓ | B:✓,D:✓ | ✓ | — |
| `21_defocus_blur.png` | 模糊 | 3 像素小模块 + 两次 3x3 高斯失焦模糊。 | DEFOCUS-BLUR-QR-2026 | Balanced,Deep | ✓ | ✓ | ✓ | B:✓,D:✓ | ✓ | — |
| `22_motion_blur.png` | 模糊 | 水平 5 像素均值运动模糊（模拟手持拍摄抖动）。 | MOTION-BLUR-QR-2026 | Balanced,Deep | ✓ | ✓ | ✓ | B:✓,D:✓ | ✓ | — |
| `23_glare_data_balanced.png` | 反光 | 数据区局部高光核心（饱和至 253）+ 洗白晕边，覆盖约 1/4 数据区。 | SPECULAR-GLARE-DATA-2026 | Balanced,Deep | ✓ | ✓ | ✓ | B:✓,D:✓ | ✓ | — |
| `24_glare_finder_edge_deep.png` | 反光 | 高光覆盖左上定位图案边缘，需要 Deep 档增强、开放外圈定位扫描与通道兜底。 | SPECULAR-GLARE-FINDER-2026 | Deep | ✓ | ✓ | ✓ | D:✓ | — | — |
| `25_glare_color_channel_deep.png` | 反光 | 彩色反光模拟：亮度通道近似恒定（约 23），红/蓝通道保留对比；默认/Balanced/Deep 静态入口与实时 Deep 帧彩色通道兜底。 | COLOR-CHANNEL-GLARE-2026 | Deep | — | ✓ | ✓ | B:✓,D:✓ | ✓ | ✓ |
| `26_wrinkle_crease_deep.png` | 褶皱 | 正弦褶皱位移场（振幅 0.70 模块）+ 横向折痕阴影（强度 0.55）。 | WRINKLE-CREASE-ROBUSTNESS-2026 | Deep | ✓ | ✓ | ✓ | D:✓ | — | — |
| `27_far_small_1080p.png` | 远距离小码 | 1920x1080 画布中央，Version 2、1.8px 模块、±10 噪声。 | DISTANT-SMALL-QR-2026 | Balanced,Deep | ✓ | ✓ | ✓ | B:✓,D:✓ | ✓ | — |
| `28_far_small_blur_deep.png` | 远距离小码 | 1920x1080 画布中央，Version 2、2.0px 模块 + 3x3 失焦模糊。 | DISTANT-SMALL-BLUR-2026 | Deep | ✓ | ✓ | ✓ | D:✓ | — | — |
| `29_far_small_multi_2codes.png` | 远距离小码 | 1920x1080 画布左右各一个 Version 2、2.0px 小码 + ±8 噪声，多码模式。 | FAR-LEFT-2026、FAR-RIGHT-2026 | Balanced,Deep | ✓ | ✓ | ✓ | — | ✓ | — |
| `30_multi_4_codes.png` | 多码 | 1000x1000 画幅四角各一个 Version 2 清晰码，验证多码检测与排序去重。 | MULTI-TL、MULTI-TR、MULTI-BR、MULTI-BL | Balanced,Deep | ✓ | ✓ | ✓ | — | ✓ | — |
| `31_multi_mixed_rotated.png` | 多码 | 1000x500 画幅左侧正向码 + 右侧旋转 18 度码，验证多码任意方向识别。 | MIXED-UPRIGHT-2026、MIXED-ROTATED-2026 | Balanced,Deep | ✓ | ✓ | ✓ | — | ✓ | — |
| `32_negative_blank.png` | 负样本 | 纯白空白图片，不得产生任何检测或解码结果。 | 拒绝解码（不误识别） | Fast,Balanced,Deep | ✓ | ✓ | ✓ | — | ✓ | — |
| `33_negative_noise.png` | 负样本 | 400x400 随机灰度噪声，验证不存在二维码误识别。 | 拒绝解码（不误识别） | Fast,Balanced,Deep | ✓ | ✓ | ✓ | — | ✓ | — |
| `34_negative_1d_barcode.png` | 负样本 | 一维条码条纹图案；当前只支持 QR Code，不得误识别为 QR。 | 拒绝解码（不误识别） | Fast,Balanced,Deep | ✓ | ✓ | ✓ | — | ✓ | — |
| `35_negative_damaged_qr.png` | 负样本 | 定位图案完整但数据区超过 70% 被随机破坏，超出 EC L 纠错能力；不得输出错误解码文本。 | 拒绝解码（不误识别） | Fast,Balanced,Deep | ✓ | ✓ | ✓ | — | ✓ | — |
| `36_jpeg_q60_compression.jpg` | 图片格式 | Version 4 / 5px 模块 PNG 转 JPEG（质量 0.60），验证有损压缩容忍度。 | JPEG-COMPRESSION-Q60-2026 | Balanced,Deep | ✓ | ✓ | ✓ | B:✓,D:✓ | ✓ | — |
| `37_jpeg_exif6.jpg` | 图片格式 | JPEG 含 EXIF Orientation=6，像素存储为逆时针旋转 90 度，读取时自动校正方向。 | JPEG-EXIF-ORIENTATION-2026 | Balanced,Deep | ✓ | ✓ | ✓ | B:✓,D:✓ | ✓ | — |
| `38_pure_barcode_mode.png` | 图片格式 | 二维码无静区、紧贴四边；需开启 pureBarcode 选项解码。 | PURE-BARCODE-MODE-2026 | Balanced,Deep | ✓ | ✓ | ✓ | B:✓,D:✓ | ✓ | — |
| `39_clean_emoji_utf8.png` | 基础编解码 | Version 4 / EC M / UTF-8 ECI 26 中英文与 emoji（非 BMP 代理对）混合文本。 | 扫码😀-QCore-2026 | Fast,Balanced,Deep | ✓ | ✓ | ✓ | F:✓,B:✓,D:✓ | ✓ | — |
| `40_mirrored_v10.png` | 方向与极性 | Version 10 水平镜像，覆盖多块交织 + 版本信息区在镜像方向解码。 | MIRRORED-V10-2026 | Balanced,Deep | ✓ | ✓ | ✓ | B:✓,D:✓ | ✓ | — |
| `41_inverted_camera_1080p.png` | 真实场景 | 1080x1920 白色相机取景画面中央放置暗底亮码（296x296），模拟实时扫描 Auto 升级单码路径。 | INVERTED-CAMERA-1080P-2026 | Balanced,Deep | ✓ | ✓ | ✓ | F:✓,B:✓,D:✓ | ✓ | — |
| `42_inverted_rotated_23deg.png` | 方向与极性 | 暗底亮码顺时针旋转 23 度，验证反色恢复与任意角度采样组合。 | INVERTED-ROTATED-23-2026 | Balanced,Deep | ✓ | ✓ | ✓ | F:✓,B:✓,D:✓ | ✓ | — |
| `43_inverted_perspective_oblique.png` | 几何变形 | 600x520 中等透视梯形反色码，验证暗底亮码的透视采样恢复。 | INVERTED-PERSPECTIVE-2026 | Balanced,Deep | ✓ | ✓ | ✓ | F:✓,B:✓,D:✓ | ✓ | — |
| `44_inverted_lowcontrast_noise.png` | 遮挡与污损 | 暗底亮码低对比度（背景 60 / 模块 170）+ ±8 噪声，验证反色低对比度恢复。 | INVERTED-LOW-CONTRAST-2026 | Balanced,Deep | ✓ | ✓ | ✓ | F:✓,B:✓,D:✓ | ✓ | — |
| `45_inverted_shadow_gradient.png` | 遮挡与污损 | 暗底亮码叠加从左上到右下的阴影梯度，验证反色码在单侧背光下的恢复。 | INVERTED-SHADOW-GRADIENT-2026 | Balanced,Deep | ✓ | ✓ | ✓ | F:✓,B:✓,D:✓ | ✓ | — |
| `46_inverted_occlusion_white.png` | 遮挡与污损 | Version 4 / EC H 反色码中心 16x16 模块白色遮挡，验证暗底亮码的遮挡擦除恢复。 | INVERTED-OCCLUSION-WHITE-2026 | Balanced,Deep | ✓ | ✓ | ✓ | F:✓,B:✓,D:✓ | ✓ | — |
| `47_inverted_occlusion_black.png` | 遮挡与污损 | Version 4 / EC H 反色码中心 16x16 模块黑色遮挡，验证暗底亮码的遮挡擦除恢复。 | INVERTED-OCCLUSION-BLACK-2026 | Balanced,Deep | ✓ | ✓ | ✓ | F:✓,B:✓,D:✓ | ✓ | — |
| `48_inverted_defocus_blur.png` | 模糊 | 4 像素模块暗底亮码 + 3x3 失焦模糊，验证反色码模糊恢复。 | INVERTED-DEFOCUS-BLUR-2026 | Balanced,Deep | ✓ | ✓ | ✓ | F:✓,B:✓,D:✓ | ✓ | — |
| `49_inverted_jpeg_q60.jpg` | 图片格式 | 暗底亮码 PNG 转 JPEG（质量 0.60），验证反色码有损压缩容忍度。 | INVERTED-JPEG-Q60-2026 | Balanced,Deep | ✓ | ✓ | ✓ | F:✓,B:✓,D:✓ | ✓ | — |
| `50_mixed_polarity_multi_2codes.png` | 多码 | 900x420 画幅左侧正向码 + 右侧暗底亮码，验证多码模式同时识别两种极性。 | MIXED-NORMAL-POLARITY-2026、MIXED-INVERTED-POLARITY-2026 | Balanced,Deep | ✓ | ✓ | ✓ | — | ✓ | — |
| `51_inverted_far_small_1080p.png` | 远距离小码 | 1920x1080 亮色画面中央约 99px 暗底亮码 + ±5 噪声，模拟远距离拍摄反色码。 | FAR-INVERTED-1080P-2026 | Balanced,Deep | ✓ | ✓ | ✓ | F:✓,B:✓,D:✓ | ✓ | — |
| `52_normal_on_dark_scene_1080p.png` | 真实场景 | 1080x1920 暗色环境（背景 30）中放置正常亮底二维码卡片，验证暗场亮码识别。 | NORMAL-ON-DARK-SCENE-2026 | Fast,Balanced,Deep | ✓ | ✓ | ✓ | F:✓,B:✓,D:✓ | ✓ | — |

## 负样本与不可读检测

| 文件 | 说明 | Balanced 不可读检测数 | 误识别数 |
| --- | --- | --- | --- |
| `32_negative_blank.png` | 纯白空白图片，不得产生任何检测或解码结果。 | 0 | 0 |
| `33_negative_noise.png` | 400x400 随机灰度噪声，验证不存在二维码误识别。 | 14 | 0 |
| `34_negative_1d_barcode.png` | 一维条码条纹图案；当前只支持 QR Code，不得误识别为 QR。 | 0 | 0 |
| `35_negative_damaged_qr.png` | 定位图案完整但数据区超过 70% 被随机破坏，超出 EC L 纠错能力；不得输出错误解码文本。 | 1 | 0 |

说明：纯噪声负样本 `33_negative_noise.png` 经纯噪声预筛后在 Fast/Balanced/Deep 档均约 4–7ms 返回，无任何误识别。

## 代码审查发现与处理

| # | 位置 | 问题 | 影响 | 处理 |
| --- | --- | --- | --- | --- |
| 1 | `QCImage.h/.m`、`QCQR.m`、`QCQRCodec.m`、`QCScannerViewController.m` | 彩色反光图仅部分入口做单通道兜底，实时相机只取亮度 Y 平面 | 亮度平坦的彩色码在默认/Balanced 文件数据入口及实时相机路径无法识别 | 已修复：静态图片非 Fast 档（默认/Balanced/Deep）统一按 R/G/B 单通道回退；实时扫描页 Deep 帧从 NV12 Y/Cb/Cr 重建 R/G/B 通道并复用缓冲与单帧预算 |
| 2 | `CLI/main.m` (`QCJSONEscape`) | 按 UTF-16 `unichar` 用 `%C` 逐字符输出，非 BMP 字符（emoji）可能被拆成非法代理项 | `qore --json` 对 emoji 文本可能输出非法 JSON | 已修复：检测到高低代理对时整体追加原字符串；已用 `39_clean_emoji_utf8.png` 实测解析通过 |
| 3 | `QCScannerViewController.m` (`ensureSessionConfiguredAndStart:`) | sessionQueue block 内通过 `weakSelf.videoOutputQueue` 访问队列 | Controller 在 block 执行前释放时可能向 `setSampleBufferDelegate:queue:` 传入 nil 队列 | 已修复：dispatch 前强持有 `videoQueue` 局部变量并在 block 中使用 |
| 4 | `Scripts/generate_test_images.m` | 负坐标整数除法向零截断导致左侧/上方多画黑条；多码图整画布重绘导致重叠 | 测试图自身生成错误，干扰能力判断 | 已修复：负差值返回 -1；多码改为叠加绘制并修正四角坐标 |
| 5 | `Scripts/run_test_images.m` | 读取清单键名写成 `cgImage_only`（清单为 `cgimage_only`），导致彩色兜底分支从未执行 | 验证矩阵漏测 CGImage 兜底路径 | 已修复：对齐键名，并按推荐档位统计必过项，复测彩色图 Deep 文件/单码/CGImage 全部通过 |

### 低风险审查项修复（已处理）

| 位置 | 说明 | 处理 |
| --- | --- | --- |
| `QCFilters` / `QCBinarizer` | 少量 `malloc`/`calloc` 结果未判空；`QCCLAHE` 输出缓冲失败分支未释放已分配辅助表 | 已修复：CLAHE、双三次放大、面积缩小、Hybrid/Otsu 二值化在分配失败时释放已分配内存并返回空对象；降采样分片缓冲分配失败时跳过该分片；本轮补全 `QCCLAHE` 失败分支 `xBounds/yBounds/luts/cx/cy/xMap` 释放 |
| `QCSauvolaBinarizer` | 外部传入 `initSumOnly` 积分图时 `sqSum == NULL` 会把方差置 0 导致阈值退化 | 已修复：检测到缺失平方积分图时自动重建完整积分图，并新增 `SauvolaBinarizer(sumOnly)` 回归测试 |
| `QCQRDecodeAllGray` / `QCQRDecodeAll` / `QCQRDecodeFile` / `QCQRDecodeRawFile` | 注释写“为空返回 nil”，实际无结果时返回空数组 | 已修复：头文件与实现注释统一为“未找到二维码返回空数组，输入无效或读取失败返回 nil” |
| `QCQRDecodeGray` | `opts == NULL` 时未显式设置 `multi = NO` | 已修复：显式设置 `dOpts.multi = NO`，降低对助手函数默认值的依赖 |

> 性能观察：纯噪声预筛已覆盖 `33_negative_noise.png`，各档位约 4–7ms 返回，无误识别。

## 测试集覆盖说明

- 基础编解码：Version 1/2/3/4/5/10/40、Numeric/Alphanumeric/Byte/UTF-8 ECI、纠错等级 L/M/Q/H、emoji 非 BMP 文本、pureBarcode 无静区贴边。
- 方向与极性：反色、水平镜像（含 Version 10 多块交织与版本信息区）、23°/180° 旋转、左右/四角/旋转混合多码。
- 几何与画质退化：透视斜拍（大/小）、曲面弓形、褶皱位移+折痕阴影、3x3 失焦模糊、水平运动模糊、低对比/噪声/污渍、JPEG Q60、EXIF Orientation=6。
- 反光与彩色：数据区高光、定位图案边缘高光、亮度平坦的彩色反光（静态图片非 Fast 档与实时 Deep 帧 R/G/B 单通道兜底）。
- 远距离小码：1080p 画布 1.8px 模块、2.0px 模糊小码、双小码、远距离 1080p 反色小码。
- 真实场景：1080p 白底相机取景反色码（对应实时扫描 Auto 升级单码路径）、1080p 暗背景正常码卡片。
- 混合极性多码：正向码 + 反色码同画幅同时识别。
- 遮挡与破坏：正常/反色白黑中心遮挡、超纠错破坏负样本；空白、噪声、一维条码负样本。

## 产物清单

- `TestImages/*.png|*.jpg`：52 张测试图片。
- `TestImages/manifest.json`：逐图元数据与期望结果。
- `TestImages/test-results.json`：本次完整验证结果（含各档耗时与解码结果）。
- `Scripts/generate_test_images.m`：测试图生成器（仅依赖 QCore 公开 API 与系统框架）。
- `Scripts/run_test_images.m`：能力矩阵验证器。
- `TestImages/README.md`：测试集使用说明。
