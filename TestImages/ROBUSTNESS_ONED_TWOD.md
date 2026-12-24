# OneD / TwoD 鲁棒性测试样本与结果

本轮围绕扭曲、褶皱、歪斜、几何变形、反光、模糊、遮挡污损补充了 OneD 15 张、TwoD 17 张样本，并用公开解码 API 回读校验。

- OneD：**32 / 32 通过**（原有 17 张 + 新增 15 张）
- TwoD：**24 / 24 通过**（原有 7 张 + 新增 17 张）
- 生成脚本：`Scripts/generate_oned_twod_robust_test_images.m`
- 清单文件：`TestImages/OneD/manifest.json`、`TestImages/TwoD/manifest.json`

## 本轮库内修复

| 问题 | 处理 | 影响范围 |
| --- | --- | --- |
| 10° 整数角档位之间斜拍漏检（如 35°） | 扫描角度改为 0..90° 内 19 档：先 0/90/10° 粗扫，再补 5/15/25/35…85° 细扫；反向解码覆盖其余象限，总角度数与原先 18 档基本持平 | `QC1DScan.h` |
| 桶形/弯曲码平行线复核失败 | 复核线不再只取“距起点最近”的单一候选，而是按静区闸门遍历可行起点 | `QC1DScan.h` |
| 强阴影/光照梯度下暗侧条空被全局阈值吞掉 | 原 Otsu 解码失败后，对扫描线和复核线追加一次局部均值+标准差对比度归一化兜底；正常路径不执行 | `QC1DScan.h` |

## OneD 样本与码值

| 文件 | 场景 | 码制 | 预期码值 | 结果 |
| --- | --- | --- | --- | --- |
| `18_code128_skew_12deg.png` | 12° 细斜角 | Code 128 | `Code128-ROBUST-2026` | PASS |
| `19_code128_skew_35deg.png` | 35° 斜拍 | Code 128 | `Code128-ROBUST-2026` | PASS |
| `20_code128_perspective.png` | 梯形透视 + 错切 | Code 128 | `Code128-ROBUST-2026` | PASS |
| `21_code128_barrel_distortion.png` | 水平桶形非线性畸变 | Code 128 | `Code128-ROBUST-2026` | PASS |
| `22_code128_wrinkle_wave.png` | 正弦褶皱 + 折痕阴影 | Code 128 | `Code128-ROBUST-2026` | PASS |
| `23_code128_defocus_blur.png` | 3×3 失焦模糊 | Code 128 | `Code128-ROBUST-2026` | PASS |
| `24_code128_motion_blur.png` | 水平运动模糊 | Code 128 | `Code128-ROBUST-2026` | PASS |
| `25_code128_glare.png` | 中段高光反光 | Code 128 | `Code128-ROBUST-2026` | PASS |
| `26_code128_shadow_gradient.png` | 强阴影光照梯度 + 噪声 | Code 128 | `Code128-ROBUST-2026` | PASS |
| `27_code128_occlusion_white.png` | 上半部白色污损 | Code 128 | `Code128-ROBUST-2026` | PASS |
| `28_code128_occlusion_black.png` | 下半部黑色污损 | Code 128 | `Code128-ROBUST-2026` | PASS |
| `29_ean13_wrinkle_wave.png` | EAN-13 褶皱 + 折痕 | EAN-13 | `4006381333931` | PASS |
| `30_code39_perspective.png` | Code 39 梯形透视 | Code 39 | `CODE39-ROBUST` | PASS |
| `31_itf14_glare.png` | ITF-14 右侧强反光 | ITF-14 | `12345678901231` | PASS |
| `32_code128_low_contrast_noise.png` | 低对比度 + 噪声 | Code 128 | `LOW-CONTRAST-1D` | PASS |

## TwoD 样本与码值

