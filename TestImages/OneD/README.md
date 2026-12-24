# QcoreScanKit 一维码测试图片集

本目录包含 32 张一维码测试图与清单 `manifest.json`，除基础码制、附加码、ISBN/ISSN、多码与负样本外，新增斜拍、透视、桶形畸变、褶皱、失焦/运动模糊、反光、阴影梯度与局部污损等鲁棒性样本（编号 18–32）。

## 文件说明

| 文件 | 说明 |
| --- | --- |
| `*.png` | 一维码测试图片（8 位灰度 PNG） |
| `manifest.json` | 文件名、类别、场景、码制、预期文本、是否多码、是否负样本等元数据 |

## 使用方式

1. 使用 `QC1DDecode` / `QC1DDecodeAll` / `QC1DDecodeGray` / `QC1DDecodeGrayAll` 加载图片或灰度缓冲。
2. `multi=true` 的条目设置 `options.multi = YES`；正样本应解码出 `expected` 中全部文本（顺序不限）。
3. `expect_no_decode=true` 的负样本应返回空结果。
4. `expected_addon` 校验 EAN 附加码 `result.addonText`；`expected_book_kind` / `expected_issn` 校验 ISBN/ISSN 业务辅助函数。

## 鲁棒性样本（18–32）

鲁棒性样本的完整场景、预期码值与校验结果见 [`../ROBUSTNESS_ONED_TWOD.md`](../ROBUSTNESS_ONED_TWOD.md)。新增样本通过 `Scripts/generate_oned_twod_robust_test_images.m` 生成并自动追加到本目录 `manifest.json`。

## 重新生成与校验

```bash
cd /Users/mars/Desktop/CarolApp/General-Library/QcoreScanKit
# 生成测试图与 manifest.json（仅依赖 Foundation / CoreGraphics / ImageIO）
xcrun clang -fobjc-arc -fmodules -isysroot "$(xcrun --show-sdk-path)" \
  -I QcoreScanKit/Classes/Core/OneD -I QcoreScanKit/Classes/Core/Public \
  -framework Foundation -framework CoreGraphics -framework ImageIO \
  -o /tmp/generate_oned_test_images Scripts/generate_oned_test_images.m
/tmp/generate_oned_test_images TestImages/OneD

# 使用 QC1D 公开 API 校验全部测试图
xcrun clang -fobjc-arc -fmodules -isysroot "$(xcrun --show-sdk-path)" \
  -I QcoreScanKit/Classes/Core/Public -I QcoreScanKit/Classes/Core/OneD \
  -framework Foundation -framework CoreGraphics -framework ImageIO \
  QcoreScanKit/Classes/Core/OneD/QC1D.m Scripts/run_oned_test_images.m \
  -o /tmp/run_oned_test_images
/tmp/run_oned_test_images TestImages/OneD
```