# QcoreScanKit 二维码测试图片集

本目录包含 24 张二维码测试图与清单 `manifest.json`，覆盖 PDF417、Data Matrix（ECC 200）与 Aztec，并包含旋转、斜拍、透视、桶形畸变、褶皱、模糊、反光、阴影、局部污损、多码与空白负样本（编号 08–24 为鲁棒性样本）。

## 文件说明

| 文件 | 说明 |
| --- | --- |
| `*.png` | 二维码测试图片（8 位灰度 PNG） |
| `manifest.json` | 文件名、类别、场景、码制、预期文本、是否多码、是否负样本等元数据 |

## 使用方式

1. 使用 `QC2DDecode` / `QC2DDecodeAll` / `QC2DDecodeGray` / `QC2DDecodeGrayAll` 加载图片或灰度缓冲。
2. `multi=true` 的条目设置 `options.multi = YES`；正样本应解码出 `expected` 中全部文本（顺序不限）。
3. `expect_no_decode=true` 的负样本应返回空结果，并返回 `QC2DErrorNotFound`。
4. 可选 `expected_type` 校验结果码制：`PDF417` / `DataMatrix` / `Aztec`；也可通过 `options.enabledTypes` 只开启指定码制。

## 鲁棒性样本（08–24）

鲁棒性样本的完整场景、预期码值与校验结果见 [`../ROBUSTNESS_ONED_TWOD.md`](../ROBUSTNESS_ONED_TWOD.md)。新增样本通过 `Scripts/generate_oned_twod_robust_test_images.m` 生成并自动追加到本目录 `manifest.json`。

## 重新生成与校验

```bash
cd /Users/mars/Desktop/CarolApp/General-Library/QcoreScanKit
# 生成测试图与 manifest.json（仅依赖 Foundation / CoreGraphics / CoreImage / ImageIO）
xcrun clang -fobjc-arc -fmodules -isysroot "$(xcrun --show-sdk-path)" \
  -framework Foundation -framework CoreGraphics -framework CoreImage -framework ImageIO \
  -o /tmp/generate_twod_test_images Scripts/generate_twod_test_images.m
/tmp/generate_twod_test_images TestImages/TwoD

# 使用 QC2D 公开 API 校验全部测试图
xcrun clang -fobjc-arc -fmodules -isysroot "$(xcrun --show-sdk-path)" \
  -I QcoreScanKit/Classes/Core/TwoD \
  -framework Foundation -framework CoreGraphics -framework ImageIO -framework Vision \
  QcoreScanKit/Classes/Core/TwoD/QC2D.m Scripts/run_twod_test_images.m \
  -o /tmp/run_twod_test_images
/tmp/run_twod_test_images TestImages/TwoD
```