| 文件 | 场景 | 码制 | 预期码值 | 结果 |
| --- | --- | --- | --- | --- |
| `08_pdf417_skew_15deg.png` | 15° 细斜角 | PDF417 | `PDF417-ROBUST-2026` | PASS |
| `09_datamatrix_skew_25deg.png` | 25° 斜拍 | Data Matrix | `DM-ROBUST-2026` | PASS |
| `10_aztec_perspective.png` | Aztec 梯形透视 | Aztec | `AZTEC-ROBUST-2026` | PASS |
| `11_pdf417_perspective.png` | PDF417 梯形透视 | PDF417 | `PDF417-ROBUST-2026` | PASS |
| `12_datamatrix_wrinkle_crease.png` | 褶皱 + 折痕阴影 | Data Matrix | `DM-ROBUST-2026` | PASS |
| `13_aztec_wrinkle_crease.png` | 褶皱 + 折痕阴影 | Aztec | `AZTEC-ROBUST-2026` | PASS |
| `14_pdf417_defocus_blur.png` | 3×3 失焦模糊 | PDF417 | `PDF417-ROBUST-2026` | PASS |
| `15_datamatrix_motion_blur.png` | 水平运动模糊 | Data Matrix | `DM-ROBUST-2026` | PASS |
| `16_aztec_glare.png` | 局部高光反光 | Aztec | `AZTEC-ROBUST-2026` | PASS |
| `17_datamatrix_shadow_gradient.png` | 强阴影梯度 + 噪声 | Data Matrix | `DM-ROBUST-2026` | PASS |
| `18_pdf417_low_contrast_noise.png` | 低对比度 + 噪声 | PDF417 | `PDF417-ROBUST-2026` | PASS |
| `19_aztec_occlusion_white.png` | 数据区局部白色污损 | Aztec | `AZTEC-ROBUST-2026` | PASS |
| `20_multi_pdf417_aztec.png` | 同图多码 | PDF417 + Aztec | `PDF417-ROBUST-2026`、`AZTEC-ROBUST-2026` | PASS |
| `21_datamatrix_barrel_distortion.png` | 桶形扭曲 | Data Matrix | `DM-ROBUST-2026` | PASS |
| `22_aztec_barrel_distortion.png` | 桶形扭曲 | Aztec | `AZTEC-ROBUST-2026` | PASS |
| `23_pdf417_barrel_distortion.png` | 桶形扭曲 | PDF417 | `PDF417-ROBUST-2026` | PASS |
| `24_datamatrix_occlusion_white.png` | 内部白色污损 | Data Matrix | `DM-ROBUST-2026` | PASS |

## 复现命令

```bash
cd /Users/mars/Desktop/CarolApp/General-Library/QcoreScanKit

# 1. 生成 OneD / TwoD 鲁棒性样本并追加 manifest
xcrun clang -fobjc-arc -fmodules -isysroot "$(xcrun --show-sdk-path)" \
  -I QcoreScanKit/Classes/Core/Public -I QcoreScanKit/Classes/Core/OneD \
  -I QcoreScanKit/Classes/Core/TwoD \
  -framework Foundation -framework CoreGraphics -framework CoreImage \
  -framework ImageIO -framework Vision \
  QcoreScanKit/Classes/Core/OneD/QC1D.m QcoreScanKit/Classes/Core/OneD/QC1DEncode.m \
  QcoreScanKit/Classes/Core/TwoD/QC2D.m QcoreScanKit/Classes/Core/TwoD/QC2DEncode.m \
  Scripts/generate_oned_twod_robust_test_images.m -o /tmp/generate_oned_twod_robust_test_images
/tmp/generate_oned_twod_robust_test_images TestImages

# 2. 校验 OneD
xcrun clang -fobjc-arc -fmodules -isysroot "$(xcrun --show-sdk-path)" \
  -I QcoreScanKit/Classes/Core/Public -I QcoreScanKit/Classes/Core/OneD \
  -framework Foundation -framework CoreGraphics -framework ImageIO \
  QcoreScanKit/Classes/Core/OneD/QC1D.m Scripts/run_oned_test_images.m \
  -o /tmp/run_oned_test_images
/tmp/run_oned_test_images TestImages/OneD

# 3. 校验 TwoD
xcrun clang -fobjc-arc -fmodules -isysroot "$(xcrun --show-sdk-path)" \
  -I QcoreScanKit/Classes/Core/TwoD \
  -framework Foundation -framework CoreGraphics -framework ImageIO -framework Vision \
  QcoreScanKit/Classes/Core/TwoD/QC2D.m Scripts/run_twod_test_images.m \
  -o /tmp/run_twod_test_images
/tmp/run_twod_test_images TestImages/TwoD
```

## 当前边界

- TwoD 解码后端仍为系统 Vision：本目录褶皱样本振幅约 0.67 个模块（6px 模块下 4px）可通过；振幅继续增大到约 1 个模块以上时 Vision 会失效，属于后续可评估的自研检测/去畸变方向。
- OneD 遮挡样本采用“保留至少一部分完整条高”的污损方式；整条高度被完全截断的条码仍无法恢复。
