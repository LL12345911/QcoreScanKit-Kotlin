# QcoreScanKit 测试图片集

本目录包含 53 张二维码测试图（含 52 张自动生成图与 1 张真实相册实拍图）与清单（12 个类别），覆盖基础编解码、方向极性、几何变形、反光、模糊、遮挡污损、多码、远距离小码、图片格式、真实场景及负样本等场景。

## 文件说明

| 文件 | 说明 |
| --- | --- |
| `*.png` / `*.jpg` | 测试图片 |
| `manifest.json` | 每张图片的类别、场景、预期文本、推荐档位等元数据 |
| `test-results.json` | 最近一次全量能力矩阵结果 |
| `REPORT.md` | 测试结论、逐图矩阵与代码审查记录 |
| `OneD/` | 一维码测试图片集（32 张，含基础与鲁棒性样本），见 `OneD/README.md` |
| `TwoD/` | 二维条码测试图片集（PDF417 / Data Matrix / Aztec，24 张），见 `TwoD/README.md` |
| `ROBUSTNESS_ONED_TWOD.md` | OneD / TwoD 鲁棒性测试样本、码值与校验报告 |

## 使用方式

1. 用 `QCQRDecodeFile` / `QCQRDecodeAllData` / `QCQRDecode` 加载图片，设置 `QCQROptions.effort` 为 `manifest.json` 中 `recommended_efforts` 推荐的档位。
2. 正样本应解码出 `expected` 中的全部文本（顺序不限）；`expect_no_decode=true` 的负样本应返回空结果。
3. `pure_barcode=true` 时需设置 `opts.pureBarcode = YES`。

## 重新生成与验证

```bash
cd /Users/mars/Desktop/CarolApp/General-Library/QcoreScanKit
xcodebuild -project QcoreScanKit.xcodeproj -scheme QCoreKit -configuration Debug \
  -destination 'platform=macOS' -derivedDataPath /tmp/qcore-robust-tests build
# 编译命令见 Scripts/generate_test_images.m 与 Scripts/run_test_images.m 头部注释
DYLD_FRAMEWORK_PATH=/tmp/qcore-robust-tests/Build/Products/Debug \
  /tmp/generate_test_images /Users/mars/Desktop/CarolApp/General-Library/QcoreScanKit/TestImages
DYLD_FRAMEWORK_PATH=/tmp/qcore-robust-tests/Build/Products/Debug \
  /tmp/run_test_images /Users/mars/Desktop/CarolApp/General-Library/QcoreScanKit/TestImages
```
